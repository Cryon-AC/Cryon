package com.rajozost.anticheat.core.check.killaura;

/** The blocks KillAuraH may count as walls, provided by the platform. */
public interface BlockView {

    /**
     * True only if the block was certainly a full cube on the attacker's client when it attacked: a type whose
     * ray-trace box is the whole block in every state, in a loaded chunk, and not changed, sent or dug since the
     * client's last answered transaction at the attack ({@code ackedSequence}, see
     * {@code LatencyTracker.ackedSequence()}) or within the last few seconds. When in doubt, false: a missing wall
     * only costs a detection, a wrong wall would flag a legitimate hit.
     */
    boolean solid(int x, int y, int z, long ackedSequence);
}
