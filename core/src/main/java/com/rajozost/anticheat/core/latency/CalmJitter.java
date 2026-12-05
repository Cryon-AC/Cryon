package com.rajozost.anticheat.core.latency;

/**
 * How late this connection answers when nothing is at stake: the slowest transaction round trip of each calm second
 * (no own attack in the last {@link #CALM_AFTER_ATTACK_NANOS}), kept for the last {@value #SECONDS} s. A downlink that
 * spikes on its own (bad wifi, packet loss) spikes while walking around too; a Backtrack that holds only while
 * fighting does not. {@link #allowanceNanos} is how far beyond its floor this player's own calm answers reach, so the
 * hit window can follow the player's real connection instead of one fixed number. O(1) per answer, O(60) per ask, no
 * allocation.
 */
public final class CalmJitter {

    static final int SECONDS = 60;
    /** Calm seconds needed in the window before the allowance counts. */
    static final int MIN_CALM_SECONDS = 10;
    /** A second within this of an own attack is fighting, not calm. */
    static final long CALM_AFTER_ATTACK_NANOS = 3_000_000_000L;
    private static final long SECOND = 1_000_000_000L;

    private final long[] second = new long[SECONDS];
    private final long[] slowest = new long[SECONDS];
    private long lastAttackNanos = Long.MIN_VALUE;

    public CalmJitter() {
        java.util.Arrays.fill(second, Long.MIN_VALUE);
    }

    public void onAttack(long nanos) {
        lastAttackNanos = nanos;
    }

    /** Records an answer with round trip {@code rtt}; ignored while fighting. */
    public void onAnswer(long rtt, long nanos) {
        if (lastAttackNanos != Long.MIN_VALUE && nanos - lastAttackNanos < CALM_AFTER_ATTACK_NANOS) {
            return;
        }
        long s = Math.floorDiv(nanos, SECOND);
        int slot = (int) Math.floorMod(s, (long) SECONDS);
        if (second[slot] != s) {
            second[slot] = s;
            slowest[slot] = rtt;
        } else if (rtt > slowest[slot]) {
            slowest[slot] = rtt;
        }
    }

    /**
     * The second slowest calm round trip of the last {@value #SECONDS} s minus {@code floor}, never below 0; -1 with
     * fewer than {@value #MIN_CALM_SECONDS} calm seconds (not known yet). The second slowest, so one outage does not
     * open the window.
     */
    public long allowanceNanos(long now, long floor) {
        long s = Math.floorDiv(now, SECOND);
        int calm = 0;
        long first = Long.MIN_VALUE;
        long next = Long.MIN_VALUE;
        for (int i = 0; i < SECONDS; i++) {
            long at = second[i];
            if (at == Long.MIN_VALUE || at > s || s - at >= SECONDS) {
                continue;
            }
            calm++;
            long v = slowest[i];
            if (v > first) {
                next = first;
                first = v;
            } else if (v > next) {
                next = v;
            }
        }
        if (calm < MIN_CALM_SECONDS || next == Long.MIN_VALUE) {
            return -1L;
        }
        return Math.max(0L, next - floor);
    }
}
