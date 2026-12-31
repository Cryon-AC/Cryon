package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * TimerA: the client has run more ticks than its own time allows. {@code tickTime} advances a tick (less
 * {@link #DRIFT_ALLOWANCE}) per tick and is never below {@code clock}, the latest time the client's answers prove: a
 * client cannot bank time by lagging. Vanilla ({@code Minecraft.Timer}) runs no more than one tick per 50 ms of its own
 * clock, but after a stall it catches up at most 10 ticks in one frame, which first answers the queued transactions. So
 * the time the floor gave back may be spent by that frame's ticks when they would otherwise fail, and what is left then
 * lowers the frame's last tick to the clock the frame proved. A legitimate client's {@code tickTime} is never beyond the
 * tick's arrival; one further ahead than the margin fails and is not counted, so every extra tick fails once.
 *
 * <p>1.14+ also answers what arrives while the frame works on other packets (chunks, a new world), after it has counted
 * its ticks ({@link Protocols#handlesPacketsAsTheyCome}). There an answer proves a time up to {@link #worked} later than
 * the ticks have, and the next frame catches up from the earlier one. 1.7 answers in every tick: {@link TurnedFrames}.
 */
final class FastTicks {

    /** Ten catch-up ticks plus the fraction the vanilla timer carries over. */
    static final long CATCH_UP_NANOS = 550_000_000L;
    /** For so long after a join any packet can take the client {@link #WARM_UP_TICKS}: its code runs for the first time. */
    private static final long WARM_UP_NANOS = 10_000_000_000L;
    private static final int WARM_UP_TICKS = 2;
    /** {@code Minecraft.Timer} runs at most this many ticks in a frame. */
    static final int CATCH_UP_TICKS = 10;
    /** Share of each tick forgiven for client clock drift. */
    private static final double DRIFT_ALLOWANCE = 0.001D;
    /**
     * Share of the lowest recent round trip taken off the margin: a legitimate tick arrives at least one uplink after it
     * ran, and the clock lags it by at least one downlink. Half of the round trip is taken as certain.
     */
    private static final double RTT_SHARE = 0.5D;
    /**
     * Added to the margin for the server's read and write timestamps, and for a client that reads its clock for the
     * frame before it handles the packets: a pause in between lets them prove a later time than the ticks have.
     */
    private static final long TIMING_NOISE_NANOS = 3_000_000L;
    /** Excess (ms) at which a failed tick gets the full weight of 2. */
    static final double FULL_WEIGHT_AT_MS = 50.0D;

    private final SubCheck rule;
    private final TickLength length;
    final FrameLengths frames;

    private long tickTime;
    /** The transaction that the last tick's frame answered, and the ticks it ran before that one. */
    private long frame;
    private int frameTicks;
    /** The client's clock when it counted that frame's ticks, as far as it is proven, and what they may catch up. */
    private long frameClock;
    private long catchUp;
    /** For how long the frame may have worked on its packets after it counted its ticks, and how long those took. */
    private long worked;
    private long ticking;
    private long warmUntil;
    /** 1.7: the frames, which its answers do not show; null for any other. */
    private TurnedFrames turned;
    /** The last tick failed; see {@link TimerChecks#takeExcessTick}. */
    boolean excessTick;
    long excessTicks;
    long maxAhead = Long.MIN_VALUE;

    FastTicks(SubCheck rule, TickLength length) {
        this.rule = rule;
        this.length = length;
        this.frames = new FrameLengths(length);
    }

    /** Joining is a stall like any other: the first frame may catch up. */
    void start(int protocol, long clock, long answer) {
        turned = null;
        warmUntil = clock + WARM_UP_NANOS;
        if (Protocols.legacy(protocol)) {
            turned = new TurnedFrames();
            tickTime = TurnedFrames.UNKNOWN;
            catchUp = 0L;
            return;
        }
        tickTime = clock;
        catchUp = length.scaled(CATCH_UP_NANOS);
        long work = Protocols.handlesPacketsAsTheyCome(protocol) ? catchUp : 0L;
        frameBegins(clock, answer, work);
        catchUp += work; // it was due ten ticks when it began, and is due more for its work
    }

    /** A right click on an entity before the tick's flying packet. */
    void clicksEntity() {
        if (turned != null) {
            turned.clicksEntity();
        }
    }

    private void frameBegins(long clock, long answer, long work) {
        frame = answer;
        frameTicks = 0;
        frameClock = clock - work;
        worked = work;
        ticking = 0L;
    }

    /**
     * {@code gap}: the time since the last tick. {@code pause}: the longest the client can have worked on packets in it.
     * {@code room}: how late a tick can be because it waits for the next frame ({@link FrameLengths#floor}).
     */
    void onTick(PlayerContext player, long nanos, long gap, long pause, long clock, long lowestRtt, long room) {
        long cost = Math.round(length.shortest * (1.0D - DRIFT_ALLOWANCE));
        long next = turned != null ? Math.max(tickTime, turned.next(player, clock, length.shortest)) + cost
                : inFrame(player, gap, pause, clock, cost);
        CheckSettings s = rule.settings();
        // In ticks: a frame can run a tick up to a whole tick late, and the next frame the next one on time.
        long margin = Math.max(length.scaled(Math.round(s.margin * 1e6)), room)
                - Math.round(lowestRtt * RTT_SHARE) + TIMING_NOISE_NANOS;
        if (next - nanos > margin) {
            long use = Math.min(catchUp, next - clock);
            next -= use;
            catchUp -= use;
        }
        tickTime = next;
        long ahead = next - nanos;
        maxAhead = Math.max(maxAhead, ahead);
        if (!s.enabled) {
            return;
        }
        if (ahead > margin) {
            tickTime -= cost;
            excessTick = true;
            fail(player, (ahead - margin) / 1e6, String.format("tick %.0fms ahead of real time", ahead / 1e6));
        } else {
            rule.pass(s);
        }
    }

    /** 1.8+: the client's time after this tick, whose frame answered before it: {@code tickTime} for the next one. */
    private long inFrame(PlayerContext player, long gap, long pause, long clock, long cost) {
        long answer = player.latency().ackedSequence();
        long next = tickTime + cost;
        if (answer != frame || ++frameTicks >= CATCH_UP_TICKS) {
            // The frame that caught up is over. Ticks that did not need the grant (high ping) may have left tickTime
            // above the client's clock: down to the one that frame proved; the current tick is not one of its ticks.
            next -= Math.min(catchUp, Math.max(0L, next - frameClock - cost));
            catchUp = 0L;
            frameBegins(clock, answer, work(player, clock, gap, pause));
        } else {
            ticking += gap;
        }
        if (clock > next) {
            // Behind what its answers prove: the lost time is gone, but for this frame's catch-up ticks.
            long most = Protocols.newerThan18(player.protocol()) ? frames.longest() : length.scaled(CATCH_UP_NANOS);
            // Ten ticks a frame, and what came due while it worked is the next one's.
            catchUp = Math.min(most + Math.min(most, worked), catchUp + clock - next);
            next = clock;
        }
        return next;
    }

    /**
     * The longest the frame can have worked on its packets before this tick, its first: the tick came that much later
     * than due. If the last one was late as well (a frame with much to do), this one was due up to a tick sooner. A
     * 1.14+ frame only handles packets there, and only a chunk, a new world or a window is much work, but for the first
     * seconds of a game.
     */
    private long work(PlayerContext player, long clock, long gap, long pause) {
        boolean loads = player.hadToLoad(frame);
        if (!Protocols.handlesPacketsAsTheyCome(player.protocol()) || !loads && clock > warmUntil) {
            return 0L;
        }
        long late = Math.min(gap, pause) > length.scaled(FrameLengths.BUSY_NANOS)
                ? Math.min(length.shortest, worked + ticking) : 0L;
        long work = Math.min(pause, Math.max(0L, gap - length.shortest + late));
        return loads ? work : Math.min(work, WARM_UP_TICKS * length.shortest);
    }

    void fail(PlayerContext player, double magnitudeMs, String detail) {
        if (rule.settings().enabled) {
            excessTicks++;
            rule.failWeighted(player, 1.0D + Math.min(1.0D, magnitudeMs / FULL_WEIGHT_AT_MS), magnitudeMs, detail);
        }
    }
}
