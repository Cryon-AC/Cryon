package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.latency.LatencyTracker;

/**
 * FakeLagC: a keep-alive answered ahead of the client's own packets, which it holds back. The client reads a transaction
 * and the keep-alive written after it in order (TCP), and answers the keep-alive at once on its network thread and the
 * transaction in its next frame, before that frame's ticks. A frame may take as long as it likes, and so may its ticks,
 * but it starts by answering all that waits. So once a keep-alive has overtaken a transaction, an older one answered and
 * a tick after it show a frame that left the answer out.
 *
 * <p>One such frame proves nothing: the game may have been reading its queue as both packets came in. A 1.7 client reads
 * at most 1,000 packets in a tick, so after a long freeze it may have two.
 */
final class OvertakenAnswer {

    static final int MIN_FRAMES = 2;
    static final int MIN_FRAMES_17 = 3;
    private static final double FULL_WEIGHT_TICKS = 20.0D;

    private final SubCheck check;
    /**
     * The newest own transaction written before a keep-alive the client answered first, or -1. A later keep-alive takes
     * over until a tick comes: a client that holds everything else lets out nothing before its burst.
     */
    private long sequence = -1;
    private long keepAliveAnswered;
    /** The ticks since, and the frames among them that answered an older transaction and not this one. */
    private int ticks;
    private int frames;
    private boolean olderAnswered;

    OvertakenAnswer(SubCheck check) {
        this.check = check;
    }

    void onKeepAlive(PlayerContext player, long nanos) {
        LatencyTracker latency = player.latency();
        long before = latency.keepAlives().lastSequence();
        if ((sequence < 0 || ticks == 0) && before > 0 && !latency.hasOverflowed() && latency.ackedSequence() < before) {
            sequence = before;
            keepAliveAnswered = nanos;
            ticks = 0;
            frames = 0;
            olderAnswered = false;
        }
    }

    void onTick() {
        ticks++;
        frames += olderAnswered ? 1 : 0;
        olderAnswered = false;
    }

    /** Judges the frames between the keep-alive and the transaction it overtook, once that is answered. */
    void onAnswer(PlayerContext player, long answered, long nanos) {
        if (sequence < 0) {
            return;
        }
        if (answered < sequence) {
            olderAnswered = true;
            return;
        }
        sequence = -1;
        if (frames >= (player.legacyClient() ? MIN_FRAMES_17 : MIN_FRAMES) + Math.round(check.settings().margin)) {
            check.judged++;
            check.failWeighted(player, 1.0D + Math.min(1.0D, ticks / FULL_WEIGHT_TICKS), ticks, String.format(
                    "keep-alive answered %.0fms before a transaction sent before it; %d ticks in %d frames came between",
                    (nanos - keepAliveAnswered) / 1e6, ticks, frames));
        }
    }
}
