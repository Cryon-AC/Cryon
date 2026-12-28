package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.latency.FreezeDip;

/**
 * How long the client can have stood still before a tick. The time between two arrivals leaves out what the tick before
 * it was late itself (it came with a lost packet, and the freeze began before that packet was sent again), and how much
 * that was shows only when newer answers come: before the tick, or after it if the client froze in the middle of that
 * tick or a packet to it was lost too. So a gap stays open for {@link #OPEN_NANOS}.
 */
final class Standstill {

    /** A gap up to this long is no hole in what arrives: a line that slowly gets slower makes no tick later. */
    private static final long HOLE_NANOS = 150_000_000L;
    /** Later answers say nothing about the gap any more: a lost packet is sent again before. */
    private static final long OPEN_NANOS = 1_000_000_000L;

    /** How late the last tick may have been itself, not only the answers, and how much of it was a freeze already. */
    private long late;
    private long counted;
    /** The longest gap of late: when it ended, and what the tick before it was late and behind the client's clock. */
    private long openAt;
    private long openGap;
    /** How long the ticks since took the client. */
    private long openTicks;
    private long openLate;
    private long openWaited;

    void restart() {
        onTime();
        close();
    }

    private void close() {
        openGap = 0L;
        openLate = 0L;
    }

    /** The last tick came at its time, whatever its answers did. */
    void onTime() {
        late = 0L;
        counted = 0L;
    }

    /**
     * How much of what the last tick was late this one no longer is: time the client spent too. {@code waited},
     * {@code waits}: how far behind the client's clock the last tick came and this one comes.
     */
    long returned(long waited, long waits) {
        return returned(late, waited, waits);
    }

    private static long returned(long late, long waited, long waits) {
        return Math.min(late, Math.max(0L, waited - waits));
    }

    /**
     * For how long the client can have stood still, if this tick shows that it can be so long that its timer runs slow
     * after it, or 0. {@code gap}: since the last tick. {@code frozen}: the longest it can have stood still in it.
     * {@code tick}: how long one takes.
     */
    long froze(long nanos, long gap, long frozen, long waited, long waits, long tick) {
        long own = late - counted;
        long still = Math.min(gap + returned(own, waited, waits), frozen);
        openTicks += tick;
        // Ticks that came faster than the client runs them: it ran them before they came, in the open gap.
        long ran = Math.max(0L, openTicks - (nanos - openAt));
        if (nanos - openAt > OPEN_NANOS) {
            close();
        }
        long open = openGap + returned(openLate, openWaited, waits) - ran;
        still = Math.max(still, open);
        if (still > FreezeDip.GAP_NANOS) {
            close();
            counted = Long.MAX_VALUE;
            return still;
        }
        if (Math.min(gap, frozen) + own > openGap + openLate - ran) {
            openAt = nanos;
            openTicks = 0L;
            openGap = Math.min(gap, frozen);
            openLate = own;
            openWaited = waited;
        }
        return 0L;
    }

    /** The tick after {@code gap} came {@code waits} behind the client's clock, the one before it {@code waited}. */
    void ticked(long gap, long waited, long waits) {
        // After a hole the tick may be late by all of it, and by what the last one was: two lost packets in a row.
        // Otherwise only the answers wait more, or the line gets slower.
        late = Math.min(waits, gap > HOLE_NANOS ? late + gap : Math.max(late, waits - waited));
        counted = Math.min(counted, late);
    }
}
