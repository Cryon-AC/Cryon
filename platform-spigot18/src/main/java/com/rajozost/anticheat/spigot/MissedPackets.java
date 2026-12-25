package com.rajozost.anticheat.spigot;

/**
 * The time after a server packet Cryon failed to read. The client got it, so what the checks believe about the client may
 * be wrong until the server says it again (a target's position: its next teleport, at most 40 s later). Violations then
 * count towards no ban; alerts, cancelled hits and setbacks go on.
 *
 * <p>Never for a packet from the client, which could cause the failure itself, and at most {@link #BUDGET_NANOS} a
 * session, so a client that finds a way to cause one gains little. The network thread writes, any thread reads.
 */
final class MissedPackets {

    static final long HOLD_NANOS = 60_000_000_000L;
    static final long BUDGET_NANOS = 3L * HOLD_NANOS;

    private long budget = BUDGET_NANOS;
    private volatile long until = Long.MIN_VALUE;

    void missed(long now) {
        long from = Math.max(now, until);
        long more = Math.min(budget, now + HOLD_NANOS - from);
        budget -= more;
        until = from + more;
    }

    /** Whether a violation now may come from what Cryon missed. */
    boolean holdsBans(long now) {
        return now < until;
    }
}
