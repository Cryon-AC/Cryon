package com.rajozost.anticheat.core.rating;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.latency.LatencyTracker;

/**
 * The player's connection at the time of a flag, from the anti-cheat's own transactions ({@link LatencyTracker}): is
 * it lagging right now, and has it been unstable lately. TCP never loses a packet; packet loss shows up as a
 * retransmit, i.e. a lag spike, which is what is counted here. Reads a few fields; no allocation.
 */
public final class LinkQuality {

    public enum State {
        STABLE("stable"),
        UNSTABLE("unstable"),
        LAGGING("lagging now");

        public final String label;

        State(String label) {
            this.label = label;
        }
    }

    /** A spike this recent counts as lag at the flag (and is the flag's own spike, not the connection's history). */
    static final long NOW_NANOS = 3_000_000_000L;
    /** Mean deviation above this is an unstable connection (Wi-Fi, mobile, a congested line). */
    static final long JITTER_NANOS = 40_000_000L;

    private LinkQuality() {
    }

    public static State state(LatencyTracker lat, long now) {
        if (lat.stalled(now) || lat.smoothed().spikedWithin(now, NOW_NANOS)) {
            return State.LAGGING;
        }
        return earlierSpikes(lat, now) >= 1.0D || lat.smoothed().jitterNanos() > JITTER_NANOS
                ? State.UNSTABLE : State.STABLE;
    }

    /** Spikes of the last minute or two, not counting one that is still going on (often the flag's own). */
    static double earlierSpikes(LatencyTracker lat, long now) {
        double spikes = lat.smoothed().recentSpikes(now);
        return lat.smoothed().spikedWithin(now, NOW_NANOS) ? Math.max(0.0D, spikes - 1.0D) : spikes;
    }

    /**
     * How much a flag of {@code type} counts towards the rating on this connection, 0.25 to 1. A lag-sensitive check
     * on a connection that keeps spiking counts a quarter: a bad connection holds packets all the time, a cheat when
     * it helps. A spike only at the flag itself counts 0.75: lag right then, but the connection was fine before.
     */
    public static double factor(CheckType type, LatencyTracker lat, long now) {
        double earlier = earlierSpikes(lat, now);
        boolean jittery = lat.smoothed().jitterNanos() > JITTER_NANOS;
        if (!CheckProfile.lagSensitive(type)) {
            return earlier >= 3.0D || jittery ? 0.85D : 1.0D;
        }
        if (earlier >= 3.0D) {
            return 0.25D;
        }
        if (earlier >= 1.0D || jittery) {
            return 0.5D;
        }
        return lat.stalled(now) || lat.smoothed().spikedWithin(now, NOW_NANOS) ? 0.75D : 1.0D;
    }
}
