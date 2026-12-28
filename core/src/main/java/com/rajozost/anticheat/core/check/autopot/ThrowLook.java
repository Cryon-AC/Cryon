package com.rajozost.anticheat.core.check.autopot;

import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.LookReturns;

/**
 * AutoPotD: the look around a throw. A module turns for the throw on the server's side only and hands the camera back; a
 * hand has to move the mouse there and back. One {@link Evidence} of two kinds:
 *
 * <ul>
 *   <li><b>Snap</b>: down in one tick and up in one tick, at most {@value #HOLD} ticks apart, from a calm pitch into a
 *       calm one. A hand speeds up and slows down: a turn of 80 ms still shows in the tick before or after.</li>
 *   <li><b>Return</b>: the look after the throw is one from before it, bit for bit ({@link LookReturns}).</li>
 * </ul>
 *
 * <p>Network thread only, no allocation unless it reports. See {@code docs/checks/autopot.md}.
 */
final class ThrowLook {

    private static final int SNAP = 0;
    private static final int RETURN = 1;

    /** Smallest turn (degrees); the margin adds. */
    private static final double TURN = 20.0D;
    /** Ticks the turned look lasts at most. */
    private static final int HOLD = 5;
    /** The pitch is calm when it moves by no more than this share of the turn a tick, and no more than this. */
    private static final double CALM_SHARE = 0.03D;
    private static final double CALM_MAX = 1.5D;
    /** Share of the turn the held pitch may move (some modules draw it anew every tick). */
    private static final double HELD_SHARE = 0.25D;
    /** Two ticks this close came out of one frame: the look of the second is the first one's, however slow the hand. */
    private static final long TOGETHER_NANOS = 10_000_000L;
    /** Ticks a throw waits for the look after it. */
    private static final int WAIT = HOLD + 1;

    /** Share of throws that snap: a hand's with turns of 40 ms, faster than any, and a module's. */
    private static final double HAND_SNAP = 0.40D;
    private static final double MODULE_SNAP = 0.90D;
    private static final double SNAPPED = Math.log(MODULE_SNAP / HAND_SNAP);
    private static final double NO_SNAP = Math.log((1D - MODULE_SNAP) / (1D - HAND_SNAP));

    /** Share of throws a module's camera stood still meanwhile, so that it returns exactly. */
    private static final double MODULE_RETURN = 0.25D;
    /**
     * A hand returns exactly in at most this share of its throws with a mouse step of {@value #COARSE_STEP} degrees, by the
     * square of the step with a finer one: both axes have to stop on the count they left.
     */
    private static final double HAND_RETURN = 0.25D;
    private static final double COARSE_STEP = 0.2D;
    private static final double HAND_RETURN_LEAST = 0.01D;
    private static final double NO_RETURN = Math.log((1D - MODULE_RETURN) / (1D - HAND_RETURN_LEAST));

    private final LookReturns looks = LookReturns.ofOneAxis(TURN);
    private final Evidence evidence = new Evidence(2);
    private final boolean[] thrown = new boolean[LookReturns.RING];
    private final boolean[] together = new boolean[LookReturns.RING];
    private long tick;
    private long tickNanos;
    /** The last tick of the last snap: another throw in it is the same turn. */
    private long snapEnd;
    /** The last snap found: its turn down and the ticks it held. */
    private double snapTurn;
    private int snapTicks;

    private long judged;
    private int snaps;
    private int snapsOf;
    private int returns;
    private int returnsOf;

    /**
     * A tick-ending flying packet.
     *
     * @param threw   an item was thrown since the last one
     * @param unknown the look may not be the player's own
     * @return {@link Evidence#settle()}
     */
    int tick(long nanos, float yaw, float pitch, boolean threw, boolean unknown, double margin) {
        tick++;
        looks.add(tick, yaw, pitch, unknown);
        thrown[slot(tick)] = threw;
        together[slot(tick)] = nanos - tickNanos < TOGETHER_NANOS;
        tickNanos = nanos;
        boolean moved = snapped(tick - WAIT, margin);
        if (looks.click(tick, threw)) {
            returned(NO_RETURN);
            moved = true;
        }
        if (looks.covered(tick, margin) > 0 && looks.turnedToClick()) {
            double step = looks.mouseStep() / COARSE_STEP;
            double hand = Math.max(HAND_RETURN_LEAST, HAND_RETURN * step * step);
            if (hand < MODULE_RETURN) {
                returned(Math.log(MODULE_RETURN / hand));
                moved = true;
            }
        }
        return moved ? evidence.settle() : 0;
    }

    private static int slot(long tick) {
        return (int) (tick & (LookReturns.RING - 1));
    }

    private void returned(double value) {
        returnsOf++;
        returns += value > 0D ? 1 : 0;
        if (!evidence.add(RETURN, value)) {
            returnsOf = 0;
            returns = 0;
        }
    }

    // ---- snap ------------------------------------------------------------------------------------------------------

    /** Judges a throw of tick {@code t}, whose look is that tick's or the one before; false if there was none. */
    private boolean snapped(long t, double margin) {
        if (t <= HOLD + 2 || !thrown[slot(t)] || t <= snapEnd) {
            return false;
        }
        for (long j = t - HOLD - 1; j <= tick; j++) {
            if (looks.blind(j) || together[slot(j)]) {
                return false;
            }
        }
        judged++;
        boolean snap = find(t, TURN + margin);
        snapsOf++;
        snaps += snap ? 1 : 0;
        if (!evidence.add(SNAP, snap ? SNAPPED : NO_SNAP)) {
            snapsOf = 0;
            snaps = 0;
        }
        return true;
    }

    private boolean find(long t, double least) {
        for (long s = t - HOLD + 1; s <= t; s++) {
            double down = step(s);
            if (Math.abs(down) < least) {
                continue;
            }
            for (long e = Math.max(s, t - 1); e < s + HOLD && e + 2 <= tick; e++) {
                double up = step(e + 1);
                double turn = Math.min(Math.abs(down), Math.abs(up));
                double calm = Math.min(CALM_MAX, CALM_SHARE * turn);
                if (turn >= least && down * up < 0D && Math.abs(step(s - 1)) <= calm && Math.abs(step(e + 2)) <= calm
                        && held(s, e, HELD_SHARE * turn)) {
                    snapEnd = e;
                    snapTurn = turn;
                    snapTicks = (int) (e - s + 1);
                    return true;
                }
            }
        }
        return false;
    }

    private boolean held(long from, long to, double most) {
        for (long j = from + 1; j <= to; j++) {
            if (Math.abs(looks.pitch(j) - looks.pitch(from)) > most) {
                return false;
            }
        }
        return true;
    }

    /** What the pitch moved into {@code tick}. */
    private double step(long tick) {
        return (double) looks.pitch(tick) - looks.pitch(tick - 1);
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    String detail() {
        return evidence.strongest() == SNAP
                ? String.format("%d of %d throws turned away and back in one tick each (last: %.0f degrees, for %d"
                        + " ticks)", snaps, snapsOf, snapTurn, snapTicks)
                : String.format("came back to the exact look after %d of %d throws", returns, returnsOf);
    }

    /** Throws whose turn was judged. */
    long judged() {
        return judged;
    }

    double evidence() {
        return evidence.value();
    }
}
