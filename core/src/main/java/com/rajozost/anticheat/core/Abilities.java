package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.PlayerEvents.TickListener;
import com.rajozost.anticheat.core.latency.LatencyTracker;

/** What the server lets a client do ({@code S39}): whether it may fly, and a {@code C13} it could not have sent. */
public final class Abilities {

    private final LatencyTracker latency;
    /** The latest flags and, until the client answered past them, the ones before. */
    private int abilityFlags;
    private int abilityFlagsBefore;
    private long abilitySeq = -1;
    /** Flags of a {@code C13} sent this span while the client certainly could not fly, or -1. */
    private int illegalAbilitiesThisTick = -1;

    Abilities(LatencyTracker latency) {
        this.latency = latency;
    }

    void onServer(int flags) {
        abilityFlagsBefore = latency.ackedSequence() > abilitySeq ? abilityFlags : abilityFlags | abilityFlagsBefore;
        abilityFlags = flags;
        abilitySeq = latency.sentSequence();
    }

    void onClient(int flags) {
        // sendPlayerAbilities runs only when the client starts or stops flying, which needs the server's may-fly or
        // flying flag (double jump with allowFlying, spectator, or landing while flying). Judged once an S39 was seen.
        if (abilitySeq != -1 && !possiblyMayFly() && illegalAbilitiesThisTick < 0) {
            illegalAbilitiesThisTick = flags;
        }
    }

    /** After the tick listeners. */
    void nextTick() {
        illegalAbilitiesThisTick = -1;
    }

    /**
     * True if the client may be allowed to fly or flying ({@code S39} flags 2 or 4) by the latest abilities, or by
     * the ones before while the latest is not certainly processed.
     */
    public boolean possiblyMayFly() {
        int flags = abilityFlags | (latency.ackedSequence() > abilitySeq ? 0 : abilityFlagsBefore);
        return (flags & 6) != 0;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: the flags of a {@code C13 PlayerAbilities} sent this
     * span while the server had certainly not let the client fly ({@link #possiblyMayFly()} false), or -1.
     */
    public int illegalAbilitiesThisTick() {
        return illegalAbilitiesThisTick;
    }
}
