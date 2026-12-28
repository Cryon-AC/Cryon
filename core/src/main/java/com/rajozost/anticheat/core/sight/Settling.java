package com.rajozost.anticheat.core.sight;

/** When what a client did is judged against the blocks it saw. */
public final class Settling {

    /**
     * What happened this close to a respawn, join or world change is not judged; what was captured longer ago than this
     * is dropped.
     */
    public static final long GRACE_NANOS = 3_000_000_000L;
    /** What was captured is judged no earlier than this after it arrived. */
    public static final long SETTLE_NANOS = 100_000_000L;

    private Settling() {
    }
}
