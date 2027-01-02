package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.util.MinWindow;

/**
 * Finds the tick of each packet from a client that leaves out idle ticks, whatever the line does to them, and passes them
 * on to a {@link TickStream.Listener} in order.
 *
 * <p>Ticks are due every 50 ms by the client's {@link #clock}: the earliest of its flying packets of late. A packet may be
 * late, never early, and they come in the order they were sent. So a flying packet ended the tick that was due when it
 * arrived, or an earlier one if those after it need the ticks up to theirs. When its tick follows the one before, that is
 * settled. When ticks seem to be missing, they were idle, or the packets after them came more than a tick late:
 * {@link TickOdds} tells from all that came since. Until it can, everything is held back, for {@link #HOLD} flying packets
 * or {@link #HOLD_NANOS} at most.
 */
final class HeldTicks {

    private static final long TICK = 50_000_000L;
    private static final double MS = 1_000_000D;
    /** More than a second of packets; a power of two. */
    private static final int SIZE = 128;
    private static final int HOLD = 20;
    private static final long HOLD_NANOS = 800_000_000L;
    private static final long CLOCK_NANOS = 3_000_000_000L;
    /** Flying packets before the clock can be trusted. */
    private static final int WARM = 10;
    /** Odds from which a tick is certain. */
    private static final double ENOUGH = 0.98D;
    /** A packet this much before its tick is due still belongs to it. */
    private static final long EARLY_NANOS = 4_000_000L;
    /** A flying packet that comes sooner than any could: less than this, and the clock was late; more, a tick too many. */
    private static final long CLOCK_LATE_NANOS = 25_000_000L;
    /** Packets this close came together; an answer this late may have held up the packet behind it. */
    private static final long TOGETHER_NANOS = 2_000_000L;
    private static final long HELD_UP_NANOS = 20_000_000L;
    /** ... and one this long after a tick was due, in ms, came after the frame that ran it. */
    private static final double FRAME = 20D;
    private static final int FLYING = -1;
    private static final int ANSWER = -2;
    /** Added to the kind of what the server did ({@link #note}). */
    private static final int NOTE = 1 << 16;

    private final TickStream.Listener listener;
    private final TickGrid grid;
    private final TickOdds odds = new TickOdds(HOLD + 2);

    // What is held, oldest first.
    private final int[] kind = new int[SIZE];
    private final long[] value = new long[SIZE];
    private final int[] extra = new int[SIZE];
    private final long[] at = new long[SIZE];
    /** {@link #handled} when it came. */
    private final long[] since = new long[SIZE];
    /** It came right behind a packet that may have held it up. */
    private final boolean[] queued = new boolean[SIZE];
    /** The last tick a flying packet can have ended. */
    private final long[] latest = new long[SIZE];
    private long head;
    private long end;
    private int flyings;
    private long lastAt;
    private boolean holdsUp;

    /** When tick 0 was due: the least of the flying packets' arrivals minus their ticks. */
    private long clock;
    private final MinWindow clocks = new MinWindow(CLOCK_NANOS);
    private int warm;
    /** When the client had the last transaction it answered, at the earliest, plus its way back. */
    private long handled = Long.MIN_VALUE;

    /** The tick that runs in what was passed on; whether the one before it is certain. */
    private long open = 1L;
    private boolean sure;
    /** The last transaction answered before it, for certain and perhaps. */
    private long answered;
    private long maybeAnswered;

    HeldTicks(TickStream.Listener listener, TickGrid grid) {
        this.listener = listener;
        this.grid = grid;
    }

    boolean steady() {
        return odds.steady();
    }

    void event(PlayerContext player, int what, long v, int more, long nanos) {
        if (warm > 0) {
            add(player, what, v, more, nanos);
            pass(player, nanos);
        }
    }

    /** Something the server did: in order with the rest, but in no tick. */
    void note(PlayerContext player, int what, long v, int more, long nanos) {
        if (warm > 0) {
            put(player, NOTE + what, v, more, nanos);
            pass(player, nanos);
        }
    }

    void acked(PlayerContext player, long sequence, long rttNanos, long nanos) {
        long floor = player.latency().floorNanos(nanos);
        long late = floor < 0L ? 0L : Math.max(0L, rttNanos - floor);
        if (floor >= 0L) {
            handled = Math.max(handled, nanos - late);
        }
        event(player, ANSWER, sequence, 0, nanos);
        holdsUp = late > HELD_UP_NANOS;
    }

    void tick(PlayerContext player, long nanos) {
        if (player.tickMaybeUse()) {
            return; // a use's rotation that ends no tick, or the tick's own: the next packet tells its tick
        }
        if (warm == 0) {
            clock = nanos - open * TICK;
            clocks.add(nanos, clock);
        }
        warm = Math.min(WARM, warm + 1);
        add(player, FLYING, 0L, 0, nanos);
        holdsUp = true;
        latest[slot(end - 1L)] = due(nanos);
        tighten(false);
        long first = latest[slot(nextFlying(head))];
        if (first < open) {
            sooner(nanos, open - first);
        }
        pass(player, nanos);
    }

    private void add(PlayerContext player, int what, long v, int more, long nanos) {
        int i = put(player, what, v, more, nanos);
        holdsUp &= nanos - lastAt < TOGETHER_NANOS;
        queued[i] = holdsUp;
        lastAt = nanos;
        flyings += what == FLYING ? 1 : 0;
    }

    private int put(PlayerContext player, int what, long v, int more, long nanos) {
        if (end - head == SIZE) {
            pass(player, nanos + HOLD_NANOS + 1L); // a flood: all of it
        }
        int i = slot(end++);
        kind[i] = what;
        value[i] = v;
        extra[i] = more;
        at[i] = nanos;
        since[i] = handled;
        return i;
    }

    // ---- which tick ------------------------------------------------------------------------------------------------

    private static int slot(long position) {
        return (int) position & SIZE - 1;
    }

    private long due(long nanos) {
        return Math.floorDiv(nanos - clock + EARLY_NANOS, TICK);
    }

    /** How long after {@code tick} was due this was, in ms. */
    private double after(long nanos, long tick) {
        return nanos == Long.MIN_VALUE ? -1E9D : (nanos - clock - tick * TICK) / MS;
    }

    /** The first flying packet from {@code position} on, {@link #end} for none. */
    private long nextFlying(long position) {
        long p = position;
        while (p < end && kind[slot(p)] != FLYING) {
            p++;
        }
        return p;
    }

    /** Each flying packet ended a tick before the next one's. {@code anew}: the clock is another. */
    private void tighten(boolean anew) {
        long next = Long.MAX_VALUE;
        for (long p = end - 1L; p >= head; p--) {
            int i = slot(p);
            if (kind[i] != FLYING) {
                continue;
            }
            long to = Math.min(anew ? due(at[i]) : latest[i], next - 1L);
            if (!anew && to == latest[i] && next != Long.MAX_VALUE) {
                return;
            }
            latest[i] = to;
            next = to;
        }
    }

    /** The flying packets since need {@code ticks} that were passed on already. */
    private void sooner(long nanos, long ticks) {
        long early = clock + (latest[slot(end - 1L)] + ticks) * TICK - nanos;
        if (early <= CLOCK_LATE_NANOS || warm < WARM) {
            clock -= Math.max(0L, early);
            clocks.add(nanos, clock);
            tighten(true);
        } else {
            open -= ticks;
        }
        sure = false;
    }

    // ---- passing on ------------------------------------------------------------------------------------------------

    private void pass(PlayerContext player, long nanos) {
        boolean told = false;
        while (head != end) {
            long flying = nextFlying(head);
            if (flying == end) {
                if (nanos - at[slot(head)] <= HOLD_NANOS) {
                    return;
                }
                passOne(player, Long.MAX_VALUE);
                continue;
            }
            int i = slot(flying);
            if (sure && latest[i] == open) {
                passTo(player, flying, open, warm == WARM);
            } else {
                if (!told) {
                    told = true;
                    tell(flying);
                }
                int less = odds.oldest((int) Math.min(1_000L, latest[i] - open), after(at[i], latest[i]),
                        after(since[i], latest[i]), queued[i], sure, ENOUGH);
                if (less < 0 && flyings <= HOLD && nanos - at[i] <= HOLD_NANOS) {
                    return;
                }
                passTo(player, flying, latest[i] - (less < 0 ? ~less : less), less >= 0 && warm == WARM);
            }
            if (told) {
                odds.pass();
            }
        }
    }

    /** Tells {@link #odds} of every flying packet held, back to the one at {@code position}. */
    private void tell(long position) {
        odds.newest();
        int next = -1;
        for (long p = end - 1L; p >= position; p--) {
            int i = slot(p);
            if (kind[i] != FLYING) {
                continue;
            }
            if (next >= 0) {
                odds.before((int) Math.min(1_000L, latest[next] - latest[i]), after(at[next], latest[next]),
                        after(since[next], latest[next]), queued[next]);
            }
            next = i;
        }
    }

    /** Everything up to the flying packet at {@code position}, which ended {@code tick}. */
    private void passTo(PlayerContext player, long position, long tick, boolean certain) {
        sure &= certain;
        while (head < position) {
            passOne(player, tick);
        }
        int i = slot(head++);
        flyings--;
        boolean idled = tick > open;
        idle(player, tick);
        open = Math.min(open, tick);
        // A frame that took long ran its ticks late: after the answers it held back.
        long ran = Math.max(clock + tick * TICK, Math.min(since[i], at[i]));
        close(player, odds.steady() ? at[i] : ran, false);
        sure = certain;
        odds.learn((at[i] - ran) / MS, queued[i], idled);
        if (certain) {
            clocks.add(at[i], at[i] - tick * TICK);
            clock = clocks.min(at[i]);
        }
    }

    /** The oldest one, something between two flying packets: in the tick that was due, in {@code last} at the latest. */
    private void passOne(PlayerContext player, long last) {
        int i = slot(head++);
        if (kind[i] >= NOTE) {
            listener.onEvent(player, kind[i] - NOTE, value[i], extra[i], at[i]);
            return;
        }
        long due = due(at[i]);
        // An answer comes with the frame that runs the tick due, or with a later one; the rest comes from ticks.
        boolean later = kind[i] == ANSWER && after(at[i], due) > FRAME;
        long tick = Math.max(open, Math.min(last, later ? due + 1L : due));
        // In no other: there is none, the line is never that late, or the client did not have that answer before.
        boolean known = last <= open || odds.steady() || after(since[i], tick - 1L) > FRAME;
        if (kind[i] != ANSWER) {
            sure &= known;
            idle(player, tick);
            listener.onEvent(player, kind[i], value[i], extra[i], at[i]);
            return;
        }
        if (known) {
            idle(player, tick);
        }
        answered = last <= open || known && later ? value[i] : answered;
        maybeAnswered = value[i];
        listener.onAnswered(player, value[i], since[i] == Long.MIN_VALUE ? at[i] : Math.min(since[i], at[i]));
    }

    private void idle(PlayerContext player, long tick) {
        open = Math.max(open, tick - TickGrid.RING);
        while (open < tick) {
            close(player, clock + open * TICK, true);
        }
    }

    private void close(PlayerContext player, long nanos, boolean idle) {
        open++;
        grid.close(player, nanos, answered, maybeAnswered, sure, idle);
        answered = maybeAnswered;
    }
}
