package com.rajozost.anticheat.core.check;

/**
 * The looks of the last {@value #RING} ticks, and the exact way back after a click (ScaffoldI, InteractD, AutoPotD): silent
 * rotations turn to the block only for the click and hand the camera's own look back, bit for bit. A hand that turns
 * away and back moves the mouse by another count of steps in at least one axis, and a float sum of the steps there and
 * back is not always the start again. No allocation.
 */
public final class LookReturns {

    public static final int RING = 32;
    /** The look before the click lies at most this many ticks before the return (less than {@link #RING}). */
    public static final int WINDOW = 30;
    /** The excursion turned at least this far (yaw, degrees) from the look it returned to; the margin adds. */
    public static final double YAW_MIN = 30.0D;
    /** ... and at least this far in pitch (degrees); the margin adds. */
    public static final double PITCH_MIN = 10.0D;

    private final double yawMin;
    private final double pitchMin;
    /** One axis turned far enough is a turn away. */
    private final boolean oneAxis;
    private final MouseStepLimit mouse = new MouseStepLimit();
    private final float[] yaws = new float[RING];
    private final float[] pitches = new float[RING];
    private final boolean[] blind = new boolean[RING];
    /** A click in this tick that no return has covered yet. */
    private final boolean[] clicks = new boolean[RING];
    /** The last tick with a click (a return is looked for while it lies in the window). */
    private long lastClick = Long.MIN_VALUE / 2;

    // The last return found.
    private double devYaw;
    private double devPitch;
    private double chance;
    private int covered;
    private boolean turnedToClick;
    private long home;

    /** Turns of {@link #YAW_MIN} and {@link #PITCH_MIN}, both: a look at a block. */
    public LookReturns() {
        this(YAW_MIN, PITCH_MIN, false);
    }

    private LookReturns(double yawMin, double pitchMin, boolean oneAxis) {
        this.yawMin = yawMin;
        this.pitchMin = pitchMin;
        this.oneAxis = oneAxis;
    }

    /** Turns of {@code degrees} in yaw or in pitch: a look down for a throw leaves the yaw alone. */
    public static LookReturns ofOneAxis(double degrees) {
        return new LookReturns(degrees, degrees, true);
    }

    private static int slot(long tick) {
        return (int) (tick & (RING - 1));
    }

    /** The look at the end of tick {@code now} (each tick once, from 1). {@code unknown}: it may not be the player's own. */
    public void add(long now, float yaw, float pitch, boolean unknown) {
        int slot = slot(now);
        yaws[slot] = yaw;
        pitches[slot] = pitch;
        blind[slot] = unknown;
        if (!unknown) {
            int prev = slot(now - 1);
            mouse.sample(now, yaws[prev], pitches[prev], now >= 2 && !blind[prev], yaw, pitch);
        }
    }

    public float yaw(long tick) {
        return yaws[slot(tick)];
    }

    public float pitch(long tick) {
        return pitches[slot(tick)];
    }

    public boolean blind(long tick) {
        return blind[slot(tick)];
    }

    /**
     * After {@link #add}: whether the client clicked in tick {@code now}. True if a click no return covered has left the
     * window: the look before it would now lie beyond it.
     */
    public boolean click(long now, boolean clicked) {
        clicks[slot(now)] = clicked;
        if (clicked) {
            lastClick = now;
        }
        int expired = slot(now - WINDOW);
        boolean uncovered = now > WINDOW && clicks[expired];
        if (uncovered) {
            clicks[expired] = false;
        }
        return uncovered;
    }

    /**
     * After {@link #click}, at the first tick of a new look: looks back up to {@link #WINDOW} ticks for the nearest tick
     * with the same yaw and pitch, bit for bit. If the look turned far enough (30 degrees in yaw and
     * 10 in pitch, or {@link #ofOneAxis}) away from it in between, and a click came in between (up to the return's own tick, whose
     * click arrived before the flying packet that returned), the client went back to exactly the look it left: the number
     * of clicks that covers, else 0. O({@link #WINDOW}) on a tick that changed the look while a click lies in the window.
     */
    public int covered(long now, double margin) {
        if (now < 2 || blind(now) || now - lastClick >= WINDOW) {
            return 0;
        }
        float yaw = yaw(now);
        float pitch = pitch(now);
        if (yaw(now - 1) == yaw && pitch(now - 1) == pitch) {
            return 0;
        }
        boolean clicked = clicks[slot(now)];
        home = -1L;
        long first = Math.max(1L, now - WINDOW);
        for (long j = now - 1; j >= first; j--) {
            int q = slot(j);
            if (blind[q]) {
                return 0;
            }
            if (yaws[q] == yaw && pitches[q] == pitch) {
                home = j;
                break;
            }
            clicked |= clicks[q];
        }
        if (home < 0L || !clicked) {
            return 0;
        }
        // Rare from here on (an exact return over a click): how far the excursion turned.
        devYaw = 0.0D;
        devPitch = 0.0D;
        for (long j = home + 1; j < now; j++) {
            devYaw = Math.max(devYaw, yawFromHome(j));
            devPitch = Math.max(devPitch, pitchFromHome(j));
        }
        if (!turned(devYaw, devPitch, 1.0D, margin)) {
            return 0;
        }
        covered = 0;
        turnedToClick = false;
        for (long k = home + 1; k <= now; k++) {
            int c = slot(k);
            if (clicks[c]) {
                covered++;
                // The click is aimed with its tick's look or the one before.
                turnedToClick |= halfway(k, margin) || halfway(k - 1, margin);
            }
            clicks[c] = false;
        }
        return covered;
    }

    /**
     * Whether the look of a click that the return just found covers was itself turned away, half as far as the excursion
     * must be (a module may click before its turn is over), and not only the looks around it.
     */
    public boolean turnedToClick() {
        return turnedToClick;
    }

    private boolean halfway(long tick, double margin) {
        return turned(yawFromHome(tick), pitchFromHome(tick), 0.5D, margin);
    }

    private boolean turned(double byYaw, double byPitch, double share, double margin) {
        boolean far = byYaw >= (yawMin + margin) * share;
        boolean steep = byPitch >= (pitchMin + margin) * share;
        return oneAxis ? far || steep : far && steep;
    }

    private double yawFromHome(long tick) {
        double dy = (double) yaw(tick) - yaw(home);
        if (dy >= 180.0D || dy < -180.0D) {
            dy -= 360.0D * Math.floor((dy + 180.0D) / 360.0D);
        }
        return Math.abs(dy);
    }

    private double pitchFromHome(long tick) {
        return Math.abs(pitch(tick) - pitch(home));
    }

    /**
     * The weight of the return just found: a coarse mouse comes back like this now and then, which counts only with
     * another one ({@link MouseStepLimit#returnWeight}), so 0.
     */
    public double weight(long now) {
        chance = mouse.returnChance(devYaw, devPitch);
        return mouse.returnWeight(now, chance);
    }

    /** An upper bound for the player's mouse step, in degrees ({@link MouseStepLimit#bound}). */
    public double mouseStep() {
        return mouse.bound();
    }

    /** The return just weighed, over {@code what}. */
    public String describe(long now, String what) {
        return String.format("turned %.1f/%.1f deg (yaw/pitch) away for %d %s and came back to the exact look of %d ticks "
                + "before (yaw %.4f, pitch %.4f, mouse step at most %.3f, chance %.5f)", devYaw, devPitch, covered, what,
                now - home, yaw(now), pitch(now), mouse.bound(), chance);
    }
}
