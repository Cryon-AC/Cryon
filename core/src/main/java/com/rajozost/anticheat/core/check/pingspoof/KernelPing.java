package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.util.MinWindow;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * PingSpoofC: the game's ping against the kernel's smoothed round trip to the client, one sample a second. The game's ping
 * is its fastest answer of either kind. A transaction waits for the client's next frame, and frames in step with the
 * server's ticks (a tabbed out client at 10 fps) keep every one waiting alike; a keep-alive waits for none. A client that
 * holds its transactions only is PingSpoofG's.
 *
 * <p>Only where the player's own machine acknowledges ({@link com.rajozost.anticheat.core.latency.SocketAcks#direct}):
 * behind a gaming accelerator the kernel's round trip ends there, and the game's is honestly longer.
 */
public final class KernelPing {

    /** Samples in a row over the margin before the first failure, and from one failure to the next. */
    private static final int RUN = 20;
    private static final int REPEAT = 10;
    /** A run ends where nothing could be measured for this long. */
    private static final long GAP_NANOS = 5_000_000_000L;
    /** The game's ping is the fastest keep-alive of the last seconds, or the newest one if that is older. */
    private static final long KEEP_ALIVES_NANOS = 5_000_000_000L;

    private final SubCheck rule;
    private final MinWindow keepAlives = new MinWindow(KEEP_ALIVES_NANOS);
    private boolean answersKeepAlives;
    private long samples;
    private int overRun;
    private long sampledNanos = Stamps.NEVER;
    private long lastExcess = Long.MIN_VALUE;
    private long maxExcess = Long.MIN_VALUE;
    private long lastRtt = -1L;

    KernelPing(SubCheck rule) {
        this.rule = rule;
    }

    void onKeepAlive(long rttNanos, long nanos) {
        answersKeepAlives = true;
        keepAlives.add(nanos, rttNanos);
    }

    void onSample(PlayerContext player, long nanos, long clientRttNanos) {
        LatencyTracker latency = player.latency();
        long transactions = latency.minRecentRttNanos();
        if (transactions < 0 || !answersKeepAlives || clientRttNanos <= 0 || latency.stalled(nanos)) {
            return;
        }
        long game = Math.min(transactions, keepAlives.min(nanos));
        if (!Stamps.within(sampledNanos, nanos, GAP_NANOS)) {
            overRun = 0;
        }
        sampledNanos = nanos;
        samples++;
        lastRtt = clientRttNanos;
        lastExcess = game - clientRttNanos;
        maxExcess = Math.max(maxExcess, lastExcess);
        CheckSettings s = rule.settings();
        double excessMs = lastExcess / 1e6;
        if (excessMs <= s.margin) {
            overRun = 0;
            rule.pass(s);
        } else if (s.enabled && player.socket().direct() && ++overRun >= RUN && (overRun - RUN) % REPEAT == 0) {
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
