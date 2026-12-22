package com.rajozost.anticheat.core.tracking;

/**
 * How many ticks a client that skips idle ticks ({@code Protocols.skipsTicks}: 1.9-1.21.1, and 1.21.2+ without the
 * tick-end flying packet) may have run without a flying packet before the one that arrives now. The entity model
 * follows that many optional ticks ({@link EntityTracker#skippedTicks}) instead of dropping the attacks after a gap.
 *
 * <p>The client's tick counter follows its clock: it cannot run more ticks between two flying packets than the time
 * between them allows. For each of the last {@link #WINDOW} flying packets as an anchor: the ticks the time since it
 * allows ({@link #SLACK_NANOS} for the anchor's frame and a delay that changed since) minus the flying packets sent
 * since. The largest over all anchors: it is a true bound as soon as one anchor was not delayed more than the slack
 * against this packet, so a burst after an uplink stall (every recent anchor late) does not hide a skipped tick. (Until
 * 2026-12-21 a window spanning no more than its ticks counted as steady by its oldest anchor alone: after a delay that
 * fell by more than the slack it hid a tick.)
 * A cheat that leaves out flying packets to make its ticks unknown only gets optional ticks, judged with every hit:
 * no attack is dropped.
 *
 * <p>That bound holds for the ticks since each anchor, not for each packet: a packet late against an anchor allows a
 * tick, and so does the next one, though both counted the same span. So every entity branch keeps a skip clock
 * ({@link TrackedPlayer}): with {@link #clock} {@code c = arrival - TICK * packets}, the earliest {@code c} of any
 * anchor so far, each shifted by a tick for every skipped tick the branch took after it. The branch may take another
 * while its clock plus a tick stays within {@link #allowance} ({@code c} of this packet plus {@link #SLACK}): exactly
 * the per-anchor bound above, minus the ticks the branch already took since that anchor. After the real tick a
 * branch's clock is at most this packet's {@link #now} and at least {@link #floor}, the earliest {@code c} in the
 * window (anchors older than the window allow nothing). O({@link #WINDOW}) per flying packet, no allocation.
 */
public final class SkippedTicks {

    /** Flying packets kept as anchors: one second of ticks. */
    public static final int WINDOW = 20;
    public static final long TICK_NANOS = 50_000_000L;
    /**
     * How much earlier than the earliest of the window's anchors (against its tick) a packet may arrive: its frame
     * came sooner after its tick, or its delay fell. The anchor with the least frame lateness and delay of a second's
     * packets is near the connection's floor, so this only fails for a packet faster than every one of them by more
     * than this (a delay that fell by more within one packet), and then only if a tick was skipped right before it.
     * Simulated networks up to 200 ms of jitter show no failure down to 0; 20 keeps a margin (40 until 2026-12-21).
     */
    public static final long SLACK_NANOS = 20_000_000L;

    private final long[] arrivals = new long[WINDOW];
    private long recorded;
    /** Arrival of the first flying packet: clocks count from it, so they stay small and exact as doubles. */
    private long origin;
    private double now;
    private double floor;
    private double arrival;
    private double floorBefore;
    private boolean counted;

    /**
     * Before the flying packet arriving at {@code nanos} is {@link #record}ed: the most ticks the client can have run
     * without a flying packet since the previous one.
     */
    public int bound(long nanos) {
        if (recorded == 0) {
            return 0;
        }
        int anchors = (int) Math.min(recorded, WINDOW);
        long most = 0;
        for (int back = 1; back <= anchors; back++) {
            long anchor = arrivals[(int) ((recorded - back) % WINDOW)];
            long ticks = (nanos - anchor + SLACK_NANOS) / TICK_NANOS;
            most = Math.max(most, ticks - back);
        }
        return (int) Math.min(Integer.MAX_VALUE, most);
    }

    /**
     * True once the window is full of anchors. With fewer, every one of them may have come late, and a {@link #bound} of
     * 0 then does not show that no tick was skipped.
     */
    public boolean anchored() {
        return recorded >= WINDOW;
    }

    /**
     * The clock of a flying packet arriving at {@code nanos} that would be recorded next: its arrival less a tick for
     * every packet recorded before it. Equal for packets sent a tick apart with the same delay; it grows by a tick for
     * every tick run without a packet, and moves with the delay.
     */
    public double clock(long nanos) {
        return recorded == 0 ? 0.0D : (double) (nanos - origin - TICK_NANOS * recorded);
    }

    /** The latest skip clock ({@link TrackedPlayer}) at which a branch may still take a skipped tick before {@code nanos}. */
    public double allowance(long nanos) {
        return clock(nanos) + SLACK_NANOS;
    }

    /**
     * The client answered a teleport at {@code nanos}: before its first flying packet the only anchor there is, for
     * ticks it runs without one from the start and for a stall of its first packets.
     */
    public void answered(long nanos) {
        if (recorded == 0) {
            record(nanos);
        }
    }

    /**
     * A flying packet arrived at {@code nanos}, its {@link #bound} taken: {@link #record} follows if it ends a tick of its
     * own.
     */
    public void arrive(long nanos) {
        arrival = clock(nanos);
        floorBefore = floor;
        counted = false;
    }

    /** A flying packet that ends a tick arrived at {@code nanos}. */
    public void record(long nanos) {
        if (recorded == 0) {
            origin = nanos;
        }
        counted = true;
        now = clock(nanos);
        arrivals[(int) (recorded % WINDOW)] = nanos;
        recorded++;
        int anchors = (int) Math.min(recorded, WINDOW);
        double least = Double.POSITIVE_INFINITY;
        for (int back = 1; back <= anchors; back++) {
            long index = recorded - back;
            least = Math.min(least, (double) (arrivals[(int) (index % WINDOW)] - origin - TICK_NANOS * index));
        }
        floor = least;
    }

    /** {@link #clock} of the packet last {@link #record}ed. */
    public double now() {
        return now;
    }

    /** The earliest {@link #clock} of the packets in the window, the last {@link #record}ed one included. */
    public double floor() {
        return floor;
    }

    /** {@link #clock} of the packet that last {@link #arrive}d. */
    public double arrival() {
        return arrival;
    }

    /** {@link #floor} when the last packet {@link #arrive}d: over the anchors its {@link #bound} counted from. */
    public double floorBefore() {
        return floorBefore;
    }

    /** The packet that last {@link #arrive}d was {@link #record}ed: it ends a tick. */
    public boolean counted() {
        return counted;
    }
}
