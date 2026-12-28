package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;

import java.util.Arrays;

/**
 * How far a 1.7 client may show a mob from where the server's updates alone put it ({@link TrackedPlayer}'s branches).
 * 1.7.10's {@code EntityLivingBase.onLivingUpdate} steps towards the last update and then runs {@code
 * moveEntityWithHeading} for every mob, on the client too: it moves by the motion of its spawn packet and the
 * {@code S12}s and falls. 1.8 does that only on the server.
 *
 * <p>The client's blocks are not known here, and they only ever stop a motion, so each axis is a range from none of it
 * to all of it. A step towards an update takes away its share of what was off before (a third, half, all of it), so
 * the ranges are kept per number of steps left, and apart for a client that has an update we can't be sure of yet.
 *
 * <p>A slime that gets its size also moves: its box keeps the lowest corner, and the next tick's motion puts its
 * position in the middle of the box, until steps towards an update take that away ({@link #onShift}).
 */
final class OwnMotion {

    private static final double GRAVITY = 0.08D;
    private static final double AIR_DRAG = 0.98D;
    /** The least a tick takes from a horizontal motion: in the air ({@code 0.91F}); on blocks it takes more. */
    private static final double SIDE_DRAG = (double) 0.91F;
    /** Below it the client stops a motion. */
    private static final double STOPPED = 0.005D;
    /** A mob on the ground falls at most onto it: the 1/32 a position is rounded by and the 1/64 of a 1.7 teleport. */
    private static final double GROUND_GAP = 1.0D / 32.0D + 1.0D / 64.0D;
    /** A mob whose landing was too short to be sent: the tracker leaves out moves under 4/32. */
    private static final double REST_GAP = GROUND_GAP + 4.0D / 32.0D;
    /** The steps of an update ({@code newPosRotationIncrements}). */
    private static final int STEPS = 3;
    /** Ticks after which a mob that stands (on one height, by every update) stands on the client too. */
    private static final int LANDS = 2 * STEPS;
    /** Ticks without any update after which the server's mob rests: its tracker sends a move every 3 ticks. */
    private static final int RESTS = 8 + STEPS;
    /** Packets remembered; with more on the way, the newest are told together. */
    private static final int WAITING = 16;
    /** Lowest and highest of x, y, z. */
    private static final int RANGE = 6;

    /** The motion this tick. */
    private final double[] motion = new double[RANGE];
    /** Motions sent that the client may not have processed yet; the ones it may have fall and slow as if it had. */
    private final double[] sent = new double[WAITING * RANGE];
    private final long[] sentSeq = new long[WAITING];
    private int sentCount;
    /** The transactions before the updates the client may not have processed yet. */
    private final long[] updateSeq = new long[WAITING];
    private int updateCount;
    /** How far off the updates' path it is with every update it certainly has, and with those it may have too. */
    private final StepRanges certain = new StepRanges();
    private final StepRanges maybe = new StepRanges();
    private final double[] off = new double[RANGE];
    /** The transaction before the first update of those saying it stands at {@link #groundY}, or -1. */
    private long groundSeq = -1L;
    private double groundY;
    private int standing;
    private int quiet;
    /** The least and most a slime's new sizes may still move it, and the transaction before the last of them, or -1. */
    private double shiftLow;
    private double shiftHigh;
    private long shiftSeq = -1L;

    OwnMotion() {
        certain.start();
    }

    /** Its motion from the spawn packet or an {@code S12}, written after transaction {@code seqBefore}. */
    void onMotion(double x, double y, double z, long seqBefore) {
        boolean full = sentCount == WAITING;
        int i = full ? WAITING - 1 : sentCount++;
        if (!full) {
            sentSeq[i] = Math.max(seqBefore, 0L);
            Arrays.fill(sent, i * RANGE, (i + 1) * RANGE, 0.0D);
        }
        hold(sent, i * RANGE, x);
        hold(sent, i * RANGE + 2, y);
        hold(sent, i * RANGE + 4, z);
    }

    private static void hold(double[] range, int at, double value) {
        range[at] = Math.min(range[at], value);
        range[at + 1] = Math.max(range[at + 1], value);
    }

    /**
     * The size of a slime (0: no slime) in its spawn packet. Its constructor makes it size 1, 2 or 4 at random and its
     * first tick gives it its own, from the lowest corner of that box.
     */
    void onSpawnSlime(int size, long seqBefore) {
        if (size > 0) {
            double half = MobSizes.slimeHalfWidth(size, Protocols.V1_7_6);
            onShift(half - MobSizes.slimeHalfWidth(4, Protocols.V1_7_6),
                    half - MobSizes.slimeHalfWidth(1, Protocols.V1_7_6), seqBefore);
        }
    }

    /** A slime's size written after transaction {@code seqBefore} moves it by {@code low} to {@code high} on x and z. */
    void onShift(double low, double high, long seqBefore) {
        shiftLow += Math.min(low, 0.0D);
        shiftHigh += Math.max(high, 0.0D);
        shiftSeq = Math.max(seqBefore, 0L);
    }

    /** A move, turn or teleport written after transaction {@code seqBefore}. */
    void onUpdate(long seqBefore) {
        updateSeq[updateCount == WAITING ? WAITING - 1 : updateCount++] = Math.max(seqBefore, 0L);
        quiet = 0;
    }

    /** The {@code onGround} of the update just written, which put the mob at {@code y}. */
    void onGround(boolean ground, double y, long seqBefore) {
        if (!ground) {
            groundSeq = -1L;
        } else if (groundSeq < 0L || y != groundY) {
            groundSeq = Math.max(seqBefore, 0L);
            groundY = y;
            standing = 0;
        }
    }

    /**
     * A client tick: the client has processed everything written before transaction {@code acked}, and nothing written
     * after {@code ackedHi} was answered. With {@code optional} it may not have run.
     */
    void tick(long acked, long ackedHi, boolean optional) {
        updates(acked, ackedHi);
        double floor = floor(acked, optional);
        int possible = motions(acked, ackedHi);
        System.arraycopy(motion, 0, off, 0, RANGE);
        for (int i = 0; i < possible * RANGE; i++) {
            hold(off, (i % RANGE) & ~1, sent[i]);
        }
        certain.step(off, floor, optional);
        maybe.step(off, floor, optional);
        if (shiftSeq >= 0L && shiftSeq < acked && !optional) {
            // It has happened now, or on an earlier tick and the steps since took some of it away.
            certain.shift(shiftLow, shiftHigh);
            maybe.shift(shiftLow, shiftHigh);
            shiftSeq = -1L;
            shiftLow = 0.0D;
            shiftHigh = 0.0D;
        }
        Arrays.fill(off, 0.0D);
        certain.addTo(off);
        maybe.addTo(off);
        for (int i = 0; i < RANGE; i += 4) {
            off[i] += shiftLow;
            off[i + 1] += shiftHigh;
        }
        slow(motion, 0, optional);
        for (int m = 0; m < possible; m++) {
            slow(sent, m * RANGE, true);
        }
        if (floor < Double.POSITIVE_INFINITY) {
            motion[2] = Math.max(motion[2], -GRAVITY * AIR_DRAG);
        }
    }

    /** The updates the client has or may have by this tick start its steps again. */
    private void updates(long acked, long ackedHi) {
        int done = 0;
        while (done < updateCount && updateSeq[done] < acked) {
            done++;
        }
        if (done > 0) {
            updateCount -= done;
            System.arraycopy(updateSeq, done, updateSeq, 0, updateCount);
            // It got them now, or on an earlier tick.
            certain.restart();
            maybe.addAllTo(certain);
            maybe.clear();
        }
        if (updateCount > 0 && updateSeq[0] <= ackedHi) {
            certain.restartInto(maybe);
            maybe.restartInto(maybe);
        }
    }

    /** How far below the updates' path the ground may be. */
    private double floor(long acked, boolean optional) {
        if (!optional) {
            quiet = updateCount == 0 ? quiet + 1 : 0;
            standing = groundSeq >= 0L && groundSeq < acked ? standing + 1 : 0;
        }
        return standing > LANDS ? GROUND_GAP : quiet >= RESTS ? REST_GAP : Double.POSITIVE_INFINITY;
    }

    /**
     * The last motion the client has certainly been given replaces the ones before it. Returns how many of the others
     * it may have.
     */
    private int motions(long acked, long ackedHi) {
        int done = 0;
        while (done < sentCount && sentSeq[done] < acked) {
            done++;
        }
        if (done > 0) {
            System.arraycopy(sent, (done - 1) * RANGE, motion, 0, RANGE);
            sentCount -= done;
            System.arraycopy(sentSeq, done, sentSeq, 0, sentCount);
            System.arraycopy(sent, done * RANGE, sent, 0, sentCount * RANGE);
        }
        int possible = 0;
        while (possible < sentCount && sentSeq[possible] <= ackedHi) {
            possible++;
        }
        return possible;
    }

    /** One tick's drag and fall; {@code maybe}: the motion may not have been there for the tick. */
    private static void slow(double[] range, int at, boolean maybe) {
        for (int i = at; i < at + RANGE; i++) {
            boolean y = i - at == 2 || i - at == 3;
            double next = y ? (range[i] - GRAVITY) * AIR_DRAG : range[i] * SIDE_DRAG;
            if (Math.abs(next) < STOPPED) {
                next = 0.0D;
            }
            boolean low = (i - at & 1) == 0;
            next = low ? Math.min(next, 0.0D) : Math.max(next, 0.0D);
            range[i] = !maybe ? next : low ? Math.min(range[i], next) : Math.max(range[i], next);
        }
    }

    /** The middle of where the client's mob may be on {@code axis} (0 = x, 1 = y, 2 = z), from the updates' path. */
    double middle(int axis) {
        return (off[2 * axis] + off[2 * axis + 1]) * 0.5D;
    }

    /** The most it may be from that middle. */
    double radius() {
        return 0.5D * Math.sqrt(TrackedPlayer.squared(off[1] - off[0], off[3] - off[2], off[5] - off[4]));
    }
}
