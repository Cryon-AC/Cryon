package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.latency.LatencyTracker;

/** PingSpoofC: the game's ping against the kernel's smoothed round trip to the client, one sample a second. */
public final class KernelPing {

    /** Samples in a row over the margin before the first failure, and from one failure to the next. */
    private static final int RUN = 20;
    private static final int REPEAT = 10;

    private final SubCheck rule;
    private long samples;
    private int overRun;
    private long lastExcess = Long.MIN_VALUE;
    private long maxExcess = Long.MIN_VALUE;
    private long lastRtt = -1L;

    KernelPing(SubCheck rule) {
        this.rule = rule;
    }

    void onSample(PlayerContext player, long nanos, long clientRttNanos) {
        LatencyTracker latency = player.latency();
        long game = latency.minRecentRttNanos();
        if (game < 0 || clientRttNanos <= 0 || latency.stalled(nanos)) {
            return;
        }
        samples++;
        lastRtt = clientRttNanos;
        lastExcess = game - clientRttNanos;
        maxExcess = Math.max(maxExcess, lastExcess);
        CheckSettings s = rule.settings();
        double excessMs = lastExcess / 1e6;
        if (excessMs <= s.margin) {
            overRun = 0;
            rule.pass(s);
        } else if (s.enabled && ++overRun >= RUN && (overRun - RUN) % REPEAT == 0) {
            rule.failWeighted(player, PingSpoofChecks.weight(excessMs - s.margin), excessMs, String.format(
                    "game ping %.0f ms, network ping %.0f ms (+%.0f ms held in the client, %d samples in a row)",
                    game / 1e6, clientRttNanos / 1e6, excessMs, overRun));
        }
    }

    public long samples() {
        return samples;
    }

    /** The last game-minus-network excess, or Long.MIN_VALUE before the first sample. */
    public long lastExcessNanos() {
        return lastExcess;
    }

    public long maxExcessNanos() {
        return maxExcess;
    }

    /** The last kernel round trip to the client, or -1. */
    public long lastRttNanos() {
        return lastRtt;
    }
}
