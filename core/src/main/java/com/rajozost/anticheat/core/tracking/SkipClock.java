package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.PlayerContext;

/**
 * The skipped ticks one line of evidence has already used, for a client that skips idle ticks. {@link
 * TickSpans#tickGap} says how many ticks a span may hold beyond its own, but one tick left out shows in the gaps of
 * up to {@link SkippedTicks#WINDOW} packets after it. A check that needs a span to hold several ticks (two blocks dug, a
 * break finished in fewer packets than it takes) takes them here, and each counts once: the same accounting as an
 * entity branch's skip clock ({@link SkippedTicks}). What no clock can pay for, the client did not have the ticks for.
 *
 * <p>Two bounds, both true for every client whose ticks follow its clock:
 * <ul>
 *   <li>against the window's anchors ({@link SkippedTicks#allowance}), once it is full and while one of them came in
 *       time: exact to a delay that falls by {@link SkippedTicks#SLACK_NANOS} at once;</li>
 *   <li>against the client's own clock, as TimerA's: every packet and every taken tick is 50 ms of the client's time,
 *       which starts no earlier than the last transaction it answered ({@link PlayerContext#clientClock}) and ends
 *       before the packet arrives, less the ticks one frame may catch up. Packets held back and sent in pairs raise the
 *       first bound with every pair, not this one.</li>
 * </ul>
 *
 * <p>{@link #settle} once per tick-ending flying packet, after the packet's ticks were taken. Everything is 0 for a
 * client that ends every tick with a flying packet. Network thread only, O(1), no allocation.
 */
public final class SkipClock {

    private static final double TICK = SkippedTicks.TICK_NANOS;
    /** A tick of the client's own clock: 0.1 % is left for its drift (TimerA's allowance). */
    private static final double OWN_TICK = TICK * 0.999D;
    /** Ten catch-up ticks of one frame and the fraction the timer carries over. */
    private static final double CATCH_UP = 11.0D * TICK;

    /** More ticks than any check asks for. */
    private static final double MANY = 1 << 16;

    /** Against the anchors: {@link SkippedTicks#clock} of the earliest one, a tick later for every tick taken since. */
    private double clock = Double.NEGATIVE_INFINITY;
    /** The earliest time (server nanos) the last counted tick can have run. */
    private double time = Double.NEGATIVE_INFINITY;

    /** In a tick listener: the most skipped ticks still left for the span the flying packet at {@code nanos} closed. */
    public int most(PlayerContext player, long nanos) {
        SkippedTicks ticks = player.spans().skippedTicks();
        boolean frames = ticks.longFrames();
        if (player.spans().tickGap() == 0 && ticks.anchored() && (!frames || player.spans().movedEveryTick())) {
            return 0;
        }
        return left(ticks, ticks.allowed() + more(frames), ticks.floorBefore(), nanos);
    }

    /** Between flying packets: the most skipped ticks still left before a packet at {@code nanos}. */
    public int mostAt(PlayerContext player, long nanos) {
        SkippedTicks ticks = player.spans().skippedTicks();
        boolean frames = ticks.longFrames(nanos);
        if (player.spans().tickGapAt(nanos) == 0 && ticks.anchored() && !frames) {
            return 0;
        }
        return left(ticks, ticks.allowance(nanos, player.latency().answeredNanos(nanos)) + more(frames),
                ticks.floor(), nanos);
    }

    /** In frames as long as a tick one may come that much later than the anchors' ({@link SkippedTicks#longFrames}). */
    private static double more(boolean longFrames) {
        return longFrames ? TICK : 0.0D;
    }

    private int left(SkippedTicks ticks, double allowance, double floor, long nanos) {
        // The span's own tick runs too.
        double own = Math.floor(((double) nanos + CATCH_UP - time) / OWN_TICK) - 1.0D;
        double most = MANY;
        if (allowance == Double.POSITIVE_INFINITY) {
            // Every anchor came late, so what was taken against them says nothing.
            clock = Double.NEGATIVE_INFINITY;
        } else if (ticks.anchored()) {
            most = Math.floor((allowance - Math.max(clock, floor)) / TICK);
        }
        // Else with few anchors yet, every one of them may have come late.
        return (int) Math.max(0.0D, Math.min(most, own));
    }

    /** {@code ticks} skipped ticks were needed (at most {@link #most}). */
    public void take(int ticks) {
        clock += ticks * TICK;
        time += ticks * OWN_TICK;
    }

    /**
     * No more than {@code ticks} of the skipped ticks taken here since this clock was a {@link #copy} of {@code from}
     * were needed.
     */
    public void giveBack(SkipClock from, int ticks) {
        clock = Math.min(clock, from.clock + ticks * TICK);
        time = Math.min(time, from.time + ticks * OWN_TICK);
    }

    public void copy(SkipClock from) {
        clock = from.clock;
        time = from.time;
    }

    /** After the tick-ending flying packet, in its tick listener. */
    public void settle(PlayerContext player) {
        SkippedTicks ticks = player.spans().skippedTicks();
        if (ticks.counted()) {
            clock = Math.max(Math.min(clock, ticks.now() + more(ticks.longFrames())), ticks.floor());
            time += OWN_TICK;
        }
        time = Math.max(time, player.clientClock());
    }
    /** As {@link #settle(PlayerContext)}, after one idle tick was used if {@code took}. */
    public void settle(PlayerContext player, boolean took) {
        if (took) {
            take(1);
        }
        settle(player);
    }
}
