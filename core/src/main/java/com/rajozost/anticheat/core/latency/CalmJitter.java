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
    /** Calm seconds per spike second the allowance needs: it is the k-th slowest second, k = calm / this. */
    static final int CALM_SECONDS_PER_SPIKE = 10;
    /** A second within this of an own attack is fighting, not calm. */
    static final long CALM_AFTER_ATTACK_NANOS = 3_000_000_000L;
    private static final long SECOND = 1_000_000_000L;

    private final long[] second = new long[SECONDS];
    private final long[] slowest = new long[SECONDS];
    private final long[] top = new long[SECONDS / CALM_SECONDS_PER_SPIKE];
    private long lastAttackNanos = Long.MIN_VALUE;

    public CalmJitter() {
        java.util.Arrays.fill(second, Long.MIN_VALUE);
    }

    public void onAttack(long nanos) {
        lastAttackNanos = nanos;
    }

    /** No own attack in the last {@link #CALM_AFTER_ATTACK_NANOS}. */
    public boolean calm(long nanos) {
        return lastAttackNanos == Long.MIN_VALUE || nanos - lastAttackNanos >= CALM_AFTER_ATTACK_NANOS;
    }

    /** Records an answer with round trip {@code rtt}; ignored while fighting. */
    public void onAnswer(long rtt, long nanos) {
        if (!calm(nanos)) {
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
     * The {@code k}-th slowest calm round trip of the last {@value #SECONDS} s minus {@code floor}, never below 0, with
     * {@code k} one per {@value #CALM_SECONDS_PER_SPIKE} calm seconds (at least 2); -1 with fewer than
     * {@value #MIN_CALM_SECONDS} calm seconds (not known yet). One outage does not open the window, and a client that
     * holds the server's packets while calm on purpose must do it in a sixth of its calm seconds (BacktrackB sees that)
     * instead of twice a minute.
     */
    public long allowanceNanos(long now, long floor) {
        long s = Math.floorDiv(now, SECOND);
        int calm = 0;
        for (int i = 0; i < SECONDS; i++) {
            long at = second[i];
            if (at != Long.MIN_VALUE && at <= s && s - at < SECONDS) {
                calm++;
            }
        }
        if (calm < MIN_CALM_SECONDS) {
            return -1L;
        }
        int k = Math.max(2, (calm + CALM_SECONDS_PER_SPIKE - 1) / CALM_SECONDS_PER_SPIKE);
        // top[0..k): the k slowest so far, descending. k <= SECONDS / CALM_SECONDS_PER_SPIKE.
        int n = 0;
        for (int i = 0; i < SECONDS; i++) {
            long at = second[i];
            if (at == Long.MIN_VALUE || at > s || s - at >= SECONDS) {
                continue;
            }
            long v = slowest[i];
            if (n == k && v <= top[k - 1]) {
                continue;
            }
            int j = n < k ? n++ : k - 1;
            while (j > 0 && top[j - 1] < v) {
                top[j] = top[j - 1];
                j--;
            }
            top[j] = v;
        }
        return n < k ? -1L : Math.max(0L, top[k - 1] - floor);
    }
}
