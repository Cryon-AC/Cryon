package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.latency.LatencyTracker;

/** FakeLagC: a keep-alive answered ahead of the client's own packets, which it holds back. */
final class OvertakenAnswer {

    /**
     * FakeLagC: a keep-alive answered while an own transaction the server wrote before it is still unanswered, and at
     * least {@value #OVERTAKE_MIN_TICKS} (+ {@code margin}) flying packets arrive before that answer. Downstream the
     * client reads both in order (TCP), answers the keep-alive at once on its network thread and the transaction in its
     * next frame, before that frame's ticks; upstream its packets arrive in the order it wrote them. So the only ticks
     * that can come between are the rest of the frame running when the transaction arrived: at most
     * {@value #OVERTAKE_FRAME_TICKS} (a 1.8.9 frame catches up at most 10 ticks), written back to back. More ticks,
     * or ticks spread over {@value #OVERTAKE_SPREAD_MS} ms or more, were written in later frames that held the
     * answer back: the client holds its own packets and lets keep-alives through.
     */
    static final int OVERTAKE_MIN_TICKS = 3;
    static final int OVERTAKE_FRAME_TICKS = 10;
    static final int OVERTAKE_SPREAD_MS = 150;
    private static final double OVERTAKE_FULL_WEIGHT_TICKS = 20.0D;

    private final LagRule rule;
    /** The newest own transaction written before a keep-alive the client answered first, or -1. */
    private long sequence = -1;
    // The ticks since.
    private int ticks;
    private long firstTick;
    private long lastTick;
    private long keepAliveAnswered;

    OvertakenAnswer(LagRule rule) {
        this.rule = rule;
    }

    void onKeepAlive(PlayerContext player, long nanos) {
        LatencyTracker latency = player.latency();
        long before = latency.lastKeepAliveSequence();
        if (sequence < 0 && before > 0 && !latency.hasOverflowed() && latency.ackedSequence() < before) {
            sequence = before;
            ticks = 0;
            keepAliveAnswered = nanos;
        }
    }

    void onTick(long nanos) {
        if (sequence < 0) {
            return;
        }
        if (ticks == 0) {
            firstTick = nanos;
        }
        ticks++;
        lastTick = nanos;
    }

    /** Judges the ticks between the keep-alive and the transaction it overtook, once that is answered. */
    void onAnswer(PlayerContext player, long answered, long nanos) {
        if (sequence < 0 || answered < sequence) {
            return;
        }
        sequence = -1;
        CheckSettings s = rule.settings();
        long spread = ticks > 1 ? lastTick - firstTick : 0;
        if (ticks < OVERTAKE_MIN_TICKS + Math.round(s.margin)
                || ticks <= OVERTAKE_FRAME_TICKS && spread < OVERTAKE_SPREAD_MS * MS) {
            return;
        }
        rule.seen++;
        if (!s.enabled) {
            return;
        }
        rule.fail(player, s, 1.0D + Math.min(1.0D, ticks / OVERTAKE_FULL_WEIGHT_TICKS), ticks, String.format(
                "keep-alive answered %.0fms before a transaction sent before it; %d ticks over %.0fms came between",
                (nanos - keepAliveAnswered) / 1e6, ticks, spread / 1e6));
    }
}
