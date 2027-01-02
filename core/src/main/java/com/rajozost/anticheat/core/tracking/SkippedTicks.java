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
 *
 * <p>Arrival times alone do not show whether such an anchor is left. After an uplink stall of more than a second the last
 * anchor sent before it leaves the window, and every packet of the burst that follows looks like one tick, however many
 * the client skipped. So each anchor keeps the server time the client had answered by then
 * ({@code LatencyTracker.answeredNanos}): the bound holds if {@link #VOUCHING} anchors were not further behind that than
 * this packet, give or take {@link #SLACK_NANOS} ({@link #sure}). Where it does not hold, the client's answers bound the
 * span instead ({@link #most}).
 *
 * <p>Nor do they where a frame is about as long as a tick (18-22 fps): every tick of a second can come more than
 * {@link #SLACK_NANOS} late, until one frame runs two of them and the first, an idle one, has no packet.
 * {@link #longFrames} tells whether the client's frames may be that long; what fails a single tick or dig asks it
 * ({@link #mostUnsteady}, {@link SkipClock}).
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

    /**
     * Anchors that must not have come further behind than a packet for its {@link #bound} to be {@link #sure}. How far a
     * packet is behind is off by up to a tick, as the client answers the server's ticks once a frame: at a low frame rate
     * a single anchor can look in time while the delay falls by a tick per packet. Measured (2026-12-22, 18 simulated
     * networks at 12-250 fps, 1.8 million spans that held a skipped tick): called one tick 181,192 times by arrival times
     * alone, 5,113 with one such anchor, 342 with three.
     */
    private static final int VOUCHING = 3;

    /**
     * {@link #steady}: how many anchors must have come no further behind than the least of the last {@value #SPAN} to
     * {@code 2 * SPAN} packets, give or take {@link #SLACK_NANOS}. On a line that loses packets both ways hardly any do.
     */
    private static final int STEADY = 5;
    private static final int SPAN = 160;

    /** {@link #frame}: packets closer than this may come from one frame, spread by the client's work or the line. */
    private static final long SAME_FRAME_NANOS = 12_000_000L;
    /** {@link #longFrames}: how much later than its frame shows an anchor's tick may have come: the line's jitter. */
    private static final long FRAME_MARGIN_NANOS = 5_000_000L;

    private final long[] arrivals = new long[WINDOW];
    /** The server time the client had answered by each arrival. */
    private final long[] answers = new long[WINDOW];
    /** How long after its tick was due each packet was sent at most: {@link #frame}. */
    private final long[] late = new long[WINDOW];
    /** When packets of the client's last frame that sent any came, and of the last one before it: {@link #frame}. */
    private long frame = Long.MIN_VALUE / 2;
    private long frameBefore = Long.MIN_VALUE / 2;
    private long recorded;
    /** How many of them came before the client's first answer; all of them until {@link #answers()}. */
    private long unanswered = Long.MAX_VALUE;
    /** How far behind the server's time the packets came at least, in the current {@link #SPAN} and the one before. */
    private long leastBehind = Long.MAX_VALUE;
    private long leastBehindBefore = Long.MAX_VALUE;
    /** Arrival of the first flying packet: clocks count from it, so they stay small and exact as doubles. */
    private long origin;
    private double now;
    private double floor;
    private double allowed;
    private double floorBefore;
    private boolean frames;
    private boolean counted;

    /**
     * Before the flying packet arriving at {@code nanos} is {@link #record}ed: the most ticks the client can have run
     * without a flying packet since the previous one, as long as one anchor came in time ({@link #most} where none did).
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
     * Whether the client's frames may be as long as a tick, so that one of them can have run an idle tick before the one
     * whose packet arrives at {@code nanos}. A tick runs in the first frame after it is due, so later than that by a frame
     * at most ({@link #late}): each anchor tells whether that leaves room for one more tick than the time since it does.
     * All of them should, but jitter on the line makes a frame look shorter now and then, so two in five are
     * enough: of 3,000 simulated players at 20 fps 7 failed a check for it within two minutes with half, 3 with these.
     */
    public boolean longFrames(long nanos) {
        int anchors = (int) Math.min(recorded, WINDOW);
        int room = 0;
        for (int back = 1; back <= anchors; back++) {
            int anchor = (int) ((recorded - back) % WINDOW);
            long since = nanos - arrivals[anchor];
            long most = (since + late[anchor] + FRAME_MARGIN_NANOS) / TICK_NANOS;
            room += most > (since + SLACK_NANOS) / TICK_NANOS ? 1 : 0;
        }
        return 5 * room > 2 * WINDOW;
    }

    /**
     * True once the window is full of anchors. With fewer, every one of them may have come late, and a {@link #bound} of
     * 0 then does not show that no tick was skipped.
     */
    public boolean anchored() {
        return recorded >= WINDOW;
    }

    /**
     * The {@link #bound} of the flying packet arriving at {@code nanos}, for proofs: true also where the delay fell since
     * every anchor. {@code answered} is the server time the client had answered by then. The client ran no more ticks
     * since the previous packet than the server time it answered in between holds, and one more, as it answers up to a
     * tick late: at least 1 there, so nothing but a bound that is {@link #sure} calls a span one tick.
     */
    public int most(int bound, long nanos, long answered) {
        if (sure(nanos, answered)) {
            return bound;
        }
        long since = answered - answers[(int) ((recorded - 1) % WINDOW)];
        return (int) Math.max(Math.max(1, bound), Math.min(Integer.MAX_VALUE, (since + SLACK_NANOS) / TICK_NANOS));
    }

    /**
     * Whether {@link #bound} holds for that packet. False if fewer than {@link #VOUCHING} anchors came no further behind
     * the server (plus {@link #SLACK_NANOS}): the delay fell since the others, and the time since them hides as many
     * ticks. With fewer anchors than that, all must.
     */
    boolean sure(long nanos, long answered) {
        long behind = nanos - answered + SLACK_NANOS;
        int anchors = (int) Math.min(recorded, WINDOW);
        int missing = Math.min(anchors, VOUCHING);
        for (int back = 1; back <= anchors && missing > 0; back++) {
            int anchor = (int) ((recorded - back) % WINDOW);
            if (arrivals[anchor] - answers[anchor] <= behind) {
                missing--;
            }
        }
        return missing == 0;
    }

    /**
     * Most ticks the client can have run without a packet before one that arrives at {@code nanos}, whatever the delay did
     * each way, for checks that fail a single tick: {@code bound} on a {@link #steady} line. Elsewhere one more, or as many
     * as the anchor that leaves the least room does: it was sent no later than the server time answered by it plus the
     * least any packet came behind. The packets of a burst all come late, by several ticks.
     */
    public int mostUnsteady(int bound, long nanos, long answered) {
        return steady(nanos, answered) && !longFrames(nanos) ? bound : Math.max(bound + 1, room(nanos, answered));
    }

    /**
     * The ticks that the anchor with the least room leaves for this packet, whatever the delay did each way: 0 before the
     * client answered anything. After a hang of a second a whole window of packets comes at once, and they vouch for each
     * other ({@link #sure}); only the least that a packet came behind in the seconds before tells that all came late.
     */
    public int room(long nanos, long answered) {
        long least = Math.min(nanos - answered, Math.min(leastBehind, leastBehindBefore)) - SLACK_NANOS;
        int anchors = (int) Math.min(Math.max(0L, recorded - unanswered), WINDOW);
        long most = anchors == 0 ? 0L : Integer.MAX_VALUE;
        for (int back = 1; back <= anchors; back++) {
            most = Math.min(most, (nanos - least - answers[(int) ((recorded - back) % WINDOW)]) / TICK_NANOS - back);
        }
        return (int) Math.max(0L, most);
    }

    /**
     * Whether {@link #bound} holds whatever the delay did each way: {@link #sure}, and
     * {@link #STEADY} anchors came about as close behind the server as any packet of the last 8-16 seconds. How far
     * behind a packet comes is what it took down and up again: where the way up got faster just as the way down got
     * slower, this packet is no further behind than the anchors, and only the least there was tells that all of them
     * came late. Packets from before the client's first answer ({@link #answers()}) tell nothing.
     */
    boolean steady(long nanos, long answered) {
        long behind = nanos - answered;
        long most = Math.min(behind, Math.min(leastBehind, leastBehindBefore)) + SLACK_NANOS;
        int missing = STEADY;
        for (int back = (int) Math.min(Math.max(0L, recorded - unanswered), WINDOW); back >= 1 && missing > 0; back--) {
            int anchor = (int) ((recorded - back) % WINDOW);
            if (arrivals[anchor] - answers[anchor] <= most) {
                missing--;
            }
        }
        return missing == 0;
    }

    /**
     * The client sent a packet at {@code nanos} that shows a frame of its: a flying packet, or the answer to a transaction,
     * which it handles at the start of a frame. A frame runs every tick that is due, so a tick was not due yet in the last
     * frame before its own: its packet is late by no more than the time since. The frame after it tells how long the
     * frames are as well (measured, not proven).
     */
    public void frame(long nanos) {
        if (nanos - frame > SAME_FRAME_NANOS) {
            frameBefore = frame;
            if (recorded > 0) {
                int last = (int) ((recorded - 1) % WINDOW);
                late[last] = Math.min(late[last], nanos - arrivals[last]);
            }
        }
        frame = nanos;
    }

    /** The client has answered a transaction: how far behind packets come is known from here on. */
    public void answers() {
        unanswered = Math.min(unanswered, recorded);
    }

    /**
     * The clock of a flying packet arriving at {@code nanos} that would be recorded next: its arrival less a tick for
     * every packet recorded before it. Equal for packets sent a tick apart with the same delay; it grows by a tick for
     * every tick run without a packet, and moves with the delay.
     */
    public double clock(long nanos) {
        return recorded == 0 ? 0.0D : (double) (nanos - origin - TICK_NANOS * recorded);
    }

    /**
     * The latest skip clock ({@link TrackedPlayer}, {@link SkipClock}) that may still take a skipped tick before a packet
     * arriving at {@code nanos}, with the client's answers up to {@code answered}: infinite where no anchor holds
     * ({@link #sure}), as the clocks count from those.
     */
    public double allowance(long nanos, long answered) {
        return sure(nanos, answered) ? clock(nanos) + SLACK_NANOS : Double.POSITIVE_INFINITY;
    }

    /**
     * The client answered a teleport at {@code nanos}: before its first flying packet the only anchor there is, for
     * ticks it runs without one from the start and for a stall of its first packets.
     */
    public void answered(long nanos, long answered) {
        if (recorded == 0) {
            record(nanos, answered);
        }
    }

    /**
     * A flying packet arrived at {@code nanos}, its {@link #bound} taken: {@link #record} follows if it ends a tick of its
     * own.
     */
    public void arrive(long nanos, long answered) {
        allowed = allowance(nanos, answered);
        frames = longFrames(nanos);
        floorBefore = floor;
        counted = false;
    }

    /** A flying packet that ends a tick arrived at {@code nanos}; the client had answered up to {@code answered} by then. */
    public void record(long nanos, long answered) {
        if (recorded == 0) {
            origin = nanos;
        }
        counted = true;
        now = clock(nanos);
        frame(nanos);
        late[(int) (recorded % WINDOW)] = Math.min(nanos - frameBefore, WINDOW * TICK_NANOS);
        arrivals[(int) (recorded % WINDOW)] = nanos;
        answers[(int) (recorded % WINDOW)] = answered;
        if (recorded % SPAN == 0) {
            leastBehindBefore = leastBehind;
            leastBehind = Long.MAX_VALUE;
        }
        if (recorded >= unanswered) {
            leastBehind = Math.min(leastBehind, nanos - answered);
        }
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

    /** {@link #longFrames} of the packet that last {@link #arrive}d. */
    public boolean longFrames() {
        return frames;
    }

    /** {@link #allowance} of the packet that last {@link #arrive}d. */
    public double allowed() {
        return allowed;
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
