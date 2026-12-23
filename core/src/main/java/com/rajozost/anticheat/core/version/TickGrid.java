package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.PlayerContext;

import java.util.Arrays;

/**
 * The client's last {@link #RING} ticks as the server saw them: when each one ended, the last transaction the client had
 * handled before it, and whether that is certain. Ticks are numbered from 1; {@link #open} is the one still running.
 *
 * <p>A client that ends every tick with a flying packet (1.8, 1.21.2+) is counted by those. One that leaves out idle
 * ticks ({@link PlayerContext#skipsTicks}) is counted by its clock: its ticks are due every 50 ms, counted from the
 * earliest of the last {@link #WINDOW} flying packets against their ticks, and a packet belongs to the tick that was
 * due last ({@link #LATE_NANOS} at most: a frame and some jitter). Idle ticks close when a later packet arrives. After
 * flying packets that came together (an uplink stall, a client that caught up) or a packet before its tick was due, the
 * ticks before are not certain, nor is anything until the next.
 *
 * <p>Call {@link #arrive} with every click before using {@link #open}, {@link #acked} on every transaction answer and
 * {@link #tick} once per tick listener call. One instance per listener. Network thread only, no allocation.
 */
public final class TickGrid {

    /** Told when a tick has ended, before its clicks are cleared; {@code idle}: it had no flying packet. */
    public interface Ticks {
        void onTickClosed(PlayerContext player, boolean idle);
    }

    public static final int RING = 64;
    private static final long TICK = 50_000_000L;
    private static final int WINDOW = 20;
    /** Flying packets before the clock is known. */
    private static final int WARM = 5;
    /** A packet this much earlier than the earliest one still belongs to its tick. */
    private static final long EARLY_NANOS = 4_000_000L;
    private static final long LATE_NANOS = 35_000_000L;
    /** Two flying packets this close came in one tick. */
    private static final long TOGETHER_NANOS = 5_000_000L;

    private final Ticks listener;
    private final long[] arrived = new long[RING];
    private final long[] answered = new long[RING];
    private final long[] maybeAnswered = new long[RING];
    private final boolean[] single = new boolean[RING];
    private long last;

    // The skipping client's clock: arrival minus tick time of the last flying packets, and the earliest of them.
    private final long[] offsets = new long[WINDOW];
    private int offsetCount;
    private long clock;
    private long frame = LATE_NANOS;
    /** Ticks before this one are not certain. */
    private long certainFrom = Long.MAX_VALUE;
    /** The last transaction handled before the open tick for certain, and perhaps. */
    private long before;
    private long maybeBefore;

    public TickGrid(Ticks listener) {
        this.listener = listener;
    }

    /** A client packet other than a flying one: closes the idle ticks that are over. */
    public void arrive(PlayerContext player, long nanos) {
        if (player.skipsTicks() && offsetCount >= WARM) {
            idleUntil(player, due(nanos));
        }
    }

    /** The client answered transaction {@code seq}; it handles packets before the ticks of a frame. */
    public void acked(PlayerContext player, long seq, long nanos) {
        if (!player.skipsTicks()) {
            return;
        }
        if (offsetCount >= WARM) {
            long due = due(nanos);
            idleUntil(player, due);
            if (open() == due) {
                if (nanos - clock - due * TICK <= frame) {
                    // Its frame ran the tick that was due, or the one before did.
                    maybeBefore = seq;
                    return;
                }
                idleUntil(player, due + 1L);
            }
        }
        before = seq;
        maybeBefore = seq;
    }

    /** The flying packet that ends a tick. */
    public void tick(PlayerContext player, long nanos) {
        long acked = player.latency().ackedSequence();
        if (!player.skipsTicks()) {
            close(player, nanos, acked, acked, player.spans().skippedBeforeTick() == 0, false);
            return;
        }
        if (last > 0L && nanos - arrived(last) < TOGETHER_NANOS) {
            // The rotation a 1.17-1.20.6 client sends before it uses an item is no tick; else two ticks in one.
            certainFrom = player.tickMaybeUse() ? certainFrom : open() + 1L;
            before = acked;
            maybeBefore = acked;
            return;
        }
        if (offsetCount < WARM) {
            close(player, nanos, acked, acked, false, false);
            certainFrom = open();
            measure(nanos);
            return;
        }
        long due = due(nanos);
        if (due < open()) {
            // Before its tick was due: the ticks before were counted too fast.
            offsetCount = 0;
            close(player, nanos, acked, acked, false, false);
            certainFrom = open();
            measure(nanos);
            return;
        }
        idleUntil(player, due);
        close(player, nanos, acked, acked, nanos - clock - due * TICK <= LATE_NANOS, false);
        measure(nanos);
    }

    private long due(long nanos) {
        return Math.floorDiv(nanos - clock + EARLY_NANOS, TICK);
    }

    private void idleUntil(PlayerContext player, long tick) {
        if (tick - open() > RING) {
            last = tick - RING;
            certainFrom = tick;
        }
        while (open() < tick) {
            close(player, clock + open() * TICK, before, maybeBefore, true, true);
            before = maybeBefore;
        }
    }

    private void close(PlayerContext player, long nanos, long acked, long maybe, boolean certain, boolean idle) {
        int i = (int) (++last & (RING - 1));
        arrived[i] = nanos;
        answered[i] = acked;
        maybeAnswered[i] = maybe;
        single[i] = certain;
        if (!idle) {
            before = acked;
            maybeBefore = acked;
        }
        listener.onTickClosed(player, idle);
    }

    /** Takes the arrival of the last tick's flying packet into the clock. */
    private void measure(long nanos) {
        offsets[(int) (last % WINDOW)] = nanos - last * TICK;
        if (offsetCount == 0) {
            Arrays.fill(offsets, nanos - last * TICK);
        }
        offsetCount = Math.min(WINDOW, offsetCount + 1);
        long least = Long.MAX_VALUE;
        long most = Long.MIN_VALUE;
        for (long o : offsets) {
            least = Math.min(least, o);
            most = Math.max(most, o);
        }
        clock = least;
        frame = Math.min(LATE_NANOS, most - least + 2L * EARLY_NANOS);
    }

    /** The tick whose packets are arriving now. */
    public long open() {
        return last + 1L;
    }

    /** The last closed tick. */
    public long last() {
        return last;
    }

    /** When {@code tick}, one of the last {@link #RING}, ended: its flying packet arrived, or would have. */
    public long arrived(long tick) {
        return arrived[(int) (tick & (RING - 1))];
    }

    /** The last transaction the client had certainly handled before {@code tick}. */
    public long answered(long tick) {
        return answered[(int) (tick & (RING - 1))];
    }

    /** The last transaction it may have handled before {@code tick}. */
    public long maybeAnswered(long tick) {
        return maybeAnswered[(int) (tick & (RING - 1))];
    }

    /**
     * The span {@code tick} ended is certainly one tick. From one click to the next, the first one's tick has to be too:
     * else that click may have been ticks earlier.
     */
    public boolean single(long tick) {
        return single[(int) (tick & (RING - 1))] && (certainFrom == Long.MAX_VALUE || tick >= certainFrom);
    }
}
