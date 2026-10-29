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
 */
public final class PingSpoofChecks implements PlayerContext.KeepAliveListener {

    /** Transactions answered ahead of the keep-alive at which a failure gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT = 20.0D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private final double[] buffers = new double[2];
    private final int[] violations = new int[2];
    private final long[] failures = new long[2];
    private long judged;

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

    private void pass(int i, CheckSettings s) {
        buffers[i] = Math.max(0.0D, buffers[i] - s.decay);
    }

    private void fail(PlayerContext player, int i, CheckSettings s, double magnitude, String detail) {
        failures[i]++;
        buffers[i] = Math.min(2.0D * s.threshold, buffers[i] + 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT));
        boolean confirmed = buffers[i] >= s.threshold;
        if (confirmed) {
            violations[i]++;
        }
        sink.onViolation(new Violation(i == 0 ? CheckType.PINGSPOOF_A : CheckType.PINGSPOOF_B, player.uuid(),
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
        throw new IllegalArgumentException(type.id() + " is not a PingSpoof check");
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.PINGSPOOF_A || type == CheckType.PINGSPOOF_B;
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
