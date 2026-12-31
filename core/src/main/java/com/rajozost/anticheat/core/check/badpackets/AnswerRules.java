package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.latency.LatencyTracker;

/**
 * What the client answers: BadPacketsA, transactions out of order or never asked; B, one left unanswered; M, a teleport
 * left unanswered. The same for every client since 1.8.
 */
final class AnswerRules {

    /**
     * B: unanswered this long beyond the fastest recent round trip. Legit worst on 224 traces: 689 ms, but a slow
     * downlink queues transactions behind chunk data for seconds (teleport, join) while ticks stay smooth, and a lossy
     * one stalls them for TCP retransmission timeouts. Only a client that stops answering for a long time is judged;
     * inbound holds of a few seconds are BacktrackB's job.
     */
    private static final int UNANSWERED_MS = 10_000;
    private static final long MS = 1_000_000L;
    private static final double FULL_WEIGHT_MS = 2000.0D;
    /** B: ticks since a keep-alive answer overtook the oldest unanswered transaction ({@link #judgeOvertaken}). */
    private static final int OVERTAKEN_TICKS = 20;
    private static final int OVERTAKEN_REPEAT_TICKS = 100;

    private final PacketRule order;
    private final PacketRule unanswered;
    private final PacketRule teleports;
    private final PacketRule confirms;
    private final TickGaps gaps;
    /** Acked sequence when B last failed: one failure per unanswered transaction. */
    private long failedAtAcked = -1;
    private long overtakenSeq = -1;
    private int overtakenTicks;
    /** M: {@link PlayerContext#unansweredTeleports()} already judged. */
    private long seenUnansweredTeleports;
    /** Z: {@link PlayerContext#unknownTeleportConfirms()} already judged. */
    private long seenUnknownConfirms;

    AnswerRules(PacketRule order, PacketRule unanswered, PacketRule teleports, PacketRule confirms, TickGaps gaps) {
        this.order = order;
        this.unanswered = unanswered;
        this.teleports = teleports;
        this.confirms = confirms;
        this.gaps = gaps;
    }

    void onAnswer() {
        order.count();
        order.pass();
    }

    /** BadPacketsA: an answer to nothing pending, or one that skipped older ones. */
    void onAnomaly(PlayerContext player, int skipped, short actionId) {
        if (player.latency().hasOverflowed()) {
            return;
        }
        String detail = skipped == LatencyTracker.UNKNOWN_ANSWER
                ? "answered transaction " + actionId + ", which is not pending (never sent or answered before)"
                : "answered transaction " + actionId + " and skipped " + skipped + " older pending";
        // Seen on a legit player stuck in a block: logged, no evidence.
        double weight = skipped != LatencyTracker.UNKNOWN_ANSWER && player.setbackBurstLost() ? 0.0D : 2.0D;
        order.check.failWeighted(player, weight, skipped == LatencyTracker.UNKNOWN_ANSWER ? 0 : skipped, detail);
    }

    /** BadPacketsM and B: what the client left unanswered; Z: what it answered without a question. */
    void onTick(PlayerContext player, long nanos) {
        if (player.unknownTeleportConfirms() != seenUnknownConfirms) {
            seenUnknownConfirms = player.unknownTeleportConfirms();
            confirms.fail(player, "confirmed a teleport the server never sent, or the same one twice");
        }
        // Not a burst of setbacks to one place lost together with transaction answers (a legit player stuck in a block).
        long ignored = player.unansweredTeleports() - player.unansweredTeleportsInLostBurst() - seenUnansweredTeleports;
        if (ignored > 0) {
            seenUnansweredTeleports += ignored;
            for (long i = 0; i < ignored; i++) {
                teleports.fail(player, player.modernSelf() == null
                        ? "ignored a teleport (answered a later transaction without answering the S08)"
                        : "ignored a teleport or a rotation (answered a later ping without answering it)");
            }
        }
        CheckSettings s = unanswered.check.settings();
        unanswered.pass();
        LatencyTracker latency = player.latency();
        if (s.enabled) {
            judgeOvertaken(player, latency);
        }
        long age = latency.oldestPendingAgeNanos(nanos);
        long limit = UNANSWERED_MS * MS + Math.round(s.margin * MS);
        if (!s.enabled || age <= limit || latency.hasOverflowed() || nanos - age < gaps.smoothSince()
                || latency.ackedSequence() == failedAtAcked) {
            return;
        }
        long floor = latency.minRecentRttNanos();
        if (floor < 0) {
            return;
        }
        long excess = age - floor;
        if (excess <= limit) {
            return;
        }
        failedAtAcked = latency.ackedSequence();
        unanswered.check.failWeighted(player, 1.0D + Math.min(1.0D, excess / (FULL_WEIGHT_MS * MS)), excess / 1e6,
                String.format("transaction unanswered %.0fms above the %.0fms round trip while ticking every %dms",
                        excess / 1e6, floor / 1e6, TickGaps.SMOOTH_MS));
    }

    /**
     * B without a clock: the client answered a keep-alive written after the oldest unanswered transaction, so it has read
     * both (one TCP stream), and it handles the transaction at the start of its next frame. One frame runs at most ten
     * ticks, so after {@value #OVERTAKEN_TICKS} it dropped the transaction. Fails again every
     * {@value #OVERTAKEN_REPEAT_TICKS} ticks while it stays unanswered.
     */
    private void judgeOvertaken(PlayerContext player, LatencyTracker latency) {
        long oldest = latency.oldestPendingSequence();
        if (oldest < 0 || oldest > latency.keepAlives().newestSequence()) {
            overtakenSeq = -1;
            return;
        }
        if (oldest != overtakenSeq) {
            overtakenSeq = oldest;
            overtakenTicks = 0;
        }
        int over = ++overtakenTicks - OVERTAKEN_TICKS;
        if (over >= 0 && over % OVERTAKEN_REPEAT_TICKS == 0) {
            unanswered.check.failWeighted(player, 2.0D, overtakenTicks, "transaction unanswered " + overtakenTicks
                    + " ticks after the answer to a keep-alive written later");
        }
    }
}
