package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;

import com.rajozost.anticheat.core.PlayerContext;

/** BlinkG: the server's packets reached the client's machine, and the client does not handle them (Blink In). */
final class UnreadPackets {

    /**
     * BlinkG (Blink In): the server's kernel says the client's kernel has acknowledged every byte written to it (the
     * socket's send queue is empty, {@link #kernelAcked}), yet the oldest own transaction is still unanswered at least
     * this long beyond the floor, while the client's ticks keep coming. The transaction reached the client's machine
     * and the game, which handles what it received at the start of every frame, has not handled it. A network that
     * holds the server's packets holds them before the client's kernel, which then acknowledges nothing. Needs a direct
     * connection: a proxy (BungeeCord, TCPShield) acknowledges for the client, so nothing is sampled behind one.
     */
    static final int BLINKG_MIN_HELD_MS = 500;
    /** BlinkG: a second empty send queue at least this long after the first, for the same unanswered transaction. */
    static final int BLINKG_CONFIRM_MS = 150;
    /** BlinkG: the client's ticks must still be coming (a frozen game handles nothing). */
    static final int BLINKG_TICK_GAP_MS = 150;

    private final LagRule rule;
    private final LagLine line;
    private final BlinkSeries series;
    /** When the oldest unanswered transaction was sent, at an empty send queue, and the first time it was seen. */
    private long pending = Long.MIN_VALUE;
    private long firstProof;
    private long flagged = Long.MIN_VALUE;

    UnreadPackets(LagRule rule, LagLine line, BlinkSeries series) {
        this.rule = rule;
        this.line = line;
        this.series = series;
    }

    void kernelAcked(PlayerContext player, long nanos) {
        long age = player.latency().oldestPendingAgeNanos(nanos);
        long floor = line.floor(nanos);
        if (age <= 0 || !LagLine.judged(floor) || age < floor + BLINKG_MIN_HELD_MS * MS
                || line.lastFlying < 0 || nanos - line.lastFlying > BLINKG_TICK_GAP_MS * MS) {
            return;
        }
        long sent = nanos - age;
        if (sent != pending) {
            pending = sent;
            firstProof = nanos;
            return;
        }
        if (nanos - firstProof < BLINKG_CONFIRM_MS * MS || flagged == sent) {
            return;
        }
        flagged = sent;
        series.fail(player, rule, age, String.format(
                "a transaction unanswered for %.0fms (floor %.0fms) although the client's machine had acknowledged it"
                        + " %.0fms earlier, while its ticks kept coming", age / 1e6, floor / 1e6,
                (nanos - firstProof) / 1e6));
    }

    /** True while the transaction the check failed on is still unanswered. */
    boolean holding(PlayerContext player, long nanos) {
        long age = player.latency().oldestPendingAgeNanos(nanos);
        return age > 0 && nanos - age == flagged;
    }
}
