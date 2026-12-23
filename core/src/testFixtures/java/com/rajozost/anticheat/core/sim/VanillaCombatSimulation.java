package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Discrete-event simulation of one 1.8.9 client (the attacker) fighting one other player on a server, used as a
 * ground-truth generator. The client side follows the decompiled 1.8.9 behaviour the core models
 * (docs/reference/client-1.8.9.md): packets are processed in frame batches before ticks, mouse-over runs at tick
 * start with the head yaw from the previous tick and the live pitch, other players interpolate over 3 ticks,
 * positions are sent only after moving more than 0.03 blocks or every 20 ticks.
 *
 * <p>The network delivers packets in order with configurable latency and jitter. The server writes one own
 * transaction per tick and moves the target every 2 ticks. The resulting server-side wire log is replayed into
 * {@link ConnectionEvents} in arrival/write order.
 *
 * <p>{@code reach} sets the cheat: the simulated client attacks whenever its mouse-over ray hits within that
 * distance. {@code reach <= 3.0} is a vanilla client.
 */
public final class VanillaCombatSimulation {

    public static final class Config {
        public long seed = 1;
        public int ticks = 2000;
        /**
         * Where in the server's tick the client's ticks run, as a share of it; below 0: the seed's first draw (seeds
         * close to each other give nearly the same one).
         */
        public double tickPhase = -1.0D;
        public double reach = 3.0;
        public double baseLatencyMs = 40;
        public double jitterMs = 15;
        /** Probability per tick of attempting a click when aiming. */
        public double clickChance = 0.6;
        /** Aim noise in degrees. */
        public double aimNoiseDeg = 2.0;
        /** Target speed in blocks per tick. */
        public double targetSpeed = 0.22;
        /** Only attack when the hit distance is above this (to focus adversarial runs on cheating hits). */
        public double minHitDistance = 0.0;
        /** Send a transaction right after each burst of entity updates, as the platform adapter does. */
        public boolean postTransaction = true;
        /** The target is a mob of this {@code MobSizes} type (spawned with {@code S0F}, hit on its box); -1: a player. */
        public int mobType = -1;
        /** Probability per tick of a right click (block-hit) when the mouse-over ray hits within {@link #interactReach}. */
        public double rightClickChance = 0.0;
        /** Reach of right clicks: 3.0 for a vanilla client, larger for an aura AutoBlock range. */
        public double interactReach = 3.0;
        /** Client tick at which a cheat is switched on mid-session (ShiftA), -1: never. */
        public long switchTick = -1;
        /** Reach, aim noise and click chance from {@link #switchTick} on. */
        public double switchReach = 3.0;
        public double switchAimNoiseDeg = 2.0;
        public double switchClickChance = 0.6;
        /** Misplace: the client shows the target this much closer, horizontally (pick, hits and hit points). */
        public double misplace = 0.0;
        /** Hitbox cheat: the mouse-over ray hits the target box grown by this much on every side (0: vanilla). */
        public double hitboxExpand = 0.0;
        /** Hitbox cheat: the target box's top this much higher in the mouse-over (0: vanilla). */
        public double hitboxTop = 0.0;
        /** Height above the target's feet the player aims at (0.9: the middle of the box). */
        public double aimHeight = 0.9;
        /** The attacker's feet this much above the target's (a ledge); negative: below. */
        public double rise = 0.0;
        /** 1.13+: the player swims: it sprints, with its eyes 0.4 above its feet. */
        public boolean swimming;
        /**
         * Box-moving reach (Drip Lite style): the mouse-over ray hits the target's box moved this much horizontally
         * towards the viewer, while the target keeps its position, so hit points are relative to the unmoved target.
         */
        public double boxShift = 0.0;
        /** Reach cheat: chance that a hit farther than 3.0 is taken (drawn only below 1, so 1 keeps the draws). */
        public double farHitChance = 1.0;
        /**
         * Ack-only hold: from client tick {@link #ackHoldFromTick} on, every transaction answer is written this long
         * after the client handled it. The client still handles (and shows) everything on time, so the server thinks
         * it shows the target where it was this long ago.
         */
        public long ackHoldMs;
        public long ackHoldFromTick = 600;
        /**
         * With a hold: only the answers to transactions written right after a target update are held (and what must
         * follow them in order), so every other round trip stays the connection's own.
         */
        public boolean ackHoldAfterMoves;
        /**
         * With a hold: a hit farther than 3.0 is only taken when the same ray also enters, within 3.0, the box this
         * client showed {@link #ackHoldMs} earlier (where the server thinks it is shown), as a cheat that knows its
         * own hold aims its reach.
         */
        public boolean smartReach;
        /** Every this many server ticks the target is destroyed and spawned again where it is (respawn); 0: never. */
        public int respawnEveryTicks;
        /** Every this many server ticks the server teleports the attacker to where it stands (S08); 0: never. */
        public int teleportEveryTicks;
        /**
         * After handling a respawn or a teleport, the client withholds every transaction answer (and the teleport's
         * {@code C06}) this long and takes hits within {@link #holdReach} meanwhile.
         */
        public long eventHoldMs;
        public double holdReach = 3.0;
        /**
         * The client's release ({@code Protocols}): its pick border, sneaking eye, look formula and pick yaw, and move
         * threshold. 1.9+ send no flying packet for a tick without movement or rotation (ViaVersion on a Bukkit
         * server ticks them directly) unless {@link #tickEnd}.
         */
        public int protocol = 47;
        /** The translator ends each tick with a flying packet ({@code ConnectionEvents.clientTickEnd}; 1.21.2+). */
        public boolean tickEnd;
        /**
         * Chance per tick that the player starts an idle stretch: neither moves nor turns for 1 to {@link #idleTicksMax}
         * ticks (clicks go on), so a 1.9+ client sends no flying packet in those ticks.
         */
        public double idleChance;
        public int idleTicksMax = 8;
        /** Chance per frame that the next frame comes {@link #stallMs} late, then the missed ticks run in one frame. */
        public double stallChance;
        public long stallMs = 250;
        /**
         * Cheat: every this many ticks the client leaves out the tick's flying packet although it moved or turned
         * (its next packet carries both ticks' movement), to make its ticks unknown to the server; 0: never.
         */
        public int skipEvery;
        /**
         * Ground movement instead of the random walk: input acceleration per tick (0.13 sprinting, 0.098 walking) in a
         * direction relative to the target (towards, away or strafing, changed every 10 to 30 ticks), the 1.9+ order
         * (input, move, friction 0.546). Idle stretches drop the input, so the player slows down to a stop. 0: off.
         */
        public double moveAccel;
        /** Chance per target update of a teleport ({@code S18}) instead of a relative move. */
        public double teleportChance = 0.02;
        /** Chance per odd server tick of a rotation-only packet ({@code S16}) for the target. */
        public double rotationChance;
        /**
         * ViaVersion 5.13+: a 1.9-1.14.4 client gets a rotation-only packet right after every teleport of the target,
         * which the server does not see.
         */
        public boolean viaTeleportRotation;
        /**
         * Cheat ("movement blink"): every {@link #flyingHoldEvery} ticks from tick 600 on, the client holds its tick
         * packets (flying packet, sprint/sneak actions) of this many ticks while it keeps handling the server's
         * packets, answering them and ticking (its own view stays fresh), then sends them at once before its next
         * tick; 0: never.
         */
        public int flyingHoldTicks;
        public int flyingHoldEvery = 40;
        /**
         * With a flying hold: the attack is banked. One the vanilla mouse-over allows (within 3.0) in the hold's first
         * tick is sent only at the end of the hold, right before the held packets, so it belongs to that first tick
         * whatever the target did meanwhile (backtrack by the hold). Without it, attacks go out at once, ahead of their
         * tick's held flying packet (KillAuraA and BadPacketsK see the answers between them).
         */
        public boolean flyingHoldBank;
        /** Blocks around the fight: the client attacks only a target its ray meets before them. Null: none. */
        public Blocks blocks;
        /** Cheat: attacks through the blocks and the bystander. */
        public boolean throughWalls;
        /**
         * Another player standing at {x, z} (y 64), who sneaks now and then: the client attacks whoever its ray meets
         * first. Null: none.
         */
        public double[] bystander;
        /**
         * 1.9-1.13.2: the bystander's box, shrunk by a sneak, does not grow back ({@code EntityPlayer.updateSize}
         * grows it only where it is free of blocks).
         */
        public boolean bystanderStaysLow;
        /**
         * 1.21.11+ ({@code Protocols.picksWithItemRange}): the client holds an item, to which ViaVersion gives an attack
         * range, so it picks with that first: the head yaw, the box grown by 0.1, a ray of 3 plus its motion along the
         * look, the attack only with the hit point within 3.1 (a reach cheat adds its excess to that). False: fists,
         * the normal pick only.
         */
        public boolean holdsItem = true;
        /**
         * The server's own protocol: a modern one (1.20.5+) sends the target's moves in 1/4096 blocks and its spawn and
         * position syncs in blocks ({@code ServerEntity.sendChanges}), and its items have no attack range.
         */
        public int serverProtocol = 47;
        /** Modern server: chance per odd server tick that the target takes another pose (its metadata). */
        public double poseChance;
        /** Modern server: chance per odd server tick of a new scale for the target or the attacker, or a new reach. */
        public double attributeChance;
        /** Modern server: chance per odd server tick that the attacker starts or stops gliding, as the server tells it. */
        public double glideChance;
        /** Modern server: chance per move of the target that it is 4 to 7 blocks long (a pearl, a chorus fruit). */
        public double leapChance;
    }

    /** The blocks a client ray-traces. */
    public interface Blocks {
        /** Distance from the eye along the unit look to where the ray stops, infinite if no block is in the way. */
        double stop(double eyeX, double eyeY, double eyeZ, double lookX, double lookY, double lookZ);
    }

    /** One attack the simulated client made, with the distance its own mouse-over measured. */
    public static final class TrueAttack {
        public final long clientTick;
        public final double distance;
        /** The attacker's feet and the target as this client had them when it picked. */
        public final double feetX;
        public final double feetY;
        public final double feetZ;
        public final double targetX;
        public final double targetY;
        public final double targetZ;

        TrueAttack(long clientTick, double distance, double feetX, double feetY, double feetZ, double targetX,
                   double targetY, double targetZ) {
            this.clientTick = clientTick;
            this.distance = distance;
            this.feetX = feetX;
            this.feetY = feetY;
            this.feetZ = feetZ;
            this.targetX = targetX;
            this.targetY = targetY;
            this.targetZ = targetZ;
        }
    }

    private interface WireEvent {
        void apply(ConnectionEvents sink, long nanos);
    }

    private static final class Timed {
        final long nanos;
        final long order;
        final WireEvent event;

        Timed(long nanos, long order, WireEvent event) {
            this.nanos = nanos;
            this.order = order;
            this.event = event;
        }
    }

    private static final int TARGET_ID = 42;
    public static final int BYSTANDER_ID = 43;
    private static final long TICK = 50_000_000L;

    private final Config cfg;
    private final Random random;
    private final List<Timed> wire = new ArrayList<>();
    private final List<TrueAttack> attacks = new ArrayList<>();
    private long order;

    // Network: in-order delivery.
    private long lastToClient;
    private long lastToServer;

    // Server-side target state.
    private double targetX = 2.0, targetY = 64.0, targetZ = 2.0;
    private double targetVx, targetVz;
    private int sentFx, sentFy, sentFz;
    /** Modern server: the last position it sent ({@code VecDeltaCodec}'s base on the server). */
    private double sentX, sentY, sentZ;
    /** The player's own reach, eye scale and the target's box, as the client has them. */
    private double cRange = 3.0;
    private float cScale = 1.0F;
    private float cScaleNext = 1.0F;
    private int ePose;
    private float eScale = 1.0F;
    private float eScaleNext = 1.0F;
    /** A client before 1.14 shows a sleeping target up to 0.4 off its place ({@code EntityPlayer.trySleep}). */
    private double eAsideX;
    private double eAsideZ;
    /** Own glide: told by the server, as the client has it, and its eye. */
    private boolean glides;
    private boolean cGlides;
    private boolean cLowEye;
    /** ViaBackwards' {@code PlayerStorage}: the sneak state it last heard, and the one it last told the server. */
    private boolean trackedSneak;
    private boolean toldSneak;
    private float eWidth = 0.6F;
    private float eHeight = 1.8F;

    // Packets in flight to the client: delivery time and an action on the client.
    private final ArrayDeque<long[]> toClientTimes = new ArrayDeque<>();
    private final ArrayDeque<Runnable> toClientActions = new ArrayDeque<>();

    // Client state.
    private double cPosX = 0.0, cPosY = 64.0, cPosZ = 0.0;
    private double lastSentX = Double.NaN, lastSentY, lastSentZ;
    private int positionTicks;
    private float cYaw, cPitch, headYaw, lastSentYaw, lastSentPitch;
    private boolean sneaking, sentSneaking;
    // Client's view of the target.
    private final ClientEntityView view;
    private boolean eSpawned;
    private long clientTick;
    // The bystander: on the server, and the height the client shows (0 before the spawn arrived).
    private boolean bSneaking;
    private double bHeight;

    public VanillaCombatSimulation(Config cfg) {
        this.cfg = cfg;
        this.random = new Random(cfg.seed);
        this.view = new ClientEntityView(cfg.protocol, cfg.serverProtocol, cfg.mobType >= 0, 263L);
        this.cPosY += cfg.rise;
    }

    public List<TrueAttack> attacks() {
        return attacks;
    }

    private static final int SELF_ID = 1;
    // Answers the client withholds, in order: release time, and the answer.
    private final ArrayDeque<long[]> heldTimes = new ArrayDeque<>();
    private final ArrayDeque<WireEvent> heldAnswers = new ArrayDeque<>();
    private long heldLast;
    /** The client withholds answers until this time (eventHoldMs after a respawn or teleport). */
    private long eventHoldUntil = -1;
    // smartReach: the view of a client that handles every target update ackHoldMs later (the server's model).
    private final ArrayDeque<double[]> lagUpdates = new ArrayDeque<>();
    private double lagX, lagY, lagZ, lagTx, lagTy, lagTz;
    private int lagInc;
    private boolean lagSpawned;

    /** smartReach: the client handled a target update {x, y, z, teleport-or-spawn (1) or move (0)} now. */
    private void lagUpdate(double x, double y, double z, boolean jump) {
        if (cfg.smartReach) {
            lagUpdates.addLast(new double[]{currentFrameTime + cfg.ackHoldMs * 1_000_000L, x, y, z, jump ? 1 : 0});
        }
    }

    private void lagApply(long frameTime) {
        while (!lagUpdates.isEmpty() && lagUpdates.peekFirst()[0] <= frameTime) {
            double[] u = lagUpdates.pollFirst();
            if (u[4] == 1 && !lagSpawned) {
                lagX = lagTx = u[1];
                lagY = lagTy = u[2];
                lagZ = lagTz = u[3];
                lagInc = 0;
                lagSpawned = true;
            } else {
                lagTx = u[1];
                lagTy = u[2];
                lagTz = u[3];
                lagInc = 3;
            }
        }
    }

    /** The client writes an answer now, or later while it withholds them (in order). */
    private void answer(WireEvent e, boolean afterMove) {
        long release = currentFrameTime;
        if (cfg.ackHoldMs > 0 && clientTick >= cfg.ackHoldFromTick && (afterMove || !cfg.ackHoldAfterMoves)) {
            release += cfg.ackHoldMs * 1_000_000L;
        }
        if (currentFrameTime < eventHoldUntil) {
            release = Math.max(release, eventHoldUntil);
        }
        release = Math.max(release, heldLast);
        if (release <= currentFrameTime && heldAnswers.isEmpty()) {
            toServerAt(currentFrameTime, e);
            return;
        }
        heldLast = release;
        heldTimes.addLast(new long[]{release});
        heldAnswers.addLast(e);
    }

    private void releaseAnswers(long frameTime) {
        while (!heldTimes.isEmpty() && heldTimes.peekFirst()[0] <= frameTime) {
            heldTimes.pollFirst();
            toServerAt(frameTime, heldAnswers.pollFirst());
        }
    }

    private boolean eventHolding() {
        return currentFrameTime < eventHoldUntil;
    }

    private void startEventHold() {
        if (cfg.eventHoldMs > 0) {
            eventHoldUntil = currentFrameTime + cfg.eventHoldMs * 1_000_000L;
        }
    }

    /** Runs the simulation and replays the server-side wire log into {@code sink}. */
    public void run(ConnectionEvents sink) {
        long serverTime = 0;
        double phase = random.nextDouble();
        long clientTime = 1_000_000L + (long) ((cfg.tickPhase >= 0.0D ? cfg.tickPhase : phase) * TICK);
        long nextClientTick = clientTime;

        if (cfg.serverProtocol != 47) {
            wire.add(new Timed(serverTime, order++, (s, n) -> s.serverVersion(n, cfg.serverProtocol)));
        }
        if (cfg.protocol != 47) {
            final int protocol = cfg.protocol;
            wire.add(new Timed(serverTime, order++, (s, n) -> s.clientVersion(n, protocol)));
            if (cfg.tickEnd) {
                wire.add(new Timed(serverTime, order++, (s, n) -> s.clientTickEnd(n)));
            }
        }
        if (cfg.teleportEveryTicks > 0 || cfg.moveAccel > 0 || cfg.serverProtocol != 47) {
            wire.add(new Timed(serverTime, order++, (s, n) -> s.serverJoinGame(n, SELF_ID)));
        }
        if (cfg.swimming) {
            wire.add(new Timed(serverTime, order++,
                    (s, n) -> s.clientEntityAction(n, ConnectionEvents.ACTION_START_SPRINTING)));
        }
        spawnTarget(serverTime, false);
        if (cfg.bystander != null) {
            final int bx = floor32(cfg.bystander[0]), bz = floor32(cfg.bystander[1]);
            toClient(serverTime, (s, n) -> s.serverSpawnPlayer(n, BYSTANDER_ID, bx, 64 * 32, bz),
                    () -> bHeight = (double) 1.8F);
        }

        short txId = 0;
        int serverTick = 0;
        long end = (long) cfg.ticks * TICK;
        long frameTime = 0;
        while (serverTime < end || frameTime < end) {
            // Advance whichever side is earlier: server tick or client frame.
            long nextFrame = frameTime + 4_000_000L + (long) (random.nextDouble() * 20_000_000L);
            if (cfg.stallChance > 0 && random.nextDouble() < cfg.stallChance) {
                nextFrame += cfg.stallMs * 1_000_000L;
            }
            if (serverTime <= nextFrame) {
                serverTick(serverTick++, serverTime, txId);
                serverTime += TICK;
            } else {
                frameTime = nextFrame;
                currentFrameTime = frameTime;
                // Process all packets delivered by now (frame batch), then run due ticks.
                while (!toClientTimes.isEmpty() && toClientTimes.peekFirst()[0] <= frameTime) {
                    toClientTimes.pollFirst();
                    toClientActions.pollFirst().run();
                }
                releaseAnswers(frameTime);
                lagApply(frameTime);
                // Mouse movement during the frame changes live yaw/pitch.
                aim();
                while (nextClientTick <= frameTime) {
                    clientTick(frameTime);
                    nextClientTick += TICK;
                }
            }
        }

        wire.sort((a, b) -> a.nanos != b.nanos ? Long.compare(a.nanos, b.nanos) : Long.compare(a.order, b.order));
        for (Timed t : wire) {
            t.event.apply(sink, t.nanos);
        }
    }

    /** Spawns the target where the server has it (again after a destroy: a respawn). */
    private void spawnTarget(long now, boolean respawn) {
        sentFx = floor32(targetX);
        sentFy = floor32(targetY);
        sentFz = floor32(targetZ);
        final int sx = sentFx, sy = sentFy, sz = sentFz;
        if (respawn) {
            toClient(now, (s, n) -> s.serverDestroyEntities(n, new int[]{TARGET_ID}), () -> eSpawned = false);
        }
        if (modernServer()) {
            sentX = targetX;
            sentY = targetY;
            sentZ = targetZ;
            final double x = targetX, y = targetY, z = targetZ;
            toClient(now, (s, n) -> s.serverEntitySpawn(n, TARGET_ID, -1, x, y, z), () -> {
                view.spawnAt(x, y, z);
                eSpawned = true;
                ePose = ConnectionEvents.POSE_STANDING;
                eScale = eScaleNext = 1.0F;
                targetBox();
            });
            return;
        }
        toClient(now, (s, n) -> {
            if (cfg.mobType >= 0) {
                s.serverSpawnMob(n, TARGET_ID, cfg.mobType, sx, sy, sz);
            } else {
                s.serverSpawnPlayer(n, TARGET_ID, sx, sy, sz);
            }
        }, () -> {
            view.spawn(sx, sy, sz);
            eSpawned = true;
            lagUpdate(view.x, view.y, view.z, true);
            if (respawn) {
                startEventHold();
            }
        });
    }

    /** S08 to the attacker at where the server has it (its last sent position): a pearl or a setback. */
    private void teleportAttacker(long now) {
        if (Double.isNaN(lastSentX)) {
            return;
        }
        final double x = lastSentX, y = lastSentY, z = lastSentZ;
        toClient(now, (s, n) -> s.serverPlayerPosLook(n, x, y, z, 0F, 0F, 0), () -> {
            // NetHandlerPlayClient.handlePlayerPosLook: position and rotation set, C06 answered at once (onGround false).
            cPosX = x;
            cPosY = y;
            cPosZ = z;
            cYaw = 0F;
            cPitch = 0F;
            headYaw = 0F;
            lastSentX = x;
            lastSentY = y;
            lastSentZ = z;
            lastSentYaw = 0F;
            lastSentPitch = 0F;
            positionTicks = 0;
            startEventHold();
            answer((s, n) -> s.clientFlying(n, true, x, y, z, true, 0F, 0F, false), false);
        });
    }

    private boolean modernServer() {
        return cfg.serverProtocol != 47;
    }

    /** {@code ServerEntity.sendChanges} for a player: a relative move in 1/4096 blocks, or a position sync. */
    private void moveTargetModern(long now) {
        targetY += (random.nextDouble() - 0.5) * 0.2;
        if (cfg.leapChance > 0 && random.nextDouble() < cfg.leapChance) {
            double far = 4.0 + 3.0 * random.nextDouble();
            double angle = Math.atan2(cPosZ - targetZ, cPosX - targetX) + random.nextDouble() - 0.5;
            targetX += Math.cos(angle) * far;
            targetZ += Math.sin(angle) * far;
        }
        if (Protocols.statesSteps(cfg.serverProtocol)) {
            pathTarget(now);
            return;
        }
        final long dx = Math.round(targetX * 4096.0) - Math.round(sentX * 4096.0);
        final long dy = Math.round(targetY * 4096.0) - Math.round(sentY * 4096.0);
        final long dz = Math.round(targetZ * 4096.0) - Math.round(sentZ * 4096.0);
        if (random.nextDouble() < cfg.teleportChance) {
            final double x = targetX, y = targetY, z = targetZ;
            toClient(now, (s, n) -> s.serverEntityPosition(n, TARGET_ID, x, y, z, true, true), () -> view.sync(x, y, z));
        } else {
            toClient(now, (s, n) -> s.serverEntityDelta(n, TARGET_ID, (int) dx, (int) dy, (int) dz, true),
                    () -> view.delta(dx, dy, dz));
            secondMove(now);
        }
        sentX = targetX;
        sentY = targetY;
        sentZ = targetZ;
    }

    private boolean secondMoveWaits;
    private int heldSwings;

    /** ViaRewind's second packet of a long move: written at once, or after the transaction that follows the moves. */
    private void secondMove(long now) {
        if (!rewind() || cfg.leapChance == 0) {
            return;
        }
        if (!secondMoveWaits && cfg.postTransaction && random.nextBoolean()) {
            secondMoveWaits = true;
            return;
        }
        secondMoveWaits = false;
        toClient(now, (s, n) -> { }, view::secondMove);
    }

    /** ViaRewind stands between this 1.7-1.8 client and the server. */
    private boolean rewind() {
        return modernServer() && cfg.protocol <= 47;
    }

    /**
     * 26.3+ ({@code SteppedInterpolationTracker}): the way since the last packet as one step of the update interval's
     * two ticks, or after a bounce or a push as one step a tick.
     */
    private void pathTarget(long now) {
        boolean sync = random.nextDouble() < cfg.teleportChance;
        int steps = random.nextInt(6) == 0 ? 2 : 1;
        final int ticks = 3 - steps;
        List<Runnable> reads = new ArrayList<>();
        List<WireEvent> writes = new ArrayList<>();
        for (int i = 0; i < steps; i++) {
            final boolean more = i < steps - 1;
            final double x = more ? (sentX + targetX) / 2 + (random.nextDouble() - 0.5) * 0.3 : targetX;
            final double y = more ? (sentY + targetY) / 2 : targetY;
            final double z = more ? (sentZ + targetZ) / 2 + (random.nextDouble() - 0.5) * 0.3 : targetZ;
            writes.add((s, n) -> s.serverEntityStep(n, TARGET_ID, ticks, more));
            if (sync) {
                writes.add((s, n) -> s.serverEntityPosition(n, TARGET_ID, x, y, z, true, true));
                reads.add(() -> view.syncStep(ticks, more, x, y, z));
            } else {
                final long dx = Math.round(x * 4096.0) - Math.round(sentX * 4096.0);
                final long dy = Math.round(y * 4096.0) - Math.round(sentY * 4096.0);
                final long dz = Math.round(z * 4096.0) - Math.round(sentZ * 4096.0);
                writes.add((s, n) -> s.serverEntityDelta(n, TARGET_ID, (int) dx, (int) dy, (int) dz, true));
                reads.add(() -> view.deltaStep(ticks, more, dx, dy, dz));
            }
            sentX = x;
            sentY = y;
            sentZ = z;
        }
        toClient(now, (s, n) -> {
            for (WireEvent write : writes) {
                write.apply(s, n);
            }
        }, () -> {
            for (Runnable read : reads) {
                read.run();
            }
        });
        secondMove(now);
    }

    private void poseTarget(long now) {
        final int pose = new int[]{ConnectionEvents.POSE_STANDING, ConnectionEvents.POSE_CROUCHING,
                ConnectionEvents.POSE_SWIMMING, ConnectionEvents.POSE_FALL_FLYING,
                ConnectionEvents.POSE_SLEEPING}[random.nextInt(5)];
        final boolean roomless = random.nextInt(3) == 0;
        toClient(now, (s, n) -> s.serverEntityPose(n, TARGET_ID, pose), () -> {
            ePose = pose;
            if (cfg.protocol < Protocols.V1_14) {
                olderTargetBox(roomless);
            } else {
                targetBox();
            }
        });
    }

    /**
     * {@code EntityPlayer.updateSize} (1.9-1.13.2), from the flags ViaBackwards makes of the pose: another box only where
     * it is free of blocks. 1.7 and 1.8 know but the sleeping one.
     */
    private void olderTargetBox(boolean roomless) {
        eAsideX = 0.0D;
        eAsideZ = 0.0D;
        eWidth = 0.6F;
        if (ePose == ConnectionEvents.POSE_SLEEPING) {
            eWidth = 0.2F;
            eHeight = 0.2F;
            double aside = random.nextBoolean() ? (double) 0.4F : -(double) 0.4F;
            if (random.nextBoolean()) {
                eAsideX = aside;
            } else {
                eAsideZ = aside;
            }
            return;
        }
        boolean older = !Protocols.newerThan18(cfg.protocol);
        float height = older ? 1.8F : ePose == ConnectionEvents.POSE_FALL_FLYING
                || ePose == ConnectionEvents.POSE_SWIMMING && cfg.protocol >= Protocols.V1_13 ? 0.6F
                : ePose == ConnectionEvents.POSE_CROUCHING ? 1.65F : 1.8F;
        if (!roomless || eHeight < 0.6F) {
            eHeight = height;
        }
    }

    /**
     * The attacker starts to glide, or stops: with {@code EntityPlayer.updateSize} up to 1.13.2 its eye follows at the
     * end of its next tick, and after a glide only where it has room to stand.
     */
    private void glide(long now) {
        glides = !glides;
        final int pose = glides ? ConnectionEvents.POSE_FALL_FLYING : random.nextBoolean()
                ? ConnectionEvents.POSE_STANDING : ConnectionEvents.POSE_CROUCHING;
        toClient(now, (s, n) -> s.serverEntityPose(n, SELF_ID, pose), () -> {
            cGlides = pose == ConnectionEvents.POSE_FALL_FLYING
                    || cfg.protocol < Protocols.V1_14 && cGlides && pose == ConnectionEvents.POSE_CROUCHING;
            if (cfg.protocol >= Protocols.V1_14) {
                cLowEye = cGlides;
            }
        });
    }

    private void changeAttribute(long now) {
        int which = random.nextInt(3);
        final double value = which == 0 ? 2.0 + random.nextInt(9) * 0.5 : 0.5 + random.nextInt(7) * 0.25;
        final int id = which == 2 ? TARGET_ID : SELF_ID;
        final int attribute = which == 0 ? ConnectionEvents.ATTRIBUTE_ENTITY_RANGE : ConnectionEvents.ATTRIBUTE_SCALE;
        toClient(now, (s, n) -> s.serverEntityAttribute(n, id, attribute, value), () -> {
            if (cfg.protocol < Protocols.V1_20_5) {
                return; // Protocol1_20_5To1_20_3 leaves both attributes out
            }
            if (which == 0) {
                cRange = value;
            } else if (which == 1) {
                cScaleNext = (float) value;
            } else {
                eScaleNext = (float) value;
            }
        });
    }

    /** {@code LivingEntity.tick}: a new scale reaches the box and the eye here ({@code refreshDirtyAttributes}). */
    private void tickScales() {
        if (cfg.protocol < Protocols.V1_14) {
            cLowEye = cGlides && Protocols.newerThan18(cfg.protocol);
        }
        cScale = cScaleNext;
        if (eScale != eScaleNext) {
            eScale = eScaleNext;
            targetBox();
        }
    }

    /** {@code Avatar.POSES} and {@code LivingEntity.getDimensions}. */
    private void targetBox() {
        if (ePose == ConnectionEvents.POSE_SLEEPING) {
            eWidth = 0.2F;
            eHeight = 0.2F;
            return;
        }
        boolean low = ePose == ConnectionEvents.POSE_SWIMMING || ePose == ConnectionEvents.POSE_FALL_FLYING;
        eWidth = 0.6F * eScale;
        eHeight = (low ? 0.6F : ePose == ConnectionEvents.POSE_CROUCHING ? 1.5F : 1.8F) * eScale;
    }

    private short nextTxId = -1;

    private void sendTransaction(long now) {
        sendTransaction(now, false);
    }

    private void sendTransaction(long now, boolean afterMove) {
        final short id = nextTxId;
        nextTxId = nextTxId == Short.MIN_VALUE ? -1 : (short) (nextTxId - 1);
        toClient(now, (s, n) -> s.serverTransaction(n, 0, id, false), () -> answer(
                (s, n) -> s.clientTransaction(n, 0, id, true), afterMove));
        if (secondMoveWaits) {
            secondMove(now);
        }
    }

    private void serverTick(int tick, long now, short unused) {
        if (Protocols.sneakToldLate(cfg.protocol, cfg.serverProtocol)) {
            // PlayerPacketsTickTask: the keys of the client's last movement, with the sneak state heard since.
            wire.add(new Timed(now, order++, (s, n) -> {
                if (toldSneak != trackedSneak) {
                    toldSneak = trackedSneak;
                    s.clientEntityAction(n, toldSneak ? ConnectionEvents.ACTION_START_SNEAKING
                            : ConnectionEvents.ACTION_STOP_SNEAKING);
                }
            }));
        }
        // Own transaction at tick start; another right after this tick's entity updates if there were any
        // (the platform adapter sends one after each outbound burst of entity packets).
        sendTransaction(now);
        if (cfg.teleportEveryTicks > 0 && tick > 0 && tick % cfg.teleportEveryTicks == 0) {
            teleportAttacker(now);
        }
        if (cfg.respawnEveryTicks > 0 && tick > 0 && tick % cfg.respawnEveryTicks == 0) {
            spawnTarget(now, true);
            if (cfg.postTransaction) {
                sendTransaction(now);
            }
        }

        if (cfg.bystander != null && random.nextDouble() < 0.05) {
            bSneaking = !bSneaking;
            final int flags = bSneaking ? 2 : 0;
            toClient(now, (s, n) -> s.serverEntityFlags(n, BYSTANDER_ID, flags), () -> bHeight = bystanderHeight(flags));
            if (cfg.postTransaction) {
                sendTransaction(now);
            }
        }

        // Move the target.
        if (tick % 40 == 0) {
            double angle = random.nextDouble() * Math.PI * 2;
            targetVx = Math.cos(angle) * cfg.targetSpeed;
            targetVz = Math.sin(angle) * cfg.targetSpeed;
        }
        // Keep the fight within a few blocks of the attacker.
        double dx = targetX - cPosX, dz = targetZ - cPosZ;
        if (dx * dx + dz * dz > 16) {
            targetVx = -dx * 0.05;
            targetVz = -dz * 0.05;
        }
        targetX += targetVx;
        targetZ += targetVz;
        if (modernServer()) {
            boolean sent = tick % 2 == 0;
            if (sent) {
                moveTargetModern(now);
            } else {
                if (random.nextDouble() < cfg.rotationChance) {
                    sent = true;
                    toClient(now, (s, n) -> s.serverEntityRotation(n, TARGET_ID, true), view::rotation);
                }
                if (random.nextDouble() < cfg.poseChance) {
                    sent = true;
                    poseTarget(now);
                }
                if (random.nextDouble() < cfg.attributeChance) {
                    sent = true;
                    changeAttribute(now);
                }
                if (cfg.glideChance > 0 && random.nextDouble() < cfg.glideChance) {
                    sent = true;
                    glide(now);
                }
            }
            if (sent && cfg.postTransaction) {
                sendTransaction(now);
            }
            return;
        }
        if (tick % 2 == 0) {
            int fx = floor32(targetX), fy = floor32(targetY), fz = floor32(targetZ);
            final int ddx = fx - sentFx, ddy = fy - sentFy, ddz = fz - sentFz;
            if (random.nextDouble() < cfg.teleportChance || Math.abs(ddx) > 127 || Math.abs(ddz) > 127) {
                toClient(now, (s, n) -> s.serverEntityTeleport(n, TARGET_ID, fx, fy, fz, true), () -> {
                    view.teleport(fx, fy, fz);
                    if (cfg.viaTeleportRotation && cfg.protocol >= 107 && cfg.protocol < 573) {
                        view.rotation();
                    }
                    lagUpdate(view.tx, view.ty, view.tz, false);
                });
            } else {
                toClient(now, (s, n) -> s.serverEntityRelativeMove(n, TARGET_ID, ddx, ddy, ddz, true), () -> {
                    view.move(ddx, ddy, ddz);
                    lagUpdate(view.tx, view.ty, view.tz, false);
                });
            }
            sentFx = fx;
            sentFy = fy;
            sentFz = fz;
            if (cfg.postTransaction) {
                sendTransaction(now, true);
            }
        } else if (cfg.rotationChance > 0 && random.nextDouble() < cfg.rotationChance) {
            toClient(now, (s, n) -> s.serverEntityRotation(n, TARGET_ID, true), view::rotation);
            if (cfg.postTransaction) {
                sendTransaction(now);
            }
        }
    }

    // The mob's box in the viewer's own release, written down from the decompiled clients (1.7.10 setSize, 1.9.4 and
    // 1.12.2 setSize, 1.14.4-26.4 EntityType sized) for the types the tests use, independently of MobSizes' tables;
    // other types as 1.8.9.
    private float clientMobWidth() {
        boolean legacy = cfg.protocol == 4 || cfg.protocol == 5;
        boolean modern = cfg.protocol > 47;
        switch (cfg.mobType) {
            case 54: // zombie
                return 0.6F;
            case 92: // cow
                return 0.9F;
            case 99: // iron golem
                return 1.4F;
            case 101: // rabbit (a chicken on 1.7)
                return legacy ? 0.3F : modern ? (cfg.protocol >= 775 ? 0.49F : 0.4F) : 0.6F;
            case 120: // villager
                return 0.6F;
            default:
                return (float) (MobSizes.halfWidth(cfg.mobType) * 2.0);
        }
    }

    private double clientMobHalfWidth() {
        return (double) (clientMobWidth() / 2.0F);
    }

    private double clientMobHeight() {
        boolean legacy = cfg.protocol == 4 || cfg.protocol == 5;
        boolean modern = cfg.protocol > 47;
        switch (cfg.mobType) {
            case 54:
                return legacy ? 1.8F : 1.95F;
            case 92:
                return modern ? 1.4F : 1.3F;
            case 99:
                return modern ? 2.7F : 2.9F;
            case 101:
                return legacy ? 0.7F : modern ? (cfg.protocol >= 775 ? 0.6F : 0.5F) : 0.7F;
            case 120:
                return modern ? 1.95F : 1.8F;
            default:
                return MobSizes.height(cfg.mobType);
        }
    }

    private List<double[]> shownTarget;

    /** From now on every flying packet adds where its tick left the target: x, y, z, 1 if the client has it (else 0). */
    public List<double[]> recordShownTarget() {
        shownTarget = new ArrayList<>();
        return shownTarget;
    }

    private long currentFrameTime;
    // Flying hold (movement blink): the held tick packets, and an attack banked in the hold's first tick.
    private final List<WireEvent> heldTickPackets = new ArrayList<>();
    private boolean flyingHolding;
    private boolean bankedAttack;
    private long bankedTick;
    private double bankedEyeX;
    private double bankedEyeY;
    private double bankedEyeZ;
    private long bankedAttacks;
    /** The player neither moves nor turns before this client tick (idle stretch). */
    private long idleUntilTick;
    private long idleSkips;
    private long skippedOnPurpose;
    private double cVx;
    private double cVz;
    private double moveOffset;
    private long moveUntilTick;

    /** Ticks a 1.9+ client sent no flying packet for because it neither moved nor turned. */
    public long idleSkips() {
        return idleSkips;
    }

    /** Attacks a {@link Config#flyingHoldBank} cheat sent at the end of a hold. */
    public long bankedAttacks() {
        return bankedAttacks;
    }

    /** Ticks the {@link Config#skipEvery} cheat left out. */
    public long skippedOnPurpose() {
        return skippedOnPurpose;
    }

    private void aim() {
        if (!eSpawned || clientTick < idleUntilTick) {
            return;
        }
        double dx = view.x - cPosX, dz = view.z - cPosZ;
        double dy = (view.y + (modernServer() ? 0.5 * eHeight : cfg.aimHeight)) - (cPosY + eyeHeight());
        float wantYaw = (float) (Math.toDegrees(Math.atan2(-dx, dz)) + random.nextGaussian() * cfg.aimNoiseDeg);
        float wantPitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)))
                + random.nextGaussian() * cfg.aimNoiseDeg);
        // Mouse moves part of the way per frame.
        float dYaw = wrap(wantYaw - cYaw);
        cYaw += dYaw * 0.5F;
        cPitch = clamp(cPitch + (wantPitch - cPitch) * 0.5F, -90F, 90F);
    }

    /** A 1.9+ player's vertical motion on flat ground after a tick: {@code (0 - 0.08) * 0.98}. */
    private static final double GROUND_MOTION_Y = (0.0D - 0.08D) * 0.98D;

    /**
     * The 1.21.11 item pick on one box ({@code AttackRange.getClosesetHit}, {@code ProjectileUtil.getHitEntitiesAlong}
     * and {@code getManyEntityHitResult}) for a ray of this length: the eye inside the box, the ray's entry into it, or
     * from its entry into the box grown by the margin towards the box's centre. An eye between the two boxes has no such
     * entry ({@code AABB.clip} finds only faces ahead). Null when it finds nothing.
     */
    public static double[] itemPick(double ex, double ey, double ez, Vec3 look, Aabb real, double length) {
        return itemPick(ex, ey, ez, look, real, length, null);
    }

    /** As above; a block of {@code blocks} (null: none) between the grown box and the centre may hide the box. */
    private static double[] itemPick(double ex, double ey, double ez, Vec3 look, Aabb real, double length,
                                     Blocks blocks) {
        if (real.contains(ex, ey, ez)) {
            return new double[]{ex, ey, ez};
        }
        double t = Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, real);
        if (t <= length) {
            return new double[]{ex + look.x * t, ey + look.y * t, ez + look.z * t};
        }
        Aabb grown = new Aabb().copyFrom(real).expand((double) 0.1F);
        double g = Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, grown);
        if (!(g <= length) || grown.contains(ex, ey, ez)) {
            return null;
        }
        double qx = ex + look.x * g;
        double qy = ey + look.y * g;
        double qz = ez + look.z * g;
        double dx = 0.5D * (real.minX + real.maxX) - qx;
        double dy = 0.5D * (real.minY + real.maxY) - qy;
        double dz = 0.5D * (real.minZ + real.maxZ) - qz;
        double l = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double u = Intersections.rayEntryDistance(qx, qy, qz, dx / l, dy / l, dz / l, real);
        if (u == Intersections.MISS || blocks != null && blocks.stop(qx, qy, qz, dx / l, dy / l, dz / l) < u) {
            return null;
        }
        return new double[]{qx + dx / l * u, qy + dy / l * u, qz + dz / l * u};
    }

    /** Distance along {@code look} from a point inside {@code box} to where the ray leaves it. */
    private static double exitDistance(double ex, double ey, double ez, Vec3 look, Aabb box) {
        double t = Double.POSITIVE_INFINITY;
        if (look.x != 0.0D) {
            t = Math.min(t, ((look.x > 0.0D ? box.maxX : box.minX) - ex) / look.x);
        }
        if (look.y != 0.0D) {
            t = Math.min(t, ((look.y > 0.0D ? box.maxY : box.minY) - ey) / look.y);
        }
        if (look.z != 0.0D) {
            t = Math.min(t, ((look.z > 0.0D ? box.maxZ : box.minZ) - ez) / look.z);
        }
        return t;
    }

    private void clientTick(long frameTime) {
        currentFrameTime = frameTime;
        clientTick++;
        int phase = cfg.flyingHoldTicks > 0 && clientTick >= 600 ? (int) (clientTick % cfg.flyingHoldEvery) : -1;
        flyingHolding = phase >= 0 && phase < cfg.flyingHoldTicks;
        boolean firstHeld = flyingHolding && phase == 0;
        if (!flyingHolding && (bankedAttack || !heldTickPackets.isEmpty())) {
            // The hold ends before this tick runs: the held ticks went out a hold late.
            releaseHeldTicks(frameTime);
        }
        if (clientTick == cfg.switchTick) {
            cfg.reach = cfg.switchReach;
            cfg.aimNoiseDeg = cfg.switchAimNoiseDeg;
            cfg.clickChance = cfg.switchClickChance;
        }
        // Mouse-over at tick start: eye at current position, head yaw from the previous tick (up to 1.10; the live yaw
        // from 1.11), live pitch.
        if (eSpawned) {
            double ex = cPosX, ey = cPosY + eyeHeight(), ez = cPosZ;
            Vec3 look = LookVector.variant(Protocols.lookFormula(cfg.protocol), 0,
                    Protocols.picksWithHeadYaw(cfg.protocol) ? headYaw : cYaw, cPitch, new Vec3());
            // The target as this client shows it (Misplace moves it towards the viewer).
            double sX = view.x;
            double sZ = view.z;
            if (cfg.misplace > 0) {
                double mx = view.x - ex, mz = view.z - ez;
                double md = Math.sqrt(mx * mx + mz * mz);
                if (md > 1e-6) {
                    double shift = Math.min(cfg.misplace, md * 0.5);
                    sX -= mx / md * shift;
                    sZ -= mz / md * shift;
                }
            }
            // The box this client ray-traces (a box-moving reach moves only the box, not the position).
            double bX = sX;
            double bZ = sZ;
            if (cfg.boxShift > 0) {
                double mx = view.x - ex, mz = view.z - ez;
                double md = Math.sqrt(mx * mx + mz * mz);
                if (md > 1e-6) {
                    bX -= mx / md * cfg.boxShift;
                    bZ -= mz / md * cfg.boxShift;
                }
            }
            bX += eAsideX;
            bZ += eAsideZ;
            double mobHalf = cfg.mobType >= 0 ? clientMobHalfWidth() : 0.0;
            double half = (double) (eWidth / 2.0F);
            Aabb box = (modernServer()
                    ? new Aabb().set(bX - half, view.y, bZ - half, bX + half, view.y + (double) eHeight, bZ + half)
                    : cfg.mobType >= 0
                    ? new Aabb().set(bX - mobHalf, view.y, bZ - mobHalf, bX + mobHalf, view.y + clientMobHeight(), bZ + mobHalf)
                    : new Aabb().setPlayer(bX, view.y, bZ)).expand(Protocols.pickBorder(cfg.protocol) + cfg.hitboxExpand);
            box.maxY += cfg.hitboxTop;
            // 1.21.11+ with an item: ViaVersion's attack range picks first (LocalPlayer.raycastHitResult); when it
            // finds the target, its hit point decides (Minecraft.startAttack), else the normal pick runs.
            double[] itemPoint = null;
            boolean itemStopped = false;
            if (Protocols.picksWithItemRange(cfg.protocol) && cfg.holdsItem && !modernServer()) {
                Vec3 head = LookVector.variant(Protocols.lookFormula(cfg.protocol), 0, headYaw, cPitch, new Vec3());
                double known = (cfg.moveAccel > 0 ? cVx * head.x + cVz * head.z : 0.0D) + GROUND_MOTION_Y * head.y;
                double length = 3.0D + Math.max(0.0D, known);
                Blocks solid = cfg.throughWalls ? null : cfg.blocks;
                double stop = solid == null ? Double.POSITIVE_INFINITY : solid.stop(ex, ey, ez, head.x, head.y, head.z);
                itemPoint = itemPick(ex, ey, ez, head, box, Math.min(length, stop), solid);
                double[] other = cfg.throughWalls || cfg.bystander == null || bHeight == 0.0D ? null
                        : itemPick(ex, ey, ez, head, bystanderBox(), Math.min(length, stop), solid);
                if (other != null && (itemPoint == null
                        || distance(other, ex, ey, ez) <= distance(itemPoint, ex, ey, ez))) {
                    itemPoint = null;
                    itemStopped = true;
                }
                // Nothing but a block: the block is the mouse-over, and the normal pick does not run.
                itemStopped |= itemPoint == null && stop <= length;
            }
            double shift = itemPoint == null ? 0.0D : AttackGeometry.ITEM_MARGIN;
            double d = itemPoint == null ? Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, box)
                    : distance(itemPoint, ex, ey, ez);
            if (itemStopped || itemPoint == null && !cfg.throughWalls && blocked(ex, ey, ez, look, d)) {
                d = Double.POSITIVE_INFINITY;
            }
            boolean far = d > 3.0 + shift && d <= cfg.reach + shift && cfg.farHitChance < 1.0;
            double reach = (eventHolding() ? Math.max(cfg.reach, cfg.holdReach) : cfg.reach) + shift;
            // A modern client's reach is the server's attribute; a cheat adds its excess over 3.0 to it.
            reach += cRange - 3.0;
            boolean allowed = true;
            if (cfg.smartReach && !(cfg.ackHoldMs > 0 && clientTick >= cfg.ackHoldFromTick)) {
                reach = Math.min(reach, 3.0 + shift);
            } else if (cfg.smartReach) {
                // Only hits the server's model allows: the target as a client that handled every update a hold later
                // shows it (lagX..., interpolated like the real view).
                Aabb old = new Aabb().setPlayer(lagX, lagY, lagZ).expand(Protocols.pickBorder(cfg.protocol));
                allowed = lagSpawned
                        && Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, old) <= 3.0
                        && Intersections.pointDistance(ex, ey, ez, old) <= 3.0;
            }
            boolean bank = flyingHolding && cfg.flyingHoldBank;
            if (bank && firstHeld && d <= Math.min(reach, 3.0) && random.nextDouble() < cfg.clickChance) {
                // Banked: sent at the end of the hold, right before the held packets (so it belongs to this tick).
                bankedAttack = true;
                bankedTick = clientTick;
                bankedEyeX = ex;
                bankedEyeY = ey;
                bankedEyeZ = ez;
            } else if (!bank && d <= reach && allowed && d >= cfg.minHitDistance
                    && random.nextDouble() < cfg.clickChance
                    && (!far || random.nextDouble() < cfg.farHitChance)) {
                attacks.add(new TrueAttack(clientTick, d, cPosX, cPosY, cPosZ, view.x, view.y, view.z));
                if (Protocols.swingsAfterAttack(cfg.protocol)) {
                    // 1.9+ startAttack: the attack, then its swing.
                    toServerAt(frameTime, (s, n) -> s.clientAttack(n, TARGET_ID));
                    toServerAt(frameTime, (s, n) -> s.clientSwing(n));
                } else if (rewind()) {
                    // PlayerPositionTracker.queueAnimation: the swing waits for the tick's flying packet.
                    heldSwings++;
                    toServerAt(frameTime, (s, n) -> s.clientAttack(n, TARGET_ID));
                } else {
                    toServerAt(frameTime, (s, n) -> s.clientSwing(n));
                    toServerAt(frameTime, (s, n) -> s.clientAttack(n, TARGET_ID));
                }
            }
            if (!flyingHolding && itemPoint != null && cfg.rightClickChance > 0
                    && Intersections.pointDistance(ex, ey, ez, box) < cfg.interactReach
                    && random.nextDouble() < cfg.rightClickChance) {
                // The item pick's hit point; the click is sent while the box is within the entity reach.
                float hx = (float) (itemPoint[0] - sX);
                float hy = (float) (itemPoint[1] - view.y);
                float hz = (float) (itemPoint[2] - sZ);
                toServerAt(frameTime, (s, n) -> s.clientInteractEntity(n, TARGET_ID, true, hx, hy, hz));
                toServerAt(frameTime, (s, n) -> s.clientInteractEntity(n, TARGET_ID, false, 0F, 0F, 0F));
            } else if (!flyingHolding && itemPoint == null && cfg.rightClickChance > 0 && d <= cfg.interactReach
                    && random.nextDouble() < cfg.rightClickChance) {
                // rightClickMouse: INTERACT_AT with the mouse-over hit point relative to the entity, then INTERACT.
                // Eye inside the box: calculateIntercept from inside gives the exit face up to 1.12.2; from 1.13 the
                // clip finds no entry face and the pick keeps the eye (Protocols.hitPointAtEyeInside).
                double t = d != 0.0D ? d : Protocols.hitPointAtEyeInside(cfg.protocol) ? 0.0D
                        : exitDistance(ex, ey, ez, look, box);
                float hx = (float) (ex + look.x * t - sX);
                float hy = (float) (ey + look.y * t - view.y);
                float hz = (float) (ez + look.z * t - sZ);
                toServerAt(frameTime, (s, n) -> s.clientInteractEntity(n, TARGET_ID, true, hx, hy, hz));
                toServerAt(frameTime, (s, n) -> s.clientInteractEntity(n, TARGET_ID, false, 0F, 0F, 0F));
            }
        }
        if (lagInc > 0) {
            lagX += (lagTx - lagX) / lagInc;
            lagY += (lagTy - lagY) / lagInc;
            lagZ += (lagTz - lagZ) / lagInc;
            lagInc--;
        }
        // Entity update: other player interpolation.
        view.tick();
        tickScales();
        // Own movement (simple random walk), sneak toggles; nothing while idle.
        boolean idle = clientTick < idleUntilTick;
        if (!idle && cfg.idleChance > 0 && random.nextDouble() < cfg.idleChance) {
            // From the next tick on (aim() runs per frame before the ticks): no movement, no turning.
            idleUntilTick = clientTick + 1 + 1 + random.nextInt(cfg.idleTicksMax);
        }
        if (cfg.moveAccel > 0) {
            if (clientTick >= moveUntilTick) {
                moveUntilTick = clientTick + 10 + random.nextInt(21);
                double[] offsets = {0.0, Math.PI, Math.PI / 2, -Math.PI / 2, Math.PI / 4, -Math.PI / 4};
                moveOffset = offsets[random.nextInt(offsets.length)];
            }
            if (!idle) {
                double angle = Math.atan2(view.z - cPosZ, view.x - cPosX) + moveOffset;
                double accel = sneaking ? cfg.moveAccel * 0.3 / 1.3 : cfg.moveAccel;
                cVx += Math.cos(angle) * accel * 0.98;
                cVz += Math.sin(angle) * accel * 0.98;
                if (random.nextDouble() < 0.01) {
                    sneaking = !sneaking;
                }
            }
            cPosX += cVx;
            cPosZ += cVz;
            cVx *= 0.546;
            cVz *= 0.546;
        } else if (!idle) {
            cPosX += (random.nextDouble() - 0.5) * 0.15;
            cPosZ += (random.nextDouble() - 0.5) * 0.15;
            if (random.nextDouble() < 0.03) {
                sneaking = !sneaking;
            }
        }
        if (sneaking != sentSneaking) {
            final int action = sneaking ? ConnectionEvents.ACTION_START_SNEAKING : ConnectionEvents.ACTION_STOP_SNEAKING;
            if (Protocols.sneakToldLate(cfg.protocol, cfg.serverProtocol)) {
                final boolean now = sneaking;
                tickPacket(frameTime, (s, n) -> trackedSneak = now);
            } else {
                tickPacket(frameTime, (s, n) -> s.clientEntityAction(n, action));
            }
            sentSneaking = sneaking;
        }
        headYaw = cYaw;
        // onUpdateWalkingPlayer send rules.
        double mx = cPosX - lastSentX, my = cPosY - lastSentY, mz = cPosZ - lastSentZ;
        boolean sendPos = Double.isNaN(lastSentX)
                || mx * mx + my * my + mz * mz > Protocols.movementThresholdSquared(cfg.protocol)
                || positionTicks >= 20;
        boolean sendLook = cYaw != lastSentYaw || cPitch != lastSentPitch;
        final double px = cPosX, py = cPosY, pz = cPosZ;
        final float yaw = cYaw, pitch = cPitch;
        final boolean fPos = sendPos, fLook = sendLook;
        if (cfg.skipEvery > 0 && clientTick % cfg.skipEvery == 0 && Protocols.skipsTicks(cfg.protocol, cfg.tickEnd)) {
            // The cheat leaves this tick's packet out; the next one carries its movement and rotation.
            positionTicks++;
            skippedOnPurpose++;
            return;
        }
        for (; heldSwings > 0; heldSwings--) {
            tickPacket(frameTime, (s, n) -> s.clientSwing(n));
        }
        if (sendPos || sendLook || !Protocols.skipsTicks(cfg.protocol, cfg.tickEnd)) {
            tickPacket(frameTime, (s, n) -> s.clientFlying(n, fPos, px, py, pz, fLook, yaw, pitch, true));
            if (shownTarget != null) {
                shownTarget.add(new double[]{view.x, view.y, view.z, eSpawned ? 1.0D : 0.0D});
            }
        } else {
            idleSkips++;
        }
        positionTicks++;
        if (sendPos) {
            lastSentX = cPosX;
            lastSentY = cPosY;
            lastSentZ = cPosZ;
            positionTicks = 0;
        }
        if (sendLook) {
            lastSentYaw = cYaw;
            lastSentPitch = cPitch;
        }
    }

    /** A packet of the client's tick: sent now, or held while a flying hold runs. */
    private void tickPacket(long frameTime, WireEvent e) {
        if (flyingHolding) {
            heldTickPackets.add(e);
        } else {
            toServerAt(frameTime, e);
        }
    }

    /**
     * End of a flying hold: a banked attack, then every held packet in order. Its distance is how far the target the
     * client shows now is from the eye it attacked with (nearest point): the backtrack the hold gave the hit.
     */
    private void releaseHeldTicks(long frameTime) {
        if (bankedAttack && eSpawned) {
            Aabb now = new Aabb().setPlayer(view.x, view.y, view.z).expand(Protocols.pickBorder(cfg.protocol));
            attacks.add(new TrueAttack(bankedTick,
                    Intersections.pointDistance(bankedEyeX, bankedEyeY, bankedEyeZ, now), bankedEyeX,
                    bankedEyeY - eyeHeight(), bankedEyeZ, view.x, view.y, view.z));
            bankedAttacks++;
            toServerAt(frameTime, (s, n) -> s.clientSwing(n));
            toServerAt(frameTime, (s, n) -> s.clientAttack(n, TARGET_ID));
        }
        bankedAttack = false;
        for (WireEvent e : heldTickPackets) {
            toServerAt(frameTime, e);
        }
        heldTickPackets.clear();
    }

    private static double distance(double[] point, double ex, double ey, double ez) {
        return Math.sqrt((point[0] - ex) * (point[0] - ex) + (point[1] - ey) * (point[1] - ey)
                + (point[2] - ez) * (point[2] - ez));
    }

    /** Whether the client's pick meets a block or the bystander no later than the target at distance {@code d}. */
    private boolean blocked(double ex, double ey, double ez, Vec3 look, double d) {
        if (d == Double.POSITIVE_INFINITY) {
            return false;
        }
        if (cfg.blocks != null && cfg.blocks.stop(ex, ey, ez, look.x, look.y, look.z) <= d) {
            return true;
        }
        if (cfg.bystander == null || bHeight == 0.0D) {
            return false;
        }
        Aabb box = bystanderBox().expand(Protocols.pickBorder(cfg.protocol));
        return Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, box) <= d;
    }

    /** The bystander's box as the client shows it. */
    private Aabb bystanderBox() {
        Aabb box = new Aabb().setPlayer(floor32(cfg.bystander[0]) / 32.0, 64.0, floor32(cfg.bystander[1]) / 32.0);
        box.maxY = box.minY + bHeight;
        return box;
    }

    /** The box height each release gives a player with this flag byte. */
    private double bystanderHeight(int flags) {
        boolean sneaks = (flags & 2) != 0;
        if (Protocols.othersCrouch(cfg.protocol)) {
            return sneaks ? (double) 1.5F : (double) 1.8F;
        }
        if (Protocols.othersShrink(cfg.protocol)) {
            return sneaks || cfg.bystanderStaysLow && bHeight < 1.7 ? (double) 1.65F : (double) 1.8F;
        }
        return (double) 1.8F;
    }

    private double eyeHeight() {
        if (cfg.swimming || cLowEye) {
            return cScale == 1.0F ? (double) 0.4F : (double) (0.4F * cScale);
        }
        double eye = sneaking ? Protocols.sneakEyeHeight(cfg.protocol) : (double) 1.62F;
        return cScale == 1.0F ? eye : (double) ((float) eye * cScale);
    }

    private void toClient(long now, WireEvent serverWrite, Runnable clientAction) {
        wire.add(new Timed(now, order++, serverWrite));
        long arrive = Math.max(lastToClient, now + latencyNanos());
        lastToClient = arrive;
        toClientTimes.addLast(new long[]{arrive});
        toClientActions.addLast(clientAction);
    }

    private void toServerAt(long clientSendTime, WireEvent serverRead) {
        long arrive = Math.max(lastToServer, clientSendTime + latencyNanos());
        lastToServer = arrive;
        wire.add(new Timed(arrive, order++, serverRead));
    }

    private long latencyNanos() {
        double ms = cfg.baseLatencyMs / 2.0 + Math.abs(random.nextGaussian()) * cfg.jitterMs / 2.0;
        return (long) (ms * 1_000_000L);
    }

    private static int floor32(double v) {
        return (int) Math.floor(v * 32.0);
    }

    private static float wrap(float deg) {
        deg %= 360F;
        if (deg >= 180F) {
            deg -= 360F;
        }
        if (deg < -180F) {
            deg += 360F;
        }
        return deg;
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
