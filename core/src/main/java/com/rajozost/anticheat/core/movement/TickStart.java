package com.rajozost.anticheat.core.movement;

/** What the tick being run starts from: how well that is known, and what the search tried because it is not. */
final class TickStart {

    /** The states it may start in besides {@link ClientState#state} ({@link ClientState#altStarts}). */
    int others;
    /** They are not all in the same pose, or did not all touch the same liquid. */
    boolean eitherBody;
    /** Whether it swam on is not known, so nor is the box the tick leaves. */
    boolean eitherSwim;
    /** Only the other of {@link Body#SWIM_UNSEEN} ends where the client did. */
    boolean swimShown;
    /** From every state the last tick may have left: judged as strictly as from a settled one. */
    boolean pinned;
    /** The start or its motion is only known to within the slack. */
    boolean fuzzy;
    /** The last tick's on-ground is not certain: the reported one is tried as well. */
    boolean groundOpen;
    /** The last move may have ended in a cobweb the client may not have had ({@link ClientState#webUnsure}). */
    boolean webUnsure;
    /** The last tick met blocks the client may have had as either of two states: where it ended may be inside one now. */
    boolean blocksChanged;
    /** The motions against a wall the last tick may have left ({@link ClientState#otherStart}), and the lifted one. */
    int wallMotions;
    double liftedY;
    /** {@link ClientState#posSlack}, {@link ClientState#motionSlack} and the keys before the tick. */
    double posSlack;
    double motionSlack;
    int keys;
    /** The places a moving piston may have ({@link PistonHypotheses#begin}): 0 without one, negative if lost. */
    int pistons;
    /** What the start the chosen tick came from leaves open. */
    final StartOptions options = new StartOptions();
    /** The client may have skipped idle ticks before it, and such ones were looked for. */
    boolean idleTried;
    /** One of them may have run. */
    boolean idleSeen;
    /** The chosen tick starts after some. */
    boolean afterIdle;
    /** Two blocks may each be either and only the all-or-nothing pairs were tried: a miss is no proof. */
    boolean mixedBlocks;
}
