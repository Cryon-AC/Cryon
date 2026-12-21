package com.rajozost.anticheat.core.movement;

/**
 * KillAuraH: Movement fix (MoveFix / "silent" movement correction) of a silent aura. The aura sends rotations the
 * camera does not have; so that the player still walks where the camera looks, the cheat rotates the WASD input by
 * the difference and takes the nearest of the 8 key directions. So in every tick the world direction of the keys the
 * server sees ({@code yaw + keyAngle}, keys from {@link MovementPredictor} relative to the sent yaw) is within 22.5
 * degrees of one direction I, the camera's, which a mouse turns only gradually.
 *
 * <p>Between two key changes, every tick with certain keys narrows the range of I that fits ({@code world +-22.5},
 * widened by {@value #DRIFT} degrees a tick for the camera). A key change <b>fits</b> MoveFix when some I in that
 * range is within 22.5 of the new keys' direction and at least 22.5 from the old keys' (turned by this tick's yaw):
 * the old keys stopped being the nearest. Changes a player makes itself mostly do not fit (a strafe swap, or keys held
 * while the yaw sweeps past 45 degrees); every MoveFix change does. A failure is {@value #NEED} fitting changes among
 * the last {@value #WINDOW}. O(1) a tick, no allocation.
 */
public final class MoveFixTracker {

    public static final int WINDOW = 16;
    public static final int NEED = 11;
    static final double HALF_SECTOR = 22.5D;
    /**
     * Degrees the old keys must be past the sector edge: a player who changes keys with the yaw still sits exactly on
     * the edge, so the yaw must have turned the old keys out by this much.
     */
    static final double FIT_MARGIN = 4.0D;
    /** Degrees a tick the camera (I) may turn. */
    static final double DRIFT = 1.0D;
    /** Ticks without certain keys after which the segment is dropped. */
    static final int MAX_GAP = 5;

    public static final int NONE = 0;
    public static final int FITS = 1;
    public static final int OTHER = 2;
    public static final int FAIL = 3;

    private boolean haveYaw;
    private float lastYaw;
    /** Unwrapped sum of the sent yaw's turns, and of the keys' turns. */
    private double yawSum;
    private double keySum;
    private int keys = -1;
    /** Range of I that fits every tick of the segment; empty when lo > hi. */
    private double lo;
    private double hi;
    private int gap;
    private int history;
    private int filled;
    private int maxWindow;
    private int lastWindow;
    private long fits;
    private long changes;

    /**
     * One client tick: its sent yaw, and the index of its keys in the predictor's tables (0 = none) with their
     * forward/strafe, or -1 when they are not certain.
     */
    public int tick(float yaw, int keyIndex, int forward, int strafe) {
        if (haveYaw) {
            yawSum += wrap(yaw - lastYaw);
        }
        lastYaw = yaw;
        haveYaw = true;
        lo -= DRIFT;
        hi += DRIFT;
        if (keyIndex <= 0) {
            if (++gap > MAX_GAP) {
                keys = -1;
            }
            return NONE;
        }
        gap = 0;
        double angle = keyAngle(forward, strafe);
        if (keys < 0) {
            keys = keyIndex;
            keySum = angle;
            start();
            return NONE;
        }
        if (keys == keyIndex) {
            double w = yawSum + keySum;
            lo = Math.max(lo, w - HALF_SECTOR);
            hi = Math.min(hi, w + HALF_SECTOR);
            return NONE;
        }
        changes++;
        double old = yawSum + keySum;
        keySum += wrap(angle - wrap(keySum));
        keys = keyIndex;
        double now = yawSum + keySum;
        double l = Math.max(lo, now - HALF_SECTOR);
        double h = Math.min(hi, now + HALF_SECTOR);
        boolean fit = l <= h && Math.max(Math.abs(old - l), Math.abs(old - h)) >= HALF_SECTOR + FIT_MARGIN;
        if (fit) {
            // I goes on: the new segment starts from what fits both.
            lo = l;
            hi = h;
            fits++;
        } else {
            start();
        }
        history = ((history << 1) | (fit ? 1 : 0)) & ((1 << WINDOW) - 1);
        filled = Math.min(WINDOW, filled + 1);
        int count = Integer.bitCount(history);
        lastWindow = count;
        maxWindow = Math.max(maxWindow, count);
        if (!fit) {
            return OTHER;
        }
        return filled == WINDOW && count >= NEED ? FAIL : FITS;
    }

    private void start() {
        double w = yawSum + keySum;
        lo = w - HALF_SECTOR;
        hi = w + HALF_SECTOR;
    }

    /** Forgets the keys (a teleport, a respawn). */
    public void reset() {
        keys = -1;
        haveYaw = false;
        gap = 0;
    }

    /** The direction of the keys relative to the yaw, in degrees (W 0, A -90, D 90, S 180). */
    public static double keyAngle(int forward, int strafe) {
        return -Math.toDegrees(Math.atan2(strafe, forward));
    }

    public static double wrap(double degrees) {
        double d = degrees % 360.0D;
        if (d >= 180.0D) {
            d -= 360.0D;
        } else if (d < -180.0D) {
            d += 360.0D;
        }
        return d;
    }

    /** Most fitting changes among any {@value #WINDOW} in a row so far. */
    public int maxWindow() {
        return maxWindow;
    }

    /** Fitting changes among the last {@value #WINDOW}. */
    public int lastWindow() {
        return lastWindow;
    }

    public long fits() {
        return fits;
    }

    public long changes() {
        return changes;
    }
}
