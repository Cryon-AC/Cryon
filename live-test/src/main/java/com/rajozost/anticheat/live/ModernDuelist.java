package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.movement.PhysicsPlayer;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.Random;

/**
 * A {@link ModernRunner} in a fight with a sword ({@link ModernClient#fight}): it runs at the other player with the sprint
 * key down, jumps, and hits once its sword is charged. A hit that a sprint made stronger stops the sprint, so its hand lets
 * go of W now and then to start another; a {@link Module} does that, or turns it, for the hit.
 */
public final class ModernDuelist extends ModernRunner {

    /** What cheats. */
    public enum Module {
        NONE,
        /** W is up in the tick of each hit. */
        WTAP,
        /** The tick before each hit looks aside, so that the server pushes the other player there. */
        HIT_FLICK,
        /** It jumps in the tick of each push it takes. */
        JUMP_RESET,
        /** It hits its opponent through whoever is in front. */
        THROUGH
    }

    /** Ticks until a sword is charged. */
    private static final int CHARGED = 13;
    /** It clicks from here on, its crosshair at most so many degrees beside the other player; it runs up to there. */
    private static final double CLICKS = 3.3D;
    private static final double OFF = 2.0D;
    private static final double NEAR = 2.6D;
    private static final double CLOSE = 1.6D;

    private final Module module;
    private final Random random;
    /** In so many of 100 ticks it holds the jump key. */
    private final int jumps;
    private boolean fights;
    private double[] other;
    /** Since its last click, and until its next. */
    private int since;
    private int next = CHARGED;
    /** Ticks until its hand lets go of W after a hit, and until it presses it again. */
    private int lets = -1;
    private int again;
    private boolean hit;
    /** The pushes it has taken until its last tick. */
    private int pushes;
    /** The view beside the one that was sent, or NaN. */
    private float camera = Float.NaN;
    private boolean turned;
    private volatile int hits;
    private volatile int behind;
    private volatile int resets;

    public ModernDuelist(float speed, long seed, Module module, int jumps) {
        super(speed, seed, Cheat.NONE);
        this.module = module;
        this.jumps = jumps;
        random = new Random(seed + 4000L);
    }

    /** Clicks that hit the other player. */
    public int hits() {
        return hits;
    }

    /** Of those: with somebody in front, who took it unless it cheats. */
    public int behind() {
        return behind;
    }

    /** Jumps of {@link Module#JUMP_RESET} for a push: one that finds it in the air is none. */
    public int resets() {
        return resets;
    }

    @Override
    public void on(boolean on) {
        super.on(on);
        moves(on);
        fights = on;
    }

    /** It never digs or places. */
    @Override
    boolean busy() {
        return true;
    }

    // ---- The mouse -------------------------------------------------------------------------------------------------

    @Override
    public float camera(float sent) {
        float now = camera == camera ? camera : sent;
        camera = Float.NaN;
        return now;
    }

    @Override
    public void sees(double x, double y, double z) {
        other = new double[] {x, y, z};
    }

    private double away() {
        return other == null ? Double.POSITIVE_INFINITY : Math.hypot(other[0] - player.body.x, other[2] - player.body.z);
    }

    /** Degrees between its look and the side of the other player's box. */
    private double off() {
        double to = Math.toDegrees(Math.atan2(other[2] - player.body.z, other[0] - player.body.x)) - 90.0D;
        return Math.abs(Math.IEEEremainder(to - yaw, 360.0D)) - Math.toDegrees(Math.atan2(0.3D, away()));
    }

    @Override
    public int clicks(int clicks, float toYaw, float toPitch) {
        yaw = toYaw;
        pitch = toPitch;
        since++;
        boolean ready = away() < CLICKS && off() < OFF;
        if (module == Module.HIT_FLICK && !turned && ready && since + 1 >= next) {
            turned = true;
            camera = yaw;
            yaw += (random.nextBoolean() ? 1.0F : -1.0F) * (60.0F + 80.0F * random.nextFloat());
            return 0;
        }
        if (since < next || !ready) {
            return 0;
        }
        turned = false;
        since = 0;
        next = CHARGED + random.nextInt(6);
        return 1;
    }

    @Override
    public boolean hits(double x, double y, double z, Vec3 look, double distance, double reach) {
        note("click " + distance + " along the look, " + away() + " away");
        if (!(distance <= reach)) {
            return false;
        }
        hits++;
        hit = true;
        player.hits();
        return true;
    }

    @Override
    public boolean hitsFirst() {
        behind++;
        return module != Module.THROUGH;
    }

    // ---- The keys --------------------------------------------------------------------------------------------------

    @Override
    void hands() {
        if (!fights || other == null) {
            keys = 0;
            return;
        }
        if (random.nextInt(12) == 0) {
            keys &= ~(PhysicsPlayer.LEFT | PhysicsPlayer.RIGHT);
            keys |= random.nextInt(3) * PhysicsPlayer.LEFT;
        }
        boolean up = random.nextInt(100) < jumps;
        if (module == Module.JUMP_RESET && knocked() != pushes) {
            up = true;
            resets += player.body.onGround ? 1 : 0;
        }
        pushes = knocked();
        keys = up ? keys | PhysicsPlayer.JUMP : keys & ~PhysicsPlayer.JUMP;
        keys |= PhysicsPlayer.SPRINT;
        boolean runs = away() > NEAR || (keys & PhysicsPlayer.FORWARD) != 0 && away() > CLOSE && random.nextInt(4) > 0;
        boolean backs = away() < CLOSE && module != Module.WTAP;
        keys = backs ? keys | PhysicsPlayer.BACKWARD : keys & ~PhysicsPlayer.BACKWARD;
        if (module == Module.WTAP) {
            runs = !hit;
        } else {
            if (hit && random.nextInt(3) > 0) {
                lets = 1 + random.nextInt(5);
                again = lets + 1 + random.nextInt(4);
            }
            runs &= lets > 0 || again <= 0;
            lets--;
            again--;
        }
        hit = false;
        keys = runs ? keys | PhysicsPlayer.FORWARD : keys & ~PhysicsPlayer.FORWARD;
    }
}
