package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.SocketAcks;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * BlinkG (Blink In): the client's machine has the oldest unanswered own transaction ({@link SocketAcks}), yet it is still
 * unanswered {@value #MIN_HELD_MS} ms beyond the floor, while the client's ticks keep coming. The game handles what it received at the start of every frame, and has not handled this. A network that holds
 * the server's packets holds them before the client's machine, which then acknowledges nothing. Needs a direct connection:
 * a proxy acknowledges for the client.
 */
final class UnreadPackets {

    static final int MIN_HELD_MS = 500;
    /** Seen again at least this long after the first time, for the same transaction. */
    static final int CONFIRM_MS = 150;
    /** The client's ticks must still be coming (a frozen game handles nothing). */
    static final int TICK_GAP_MS = 150;

    private final SubCheck check;
    private final LagLine line;
    private final BlinkSeries series;
    /** The oldest unanswered transaction when all of this was first true for it, and when that was. */
    private long pending = -1L;
    private long firstSeen;
    /** The transaction the check failed on. */
    private long flagged = -1L;

    UnreadPackets(SubCheck check, LagLine line, BlinkSeries series) {
        this.check = check;
        this.line = line;
        this.series = series;
    }

    /** {@code nanos}: when the player's socket was read. */
    void onSample(PlayerContext player, long nanos) {
        LatencyTracker latency = player.latency();
        long oldest = latency.oldestPendingSequence();
        long age = latency.oldestPendingAgeNanos(nanos);
        long floor = latency.floorNanos(nanos);
        if (oldest < 0 || oldest == flagged || !LagLine.judged(floor) || age < floor + MIN_HELD_MS * MS
                || line.lastFlying < 0 || nanos - line.lastFlying > TICK_GAP_MS * MS) {
            return;
        }
        long received = player.socket().receivedNanos(oldest);
        if (received == Stamps.NEVER) {
            return;
        }
        if (oldest != pending) {
            pending = oldest;
            firstSeen = nanos;
        } else if (nanos - firstSeen >= CONFIRM_MS * MS) {
            flagged = oldest;
            series.fail(player, check, age, String.format(
                    "a transaction unanswered for %.0fms (floor %.0fms) although the client's machine had acknowledged"
                            + " it %.0fms earlier, while its ticks kept coming", age / 1e6, floor / 1e6,
                    (nanos - received) / 1e6));
        }
    }

    /** True while the transaction the check failed on is still unanswered. */
    boolean holding(PlayerContext player) {
        long oldest = player.latency().oldestPendingSequence();
        return oldest >= 0 && oldest == flagged;
    }
}
