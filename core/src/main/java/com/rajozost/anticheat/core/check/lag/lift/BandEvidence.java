package com.rajozost.anticheat.core.check.lag.lift;

/** All the fights in one band of {@link Samples}: how much later its keep-alives, answers and ticks came. */
final class BandEvidence {

    /** This much of a lift the player's own packets had too, on top of the frames: it held those. */
    private static final double OWN_SHARE = 0.9D;
    /** The answers have at least so much of what the keep-alives have, but for this many of their errors. */
    private static final double SHARED = 0.5D;
    private static final double SURE_ERRORS = 3.0D;

    private final int band;
    private final LiftEvidence keepAlives = new LiftEvidence();
    /** The answers less what the frames kept them waiting. */
    private final LiftEvidence answers = new LiftEvidence();
    /** What the player's own ticks were later by, and what the answers were beyond the keep-alives: the frames' part. */
    private final LiftEvidence own = new LiftEvidence();
    private final LiftEvidence framed = new LiftEvidence();

    BandEvidence(int band) {
        this.band = band;
    }

    void clear() {
        keepAlives.clear();
        answers.clear();
        own.clear();
        framed.clear();
    }

    void addKeepAlives(FightLift fight) {
        keepAlives.add(fight.lift[band], fight.errorSq[band]);
    }

    void addAnswers(FightLift fight, FightLift ticks) {
        answers.add(fight.lift[band] - Math.max(0.0D, ticks.lift[band]), fight.errorSq[band] + ticks.errorSq[band]);
    }

    void addFrames(FightLift keepAlive, FightLift answer, FightLift ticks) {
        own.add(ticks.lift[band], ticks.errorSq[band]);
        framed.add(answer.lift[band] - keepAlive.lift[band], answer.errorSq[band]);
    }

    /**
     * The kind that shows the most above {@code limit} ms. The client answers both, so a hold that the answers clearly do
     * not have is none: the line had other moments for the one than for the other.
     */
    LiftEvidence best(double limit) {
        boolean denied = answers.fights() > 0.0D
                && answers.mean() + SURE_ERRORS * answers.error() < SHARED * keepAlives.mean();
        return !denied && keepAlives.sigmasAbove(limit) >= answers.sigmasAbove(limit) ? keepAlives : answers;
    }

    String name(LiftEvidence evidence) {
        return (band == Samples.FAST ? "fast " : "") + (evidence == keepAlives ? "keep-alives" : "answers");
    }

    /** The player's own ticks came later by about as much, beyond what its frames kept both waiting. */
    boolean heldItsOwn(LiftEvidence evidence) {
        return own.fights() > 0.0D && own.mean() - Math.max(0.0D, framed.mean()) >= OWN_SHARE * evidence.mean();
    }

    @Override
    public String toString() {
        return name(keepAlives) + " " + keepAlives + ", " + name(answers) + " " + answers;
    }
}
