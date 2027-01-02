package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.Evidence;

/**
 * What the scores of AimP's reflex rules ({@link ReflexCheck}, {@link PitchReflexCheck}) say against a hand, over a whole
 * session: two scores a window, the later turn's and the turn's in the move's own tick.
 *
 * <p>A hand's scatter like a normal distribution with a deviation of at most {@value #SPREAD}, around a mean of its own
 * that is at most {@link #YAW} or {@link #PITCH}: measured on 2,219 people ({@code docs/checks/aim.md}). Against that,
 * {@code exp(s * (score - mean - s * SPREAD^2 / 2))} is an e-value for every slope s. {@link Evidence} adds them up over the
 * windows of the yaw, of the pitch and of both: a strong cheat shows at once with a steep slope, a weak one over many
 * windows with a flat one, and a hand is reported no more often however long it fights.
 */
final class WindowEvidence {

    static final double SPREAD = 1.6D;
    /** As high as a player's mean score gets: 0.1-0.9 over all of them, 0.3-0.5 from one to the next. */
    private static final double YAW = 1.5D;
    /** -5 over all players, -0.6 of the highest. */
    private static final double PITCH = -0.5D;
    /** The {@code margin} the scores are measured for; at twice as much they count half. */
    private static final double MARGIN = 5.0D;
    private static final double[] SLOPES = {0.5D, 1.0D, 2.0D, 4.0D};

    /** Kinds come in groups of one turn's slopes: later and in the tick, of the yaw, then of the pitch, then of both. */
    private static final int AXIS = 2 * SLOPES.length;
    private static final int BOTH = 2 * AXIS;

    private final Evidence evidence = new Evidence(3 * AXIS);
    /** Fight ticks since each kind began to speak against the hand. */
    private final int[] ticks = new int[3 * AXIS];
    private double most;

    /** The scores of a window of the yaw: the later turn's, and that in the move's own tick. True for a report. */
    boolean yaw(double later, double within, double margin) {
        return window(0, ReflexCheck.WINDOW, later * MARGIN / margin - YAW, within * MARGIN / margin - YAW);
    }

    /** The same of the pitch. */
    boolean pitch(double later, double within, double margin) {
        return window(AXIS, PitchReflexCheck.WINDOW, later * MARGIN / margin - PITCH, within * MARGIN / margin - PITCH);
    }

    private boolean window(int axis, int window, double later, double within) {
        for (int i = 0; i < SLOPES.length; i++) {
            add(axis + i, window, SLOPES[i], later);
            add(BOTH + i, window, SLOPES[i], later);
            add(axis + SLOPES.length + i, window, SLOPES[i], within);
            add(BOTH + SLOPES.length + i, window, SLOPES[i], within);
        }
        most = Math.max(most, evidence.value());
        return evidence.settle() > 0;
    }

    private void add(int kind, int window, double slope, double over) {
        boolean speaks = evidence.add(kind, slope * (over - slope * SPREAD * SPREAD / 2.0D));
        ticks[kind] = speaks ? ticks[kind] + window : 0;
    }

    /** Nothing much speaks against the hand. */
    boolean clear() {
        return evidence.value() < Evidence.FIRST / 2.0D;
    }

    double value() {
        return evidence.value();
    }

    /** What speaks loudest is the turn in the move's own tick. */
    boolean inTick() {
        return evidence.strongest() % AXIS >= SLOPES.length;
    }

    /** How many fight ticks it is made of. */
    int ticks() {
        return ticks[evidence.strongest()];
    }

    /** The most that ever spoke against the hand (tests). */
    double most() {
        return most;
    }
}
