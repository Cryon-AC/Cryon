package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * A 1.8.9 client in melee with players that strafe around it and take its knockback, as the packets of the connection:
 * aimed by hand, or by an aura that turns the camera in the movement event. {@link KillAuraSimulation} has the click,
 * sprint and camera order in detail against players that keep their place; here the target moves in every tick, so a
 * hand keeps chasing it and an aura keeps turning.
 * <ul>
 *   <li>A frame handles the server packets that arrived, runs the ticks that are due and then applies the mouse in whole
 *       counts, rounded to float per frame. A tick clicks first (mouse-over with the head yaw of the tick before, live
 *       pitch, reach 3), then sends the flying packet, then moves the other players a step of their interpolation.</li>
 *   <li>The hand follows the player's angular speed one reaction time late and corrects with aimed movements whose speed
 *       is bell-shaped (minimum jerk, the measured shape of fast aimed movements): it cannot start at full speed.</li>
 *   <li>The aura turns a share of the angle left every tick, drawn anew from its range, towards a point of the target,
 *       in whole mouse counts summed over the frames of the tick, and attacks in the same tick if its look hits.</li>
 * </ul>
 * For the rotation, attack, reach and hitbox checks only: the client's own steps are no 1.8.9 physics.
 */
public final class AuraSimulation {

    /** Where on the target the aura aims. */
    public enum Point {
        /** The middle of the body. */
        CENTER,
        /** A new random point of the body for every click. */
        RANDOM,
        /** One of nine fixed points, another every 4-12 ticks (multipoint). */
        MULTI,
        /** A point that drifts smoothly over the body ({@link Profile#wander}). */
        WANDER
    }

    public static final class Profile {
        public double durationMs = 120_000.0D;
        public double fps = 140.0D;
        public double pingMs = 40.0D;
        public double jitterMs = 6.0D;
        public float sensitivity = 0.5F;
        public double cps = 9.0D;
        /** A fight between two pauses lasts one to three times this long. */
        public double fightMs = 4000.0D;
        public int opponents = 1;
        /** Blocks per tick an opponent strafes at most. */
        public double opponentSpeed = 0.22D;
        /** The opponents keep within this many degrees of each other (they come from one side); 0: all around. */
        public double arc;

        /** The hand turns to another opponent after this many hits on one; 0: it stays with the one at its crosshair. */
        public int handSwitches;
        /** The hand sees everything this long ago. */
        public double reactionMs = 120.0D;
        /** The time of the hand's aimed movements, 1: as measured. */
        public double moveScale = 1.0D;
        /** The hand plans its next aimed movement this long after the last one began at the soonest, ms. */
        public double pauseMs = 100.0D;

        /** The aura turns the camera in fights; otherwise the hand does all of it. */
        public boolean aura;
        /** The share of the angle left that a tick closes, drawn anew from this range every tick. */
        public double shareMin = 1.0D;
        public double shareMax = 1.0D;
        public Point point = Point.CENTER;
        /** {@link Point#WANDER}: standard deviation of the drift, blocks. */
        public double wander = 0.3D;
        /** Share of the clicks that swing without attacking. */
        public double missShare;
        /** The look must pass this far inside the hitbox before the aura attacks, blocks. */
        public double inset;
        /** 0: the nearest player; otherwise the next player in range after this many ticks. */
        public int switchTicks;
    }

    private interface Event {
        void apply(ConnectionEvents sink, long nanos);
    }

    private static final class Timed {
        final double t;
        final Event event;

        Timed(double t, Event event) {
            this.t = t;
            this.event = event;
        }
    }

    /** A server packet on its way to the client: an answer to give, or an opponent's position. */
    private static final class Down {
        double at;
        short transaction;
        Opponent opponent;
        double x;
        double z;
    }

    private static final class Opponent {
        final int id;
        // On the server.
        double x;
        double z;
        double knockbackX;
        double knockbackZ;
        double direction;
        double pace = 1.0D;
        double nextTurn;
        double hurtUntil;
        int sentX;
        int sentZ;
        boolean spawned;
        // In the client's view.
        boolean seen;
        double viewX;
        double viewZ;
        double goalX;
        double goalZ;
        int steps;

        Opponent(int id) {
            this.id = id;
        }
    }

    private static final int SELF_ID = 1;
    private static final int FIRST_ID = 10;
    private static final double EYE = 64.0D + 1.62F;
    private static final double REACH = 3.0D;
    /** The distance the opponents keep, blocks. */
    private static final double RING = 2.7D;
    private static final int HISTORY = 64;

    private final Profile p;
    private final Random rnd;
    private final Random auraRnd;
    private final List<Timed> wire = new ArrayList<>();
    private final ArrayDeque<Down> down = new ArrayDeque<>();
    private final Opponent[] opponents;
    private final Vec3 look = new Vec3();
    private final Aabb box = new Aabb();

    private double now;
    /** When the last server tick's packets reach the client. */
    private double lastDown;
    private int transactions;
    private double lastUp;
    private boolean fighting;
    private double phaseEnd = 1500.0D;
    private double nextClick = Double.MAX_VALUE;
    private int clicks;

    // The client's player.
    private long tick;
    private double x;
    private double z;
    private double sentX;
    private double sentZ;
    private int ticksSincePosition;
    private float yaw;
    private float pitch;
    private float headYaw;
    private float sentYaw;
    private float sentPitch;

    // The hand: the angles to its player in the last ticks, the aimed movement under way, pursuit.
    private final double[] seenAt = new double[HISTORY];
    private final double[][] seenYaw;
    private final double[][] seenPitch;
    private int seen;
    private int focus = -1;
    private int hitsOnFocus;
    private double moveStart = -1000.0D;
    private double moveMs = 1.0D;
    private double moveYaw;
    private double movePitch;
    private double nextMove;
    private double pursuit;
    private double pursuitGain = 0.75D;
    private double countsX;
    private double countsY;

    // The aura.
    private int target = -1;
    private long targetSince;
    private double pointSide;
    private double pointHeight = 1.1D;
    private double driftSide;
    private double driftHeight;
    private long pointUntil;

    /** Attacks sent and those that could hurt (the target not in its damage pause). */
    public long attacks;
    public long hits;

    public AuraSimulation(Profile profile, long seed) {
        p = profile;
        rnd = new Random(seed);
        auraRnd = new Random(seed * 31 + 5);
        opponents = new Opponent[p.opponents];
        seenYaw = new double[p.opponents][HISTORY];
        seenPitch = new double[p.opponents][HISTORY];
        for (int i = 0; i < opponents.length; i++) {
            Opponent o = opponents[i] = new Opponent(FIRST_ID + i);
            double angle = p.arc > 0.0D ? Math.toRadians(p.arc) * ((i + 0.5D) / opponents.length - 0.5D)
                    : 2.0D * Math.PI * i / opponents.length + rnd.nextDouble();
            o.x = RING * Math.sin(angle);
            o.z = RING * Math.cos(angle);
            o.direction = rnd.nextBoolean() ? 1.0D : -1.0D;
        }
    }

    public void run(ConnectionEvents sink) {
        write(0.0D, (s, n) -> {
            s.serverJoinGame(n, SELF_ID);
            s.serverGameMode(n, ConnectionEvents.GAME_MODE_SURVIVAL);
            s.serverPlayerPosLook(n, 0.0D, 64.0D, 0.0D, 0.0F, 0.0F, 0);
        });
        now = 100.0D;
        send((s, n) -> s.clientFlying(n, true, 0.0D, 64.0D, 0.0D, true, 0.0F, 0.0F, false));
        double nextServerTick = 50.0D;
        double nextTick = 150.0D;
        double last = now;
        int serverTick = 0;
        while (now < p.durationMs) {
            for (; nextServerTick <= now; nextServerTick += 50.0D) {
                serverTick(nextServerTick, serverTick++);
            }
            while (!down.isEmpty() && down.peek().at <= now) {
                handle(down.poll());
            }
            if (now >= phaseEnd) {
                fighting = !fighting;
                phaseEnd = now + (fighting ? p.fightMs + rnd.nextDouble() * 2.0D * p.fightMs
                        : 1000.0D + rnd.nextDouble() * 1500.0D);
                nextClick = fighting ? now + 150.0D : Double.MAX_VALUE;
                target = -1;
            }
            for (; nextClick <= now; nextClick += clickGap()) {
                clicks++;
            }
            for (; nextTick <= now; nextTick += 50.0D) {
                tick();
            }
            if (!(p.aura && fighting && target >= 0)) {
                hand(now - last);
            }
            last = now;
            now += rnd.nextDouble() < 0.03D / p.fps ? 100.0D + rnd.nextDouble() * 200.0D
                    : 1000.0D / p.fps * (0.7D + 0.6D * rnd.nextDouble());
        }
        // Stable: two events at the same time stay in the order they were written.
        wire.sort((a, b) -> Double.compare(a.t, b.t));
        for (Timed e : wire) {
            e.event.apply(sink, 1_000_000_000L + (long) (e.t * 1_000_000.0D));
        }
    }

    /** A hand's click intervals: about normal, with a slower one now and then. */
    private double clickGap() {
        double mean = 1000.0D / p.cps;
        double gap = mean * (1.0D + 0.22D * rnd.nextGaussian());
        return Math.max(35.0D, rnd.nextDouble() < 0.06D ? gap + mean * (0.4D + rnd.nextDouble()) : gap);
    }

    // ---- wire -----------------------------------------------------------------------------------------------------

    private void write(double t, Event e) {
        wire.add(new Timed(t, e));
    }

    private double oneWay() {
        return p.pingMs / 2.0D + rnd.nextDouble() * p.jitterMs;
    }

    /** A server tick's packets come in one segment. */
    private void arrive(Down packet) {
        packet.at = lastDown;
        down.add(packet);
    }

    private void send(Event e) {
        lastUp = Math.max(lastUp, now + oneWay());
        write(lastUp, e);
    }

    // ---- server ---------------------------------------------------------------------------------------------------

    private static int fixed(double v) {
        return (int) Math.floor(v * 32.0D);
    }

    private void serverTick(double t, int k) {
        lastDown = Math.max(lastDown, t + oneWay());
        transaction(t);
        if (t < 300.0D) {
            return;
        }
        boolean moved = false;
        for (Opponent o : opponents) {
            if (!o.spawned) {
                o.spawned = true;
                o.sentX = fixed(o.x);
                o.sentZ = fixed(o.z);
                int spawnX = o.sentX;
                int spawnZ = o.sentZ;
                write(t, (s, n) -> s.serverSpawnPlayer(n, o.id, spawnX, 64 * 32, spawnZ));
                arrive(position(o));
                moved = true;
                continue;
            }
            strafe(o, t);
            // The tracker sends players every second tick.
            int dx = fixed(o.x) - o.sentX;
            int dz = fixed(o.z) - o.sentZ;
            if (k % 2 == 0 && (dx != 0 || dz != 0)) {
                o.sentX += dx;
                o.sentZ += dz;
                write(t, (s, n) -> s.serverEntityRelativeMove(n, o.id, dx, 0, dz, true));
                arrive(position(o));
                moved = true;
            }
        }
        if (moved) {
            // As the plugin writes them, and every trace has them: one before a batch of moves and one behind it.
            transaction(t);
        }
    }

    private void transaction(double t) {
        short id = (short) -(1 + transactions++ % 32_767);
        write(t, (s, n) -> s.serverTransaction(n, 0, id, false));
        Down down = new Down();
        down.transaction = id;
        arrive(down);
    }

    private static Down position(Opponent o) {
        Down d = new Down();
        d.opponent = o;
        d.x = o.sentX / 32.0D;
        d.z = o.sentZ / 32.0D;
        return d;
    }

    /** Circles the attacker near {@link #RING}, turning back now and then, out of the other opponents' way. */
    private void strafe(Opponent o, double t) {
        if (t >= o.nextTurn) {
            o.nextTurn = t + 250.0D + rnd.nextDouble() * 1100.0D;
            o.direction = rnd.nextDouble() < 0.7D ? -o.direction : o.direction;
            o.pace = 0.6D + 0.4D * rnd.nextDouble();
        }
        double dx = o.x - x;
        double dz = o.z - z;
        double distance = Math.max(0.3D, Math.hypot(dx, dz));
        double out = clamp((RING - distance) * 0.25D, -0.2D, 0.2D);
        if (p.arc > 0.0D) {
            // Bearing from the middle of the arc (+z); beyond half of it the player turns back.
            double bearing = Math.toDegrees(Math.atan2(dx, dz));
            if (Math.abs(bearing) > p.arc / 2.0D) {
                o.direction = bearing > 0.0D ? -1.0D : 1.0D;
            }
        }
        double side = p.opponentSpeed * o.direction * o.pace;
        double moveX = (dx * out + dz * side) / distance + o.knockbackX;
        double moveZ = (dz * out - dx * side) / distance + o.knockbackZ;
        for (Opponent other : opponents) {
            double awayX = o.x - other.x;
            double awayZ = o.z - other.z;
            double gap = Math.hypot(awayX, awayZ);
            if (other != o && gap < 0.9D && gap > 1.0E-3D) {
                moveX += awayX / gap * 0.1D;
                moveZ += awayZ / gap * 0.1D;
            }
        }
        o.x += moveX;
        o.z += moveZ;
        o.knockbackX *= 0.546D;
        o.knockbackZ *= 0.546D;
    }

    // ---- client ---------------------------------------------------------------------------------------------------

    private void handle(Down packet) {
        Opponent o = packet.opponent;
        if (o == null) {
            send((s, n) -> s.clientTransaction(n, 0, packet.transaction, true));
            return;
        }
        o.goalX = packet.x;
        o.goalZ = packet.z;
        o.steps = 3;
        if (!o.seen) {
            o.seen = true;
            o.viewX = packet.x;
            o.viewZ = packet.z;
            o.steps = 0;
        }
    }

    private void tick() {
        tick++;
        int pressed = clicks;
        clicks = 0;
        boolean aura = p.aura && fighting;
        if (!aura) {
            int over = over(headYaw, pitch, 0.0D);
            for (int i = 0; i < pressed; i++) {
                click(over);
            }
        }
        x = 0.7D * Math.sin(tick * 2.0D * Math.PI / 70.0D);
        z = 0.35D * Math.sin(tick * 2.0D * Math.PI / 111.0D);
        if (aura) {
            aura(pressed);
        }
        headYaw = yaw;
        boolean moved = (x - sentX) * (x - sentX) + (z - sentZ) * (z - sentZ) > 9.0E-4D || ticksSincePosition >= 20;
        boolean looked = yaw != sentYaw || pitch != sentPitch;
        double px = x;
        double pz = z;
        float pyaw = yaw;
        float ppitch = pitch;
        send((s, n) -> s.clientFlying(n, moved, px, 64.0D, pz, looked, pyaw, ppitch, true));
        ticksSincePosition++;
        if (moved) {
            sentX = x;
            sentZ = z;
            ticksSincePosition = 0;
        }
        sentYaw = yaw;
        sentPitch = pitch;
        for (Opponent o : opponents) {
            if (o.steps > 0) {
                o.viewX += (o.goalX - o.viewX) / o.steps;
                o.viewZ += (o.goalZ - o.viewZ) / o.steps;
                o.steps--;
            }
        }
        see();
    }

    private void click(int over) {
        send((s, n) -> s.clientSwing(n));
        if (over < 0) {
            return;
        }
        Opponent o = opponents[over];
        send((s, n) -> s.clientAttack(n, o.id));
        attacks++;
        if (p.handSwitches > 0 && !p.aura && over == focus && ++hitsOnFocus >= p.handSwitches) {
            hitsOnFocus = 0;
            focus = other(over);
            // It knows where the next one is and turns at once.
            nextMove = now;
            moveStart = Math.min(moveStart, now - moveMs);
        }
        if (now >= o.hurtUntil) {
            hits++;
            o.hurtUntil = now + 500.0D;
            double dx = o.x - x;
            double dz = o.z - z;
            double distance = Math.max(0.2D, Math.hypot(dx, dz));
            o.knockbackX += dx / distance * 0.32D;
            o.knockbackZ += dz / distance * 0.32D;
        }
    }

    /** The other player nearest to the crosshair that is in reach, or the same one. */
    private int other(int last) {
        int best = last;
        double least = 110.0D;
        for (int i = 0; i < opponents.length; i++) {
            double away = Math.abs(yawTo(opponents[i].viewX, opponents[i].viewZ) - yaw);
            // The one hit longest ago first, as far as the hand sees it.
            double cost = away + (now < opponents[i].hurtUntil ? 40.0D : 0.0D);
            if (i != last && opponents[i].seen && distance(opponents[i]) <= REACH + 0.2D && cost < least) {
                least = cost;
                best = i;
            }
        }
        return best;
    }

    /** The nearest player the look hits within reach, at least {@code inset} inside its box, or -1. */
    private int over(float lookYaw, float lookPitch, double inset) {
        LookVector.vanilla(lookYaw, lookPitch, look);
        int hit = -1;
        double nearest = REACH;
        for (int i = 0; i < opponents.length; i++) {
            if (opponents[i].seen) {
                box.setPlayer(opponents[i].viewX, 64.0D, opponents[i].viewZ).expand((float) (0.1D - inset));
                double entry = look.length()
                        * Intersections.rayEntryDistance(x, EYE, z, look.x, look.y, look.z, box);
                if (entry <= nearest) {
                    nearest = entry;
                    hit = i;
                }
            }
        }
        return hit;
    }

    private double yawTo(double toX, double toZ) {
        double angle = Math.toDegrees(Math.atan2(-(toX - x), toZ - z));
        return yaw + Math.IEEEremainder(angle - yaw, 360.0D);
    }

    private double pitchTo(double toX, double height, double toZ) {
        return -Math.toDegrees(Math.atan2(64.0D + height - EYE, Math.hypot(toX - x, toZ - z)));
    }

    /** Distance from the eye to the player's hitbox, seen from above. */
    private double distance(Opponent o) {
        return Math.hypot(Math.max(0.0D, Math.abs(o.viewX - x) - 0.4D), Math.max(0.0D, Math.abs(o.viewZ - z) - 0.4D));
    }

    /** Turns the camera by whole mouse counts, rounded to float in every frame ({@code Entity.setAngles}). */
    private void turn(int counts, int countsDown, int frames) {
        float f = p.sensitivity * 0.6F + 0.2F;
        float f1 = f * f * f * 8.0F;
        int doneX = 0;
        int doneY = 0;
        for (int i = 1; i <= frames; i++) {
            int toX = Math.round((float) counts * i / frames);
            int toY = Math.round((float) countsDown * i / frames);
            yaw = (float) ((double) yaw + (double) ((float) (toX - doneX) * f1) * 0.15D);
            pitch = (float) ((double) pitch - (double) ((float) (toY - doneY) * f1) * 0.15D);
            pitch = Math.max(-90.0F, Math.min(90.0F, pitch));
            doneX = toX;
            doneY = toY;
        }
    }

    /** Degrees per mouse count. */
    private double step() {
        float f = p.sensitivity * 0.6F + 0.2F;
        return 0.15D * (f * f * f * 8.0F);
    }

    // ---- hand -----------------------------------------------------------------------------------------------------

    /** Remembers where the hand's player is: the one nearest to the crosshair, the same as long as it can. */
    private void see() {
        int nearest = -1;
        double least = Double.MAX_VALUE;
        for (int i = 0; i < opponents.length; i++) {
            Opponent o = opponents[i];
            double cost = Math.abs(yawTo(o.viewX, o.viewZ) - yaw) + 12.0D * distance(o) - (i == focus ? 45.0D : 0.0D);
            if (o.seen && cost < least) {
                least = cost;
                nearest = i;
            }
        }
        if (p.handSwitches == 0 || focus < 0) {
            focus = nearest;
        }
        seenAt[seen % HISTORY] = now;
        for (int i = 0; i < opponents.length; i++) {
            seenYaw[i][seen % HISTORY] = yawTo(opponents[i].viewX, opponents[i].viewZ);
            seenPitch[i][seen % HISTORY] = pitchTo(opponents[i].viewX, 1.1D, opponents[i].viewZ);
        }
        seen++;
    }

    /** One frame of the hand: pursuit, the aimed movement under way, tremor. */
    private void hand(double dt) {
        double oldYaw = countsX;
        double oldPitch = countsY;
        double turnYaw = rnd.nextGaussian() * 0.012D * dt;
        double turnPitch = rnd.nextGaussian() * 0.012D * dt;
        int i = seen - 1;
        while (i > 0 && i > seen - HISTORY + 1 && seenAt[i % HISTORY] > now - p.reactionMs) {
            i--;
        }
        boolean chases = fighting && i > 0 && focus >= 0 && opponents[focus].seen;
        double speed = chases ? Math.IEEEremainder(seenYaw[focus][i % HISTORY] - seenYaw[focus][(i - 1) % HISTORY],
                360.0D) / 50.0D : 0.0D;
        // A hand's gain wanders: a perfectly even pursuit beside the target would be a fixed share of the angle left.
        pursuitGain += (0.75D - pursuitGain) * dt / 200.0D + rnd.nextGaussian() * 0.35D * Math.sqrt(dt / 100.0D);
        pursuit += (clamp(pursuitGain * speed, -0.6D, 0.6D) - pursuit) * Math.min(1.0D, dt / 60.0D);
        turnYaw += pursuit * dt;
        if (now >= moveStart + moveMs && now >= nextMove) {
            aimMovement(chases, i, speed);
        }
        double part = bell((now + dt - moveStart) / moveMs) - bell((now - moveStart) / moveMs);
        countsX += (turnYaw + moveYaw * part) / step();
        countsY -= (turnPitch + movePitch * part) / step();
        turn((int) (Math.floor(countsX) - Math.floor(oldYaw)), (int) (Math.floor(countsY) - Math.floor(oldPitch)), 1);
    }

    /** Plans the next aimed movement: onto the player if it is off the crosshair, or a look around between fights. */
    private void aimMovement(boolean chases, int i, double speed) {
        moveStart = now;
        if (chases) {
            // Extrapolates part of the way the player went during the reaction time, towards somewhere on the body: half
            // of the legit traces' turns end more than 5 degrees off the centre, a tenth more than 13.
            moveYaw = Math.IEEEremainder(seenYaw[focus][i % HISTORY] + 0.7D * p.reactionMs * speed - yaw, 360.0D);
            movePitch = seenPitch[focus][i % HISTORY] - pitch;
            nextMove = now + p.pauseMs * (1.0D + 1.2D * rnd.nextDouble());
            if (Math.hypot(moveYaw, movePitch) < 7.0D) {
                moveYaw = 0.0D;
                movePitch = 0.0D;
            } else {
                moveYaw += rnd.nextGaussian() * 5.0D;
                movePitch += rnd.nextGaussian() * 4.0D;
            }
        } else {
            moveYaw = rnd.nextGaussian() * 30.0D;
            movePitch = rnd.nextGaussian() * 6.0D - pitch * 0.5D;
            nextMove = now + 400.0D + rnd.nextDouble() * 1200.0D;
        }
        double size = Math.hypot(moveYaw, movePitch);
        // The first movement falls short, a second one corrects.
        moveYaw *= 0.92D + 0.07D * rnd.nextGaussian();
        movePitch *= 0.92D + 0.07D * rnd.nextGaussian();
        // Fitts' law, fitted to the turns of 20+ degrees onto a player in every legit trace: 180 ms for 25 degrees,
        // 300 ms for 52, 480 ms for 150, half of them within 17 % of that.
        moveMs = Math.max(150.0D, 125.0D * Math.log(1.0D + size / 4.0D) / Math.log(2.0D) - 180.0D)
                * Math.exp(0.25D * rnd.nextGaussian()) * p.moveScale;
    }

    /** The share of an aimed movement done after the share {@code u} of its time: minimum jerk, fastest at 42 %. */
    private static double bell(double u) {
        double w = Math.pow(clamp(u, 0.0D, 1.0D), 0.8D);
        return w * w * w * (10.0D - 15.0D * w + 6.0D * w * w);
    }

    // ---- aura -----------------------------------------------------------------------------------------------------

    /** The movement event of a fight's tick: pick a target, turn towards it, attack once per click if the look hits. */
    private void aura(int pressed) {
        int last = target;
        target = select();
        if (target != last) {
            targetSince = tick;
        }
        if (target >= 0) {
            Opponent o = opponents[target];
            movePoint(pressed > 0);
            double dx = o.viewX - x;
            double dz = o.viewZ - z;
            double distance = Math.max(0.1D, Math.hypot(dx, dz));
            double aimX = o.viewX - dz / distance * pointSide;
            double aimZ = o.viewZ + dx / distance * pointSide;
            double share = p.shareMin + auraRnd.nextDouble() * (p.shareMax - p.shareMin);
            turn((int) Math.round((yawTo(aimX, aimZ) - yaw) * share / step()),
                    (int) Math.round((pitch - pitchTo(aimX, pointHeight, aimZ)) * share / step()),
                    Math.max(1, (int) Math.round(p.fps / 20.0D * (0.8D + 0.4D * auraRnd.nextDouble()))));
        }
        for (int i = 0; i < pressed; i++) {
            click(auraRnd.nextDouble() < p.missShare || over(yaw, pitch, p.inset) < 0 ? -1 : over(yaw, pitch, 0.0D));
        }
    }

    private int select() {
        if (p.switchTicks > 0) {
            if (target >= 0 && tick - targetSince < p.switchTicks && distance(opponents[target]) <= REACH + 0.3D) {
                return target;
            }
            for (int k = 1; k <= opponents.length; k++) {
                int i = (Math.max(0, target) + k) % opponents.length;
                if (opponents[i].seen && distance(opponents[i]) <= REACH) {
                    return i;
                }
            }
            return -1;
        }
        int nearest = -1;
        double least = REACH + 0.3D;
        for (int i = 0; i < opponents.length; i++) {
            double distance = distance(opponents[i]) - (i == target ? 0.8D : 0.0D);
            if (opponents[i].seen && distance < least) {
                least = distance;
                nearest = i;
            }
        }
        return nearest;
    }

    /** Moves the aim point over the body: {@link #pointSide} to the side, {@link #pointHeight} above the feet. */
    private void movePoint(boolean clicked) {
        switch (p.point) {
            case RANDOM:
                if (clicked) {
                    pointSide = (auraRnd.nextDouble() - 0.5D) * 0.6D;
                    pointHeight = 0.3D + auraRnd.nextDouble() * 1.3D;
                }
                break;
            case MULTI:
                if (tick >= pointUntil) {
                    int spot = auraRnd.nextInt(9);
                    pointSide = (spot % 3 - 1) * 0.22D;
                    pointHeight = 0.5D + 0.5D * (spot / 3);
                    pointUntil = tick + 4 + auraRnd.nextInt(9);
                }
                break;
            case WANDER:
                // An autoregressive drift: 0.9 of the last tick's offset is kept.
                driftSide = 0.9D * driftSide + Math.sqrt(0.19D) * auraRnd.nextGaussian();
                driftHeight = 0.9D * driftHeight + Math.sqrt(0.19D) * auraRnd.nextGaussian();
                pointSide = clamp(driftSide * p.wander, -0.38D, 0.38D);
                pointHeight = clamp(1.1D + driftHeight * p.wander, 0.1D, 1.75D);
                break;
            default:
        }
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
