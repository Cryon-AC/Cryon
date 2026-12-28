package com.rajozost.anticheat.core.check.lag.lift;

/** All the blocks of {@link HitPhases} in one of its phases: how much later its keep-alives, answers and ticks came. */
final class PhaseEvidence {

    /**
     * For the answers to count the keep-alives must be above the limit by this many of their errors, and each kind must
     * show this share of the other's lift.
     */
    private static final double AGREED_ERRORS = 3.0D;
    private static final double AGREED_SHARE = 0.5D;

    private final int phase;
    private final LiftEvidence keepAlives;
    private final LiftEvidence answers;
    private final LiftEvidence ticks;
    /** The answers with what the frames kept them waiting. */
    private final LiftEvidence whole;

    PhaseEvidence(int phase, Moods moods) {
        this.phase = phase;
        keepAlives = new LiftEvidence(moods);
        answers = new LiftEvidence(moods);
        ticks = new LiftEvidence(moods);
        whole = new LiftEvidence(moods);
    }

    /** The blocks so far are reported. */
    void clear() {
        keepAlives.clear();
        answers.clear();
        ticks.clear();
        whole.clear();
    }

    /** Leaves out the blocks so far if they speak against a hold of over {@code limit} ms. */
    void startAgain(double limit) {
        if (!keepAlives.speaksFor(limit) && !answers.speaksFor(limit)) {
            keepAlives.startAgain();
            answers.startAgain();
            ticks.startAgain();
            whole.startAgain();
        }
    }

    /** True if the block says something new. */
    boolean add(HitPhases block) {
        double tickErrorSq = block.errorSq[HitPhases.TICKS][phase];
        boolean ticksKnown = tickErrorSq >= 0.0D;
        double tickLift = ticksKnown ? Math.max(0.0D, block.lift[HitPhases.TICKS][phase]) : 0.0D;
        if (ticksKnown) {
            ticks.add(block.lift[HitPhases.TICKS][phase], tickErrorSq);
        } else {
            tickErrorSq = 0.0D;
        }
        boolean lossy = phase == HitPhases.AFTER;
        boolean framed = lossy || phase == HitPhases.DURING;
        add(whole, block, HitPhases.ANSWERS, 0.0D, 0.0D);
        return add(keepAlives, block, HitPhases.KEEP_ALIVES, lossy ? tickLift : 0.0D, lossy ? tickErrorSq : 0.0D)
                | add(answers, block, HitPhases.ANSWERS, framed ? tickLift : 0.0D, framed ? tickErrorSq : 0.0D);
    }

    /**
     * {@code tickLift}: what the player's own ticks were later by, where that is not the cheat's doing. A hit is a few
     * packets more on the way up, each of which can be lost, and then what comes right after it waits, the ticks too. And
     * the answers wait for the client's frames, which take longer in a fight.
     */
    private boolean add(LiftEvidence evidence, HitPhases block, int kind, double tickLift, double tickErrorSq) {
        double errorSq = block.errorSq[kind][phase];
        if (errorSq < 0.0D) {
            return false;
        }
        evidence.add(block.lift[kind][phase] - tickLift, errorSq + tickErrorSq);
        return true;
    }

    /**
     * The kind that shows the most above {@code limit} ms. The answers wait for the client's frames, and a slow computer
     * takes longer over them in a fight, longest over one with a hit. Its network thread does not, and it answers the
     * keep-alives: they must be above the limit too. Where the ticks are not known the answers still have all of the
     * frames' time in them. And the answers must agree, of which there are five times as many: a few keep-alives that came
     * late together are the line.
     */
    LiftEvidence best(double limit) {
        boolean agreed = keepAlives.mean() > limit + AGREED_ERRORS * keepAlives.error()
                && keepAlives.mean() > AGREED_SHARE * answers.mean();
        boolean denied = whole.fights() > 0.0D && whole.mean() < AGREED_SHARE * keepAlives.mean();
        return denied || agreed && answers.sigmasAbove(limit) > keepAlives.sigmasAbove(limit) ? answers : keepAlives;
    }

    String name(LiftEvidence evidence) {
        return evidence == keepAlives ? "keep-alives" : "answers";
    }

    String when() {
        return phase == HitPhases.AFTER ? "right after own hits than between them"
                : phase == HitPhases.BEFORE ? "right before own hits than between them"
                : "among own hits than in the breaks";
    }

    /** As {@link BandEvidence#framesKnown}. */
    boolean framesKnown() {
        return whole.fights() > 0.0D;
    }

    /** As {@link BandEvidence#ownShare}. */
    double ownShare(LiftEvidence evidence) {
        if (ticks.fights() == 0.0D) {
            return Double.NaN;
        }
        double frames = framesKnown() ? Math.max(0.0D, whole.mean() - keepAlives.mean()) : 0.0D;
        return (ticks.mean() - frames) / evidence.mean();
    }

    @Override
    public String toString() {
        return when() + " keep-alives " + keepAlives + ", answers " + answers + ", ticks " + ticks;
    }
}
