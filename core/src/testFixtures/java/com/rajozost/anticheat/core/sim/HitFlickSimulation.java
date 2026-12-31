package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.Random;

/**
 * Fights in which the player's look is turned away and back for the hits, so that they push the target to the side: by a
 * hand that flicks its mouse, or by a module. Frame by frame: the camera follows the target as {@link HumanHand} does and
 * turns by whole mouse counts, the ticks a frame owes run together, and their packets travel together.
 *
 * <p>The hand's flick is two minimum-jerk strokes with a pause between; it aims with the look of the current frame (as
 * clients with a mouse delay fix, and every client from 1.11, do) and clicks as it lands. The module turns the look for
 * the packets of some ticks and hits in the tick it turns back.
 */
public final class HitFlickSimulation {

    /** Who flicks, and how. */
    public static final class Profile {
        public SimClient client = new SimClient(Protocols.V1_8, false, false);
        public HumanHand.Skill hand = HumanHand.CORPUS[0];
        public double fps = 144.0D;
        /** Of each frame's length. */
        public double fpsJitter = 0.15D;
        /** Of the way to the server, each frame's packets together. */
        public double jitterMs = 5.0D;
        public int flicks = 60;
        /** Milliseconds between two flicks, and hits without one between them. */
        public double restMs = 900.0D;
        public int plainHits = 1;

        public boolean module;
        /** Degrees turned away; its spread is a share of it. */
        public double angle = 80.0D;
        public double angleSpread = 0.2D;

        /** Hand: how long a stroke takes, the pause between the two, each with a spread as a share of it. */
        public double strokeMs = 70.0D;
        public double pauseMs = 60.0D;
        public double timeSpread = 0.2D;
        /** Hand: degrees it rises or falls per degree to the side, standard deviation. */
        public double slope = 0.045D;
        /** Hand: a mouse that straightens lines makes strokes flatter than this wholly flat, slow turns too. */
        public double straightens;
        /** Hand: how far the stroke back misses where the camera was, degrees, standard deviation. */
        public double missDeg = 4.0D;
        /** Hand: when it clicks after landing, mean and spread; before 0 the crosshair is not back yet. */
        public double clickMs = 15.0D;
        public double clickSpreadMs = 20.0D;

        /** Module: ticks the look stays turned away. */
        public int holdMin = 2;
        public int holdMax = 3;
        /** Module: the angle in whole mouse steps. */
        public boolean wholeSteps = true;
        /** Module: degrees it also turns up or down, standard deviation, each jump its own. */
        public double pitchNoise;
        /** Module: the mouse is dead while the look is turned away. */
        public boolean freezes;
    }

    public static final int TARGET = 42;
    private static final double DISTANCE = 2.6D;
    private static final double EYE = 64.0D + (double) 1.62F;
    private static final double REACH = 3.0D;
    /** With the border the client picks by. */
    private static final Aabb TARGET_BOX = new Aabb().set(-0.4D, 63.9D, DISTANCE - 0.4D, 0.4D, 65.9D,
            DISTANCE + 0.4D);
    private static final double TICK = 50.0D;
    private static final long NANOS = 1_000_000L;

    private final Profile p;
    private final ConnectionEvents out;
    private final Random rnd;
    private final HumanHand human;
    private final double step;
    private final float factor;
    private final int[] counts = new int[2];
    private final Vec3 look = new Vec3();

    private double now;
    private double nextTick = TICK;
    private double arrival;
    private double x;
    private float yaw;
    private float pitch = 8.0F;
    /** The stroke under way: when it began, how long it takes, where it goes, what of it was sent, all in counts. */
    private double strokeAt = Double.NaN;
    private double strokeMs;
    private double strokeX;
    private double strokeY;
    private long doneX;
    private long doneY;
    private int stroke;
    private double pauseUntil;
    private double strokeBackX;
    private double strokeBackY;
    private double clickAt = Double.POSITIVE_INFINITY;
    private double flickAt;
    private double plainAt = Double.POSITIVE_INFINITY;
    private int flicksLeft;
    /** Module: ticks of the flick left, its angles for the packets. */
    private int held;
    private float turnedYaw;
    private float turnedPitch;
    private float lastYaw = Float.NaN;
    private float lastPitch;
    public int hits;

    public HitFlickSimulation(Profile profile, long seed, ConnectionEvents server) {
        p = profile;
        out = server;
        rnd = new Random(seed);
        human = new HumanHand(p.hand, new Random(seed * 31L + 7L));
        float f = p.hand.sensitivity * 0.6F + 0.2F;
        factor = f * f * f * 8.0F;
        step = 0.15D * factor;
    }

    /** {@code server}: made with {@code ModernServer.of(profile.client.server, player)}. */
    public void run() {
        out.serverJoinGame(0, 7);
        if (p.client.protocol != Protocols.V1_8) {
            out.clientVersion(0L, p.client.protocol);
        }
        if (p.client.tickEnd) {
            out.clientTickEnd(0L);
        }
        out.serverTransaction(0, 0, (short) -1, false);
        out.serverSpawnPlayer(0, TARGET, 0, 64 * 32, (int) (DISTANCE * 32.0D));
        out.serverTransaction(0, 0, (short) -2, false);
        out.clientTransaction(NANOS, 0, (short) -1, true);
        out.clientTransaction(NANOS, 0, (short) -2, true);
        flicksLeft = p.flicks;
        // Looking around first: the mouse step has to be known.
        flickAt = 8_000.0D;
        while (flicksLeft > 0 || now < flickAt) {
            double frame = 1000.0D / p.fps * (1.0D + (rnd.nextDouble() * 2.0D - 1.0D) * p.fpsJitter);
            now += frame;
            arrival = Math.max(arrival + 0.01D, now + rnd.nextDouble() * p.jitterMs);
            while (nextTick <= now) {
                tick();
                nextTick += TICK;
            }
            render(frame);
        }
    }

    // ---- the camera -----------------------------------------------------------------------------------------------

    private double targetYaw() {
        return Math.toDegrees(Math.atan2(x, DISTANCE)) + (now < 6_000.0D ? 25.0D * Math.sin(now / 400.0D) : 0.0D);
    }

    private double targetPitch() {
        return 8.0D + (now < 6_000.0D ? 10.0D * Math.sin(now / 610.0D) : 0.0D);
    }

    private void render(double frame) {
        boolean flicking = stroke > 0;
        if (!flicking && !(p.freezes && held > 0)) {
            human.frame(now, frame, targetYaw(), targetPitch(), yaw, pitch, step, counts);
            turn(counts[0], p.straightens > 0.0D && Math.abs(counts[1]) <= Math.abs(counts[0]) * p.straightens ? 0
                    : -counts[1]);
        }
        if (!p.module) {
            handFlick();
        }
    }

    /** {@code EntityRenderer.updateCameraAndRender}: whole counts, rounded to float once per frame. */
    private void turn(long dx, long dy) {
        yaw = (float) ((double) yaw + (double) ((float) dx * factor) * 0.15D);
        pitch = (float) ((double) pitch + (double) ((float) dy * factor) * 0.15D);
    }

    private double spread(double mean, double share) {
        return Math.max(mean * 0.3D, mean * (1.0D + share * rnd.nextGaussian()));
    }

    /**
     * Stroke 1 goes away, 2 is the pause, 3 comes back; then the click. A hand knows no frames: strokes begin and end
     * between them, and a frame shows as far as its hand has come.
     */
    private void handFlick() {
        if (stroke == 0 && now >= flickAt && flicksLeft > 0) {
            double away = spread(p.angle, p.angleSpread) * (rnd.nextInt(4) == 0 ? -1.0D : 1.0D);
            begin(1, flickAt, away, away * slope());
            strokeBackX = -away + rnd.nextGaussian() * p.missDeg;
            strokeBackY = -away * slope();
            plainAt = Double.POSITIVE_INFINITY;
        }
        if (stroke == 1 && follow()) {
            stroke = 2;
            pauseUntil = strokeAt + strokeMs + (p.pauseMs <= 0.0D ? 0.0D : spread(p.pauseMs, p.timeSpread));
        }
        if (stroke == 2 && now >= pauseUntil) {
            begin(3, pauseUntil, strokeBackX, strokeBackY);
            clickAt = strokeAt + strokeMs + p.clickMs + rnd.nextGaussian() * p.clickSpreadMs;
        }
        if (stroke == 3 && follow()) {
            stroke = 0;
            flickOver();
        }
    }

    /** Turns as far as the stroke has come; true when it is over. */
    private boolean follow() {
        double u = Math.min(1.0D, (now - strokeAt) / strokeMs);
        double done = u * u * u * (10.0D + u * (-15.0D + 6.0D * u));
        long wholeX = Math.round(strokeX * done);
        long wholeY = Math.round(strokeY * done);
        turn(wholeX - doneX, wholeY - doneY);
        doneX = wholeX;
        doneY = wholeY;
        return u >= 1.0D;
    }

    private double slope() {
        double s = rnd.nextGaussian() * p.slope;
        return Math.abs(s) <= p.straightens ? 0.0D : s;
    }

    private void begin(int which, double at, double yawDeg, double pitchDeg) {
        stroke = which;
        strokeAt = at;
        strokeMs = spread(p.strokeMs, p.timeSpread);
        strokeX = yawDeg / step;
        strokeY = pitchDeg / step;
        doneX = 0L;
        doneY = 0L;
    }

    private void flickOver() {
        flicksLeft--;
        flickAt = now + spread(p.restMs, 0.3D);
        plainAt = p.plainHits > 0 ? now + (flickAt - now) * 0.55D : Double.POSITIVE_INFINITY;
    }

    // ---- the ticks ------------------------------------------------------------------------------------------------

    /** The crosshair is on the target, within the client's reach. */
    private boolean onTarget() {
        LookVector.vanilla(yaw, pitch, look);
        return Intersections.rayEntryDistance(x, EYE, 0.0D, look.x, look.y, look.z, TARGET_BOX) <= REACH;
    }

    private void tick() {
        long at = (long) (arrival * NANOS);
        if (p.module) {
            moduleTick(at);
        } else if (now >= clickAt) {
            clickAt = Double.POSITIVE_INFINITY;
            click(at);
        }
        if (now >= plainAt && held == 0 && stroke == 0) {
            plainAt = Double.POSITIVE_INFINITY;
            click(at);
        }
        x = 1.1D * Math.sin(nextTick / 700.0D);
        boolean turned = held > 0;
        float sentYaw = turned ? yaw + turnedYaw : yaw;
        float sentPitch = turned ? pitch + turnedPitch : pitch;
        boolean look = !Protocols.newerThan18(p.client.protocol) || sentYaw != lastYaw || sentPitch != lastPitch;
        out.clientFlying(at, true, x, 64.0D, 0.0D, look, sentYaw, sentPitch, true);
        lastYaw = sentYaw;
        lastPitch = sentPitch;
    }

    /** From 1.9 the arm swings after the attack. */
    private void click(long at) {
        boolean attack = onTarget();
        boolean swingFirst = !Protocols.newerThan18(p.client.protocol);
        if (swingFirst) {
            out.clientSwing(at);
        }
        if (attack) {
            hits++;
            out.clientAttack(at, TARGET);
        }
        if (!swingFirst) {
            out.clientSwing(at);
        }
    }

    /** The click that hits turns the look first; the hit waits for the tick it turns back. */
    private void moduleTick(long at) {
        if (held > 0 && --held == 0) {
            click(at);
            flickOver();
        } else if (held == 0 && flicksLeft > 0 && now >= flickAt && onTarget()) {
            held = p.holdMin + rnd.nextInt(p.holdMax - p.holdMin + 1);
            double angle = spread(p.angle, p.angleSpread);
            turnedYaw = (float) (p.wholeSteps ? Math.rint(angle / step) * step : angle);
            turnedPitch = (float) (Math.rint(rnd.nextGaussian() * p.pitchNoise / step) * step);
            plainAt = Double.POSITIVE_INFINITY;
        }
    }
}
