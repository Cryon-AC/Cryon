package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.latency.LatencyTracker;

import java.util.function.Supplier;

/**
 * PingSpoofA and PingSpoofB: keep-alive answers a 1.8.9 client cannot send. See {@code docs/checks/pingspoof.md}.
 *
 * <p>The server's keep-alives and the anti-cheat's transactions travel in one TCP stream. The 1.8.9 client answers a
 * keep-alive on its network thread the moment it reads it, and a transaction later, in a game frame; a client that
 * handles both in the game thread still handles them in the order they came. So no transaction written after a
 * keep-alive is ever answered before it. A client that delays its keep-alive answers (ping spoof: look laggier than it
 * is, or hide a hold from keep-alive based ping) breaks that order as soon as it holds one longer than the next
 * transaction takes, and the anti-cheat writes one every tick.
 * <ul>
 *   <li><b>PingSpoofA</b>: a keep-alive answered after a transaction written after it. Magnitude: how many such
 *       transactions were answered first.</li>
 *   <li><b>PingSpoofB</b>: a keep-alive answer that matches no keep-alive the server wrote and has not answered yet,
 *       once ids are reliable ({@link LatencyTracker#keepAliveIdsReliable()}).</li>
 * </ul>
 * Both are exact protocol facts with no timing in them, so a single failure is enough evidence; the buffer still
 * needs two before a failure is confirmed. Every call is O(1) and allocates only when it reports.
 *
 * <p><b>PingSpoofC</b> (game ping above network ping): the client's kernel acknowledges the proxy's TCP segments the
 * moment they arrive, whatever the game does with them, so the proxy's kernel round trip ({@code tcpi_rtt}, via
 * AntiCheat189-Proxy) is the network's own ping. The game's round trip (transaction to answer) is that plus at most one
 * client frame, plus the proxy-backend hop. A client that holds packets in the game, in either direction (constant
 * FakeLag, Backtrack, ping spoof), adds its delay to the game's round trip only. Each sample (one a second) compares
 * the fastest of the last 64 transaction round trips with the sum of both kernel round trips; delayed ACKs and queues
 * in the network make the kernel's value larger, never smaller, so they can only hide a cheat. A sample more than
 * {@code margin} ms over fails once {@value #C_RUN} samples in a row are over, then every {@value #C_REPEAT} more.
 */
public final class PingSpoofChecks implements PlayerContext.KeepAliveListener {

    /** Transactions answered ahead of the keep-alive at which a failure gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT = 20.0D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    /** PingSpoofC: samples in a row over the margin before the first failure (one sample a second). */
    static final int C_RUN = 20;
    static final int C_REPEAT = 10;
    /** PingSpoofC: excess (ms) over the margin at which a failure gets the full weight of 2. */
    private static final double C_FULL_WEIGHT_MS = 100.0D;
    private static final CheckType[] TYPES = {CheckType.PINGSPOOF_A, CheckType.PINGSPOOF_B, CheckType.PINGSPOOF_C};

    private final double[] buffers = new double[3];
    private final int[] violations = new int[3];
    private final long[] failures = new long[3];
    private long judged;
    private long kernelSamples;
    private int overRun;
    private long lastExcessNanos = Long.MIN_VALUE;
    private long maxExcessNanos = Long.MIN_VALUE;
    private long lastKernelRttNanos = -1L;

    public PingSpoofChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onKeepAliveAck(PlayerContext player, long rttNanos, long nanos) {
        LatencyTracker latency = player.latency();
        long before = latency.lastKeepAliveSequence();
        if (before <= 0 || latency.hasOverflowed()) {
            return;
        }
        judged++;
        long ahead = latency.ackedSequence() - before;
        CheckSettings s = config.get().get(CheckType.PINGSPOOF_A);
        if (ahead <= 0 || !s.enabled) {
            pass(0, s);
            return;
        }
        fail(player, 0, s, ahead, String.format("keep-alive answered after %d later transaction%s, rtt %.0f ms", ahead,
                ahead == 1 ? "" : "s", rttNanos / 1e6));
    }

    @Override
    public void onUnknownKeepAlive(PlayerContext player, long id, long nanos) {
        if (!player.latency().keepAliveIdsReliable()) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.PINGSPOOF_B);
        if (!s.enabled) {
            return;
        }
        fail(player, 1, s, FULL_WEIGHT_AT, "keep-alive id " + id + " was never sent or already answered");
    }

    /**
     * PingSpoofC: one sample of the kernel's smoothed round trips from the proxy, in nanoseconds ({@code backendRtt}
     * 0 when the proxy and backend share a host). O(64), no allocation unless it reports.
     */
    public void kernelRtt(PlayerContext player, long nanos, long clientRttNanos, long backendRttNanos) {
        LatencyTracker latency = player.latency();
        long game = latency.minRecentRttNanos();
        if (game < 0 || clientRttNanos <= 0 || latency.stalled(nanos)) {
            return;
        }
        kernelSamples++;
        lastKernelRttNanos = clientRttNanos;
        long excess = game - clientRttNanos - Math.max(0L, backendRttNanos);
        lastExcessNanos = excess;
        maxExcessNanos = Math.max(maxExcessNanos, excess);
        CheckSettings s = config.get().get(CheckType.PINGSPOOF_C);
        if (!s.enabled) {
            return;
        }
        double excessMs = excess / 1e6;
        if (excessMs <= s.margin) {
            overRun = 0;
            pass(2, s);
            return;
        }
        overRun++;
        if (overRun < C_RUN || (overRun - C_RUN) % C_REPEAT != 0) {
            return;
        }
        fail(player, 2, s, 1.0D + Math.min(1.0D, (excessMs - s.margin) / C_FULL_WEIGHT_MS), excessMs,
                String.format("game ping %.0f ms, network ping %.0f ms (+%.0f ms held in the client, %d s in a row)",
                        game / 1e6, (clientRttNanos + Math.max(0L, backendRttNanos)) / 1e6, excessMs, overRun));
    }

    private void pass(int i, CheckSettings s) {
        buffers[i] = Math.max(0.0D, buffers[i] - s.decay);
    }

    private void fail(PlayerContext player, int i, CheckSettings s, double magnitude, String detail) {
        fail(player, i, s, 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT), magnitude, detail);
    }

    private void fail(PlayerContext player, int i, CheckSettings s, double weight, double magnitude, String detail) {
        failures[i]++;
        buffers[i] = Math.min(2.0D * s.threshold, buffers[i] + weight);
        boolean confirmed = buffers[i] >= s.threshold;
        if (confirmed) {
            violations[i]++;
        }
        sink.onViolation(new Violation(TYPES[i], player.uuid(),
                player.name(), (int) failures[i], confirmed, buffers[i], magnitude, detail,
                player.latency().medianRttNanos()));
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    private static int index(CheckType type) {
        if (type == CheckType.PINGSPOOF_A) {
            return 0;
        }
        if (type == CheckType.PINGSPOOF_B) {
            return 1;
        }
        if (type == CheckType.PINGSPOOF_C) {
            return 2;
        }
        throw new IllegalArgumentException(type.id() + " is not a PingSpoof check");
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.PINGSPOOF_A || type == CheckType.PINGSPOOF_B || type == CheckType.PINGSPOOF_C;
    }

    /** PingSpoofC: kernel round-trip samples judged. */
    public long kernelSamples() {
        return kernelSamples;
    }

    /** PingSpoofC: the last game-minus-network excess, or Long.MIN_VALUE before the first sample. */
    public long lastExcessNanos() {
        return lastExcessNanos;
    }

    public long maxExcessNanos() {
        return maxExcessNanos;
    }

    /** The proxy's last kernel round trip to the client, or -1. */
    public long lastKernelRttNanos() {
        return lastKernelRttNanos;
    }

    /** Keep-alive answers judged by PingSpoofA. */
    public long judged() {
        return judged;
    }

    public double buffer(CheckType type) {
        return buffers[index(type)];
    }

    public int violations(CheckType type) {
        return violations[index(type)];
    }

    public long failures(CheckType type) {
        return failures[index(type)];
    }
}
