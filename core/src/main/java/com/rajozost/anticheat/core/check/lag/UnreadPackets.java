package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * BlinkG (Blink In): the client's kernel has acknowledged every byte the server wrote ({@link #kernelAcked}), yet the
 * oldest own transaction is still unanswered {@value #MIN_HELD_MS} ms beyond the floor, while the client's ticks keep
 * coming. The game handles what it received at the start of every frame, and has not handled this. A network that holds
 * the server's packets holds them before the client's kernel, which then acknowledges nothing. Needs a direct connection:
 * a proxy acknowledges for the client, so nothing is sampled behind one.
 */
final class UnreadPackets {

    static final int MIN_HELD_MS = 500;
    /** A second empty send queue at least this long after the first, for the same unanswered transaction. */
    static final int CONFIRM_MS = 150;
    /** The client's ticks must still be coming (a frozen game handles nothing). */
    static final int TICK_GAP_MS = 150;

    private final SubCheck check;
    private final LagLine line;
    private final BlinkSeries series;
    /** When the oldest unanswered transaction was sent, at an empty send queue, and the first time it was seen. */
    private long pending = Stamps.NEVER;
    private long firstProof;
    private long flagged = Stamps.NEVER;

    UnreadPackets(SubCheck check, LagLine line, BlinkSeries series) {
        this.check = check;
        this.line = line;
        this.series = series;
    }

    void kernelAcked(PlayerContext player, long nanos) {
        long age = player.latency().oldestPendingAgeNanos(nanos);
        long floor = player.latency().floorNanos(nanos);
        if (age <= 0 || !LagLine.judged(floor) || age < floor + MIN_HELD_MS * MS
                || line.lastFlying < 0 || nanos - line.lastFlying > TICK_GAP_MS * MS) {
            return;
        }
        long sent = nanos - age;
        if (sent != pending) {
            pending = sent;
            firstProof = nanos;
        } else if (nanos - firstProof >= CONFIRM_MS * MS && flagged != sent) {
            flagged = sent;
            series.fail(player, check, age, String.format(
                    "a transaction unanswered for %.0fms (floor %.0fms) although the client's machine had acknowledged"
                            + " it %.0fms earlier, while its ticks kept coming", age / 1e6, floor / 1e6,
                    (nanos - firstProof) / 1e6));
        }
    }

    /** True while the transaction the check failed on is still unanswered. */
    boolean holding(PlayerContext player, long nanos) {
        long age = player.latency().oldestPendingAgeNanos(nanos);
        return age > 0 && nanos - age == flagged;
    }
}
