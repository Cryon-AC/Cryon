package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.latency.LatencyTracker;

import java.util.function.Supplier;

/**
 * BadPacketsA: an answer to the anti-cheat's own transactions that a 1.8.9 client never gives. See
 * {@code docs/checks/badpackets.md}.
 *
 * <p>The 1.8.9 client answers every {@code S32} for window 0 that is not accepted, in a game frame, in the order it
 * read them ({@code NetHandlerPlayClient.handleConfirmTransaction}). So the answers come back one by one, oldest
 * first. An answer that passes over pending transactions (a cheat that drops answers, or cancels them while it holds
 * or "disables" the connection) or answers one that is not pending (never sent, answered twice) cannot come from it.
 * Checks that read transactions (Reach's entity model, Velocity, the lag checks) all trust that order; this check
 * makes breaking it visible. Exact protocol facts, no timing: each failure adds 2, every answer in order removes
 * {@code decay}. Not judged after pending transactions had to be dropped ({@link LatencyTracker#hasOverflowed()}).
 * O(1) per answer; allocates only when it reports.
 */
public final class BadPacketsChecks implements PlayerContext.TransactionListener {

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private double buffer;
    private int violations;
    private long failures;
    private long judged;

    public BadPacketsChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        judged++;
        CheckSettings s = config.get().get(CheckType.BADPACKETS_A);
        buffer = Math.max(0.0D, buffer - s.decay);
    }

    @Override
    public void onTransactionAnomaly(PlayerContext player, int skipped, short actionId, long nanos) {
        CheckSettings s = config.get().get(CheckType.BADPACKETS_A);
        if (!s.enabled || player.latency().hasOverflowed()) {
            return;
        }
        failures++;
        buffer = Math.min(2.0D * s.threshold, buffer + 2.0D);
        boolean confirmed = buffer >= s.threshold;
        if (confirmed) {
            violations++;
        }
        String detail = skipped == LatencyTracker.UNKNOWN_ANSWER
                ? "answered transaction " + actionId + ", which is not pending (never sent or answered before)"
                : "answered transaction " + actionId + " and skipped " + skipped + " older pending";
        sink.onViolation(new Violation(CheckType.BADPACKETS_A, player.uuid(), player.name(), (int) failures,
                confirmed, buffer, skipped == LatencyTracker.UNKNOWN_ANSWER ? 0 : skipped, detail,
                player.latency().medianRttNanos()));
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.BADPACKETS_A;
    }

    /** Transaction answers in order. */
    public long judged() {
        return judged;
    }

    public double buffer() {
        return buffer;
    }

    public int violations() {
        return violations;
    }

    public long failures() {
        return failures;
    }
}
