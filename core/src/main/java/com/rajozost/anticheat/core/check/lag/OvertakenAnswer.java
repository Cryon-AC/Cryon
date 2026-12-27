package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.latency.LatencyTracker;

/**
 * FakeLagC: a keep-alive answered ahead of the client's own packets, which it holds back. The client reads a transaction
 * and the keep-alive written after it in order (TCP), answers the keep-alive at once on its network thread and the
 * transaction in its next frame, before that frame's ticks; its packets arrive in the order it wrote them. So the only
 * ticks that can come between are the rest of the frame running when the transaction arrived: at most
 * {@value #FRAME_TICKS}, written back to back. More of them, or spread over {@value #SPREAD_MS} ms or more, were written
 * in later frames that held the answer back.
 */
final class OvertakenAnswer {

    static final int MIN_TICKS = 3;
    static final int FRAME_TICKS = 10;
    static final int SPREAD_MS = 150;
    private static final double FULL_WEIGHT_TICKS = 20.0D;

    private final SubCheck check;
    /** The newest own transaction written before a keep-alive the client answered first, or -1. */
    private long sequence = -1;
    // The ticks since.
    private int ticks;
    private long firstTick;
    private long lastTick;
    private long keepAliveAnswered;

    OvertakenAnswer(SubCheck check) {
        this.check = check;
    }

    void onKeepAlive(PlayerContext player, long nanos) {
        LatencyTracker latency = player.latency();
        long before = latency.keepAlives().lastSequence();
        if (sequence < 0 && before > 0 && !latency.hasOverflowed() && latency.ackedSequence() < before) {
            sequence = before;
            ticks = 0;
            keepAliveAnswered = nanos;
        }
    }

    void onTick(long nanos) {
        if (ticks++ == 0) {
            firstTick = nanos;
        }
        lastTick = nanos;
    }

    /** Judges the ticks between the keep-alive and the transaction it overtook, once that is answered. */
    void onAnswer(PlayerContext player, long answered, long nanos) {
        if (sequence < 0 || answered < sequence) {
            return;
        }
        sequence = -1;
        long spread = ticks > 1 ? lastTick - firstTick : 0;
        if (ticks >= MIN_TICKS + Math.round(check.settings().margin)
                && (ticks > FRAME_TICKS || spread >= SPREAD_MS * MS)) {
            check.judged++;
            check.failWeighted(player, 1.0D + Math.min(1.0D, ticks / FULL_WEIGHT_TICKS), ticks, String.format(
                    "keep-alive answered %.0fms before a transaction sent before it; %d ticks over %.0fms came between",
                    (nanos - keepAliveAnswered) / 1e6, ticks, spread / 1e6));
        }
    }
}
