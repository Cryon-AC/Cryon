package com.rajozost.anticheat.core.check.lag.lift;

/** All the blocks of {@link HitPhases} in one of its phases: how much later its keep-alives, answers and ticks came. */
final class PhaseEvidence {

    /** The player's own packets came later by this share of it too: it held those. */
    private static final double OWN_SHARE = 0.5D;
    /** For the answers to count the keep-alives must show a lift of this many of their errors and so much of theirs. */
    private static final double AGREED_ERRORS = 3.0D;
    private static final double AGREED_SHARE = 0.5D;

    private final int phase;
    private final LiftEvidence keepAlives = new LiftEvidence();
    private final LiftEvidence answers = new LiftEvidence();
    private final LiftEvidence ticks = new LiftEvidence();

    PhaseEvidence(int phase) {
        this.phase = phase;
    }

    void clear() {
        keepAlives.clear();
        answers.clear();
        ticks.clear();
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
     * keep-alives: they must agree.
     */
    LiftEvidence best(double limit) {
        boolean agreed = keepAlives.mean() > AGREED_ERRORS * keepAlives.error()
                && keepAlives.mean() > AGREED_SHARE * answers.mean();
        return agreed && answers.sigmasAbove(limit) > keepAlives.sigmasAbove(limit) ? answers : keepAlives;
    }

    String name(LiftEvidence evidence) {
        return evidence == keepAlives ? "keep-alives" : "answers";
    }

    String when() {
        return phase == HitPhases.AFTER ? "right after own hits than between them"
                : phase == HitPhases.BEFORE ? "right before own hits than between them"
                : "among own hits than in the breaks";
    }

    boolean heldItsOwn(LiftEvidence evidence) {
        return ticks.mean() >= OWN_SHARE * evidence.mean();
    }

    @Override
    public String toString() {
        return when() + " keep-alives " + keepAlives + ", answers " + answers + ", ticks " + ticks;
    }
}
