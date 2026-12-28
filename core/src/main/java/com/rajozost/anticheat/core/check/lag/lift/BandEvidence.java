package com.rajozost.anticheat.core.check.lag.lift;

/** All the fights in one band of {@link Samples}: how much later its keep-alives, answers and ticks came. */
final class BandEvidence {

    /** Each kind has at least so much of what the other has, but for this many of its errors. */
    private static final double SHARED = 0.5D;
    private static final double SURE_ERRORS = 3.0D;

    private final int band;
    private final LiftEvidence keepAlives;
    /** The answers less what the frames kept them waiting. */
    private final LiftEvidence answers;
    /** What the player's own ticks were later by, and what the answers were beyond the keep-alives: the frames' part. */
    private final LiftEvidence own;
    private final LiftEvidence framed;

    BandEvidence(int band, Moods moods) {
        this.band = band;
        keepAlives = new LiftEvidence(moods);
        answers = new LiftEvidence(moods);
        own = new LiftEvidence(moods);
        framed = new LiftEvidence(moods);
    }

    /** The fights so far are reported. */
    void clear() {
        keepAlives.clear();
        answers.clear();
        own.clear();
        framed.clear();
    }

    /** Adds a fight. Null: too few keep-alives, answers or ticks to say anything; without the ticks, no answers either. */
    void add(FightLift keepAlive, FightLift answer, FightLift tick) {
        if (keepAlive != null) {
            keepAlives.add(keepAlive.lift[band], keepAlive.errorSq[band]);
        }
        if (answer != null) {
            answers.add(answer.lift[band] - Math.max(0.0D, tick.lift[band]), answer.errorSq[band] + tick.errorSq[band]);
        }
        if (keepAlive != null && tick != null) {
            own.add(tick.lift[band], tick.errorSq[band]);
        }
        if (keepAlive != null && answer != null) {
            framed.add(answer.lift[band] - keepAlive.lift[band], answer.errorSq[band]);
        }
    }

    /** Leaves out the fights so far if they speak against a hold of over {@code limit} ms. */
    void startAgain(double limit) {
        if (!keepAlives.speaksFor(limit) && !answers.speaksFor(limit)) {
            keepAlives.startAgain();
            answers.startAgain();
            own.startAgain();
            framed.startAgain();
        }
    }

    /**
     * The kind that shows the most above {@code limit} ms. The client answers both, so a hold that one of them clearly
     * does not have is none. If the answers do not, the line had other moments for the one than for the other: with what
     * the frames kept them waiting, for a client that holds its own packets too has it in its ticks as well. If the
     * keep-alives do not, it is the computer: they are answered on its network thread, and the answers wait for frames
     * that may take longer in a fight than its ticks show.
     */
    LiftEvidence best(double limit) {
        if (framed.fights() > 0.0D
                && framed.mean() + SURE_ERRORS * framed.error() < (SHARED - 1.0D) * keepAlives.mean()) {
            return answers;
        }
        boolean frames = keepAlives.fights() > 0.0D
                && keepAlives.mean() + SURE_ERRORS * keepAlives.error() < SHARED * answers.mean();
        return frames || keepAlives.sigmasAbove(limit) >= answers.sigmasAbove(limit) ? keepAlives : answers;
    }

    String name(LiftEvidence evidence) {
        return (band == Samples.FAST ? "fast " : "") + (evidence == keepAlives ? "keep-alives" : "answers");
    }

    /** Whether some fight had answers between the ticks. Frames of a tick or more have none, nor has a FakeLag's batch. */
    boolean framesKnown() {
        return framed.fights() > 0.0D;
    }

    /**
     * The share of it by which the player's own ticks came later too, beyond what its frames kept both waiting; NaN if they
     * are not known in any of the fights. Without {@link #framesKnown} the frames' part is still in it.
     */
    double ownShare(LiftEvidence evidence) {
        return own.fights() == 0.0D ? Double.NaN : (own.mean() - Math.max(0.0D, framed.mean())) / evidence.mean();
    }

    @Override
    public String toString() {
        return name(keepAlives) + " " + keepAlives + ", " + name(answers) + " " + answers;
    }
}
