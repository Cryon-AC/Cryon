package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.TickRate;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.TickGaps;

import java.util.function.Supplier;

/**
 * TimerA (client ticks faster than 20 per second), TimerB (slower) and TimerC (slightly faster over a long time) for
 * one player. Runs on the player's network
 * thread as a {@link PlayerContext.TickListener}, so it sees exactly one call per client tick: teleport answers are
 * not ticks and never reach it (client reference M1, M4). See {@code docs/checks/timer.md}.
 *
 * <h2>Client clock lower bound</h2>
 * The client answers a transaction no earlier than the server wrote it, and every flying packet that arrives after
 * that answer (same TCP stream) was produced after it. So {@code clock} = write time of the latest answered own
 * transaction is a lower bound on the client's time when the current tick ran, independent of how long the uplink
 * delayed or clumped the flying packets. Arrival time is an upper bound.
 *
 * <h2>TimerA</h2>
 * {@code tickTime} advances 50 ms (minus {@link #DRIFT_ALLOWANCE}) per tick and is never allowed below {@code clock}:
 * a client can not bank time by lagging, it can only be as far behind as its transactions show. The vanilla timer
 * (Minecraft.Timer) never runs more than one tick per 50 ms of its own clock, except that after a stall it catches up
 * at most 10 missed ticks in one frame; that frame starts by processing the queued transactions, so the floor is
 * raised at the first catch-up tick. The time the floor gave back (at most {@link #CATCH_UP_NANOS}) may be spent by
 * the catch-up ticks of that same frame when they would otherwise fail: the grant ends at the next answered
 * transaction (a later frame) or after {@link #CATCH_UP_TICKS} ticks, and what is left of it then lowers the frame's
 * last tick to the clock that frame proved, never below it (at the latest {@link #CATCH_UP_WINDOW_NANOS} after the
 * grant, down to the current {@code clock}). A legitimate client therefore never has
 * {@code tickTime} beyond its arrival time; each tick that is more than {@code margin} ms ahead fails and is then
 * not counted (one failure per extra tick).
 *
 * <h2>TimerB</h2>
 * {@code slowBalance} gains the progress of {@code clock} between two ticks and loses 50 ms per tick, plus a small
 * leak ({@link #SLOW_LEAK_NANOS}) for clock drift and ticks the vanilla timer really drops. A client that keeps
 * processing transactions while sending fewer ticks accumulates it. The time between two ticks counts at most
 * {@link #SLOW_CREDIT_NANOS}, so a gap without any tick (death screen, world loading, a frozen window) adds at most two
 * ticks' worth; low frame rates below ~7 fps are therefore judged leniently. Ticks held up on the way get the rest of
 * their gap back when they come in one read with their answers between them.
 *
 * <p>Answers waiting on the line (a downlink queue or stall, server lag) hold {@code clock} back: the balance falls by
 * what waits and rises again by exactly that when the queue empties, over however many ticks. {@code waiting} is the
 * most that can be: how much later than ever before on this connection the tick came after {@code clock}. The balance's
 * floor lies that much deeper, so only what the client really lost can take it above zero. The balance starts at its
 * floor, and the check judges its lowest value over the last {@link #SLOW_WINDOW_NANOS}: a jump of the clock that the
 * ticks run meanwhile cancel in the same moment is not a slow client. The balance holds until the next tick: after a
 * gap longer than the window the value from before it still counts, as the ticks that catch up come right behind the
 * first. Outside the freeze allowance's lifetime the margin is cut to {@link #CALM_MARGIN_SHARE} of the setting.
 *
 * <p>Long freezes: a frame more than 1 s after the previous one makes {@code Minecraft.Timer.updateTimer} skip its
 * clock sync bookkeeping, so the next sync measures a ratio across the freeze and pulls {@code timeSyncAdjustment}
 * down by up to 20%; it recovers by a fifth per second. The client then legitimately runs slow, losing in total
 * {@code 1 - ratio} seconds, under 1 s (client reference M6). Each tick gap over {@link #FREEZE_GAP_NANOS} therefore
 * grants {@link #FREEZE_ALLOWANCE_NANOS} that absorbs positive TimerB balance for
 * {@link #FREEZE_ALLOWANCE_TTL_NANOS}, spent only by ticks less than {@link #DIP_TICK_GAP_NANOS} apart, and per tick
 * at most {@link #DIP_RATE_FACTOR} times what a client slowed by the modelled dip loses (the dip starts at 20% per
 * freeze and fades by a fifth per second), so a slow timer right after a freeze is not hidden by the whole second.
 *
 * <h2>TimerC</h2>
 * TimerA must wait until the extra ticks are ahead of the arrival time, about half a round trip plus its margin. The
 * lowest arrival offset against a 20 per second schedule shows the drift much sooner, because the uplink delay floor
 * is steady; see {@link #skew}. Measures what TimerA has not caught yet: ticks TimerA failed are not counted.
 *
 * <h2>1.21.2+ through ViaVersion</h2>
 * Judged only when each tick ends with a flying packet ({@code PlayerContext.clientTickEnd}). ViaVersion sends it for
 * a tick that sent no movement, and a teleport answer counts as that tick's movement: the tick after an answer may
 * have no flying packet of its own (a teleport to the last sent position). Each answer therefore gives TimerB back one
 * tick. The same for each flying packet ViaVersion writes before a 1.21+ use-item packet
 * ({@code PlayerContext.clientUseRotation}), which is not counted as a tick, unless the span's movement shows that
 * every tick sent a packet of its own. See {@code docs/checks/timer.md}.
 *
 * <h2>Clients that skip idle ticks (1.9-1.21.1 through ViaVersion)</h2>
 * A tick that neither moved past the move threshold, turned nor changed onGround sends nothing (and a 1.21.2+ client
 * the same without the tick end). The same engine judges them, as a version branch: a skipped tick only makes the
 * client look slower, so TimerA (clamped to {@code clock}: idle time is never banked beyond one catch-up frame, as
 * after any stall) and TimerC (a skipped tick only raises the offset) need
 * nothing else. TimerB judges only ticks that the client's own motion proves came right after the previous packet
 * ({@link TickGaps#adjacentInFreeFall}: a fall, proven free by the two moves before it, since a hover in flight or a
 * 1.13+ sink in water moves less than the threshold and may skip ticks; {@code PlayerContext.movedEveryTick}: a move
 * no tick after a skipped one can make). Any other tick keeps the balance and moves its clock up to the present, so time
 * the client spent idle never counts as missing ticks and a slow walk adds up across the stops in between.
 * The status-only packets a translator writes for skipped ticks ({@code PlayerContext.tickStatusOnly}: ViaVersion on a
 * proxy, or with {@code nms-player-ticking: false}, on its own 50 ms clock) are not the client's ticks and are left out.
 *
 * <h2>1.9+ clients</h2>
 * From 1.12.2 the client's timer has no clock sync, so nothing slows it after a freeze: no freeze allowance, and
 * {@link #NO_DIP_MARGIN_SHARE} of the margin where a 1.8.9 client gets all of it. The gaps between the client's answers
 * bound its longest frame ({@link #longestFrame}) and with it TimerA's catch-up time, since silence alone may be idling.
 * The server ticks the player for every flying packet, so one that is no tick of the client and that neither the client
 * nor its translator sends ({@link #onIdlePacket}, {@link #onUseRotation}) is an extra tick for TimerA.
 *
 * <h2>Modern servers</h2>
 * A 1.21.2+ client's own {@code CLIENT_TICK_END} is read there, so every tick is seen, a teleport answer is never one,
 * and nothing is given back for it. Ticks are as long as the server's {@code /tick} makes them ({@link TickRate}): TimerA
 * and TimerC count the shortest length the client may run, TimerB the longest, and a change starts all three again as
 * a join does. The server ticks no player for a packet, so no packet but a tick counts for TimerA.
 */
public final class TimerChecks implements PlayerContext.TickListener, PlayerContext.TeleportAnswerListener,
        PlayerContext.TransactionListener, PlayerContext.UseRotationListener, PlayerContext.IdlePacketListener,
        PlayerContext.ItemUseListener {

    static final long TICK_NANOS = 50_000_000L;
    /** Ten catch-up ticks plus the fraction the vanilla timer carries over. */
    static final long CATCH_UP_NANOS = 550_000_000L;
    /**
     * How long one grant of time given back by the floor may be spent by catch-up ticks, counted from that grant, not
     * from the latest one: jitter grants small shortfalls every few ticks, and before (2026-12-04) they added up to
     * 550 ms that a timer could spend at any moment. 2 s fails a legit 8 fps client in the simulator, 3 s does not.
     */
    static final long CATCH_UP_WINDOW_NANOS = 4_000_000_000L;
    /** Share of each tick forgiven for client clock drift (TimerA). */
    static final double DRIFT_ALLOWANCE = 0.001D;
    /**
     * Share of the lowest recent transaction round trip subtracted from the TimerA margin. A legitimate tick arrives at
     * least one uplink delay after it ran, and the clock bound lags it by at least one downlink delay, so a
     * legitimate client stays a round trip behind; half of the lowest one is taken as certain. The lowest round trip
     * starts at 0 and only rises by {@link #MIN_RTT_RISE_NANOS}: right after join the downlink is full of chunks and
     * the first round trips are seconds long while the uplink is fast, so they say nothing about the uplink.
     */
    static final double RTT_SHARE = 0.5D;
    /**
     * Added to the TimerA margin for timestamp noise. At 20 fps or less a frame runs its ticks right after answering
     * the transactions, and the frame's later ticks come up to 49.95 ms minus one round trip ahead of their arrival:
     * on a LAN that is within a fraction of a millisecond of the margin, and the server's read and write timestamps
     * are not that exact (the live test's 10 fps bot on localhost failed by 0.04 and 0.06 ms). The client reads its clock
     * for the frame before it handles the packets: a pause in between lets them prove a later time than the ticks have
     * (its 20 fps bot on a loaded machine failed by 0.29 ms over 1 ms).
     */
    static final long TIMING_NOISE_NANOS = 3_000_000L;
    /** How fast the lowest round trip is allowed to rise again per tick (2 ms per second). */
    static final long MIN_RTT_RISE_NANOS = 100_000L;
    /** Most time credited to TimerB between two ticks. */
    static final long SLOW_CREDIT_NANOS = 150_000_000L;
    /** TimerB balance removed per tick: tolerates a client up to 1% slow. */
    static final long SLOW_LEAK_NANOS = 500_000L;
    /**
     * Lowest slow balance on a line without a queue (see {@code slowFloor()}). A frame of a client at 5 to 7 fps moves
     * the balance by 150 ms: with a floor of 100 ms it failed the calm margin.
     */
    static final long SLOW_FLOOR_NANOS = -150_000_000L;
    /** Tick gap (arrival time) treated as a possible client freeze over 1 s; lower than 1 s for uplink jitter. */
    static final long FREEZE_GAP_NANOS = 800_000_000L;
    /** Upper bound of the time a vanilla client loses to timeSyncAdjustment after one freeze. */
    static final long FREEZE_ALLOWANCE_NANOS = 1_000_000_000L;
    static final long MAX_FREEZE_ALLOWANCE_NANOS = 2_000_000_000L;
    /**
     * Only ticks closer together than this spend the allowance: the vanilla dip is at most 20% slow (ticks about
     * 62 ms apart), while a client ticking every half second or slower is a slow timer, not a dip.
     */
    static final long DIP_TICK_GAP_NANOS = 500_000_000L;
    /** Share of the way to zero one clock sync across a freeze moves timeSyncAdjustment (and back, per second). */
    static final double DIP_STEP = 0.2D;
    /** Highest slowdown share the dip model grants (many freezes in a row). */
    static final double DIP_MAX = 0.9D;
    /** The allowance may absorb up to this many times what the modelled dip loses per tick (jitter, sync timing). */
    static final double DIP_RATE_FACTOR = 2.0D;
    /**
     * Share of the TimerB margin used while no freeze allowance is active: without a recent freeze, a legitimate
     * client's balance stays well below it (simulator and corpus), so a slow timer is reported sooner. 30 ms by
     * default (was a third, 100 ms, until 2026-12-04): 0 failures on all 295 traces down to 30 ms and in the
     * simulator down to 15 ms.
     */
    static final double CALM_MARGIN_SHARE = 0.1D;
    /**
     * The same while a gap is that recent, and always for a client that skips idle ticks (it is judged in stretches, and
     * each may start late by the frame its tick ran in), if its timer does not dip ({@link Protocols#steadyTimer}):
     * 100 ms by default. The largest balance of a legitimate one over 38,400 simulated sessions of 200 s was 93 ms (up to
     * 300 ms ping with 200 ms of jitter, freezes, stalls, teleports, uses, 5 to 240 fps).
     */
    static final double NO_DIP_MARGIN_SHARE = 1.0D / 3.0D;
    /** The adjustment recovers 20% per second; after 30 s less than 0.2% of the dip is left. */
    static final long FREEZE_ALLOWANCE_TTL_NANOS = 30_000_000_000L;
    /**
     * TimerB judges the lowest balance over this much arrival time. A legitimate spike (the clock jumps, and the ticks
     * the client ran meanwhile arrive in the same moment) is gone within it; a slow client stays up.
     */
    static final long SLOW_WINDOW_NANOS = 150_000_000L;
    /**
     * Most ticks after the answers that proved a grant that may still spend it: Minecraft.Timer runs at most 10 ticks
     * per frame, and the frame that catches up starts by answering the queued transactions.
     */
    static final int CATCH_UP_TICKS = 10;
    /** TimerC: the current offset (and round trip) floor is the lowest over this much arrival time. */
    static final long SKEW_WINDOW_NANOS = 3_000_000_000L;
    /**
     * TimerC: the epoch's anchor is the floor over its first this-much, and later follows every rise of the floor
     * over this much: long enough that the lowest sample is near the true floor even at high jitter.
     */
    static final long SKEW_ANCHOR_NANOS = 8_000_000_000L;
    /**
     * TimerC: a tick gap (arrival) that may hide lost ticks (a frame over 500 ms loses ticks in Minecraft.Timer, a
     * frame over 1 s all of them) starts a new epoch, so the offset step the lost ticks cause is forgiven.
     */
    static final long SKEW_BREAK_GAP_NANOS = 400_000_000L;
    /**
     * TimerC: share of the uplink spread (average offset above the floor) added to the margin, at most
     * {@link #SKEW_SPREAD_CAP_NANOS}. The lowest of a few seconds of samples is further above the true floor the more
     * the uplink jitters; a client adding jitter on purpose buys at most the cap.
     */
    static final double SKEW_SPREAD_SHARE = 0.3D;
    static final long SKEW_SPREAD_CAP_NANOS = 60_000_000L;
    /** TimerC: ticks the spread average spans (10 s). */
    private static final int SKEW_SPREAD_TICKS = 200;
    /**
     * TimerC: a transaction answer this close before the next tick may have come in the frame that ran that tick (a
     * 1.8.9 client answers at the start of a frame, before the frame's ticks; a 1.7 client answers inside the tick)
     * and says nothing about the frame interval.
     */
    static final long SAME_FRAME_NANOS = 15_000_000L;
    /** TimerC: the frame interval is at most the shortest of this many latest answer-to-tick gaps. */
    private static final int FRAME_GAPS = 32;
    /**
     * TimerC: no answer-to-tick gap for this long without a stall (and at least {@link #TICK_FRAME_SAMPLES} answers):
     * every frame runs a tick (20 fps or less), or the frames are phase-locked to the server's ticks so the answers
     * keep landing in tick frames. Either way the room is a whole tick. It is also how late the room can be.
     */
    static final long TICK_FRAME_NANOS = 2_000_000_000L;
    private static final int TICK_FRAME_SAMPLES = 10;
    /** TimerA: how much later than its interval a frame may come ({@link #phaseRoom} takes the shortest one seen). */
    private static final long FRAME_JITTER_NANOS = 10_000_000L;
    private static final int WINDOW_SIZE = 256;
    /** Catch-up grants kept apart; more within one window merge into the newest. */
    private static final int GRANTS = 32;
    /**
     * 1.9+: ViaVersion's idle filler comes when no flying packet came for its 50 ms, counted from at most this long ago
     * ({@code MovementTracker}: 20 packets behind).
     */
    static final long FILLER_LIMIT_NANOS = 1_000_000_000L;
    /** How far the filler's count may run ahead of its arrival: the steps of the clocks ({@code currentTimeMillis}). */
    static final long FILLER_SLACK_NANOS = 50_000_000L;
    /**
     * 1.17+: use rotations ({@code PlayerContext.clientUseRotation}) are extra player ticks on the server, one per right
     * click of a hand: at most 50 per second over {@link #USE_BANK_NANOS} (drag clicking).
     */
    static final long USE_COST_NANOS = 20_000_000L;
    static final long USE_BANK_NANOS = 1_000_000_000L;
    /** Use rotations while the client certainly uses an item already: a use of each hand may still have been its start. */
    private static final int USES_AT_START = 2;
    /** Answers looked back for the frame that catches up ({@link #longestFrame}). */
    private static final int ANSWERS = 64;
    /** A frame this many server ticks long is remembered on its own: its answers may not fit in {@link #ANSWERS}. */
    private static final long LONG_FRAME_TICKS = 20;
    /**
     * Answers this close together share a place in {@link #ANSWERS}, which so hold a second of them however many a frame
     * answers: every knockback has two transactions of its own, and {@code /tick rate} makes a modern server tick, and
     * ask, far more than 20 times a second.
     */
    private static final long SAME_ANSWERS_NANOS = 16_000_000L;
    /** Excess (ms) at which a failed tick gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT_MS = 50.0D;

    private static final long TICK_COST_A = Math.round(TICK_NANOS * (1.0D - DRIFT_ALLOWANCE));

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    /** The shortest and longest tick the client may run ({@link TickRate}): 50 ms unless a modern server's /tick. */
    private long tickShort = TICK_NANOS;
    private long tickLong = TICK_NANOS;
    /** {@link #tickShort} less the drift allowance: what a tick costs TimerA and TimerC. */
    private long tickCost = TICK_COST_A;
    private int seenRateChanges;
    /** A modern server's client whose timer no freeze slows down: TimerC averages its jitter from the first tick on. */
    private boolean steady;
    /** Ticks in {@link #skewSpread} of a steady client, up to {@link #SKEW_SPREAD_TICKS}. */
    private int spreadTicks;

    private boolean started;
    private long tickTime;
    /** Sum of the unspent grants below. */
    private long catchUpNanos;
    /** Unspent catch-up grants (ring, oldest first), each usable for {@link #CATCH_UP_WINDOW_NANOS}. */
    private final long[] grantAt = new long[GRANTS];
    private final long[] grantLeft = new long[GRANTS];
    private int grantHead;
    private int grantLength;
    /** Answered-transaction count when the live grants were made, and ticks run since then. */
    private long grantSequence;
    private int ticksSinceGrant;
    /** The clock that frame proved. */
    private long grantClock;
    private long minRttNanos;
    private long lastClock;
    /** {@code PlayerContext.stillUseRotations} already given back to TimerB. */
    private long seenUseTicks;
    private long slowBalance;
    /** The least a tick arrived behind the client's clock on this connection: the line without a queue. */
    private long lowestLag;
    /**
     * How much more than {@link #lowestLag} the last tick was behind: the most that answers waiting on the line took
     * from {@code slowBalance}, and what it gets back when they come.
     */
    private long waiting;
    /** Time before the last read's first tick that was over the credit and may still prove to be an uplink stall. */
    private long uncredited;
    /** The part of {@code waiting} that came with the last tick: it may have been late itself, not only the answers. */
    private long late;
    /** Sliding minimum of {@code slowBalance} over {@link #SLOW_WINDOW_NANOS} (monotonic queue, ring buffer). */
    private final long[] windowNanos = new long[WINDOW_SIZE];
    private final long[] windowValues = new long[WINDOW_SIZE];
    private int windowHead;
    private int windowLength;
    private long lastTickNanos;
    private long freezeAllowance;
    private long freezeAllowanceUntil;
    /** Largest share the vanilla timer may run slow by after the freezes seen, as of {@link #dipAt}. */
    private double dip;
    private long dipAt;

    /** TimerC: ticks counted (TimerA's extra ticks excluded), epoch anchor and carried lead. */
    private long skewTicks;
    private long skewEpochStart;
    private long skewAnchorOffset;
    private long skewAnchorRtt;
    private long skewCarried;
    private long skewLead;
    private long skewSpread;
    /**
     * TimerC continuous anchors: like the epoch's, but never reset at a tick gap (see {@link #skew}). Set when the
     * first epoch's anchor is complete; {@code skewCaught} is what the failures counted as caught.
     */
    private boolean skewContinuous;
    private long contAnchorOffset;
    private long contAnchorRtt;
    private long skewCaught;
    /** Arrival time of the latest tick gap over {@link #SKEW_BREAK_GAP_NANOS}. */
    private long skewGapAt;
    private long seenAckNanos;
    /** TimerC: arrival of the newest answer when the previous tick was judged, and the ticks since that judgment. */
    private long skewAnswerNanos;
    private long skewUnjudged;
    /** Latest answer-to-tick gaps over {@link #SAME_FRAME_NANOS} (ring) and the answers in tick frames since. */
    private final long[] frameGaps = new long[FRAME_GAPS];
    private int frameGapCount;
    private int frameGapNext;
    /** Start of the current run of answers right before a tick, and its length. */
    private long tickFrameSince;
    private int tickFrameSamples;
    /** TimerC: how far the frame phase can move now ({@link #phaseRoom}), and its highest over 8 s (negated). */
    private long frameRoom = TICK_NANOS;
    private final MinWindow frameRooms = new MinWindow(SKEW_ANCHOR_NANOS);
    /** Highest room over the time the continuous and the epoch's anchor came from, and until when it still rises. */
    private long contRoom;
    private long contRoomUntil;
    private long epochRoom;
    private long epochRoomUntil;
    private long maxSkewLeadNanos = Long.MIN_VALUE;
    private final MinWindow skewOffsets = new MinWindow(SKEW_WINDOW_NANOS);
    private final MinWindow skewRtts = new MinWindow(SKEW_WINDOW_NANOS);
    private final MinWindow skewOffsetsLong = new MinWindow(SKEW_ANCHOR_NANOS);
    private final MinWindow skewRttsLong = new MinWindow(SKEW_ANCHOR_NANOS);

    /** Whether a tick of a client that skips idle ticks certainly came right after the previous one (TimerB). */
    private final TickGaps gaps = new TickGaps();
    private long gapAnswers;
    private int gapRespawns;
    /** 1.9+: how much later than the clock it proves a tick arrives, lowest over 8 s (TimerB). */
    private final MinWindow lags = new MinWindow(SKEW_ANCHOR_NANOS);

    /** Arrival gap before each of the last answers, as a bound of the frame it may have ended (ring). */
    private final long[] frames = new long[ANSWERS];
    private long answers;
    private long answerNanos;
    private long answerRtt;
    /** When the first answer of the newest place in {@link #frames} came ({@link #SAME_ANSWERS_NANOS}). */
    private long placeNanos;
    /** The latest gap over {@link #LONG_FRAME_TICKS}, and the answer after it. */
    private long longFrame;
    private long longFrameAnswer;

    /** When ViaVersion's idle filler may come next, as far as this server saw the flying packets. */
    private long fillerNext;
    private boolean fillerCounted;
    /** Schedule of the use rotations, {@link #USE_COST_NANOS} each. */
    private long useTime = Long.MIN_VALUE;
    private boolean using;
    private long usingSince;
    private int usesWhileUsing;

    private final SubCheck[] checks = SubCheck.of(CheckType.TIMER_A, CheckType.TIMER_B, CheckType.TIMER_C);
    private long evaluatedTicks;
    private long maxAheadNanos = Long.MIN_VALUE;
    private long maxSlowNanos = Long.MIN_VALUE;
    /** The last tick failed TimerA (one tick more than real time allows); see {@link #takeExcessTick()}. */
    private boolean excessTick;
    private long excessTicks;

    public TimerChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onTeleportAnswer(PlayerContext player, long nanos, boolean judged, boolean matched, float yaw,
                                 float pitch, float expectedYaw, float expectedPitch, int relativeFlags) {
        if (player.skipsTicks()) {
            flyingSeen(player.latency());
        } else if (player.tickEndReported() && player.serverProtocol() == Protocols.V1_8) {
            slowBalance = Math.max(slowFloor(), slowBalance - TICK_NANOS);
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean skips = player.skipsTicks();
        boolean via = Protocols.newerThan18(player.protocol());
        excessTick = false;
        if (skips) {
            flyingSeen(player.latency());
        }
        boolean reset = player.teleportAnswers() != gapAnswers || player.respawns() != gapRespawns;
        gapAnswers = player.teleportAnswers();
        gapRespawns = player.respawns();
        gaps.onTick(skips, player.protocol(), player.self(), 0, reset);
        long uses = player.stillUseRotations();
        if (uses != seenUseTicks) {
            if (!skips && !player.movedEveryTick()) {
                slowBalance = Math.max(slowFloor(), slowBalance - (uses - seenUseTicks) * TICK_NANOS);
            }
            seenUseTicks = uses;
        }
        TickRate rate = player.tickRate();
        if (rate != null && rate.changes() != seenRateChanges) {
            seenRateChanges = rate.changes();
            restart(rate.shortest(), rate.longest());
        }
        long gap = nanos - lastTickNanos;
        lastTickNanos = nanos;
        LatencyTracker latency = player.latency();
        if (latency.ackedSequence() == 0) {
            // No answered transaction yet: no lower bound on the client's clock.
            return;
        }
        long ack = latency.lastAckNanos();
        if (ack != seenAckNanos) {
            frameSample(nanos, nanos - ack, gap);
            seenAckNanos = ack;
        }
        long clock = ack - latency.lastRttNanos();
        long rtt = latency.lastRttNanos();
        minRttNanos = rtt < minRttNanos ? rtt : Math.min(rtt, minRttNanos + MIN_RTT_RISE_NANOS);
        if (!started) {
            started = true;
            steady = player.serverProtocol() != Protocols.V1_8 && Protocols.steadyTimer(player.protocol());
            tickTime = clock;
            lastClock = clock;
            lowestLag = nanos - clock;
            slowBalance = slowFloor();
            // Joining is a stall like any other; the first frame may catch up, and the freeze may slow the timer.
            grant(nanos, ticks(CATCH_UP_NANOS));
            grantSequence = latency.ackedSequence();
            grantClock = clock;
            grantFreezeAllowance(player, nanos);
            skewEpoch(nanos);
            return;
        }
        evaluatedTicks++;
        CheckConfig cfg = config.get();
        if (via) {
            lags.add(nanos, nanos - clock);
        }
        long returned = Math.min(late, Math.max(0L, waiting - Math.max(0L, nanos - clock - lowestLag)));
        if (gap + returned > FREEZE_GAP_NANOS) {
            grantFreezeAllowance(player, nanos);
        }
        fast(player, cfg, nanos, clock, latency.ackedSequence());
        slow(player, cfg, nanos, gap, returned, clock);
        skew(player, cfg, nanos, gap, rtt, ack);
    }

    /**
     * TimerC. {@code offset} = arrival time minus the tick's place in a 20 per second schedule (50 ms less the drift
     * allowance per tick). For a client keeping real time it is its start time plus the uplink delay plus how late
     * the frame ran the tick: all non-negative extras, so its floor over 3 s is flat, and lost ticks only raise it.
     * A timer client's floor falls by its speed-up times the elapsed time. The lead is the fall of the floor since
     * the anchor (the floor over the first 3 s), minus how much the round trip floor fell meanwhile (a shorter uplink
     * lowers both). Ticks TimerA already failed are not counted.
     *
     * <p>Two anchors are kept and the larger lead counts. The epoch's anchor starts again after every tick gap that
     * may hide lost ticks (what the epoch proved, never below 0, is carried). The continuous anchor is never reset:
     * lost ticks and the timer dip after a freeze only raise the offset, so keeping the anchor across a gap can only
     * lower the lead, and it follows every rise of the 8 s floor like the epoch's. Without it a client that left a
     * gap over 400 ms every 3 s (a short Blink, a stalled frame) was never judged by TimerC at all.
     *
     * <p>Frame phase: a client at a steady frame rate (an FPS cap, {@code Display.sync} when tabbed out) runs every
     * tick the same time late, by up to one frame interval (at most a tick). The floor carries that phase, and a
     * late frame can move it (a frame two intervals late restarts the schedule; a slightly late one runs an extra
     * tick on time). A fall of the phase looks like a timer of up to the phase room, once. So each anchor's lead
     * forgives the highest room ({@link #phaseRoom}) measured over the time its floor came from, beyond the
     * configured margin: 30 ms at 20 fps or less (and for 1.7 clients, which answer inside the tick), nothing at
     * 60 fps or more. A timer gains that much once on the continuous anchor; an epoch carries its lead after the
     * allowance, since a legitimate phase can move again after every gap.
     *
     * <p>Pairing: the lead is judged only at a tick with a new answer, from the floor of the ticks before it against
     * the round trip of that answer. TCP keeps the order, so the answer was sent after those ticks. When a congested
     * uplink clears at once, the ticks and answers queued behind it arrive together and both floors fall in send
     * order; a tick judged against the answer before it was up to a tick ahead of the round trip's fall (uplink 150
     * to 1000 ms slower for 15 s, then clear: up to 5 false failures in 5 x 3 min at 150 ms).
     */
    private void skew(PlayerContext player, CheckConfig cfg, long nanos, long gap, long rtt, long ack) {
        if (excessTick) {
            return;
        }
        skewTicks++;
        if (gap > ticks(SKEW_BREAK_GAP_NANOS)) {
            skewEpoch(nanos);
            skewGapAt = nanos;
        }
        long offset = nanos - skewTicks * tickCost;
        skewUnjudged++;
        boolean answered = ack != skewAnswerNanos;
        skewAnswerNanos = ack;
        long priorFloor = skewOffsets.isEmpty() ? Long.MAX_VALUE : skewOffsets.min(nanos);
        skewOffsets.add(nanos, offset);
        skewRtts.add(nanos, rtt);
        skewOffsetsLong.add(nanos, offset);
        skewRttsLong.add(nanos, rtt);
        // An anchor takes the highest room over the time its floor came from, and the room lags by up to 2 s.
        if (nanos <= epochRoomUntil) {
            epochRoom = Math.max(epochRoom, frameRoom);
        }
        if (nanos <= contRoomUntil) {
            contRoom = Math.max(contRoom, frameRoom);
        }
        long window = ticks(SKEW_WINDOW_NANOS);
        boolean anchoring = nanos - skewEpochStart < window;
        if (anchoring) {
            skewAnchorOffset = Math.min(skewAnchorOffset, offset);
            skewAnchorRtt = Math.min(skewAnchorRtt, rtt);
        }
        if (!skewContinuous) {
            // The first epoch hands its anchor over once it is complete (a tick that opens an epoch never fails
            // TimerA, so it is set by then; checked anyway, an unset anchor must never become the continuous one).
            if (anchoring || skewAnchorOffset == Long.MAX_VALUE) {
                return;
            }
            skewContinuous = true;
            contAnchorOffset = skewAnchorOffset;
            contAnchorRtt = skewAnchorRtt;
            contRoom = epochRoom;
            contRoomUntil = epochRoomUntil;
        }
        long floor = skewOffsets.min(nanos);
        long rttFloor = skewRtts.min(nanos);
        long longFloor = skewOffsetsLong.min(nanos);
        long longRttFloor = skewRttsLong.min(nanos);
        if (!anchoring) {
            // Not in the 3 s after a gap: the clump a stalled uplink delivers there is not jitter.
            // A steady client's first seconds are not slowed by the join's freeze, which gives a 1.8 client room until
            // the average has settled: there it is the plain average from the first tick on.
            skewSpread += (offset - floor - skewSpread)
                    / (steady && spreadTicks < SKEW_SPREAD_TICKS ? ++spreadTicks : SKEW_SPREAD_TICKS);
        }
        // The anchors follow every rise of the long floor: a client that kept real time banks neither the drift
        // allowance nor a legitimate slow phase (the timer dip after a freeze, lost ticks) against a later timer.
        // Over 8 s a rise is real, not one lucky window. A long gap empties the windows, so the continuous anchor
        // rises only once 3 s of ticks after the latest gap are in them (the epoch's anchor rule).
        if (nanos - skewGapAt >= window && longFloor > contAnchorOffset) {
            contAnchorOffset = longFloor;
            contRoom = -frameRooms.min(nanos);
            contRoomUntil = nanos + TICK_FRAME_NANOS;
        }
        if (nanos - skewGapAt >= window) {
            contAnchorRtt = Math.max(contAnchorRtt, longRttFloor);
        }
        // Cap with this tick's floor: the newest answer was sent before this tick, so a fall of the uplink lowers the
        // offsets at least as far as the round trip, and only a round trip that fell alone is cut.
        contAnchorRtt = rttDropAnchor(contAnchorRtt, rttFloor, contAnchorOffset - floor - skewCaught);
        if (!anchoring) {
            if (longFloor > skewAnchorOffset) {
                skewAnchorOffset = longFloor;
                epochRoom = -frameRooms.min(nanos);
                epochRoomUntil = nanos + TICK_FRAME_NANOS;
            }
            skewAnchorRtt = Math.max(skewAnchorRtt, longRttFloor);
            skewAnchorRtt = rttDropAnchor(skewAnchorRtt, rttFloor, skewAnchorOffset - floor);
        }
        if (!answered) {
            return;
        }
        long covered = skewUnjudged;
        skewUnjudged = 0;
        // Judge the ticks before this one against the round trip of the newest answer, which was sent after them.
        CheckSettings s = cfg.get(CheckType.TIMER_C);
        long base = Math.round(s.margin * 1e6);
        long lead = contAnchorOffset - priorFloor - skewCaught - Math.max(0L, contAnchorRtt - rttFloor)
                - Math.max(0L, contRoom - base);
        if (!anchoring) {
            lead = Math.max(lead, skewCarried + skewAnchorOffset - priorFloor
                    - Math.max(0L, skewAnchorRtt - rttFloor) - Math.max(0L, epochRoom - base));
        }
        skewLead = lead;
        maxSkewLeadNanos = Math.max(maxSkewLeadNanos, skewLead);
        if (!s.enabled) {
            return;
        }
        long marginNanos = base + spreadAllowance();
        // The buffer decays per tick, as when every tick was judged: the ticks since the last judgment passed with
        // this one (at 4 fps one tick in five has a new answer). A failure still counts once per judgment.
        checks[2].pass(s, covered - 1);
        if (skewLead > marginNanos) {
            // Count the extra tick as caught on both anchors, so every extra tick fails once.
            skewCarried -= tickCost;
            skewCaught += tickCost;
            skewLead -= tickCost;
            judge(player, s, 2, (lead - marginNanos) / 1e6, String.format(
                    "ticks %.0fms ahead of schedule over %.0fs", lead / 1e6, (nanos - skewEpochStart) / 1e9));
        } else {
            decay(s, 2);
        }
    }

    /**
     * TimerC: an anchor's round trip, lowered so that the round trip's fall since the anchor is forgiven only as far as
     * the offsets fell too (plus the uplink spread's share, as for the margin: the two floors are minima of different
     * samples). A shorter uplink lowers both by the same amount; a shorter downlink (or answers no longer held back)
     * lowers only the round trip and moves no tick earlier. Without the cap such a fall stayed forgivable for the rest
     * of the session, and a timer started afterwards spent it unseen (a downlink 300 ms slower for 15 s, then a 1%
     * timer at 150 ms: no TimerC failure at all, first alert by TimerA after 21 s). The lowered round trip is kept, so
     * the surplus is not banked for a later fall of the offsets either.
     */
    private long rttDropAnchor(long anchorRtt, long rttFloor, long offsetFall) {
        long room = Math.max(0L, offsetFall) + spreadAllowance();
        return anchorRtt - rttFloor > room ? rttFloor + room : anchorRtt;
    }

    /** TimerC: what the uplink spread adds to the margin (see {@link #SKEW_SPREAD_SHARE}). */
    private long spreadAllowance() {
        return Math.min(SKEW_SPREAD_CAP_NANOS, Math.round(skewSpread * SKEW_SPREAD_SHARE));
    }

    /**
     * TimerC: the first tick after a new answer, {@code frameGap} after it. An answer from a frame that ran no tick
     * is at least one frame interval older than the next tick. An answer right before a tick that came in a clump
     * (ticks held by the network arrive together with the answers) says nothing about the frames.
     */
    private void frameSample(long nanos, long frameGap, long tickGap) {
        if (frameGap > SAME_FRAME_NANOS) {
            frameGaps[frameGapNext] = frameGap;
            frameGapNext = (frameGapNext + 1) % FRAME_GAPS;
            frameGapCount = Math.min(FRAME_GAPS, frameGapCount + 1);
            tickFrameSince = nanos;
            tickFrameSamples = 0;
        } else if (tickGap < SAME_FRAME_NANOS) {
            return;
        } else if (tickGap > SKEW_BREAK_GAP_NANOS) {
            // A stall: the run has to show itself again after it.
            tickFrameSince = nanos;
            tickFrameSamples = 0;
        } else if (tickFrameSamples < TICK_FRAME_SAMPLES) {
            tickFrameSamples++;
        } else if (nanos - tickFrameSince >= TICK_FRAME_NANOS) {
            // Every frame runs a tick now: older gaps are from a faster frame rate.
            frameGapCount = 0;
        }
        frameRoom = phaseRoom();
        frameRooms.add(nanos, -frameRoom);
    }

    /**
     * TimerC: how far the frame phase can move: the frame interval, at most a tick. An answer from a frame that ran
     * no tick is at least one interval older than the next tick, so the shortest of the latest such gaps bounds the
     * interval. At 20 fps or less every frame runs a tick and every answer comes right before one: no gap for 2 s
     * (or none yet), a whole tick.
     */
    private long phaseRoom() {
        long interval = tickLong;
        for (int i = 0; i < frameGapCount; i++) {
            interval = Math.min(interval, frameGaps[i]);
        }
        return interval;
    }

    /**
     * TimerA: the smallest margin this client can be held to, whatever is configured (adaptive strictness goes down to
     * 15 ms): the highest {@link #phaseRoom} of the last {@link #SKEW_ANCHOR_NANOS}, since a tick waits for the next
     * frame, plus {@link #FRAME_JITTER_NANOS}; at most a tick, and a tick while no frame is known.
     */
    private long frameFloor(long nanos) {
        long lowest = frameRooms.min(nanos);
        return lowest >= 0L ? tickLong : Math.min(tickLong, FRAME_JITTER_NANOS - lowest);
    }

    private void skewEpoch(long nanos) {
        if (skewContinuous) {
            skewCarried = Math.max(0L, skewLead);
        }
        skewEpochStart = nanos;
        skewAnchorOffset = Long.MAX_VALUE;
        epochRoom = frameRoom;
        epochRoomUntil = nanos + ticks(SKEW_WINDOW_NANOS) + TICK_FRAME_NANOS;
        // The round trip floor just before the gap also counts, so holding answers across it gains nothing.
        skewAnchorRtt = skewRtts.isEmpty() ? Long.MAX_VALUE : skewRtts.min(nanos);
        // The windows are kept: the epoch is not judged until its own 3 s floor is complete, and older samples in
        // the 8 s floor can only hold an anchor back. The continuous anchor needs them.
    }

    /** {@code nanos} of 50 ms ticks in ticks of {@link #tickLong}. */
    private long ticks(long nanos) {
        return tickLong == TICK_NANOS ? nanos : nanos / TICK_NANOS * tickLong + nanos % TICK_NANOS * tickLong / TICK_NANOS;
    }

    /** The length of the client's ticks changed ({@link TickRate}): judge from here, as after the join. */
    private void restart(long shortest, long longest) {
        tickShort = shortest;
        tickLong = longest;
        tickCost = Math.round(shortest * (1.0D - DRIFT_ALLOWANCE));
        started = false;
        catchUpNanos = 0;
        grantLength = 0;
        ticksSinceGrant = 0;
        windowLength = 0;
        skewContinuous = false;
        skewCarried = 0;
        skewCaught = 0;
        skewLead = 0;
        skewTicks = 0;
        skewUnjudged = 0;
        spreadTicks = 0;
        frameGapCount = 0;
        tickFrameSamples = 0;
        frameRoom = longest;
        skewOffsets.restart(ticks(SKEW_WINDOW_NANOS));
        skewRtts.restart(ticks(SKEW_WINDOW_NANOS));
        skewOffsetsLong.restart(ticks(SKEW_ANCHOR_NANOS));
        skewRttsLong.restart(ticks(SKEW_ANCHOR_NANOS));
        frameRooms.restart(ticks(SKEW_ANCHOR_NANOS));
        lags.restart(ticks(SKEW_ANCHOR_NANOS));
    }

    /**
     * A flying packet passed ViaVersion ({@code MovementTracker.incrementIdlePacket}): the client's, a use rotation or
     * the filler itself. It counts from ViaVersion's clock at the packet, which is no earlier than the write of the
     * transaction the client answered last: {@link #fillerNext} is never later than ViaVersion's own, however the path
     * between ViaVersion and this server delays or clumps the packets.
     */
    private void flyingSeen(LatencyTracker latency) {
        if (latency.ackedSequence() == 0) {
            return;
        }
        long least = latency.lastAckNanos() - latency.lastRttNanos() - FILLER_LIMIT_NANOS;
        fillerNext = fillerCounted ? Math.max(fillerNext + TICK_NANOS, least) : least;
        fillerCounted = true;
    }

    /**
     * A status-only packet that left onGround as it was, from a client that skips idle ticks. The client sends none
     * (1.9-1.21.1: only when its ground changed), and ViaVersion's filler only comes when no flying packet came for its
     * 50 ms: any other is one more player tick on the server, as TimerA's extra ticks are.
     */
    @Override
    public void onIdlePacket(PlayerContext player, long nanos) {
        boolean hidden = player.idleFillerHidden();
        long ahead = fillerCounted ? fillerNext - nanos : 0L;
        if (!hidden && ahead <= FILLER_SLACK_NANOS) {
            flyingSeen(player.latency());
            return;
        }
        if (!hidden && Protocols.sendsTickEnd(player.protocol())) {
            // A 1.21.2+ client sends one of its own when it begins or stops to touch a wall.
            flyingSeen(player.latency());
            return;
        }
        CheckSettings s = config.get().get(CheckType.TIMER_A);
        if (!s.enabled || player.serverProtocol() != Protocols.V1_8) {
            return;
        }
        excessTicks++;
        judge(player, s, 0, FULL_WEIGHT_AT_MS, hidden ? "a status-only packet that changes nothing"
                : String.format("a status-only packet that changes nothing, %.0fms before the translator's",
                        ahead / 1e6));
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        boolean now = kind == ConnectionEvents.USE_CONSUME || kind == ConnectionEvents.USE_BOW;
        if (now && !using) {
            usingSince = player.latency().sentSequence();
            usesWhileUsing = 0;
        }
        using = now;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        using = false;
    }

    /**
     * 1.17+: the position-and-look packet of a use, not one of the client's ticks but a player tick on the server. A
     * client that is using an item (it has processed everything the server wrote before that use began) starts no other
     * use, and no one clicks more often than {@link #USE_COST_NANOS} allows for long.
     */
    @Override
    public void onUseRotation(PlayerContext player, long nanos, float yaw, float pitch) {
        LatencyTracker latency = player.latency();
        flyingSeen(latency);
        long acked = latency.ackedSequence();
        if (acked == 0) {
            return;
        }
        long next = Math.max(useTime + USE_COST_NANOS,
                latency.lastAckNanos() - latency.lastRttNanos() - USE_BANK_NANOS);
        boolean busy = using && acked > usingSince && ++usesWhileUsing > USES_AT_START;
        if (!busy && next <= nanos) {
            useTime = next;
            return;
        }
        CheckSettings s = config.get().get(CheckType.TIMER_A);
        if (!s.enabled || player.serverProtocol() != Protocols.V1_8) {
            return;
        }
        excessTicks++;
        judge(player, s, 0, 0.0D, busy ? "a use while it is using an item"
                : String.format("uses %.0fms ahead of 50 per second", (next - nanos) / 1e6));
    }

    /**
     * How far apart the client's frames were, from the arrival gap before each answer: a frame answers everything that
     * waited, and the answer before the gap may have come late by as much as its round trip was above the lowest.
     */
    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        if (!Protocols.newerThan18(player.protocol())) {
            return;
        }
        long bound = answers == 0 ? ticks(CATCH_UP_NANOS) : nanos - answerNanos + Math.max(0L, answerRtt - minRttNanos);
        if (answers == 0 || nanos - placeNanos > SAME_ANSWERS_NANOS) {
            answers++;
            placeNanos = nanos;
            frames[(int) (answers % ANSWERS)] = bound;
        } else {
            int place = (int) (answers % ANSWERS);
            frames[place] = Math.max(frames[place], bound);
        }
        if (bound > LONG_FRAME_TICKS * tickShort) {
            longFrame = bound;
            longFrameAnswer = answers;
        }
        answerNanos = nanos;
        answerRtt = rttNanos;
    }

    /**
     * 1.9+: the longest frame that may have ended with the current ticks. Idle ticks send nothing, so a pause between
     * flying packets is no stall for such a client; its answers show the frames that ran meanwhile. After a frame of
     * {@code n} transactions the next one catches up, and answers the {@code n} that arrived during it first.
     */
    private long longestFrame() {
        long most = ticks(CATCH_UP_NANOS);
        if (answers == 0) {
            return most;
        }
        long longest = longFrameAnswer > 0 && answers - longFrameAnswer <= 2L * longFrame / tickShort + 4L ? most : 0L;
        int count = (int) Math.min(answers, ANSWERS);
        for (int back = 0; back < count && longest < most; back++) {
            long bound = frames[(int) ((answers - back) % ANSWERS)];
            if (bound > longest && back <= 2L * bound / tickShort + 4L) {
                longest = bound;
            }
        }
        return longest;
    }

    private void grantFreezeAllowance(PlayerContext player, long nanos) {
        freezeAllowanceUntil = nanos + FREEZE_ALLOWANCE_TTL_NANOS;
        if (Protocols.steadyTimer(player.protocol())) {
            return;
        }
        freezeAllowance = Math.min(MAX_FREEZE_ALLOWANCE_NANOS, freezeAllowance + FREEZE_ALLOWANCE_NANOS);
        // Each sync across a freeze moves timeSyncAdjustment at most a fifth of the way towards zero.
        dip = DIP_STEP + (1.0D - DIP_STEP) * dipNow(nanos);
        dipAt = nanos;
    }

    /** The slowdown share still possible now: the adjustment recovers a fifth of the way back per second. */
    private double dipNow(long nanos) {
        return dip == 0.0D ? 0.0D : dip * Math.pow(1.0D - DIP_STEP, (nanos - dipAt) / 1e9);
    }

    private void fast(PlayerContext player, CheckConfig cfg, long nanos, long clock, long sequence) {
        long next = tickTime + tickCost;
        // Vanilla catches up only in the frame that answered the transactions proving the lost time: once a later
        // transaction is answered (a later frame) or more ticks ran than one frame can run, every grant is over.
        boolean frameOver = sequence != grantSequence || ++ticksSinceGrant >= CATCH_UP_TICKS;
        // Each shortfall may be spent by the catch-up ticks within the window after it, not by ticks long after:
        // otherwise jitter keeps granting small ones, which add up to a bank a timer can spend at any moment.
        while (grantLength > 0 && (frameOver || nanos - grantAt[grantHead] > CATCH_UP_WINDOW_NANOS)) {
            // Catch-up ticks that did not need this grant (high ping) may still have left tickTime above the client's
            // real clock; settle that now, never below what the transactions prove.
            long left = grantLeft[grantHead];
            // At the end of the catch-up frame, the frame's last tick down to the clock that frame proved: the
            // ticks after its first one ran for time before that clock (the current tick is not one of them).
            long floor = frameOver ? grantClock + tickCost : clock;
            next -= Math.min(left, Math.max(0L, next - floor));
            catchUpNanos -= left;
            grantHead = (grantHead + 1) % GRANTS;
            grantLength--;
        }
        if (clock > next) {
            // The client is behind what its transactions prove: forget the lost time, but let the vanilla catch-up
            // ticks that may follow spend it.
            long most = Protocols.newerThan18(player.protocol()) ? longestFrame() : ticks(CATCH_UP_NANOS);
            grant(nanos, Math.min(most - catchUpNanos, clock - next));
            grantSequence = sequence;
            grantClock = clock;
            ticksSinceGrant = 0;
            next = clock;
        }
        CheckSettings s = cfg.get(CheckType.TIMER_A);
        // In ticks: a frame can run a tick up to a whole tick late, and the next frame the next one on time.
        long marginNanos = Math.max(ticks(Math.round(s.margin * 1e6)), frameFloor(nanos))
                - Math.round(minRttNanos * RTT_SHARE) + TIMING_NOISE_NANOS;
        long ahead = next - nanos;
        if (ahead > marginNanos && catchUpNanos > 0 && next > clock) {
            // A catch-up tick: spend the forgiven time, but never below what the transactions prove.
            long use = Math.min(catchUpNanos, next - clock);
            next -= use;
            ahead -= use;
            spend(use);
        }
        tickTime = next;
        maxAheadNanos = Math.max(maxAheadNanos, ahead);
        if (!s.enabled) {
            return;
        }
        if (ahead > marginNanos) {
            // Do not count this tick, so every extra tick fails exactly once.
            tickTime -= tickCost;
            excessTick = true;
            excessTicks++;
            judge(player, s, 0, (ahead - marginNanos) / 1e6, String.format(
                    "tick %.0fms ahead of real time", ahead / 1e6));
        } else {
            decay(s, 0);
        }
    }

    private void grant(long nanos, long amount) {
        if (amount <= 0) {
            return;
        }
        if (grantLength == GRANTS) {
            // Merge into the newest grant (it now expires with it).
            int last = (grantHead + grantLength - 1) % GRANTS;
            grantLeft[last] += amount;
            grantAt[last] = nanos;
        } else {
            int tail = (grantHead + grantLength) % GRANTS;
            grantAt[tail] = nanos;
            grantLeft[tail] = amount;
            grantLength++;
        }
        catchUpNanos += amount;
    }

    /** Spends the oldest grants first. */
    private void spend(long amount) {
        catchUpNanos -= amount;
        while (amount > 0 && grantLength > 0) {
            long take = Math.min(amount, grantLeft[grantHead]);
            grantLeft[grantHead] -= take;
            amount -= take;
            if (grantLeft[grantHead] == 0) {
                grantHead = (grantHead + 1) % GRANTS;
                grantLength--;
            }
        }
    }

    /** {@code returned}: how much of the last tick's own lateness this one no longer has: time the client spent too. */
    private void slow(PlayerContext player, CheckConfig cfg, long nanos, long gap, long returned, long clock) {
        CheckSettings s = cfg.get(CheckType.TIMER_B);
        long waited = waiting;
        lowestLag = Math.min(lowestLag, nanos - clock);
        if (player.skipsTicks() && !player.movedEveryTick() && !gaps.adjacentInFreeFall()) {
            // Ticks may have been skipped since the previous packet (idle: nothing to send): the time before this tick
            // proves nothing. What the proven stretches before it lost stays, and the next one starts from the latest
            // the client's clock can have been here, so a stretch never counts time from before it.
            lastClock = Math.max(lastClock, Math.max(clock, nanos - lags.min(nanos)));
            waiting = Math.max(0L, nanos - lastClock - lowestLag);
            uncredited = 0;
            late = 0;
            slowBalance = Math.max(slowFloor(), slowBalance - ticks(SLOW_LEAK_NANOS));
            windowMin(nanos, slowBalance);
            if (s.enabled) {
                decay(s, 1);
            }
            return;
        }
        long progress = Math.max(0L, clock - lastClock);
        lastClock = player.skipsTicks() ? Math.max(lastClock, clock) : clock;
        waiting = Math.max(0L, nanos - lastClock - lowestLag);
        // The clock's progress is the time since the last tick, less what waits on the line more than before. Only the
        // time is limited: answers that waited come back in full, however many ticks they take.
        long credit = gap;
        if (gap > SAME_FRAME_NANOS) {
            credit = Math.min(gap, ticks(SLOW_CREDIT_NANOS));
            // The last tick was late on the way, so the client stood still longer than between the two arrivals: the
            // limit holds for both together. What it kept back before the last tick is proven to be the way's now.
            long over = credit + returned - ticks(SLOW_CREDIT_NANOS) - uncredited;
            uncredited = Math.min(gap - credit, waiting);
            credit -= Math.max(0L, over);
            late = Math.max(0L, waiting - waited);
        } else {
            // Ticks in one read with their own answers between them were late on the way: the client did not stand still.
            long proven = Math.min(uncredited, progress);
            uncredited -= proven;
            credit += Math.min(proven, ticks(SLOW_CREDIT_NANOS));
            late -= returned;
        }
        if (player.cameraAwayThisTick()) {
            // The camera may have been on another entity (S43) since the previous tick, and then the client ran its
            // ticks without sending them (client reference M1): only this tick is proven, not the time before it.
            credit = Math.min(credit, tickLong);
            uncredited = 0;
            late = 0;
        }
        slowBalance = Math.max(slowFloor(),
                slowBalance + credit + waited - waiting - tickLong - ticks(SLOW_LEAK_NANOS));
        long marginNanos = Math.round(s.margin * 1e6);
        if (freezeAllowance > 0 && nanos - freezeAllowanceUntil > 0) {
            freezeAllowance = 0;
        }
        if (nanos - freezeAllowanceUntil > 0 && !player.skipsTicks()) {
            marginNanos = Math.round(marginNanos * CALM_MARGIN_SHARE);
        } else if (Protocols.steadyTimer(player.protocol())) {
            marginNanos = Math.round(marginNanos * NO_DIP_MARGIN_SHARE);
        }
        // Behind a queue the loss shows first when its answers come, and the allowance may have ended by then.
        long lost = waiting > ticks(SLOW_CREDIT_NANOS) ? slowBalance + waiting : slowBalance;
        if (lost > 0 && freezeAllowance > 0 && gap < DIP_TICK_GAP_NANOS) {
            // Time a vanilla timer may lose after a long freeze; see the class comment. Absorbed down to zero, not
            // just to the margin, so a later freeze does not start from a balance already at the margin.
            // At most what a client running that much slow loses per tick, so a slow timer right after a freeze
            // is not hidden by the whole allowance at once.
            double q = Math.min(DIP_MAX, dipNow(nanos));
            long rate = Math.round(TICK_NANOS * DIP_RATE_FACTOR * q / (1.0D - q));
            long use = Math.min(Math.min(freezeAllowance, rate), lost);
            slowBalance -= use;
            freezeAllowance -= use;
        }
        long sustained = windowMin(nanos, slowBalance);
        maxSlowNanos = Math.max(maxSlowNanos, sustained);
        if (!s.enabled) {
            return;
        }
        if (sustained > marginNanos) {
            long behind = sustained;
            // Count the missing tick as sent, so every missing tick fails exactly once.
            slowBalance -= tickLong;
            for (int k = 0; k < windowLength; k++) {
                windowValues[(windowHead + k) % WINDOW_SIZE] -= tickLong;
            }
            judge(player, s, 1, (behind - marginNanos) / 1e6, String.format(
                    "ticks %.0fms behind the client's clock", behind / 1e6));
        } else {
            decay(s, 1);
        }
    }

    /**
     * The lowest {@code slowBalance} may be now. What waits on the line comes back into it, so it is no slack: a floor
     * that cuts it off turns the queue's end into a slow client.
     */
    private long slowFloor() {
        return ticks(SLOW_FLOOR_NANOS) - waiting - uncredited;
    }

    /**
     * Adds a value to the sliding window and returns the window's minimum. A value holds until the next tick: after a
     * gap longer than the window the one from before it still counts, since of the ticks that catch up only the first
     * has come.
     */
    private long windowMin(long nanos, long value) {
        if (windowLength > 0) {
            windowNanos[(windowHead + windowLength - 1) % WINDOW_SIZE] = nanos;
        }
        while (windowLength > 0 && windowValues[(windowHead + windowLength - 1) % WINDOW_SIZE] >= value) {
            windowLength--;
        }
        if (windowLength == WINDOW_SIZE) {
            windowHead = (windowHead + 1) % WINDOW_SIZE;
            windowLength--;
        }
        int tail = (windowHead + windowLength) % WINDOW_SIZE;
        windowNanos[tail] = nanos;
        windowValues[tail] = value;
        windowLength++;
        while (nanos - windowNanos[windowHead] > SLOW_WINDOW_NANOS) {
            windowHead = (windowHead + 1) % WINDOW_SIZE;
            windowLength--;
        }
        return windowValues[windowHead];
    }

    private void decay(CheckSettings s, int i) {
        checks[i].pass(s);
    }

    private void judge(PlayerContext player, CheckSettings s, int i, double magnitudeMs, String detail) {
        double weight = 1.0D + Math.min(1.0D, magnitudeMs / FULL_WEIGHT_AT_MS);
        // Every failed tick is reported; only confirmed ones count as violations for punishment.
        checks[i].failWeighted(player, s, sink, weight, magnitudeMs, detail);
    }

    private static int index(CheckType type) {
        if (type == CheckType.TIMER_A) {
            return 0;
        }
        if (type == CheckType.TIMER_B) {
            return 1;
        }
        if (type == CheckType.TIMER_C) {
            return 2;
        }
        throw new IllegalArgumentException(type.id() + " is not a timer check");
    }

    public double buffer(CheckType type) {
        return checks[index(type)].buffer();
    }

    /** Failed ticks that left the buffer at or above the threshold (confirmed violations). */
    public int violations(CheckType type) {
        return checks[index(type)].violations();
    }

    /** Ticks that failed the check, whether or not they raised a violation. */
    public long failedTicks(CheckType type) {
        return checks[index(type)].failures();
    }

    /**
     * Network thread, right after the flying packet that ran {@link #onClientTick}: true (once) if that tick was one more
     * than the client's real time allows (it failed TimerA). Timer mitigation drops such a packet before the server
     * handles it, so the server runs exactly as many player ticks as real time allows. The tick is
     * already not counted by TimerA, so a client that then slows down is not judged slow for the dropped ticks, and a
     * legitimate client never fails it (lag bursts are covered by the catch-up allowance, see the class comment).
     */
    public boolean takeExcessTick() {
        boolean excess = excessTick;
        excessTick = false;
        return excess;
    }

    /**
     * Valid during {@link PlayerContext.TickListener} callbacks registered after this one: the current tick failed
     * TimerA (one more tick than the client's real time allows). Does not consume it; see {@link #takeExcessTick()}.
     * Always false while TimerA is disabled.
     */
    public boolean excessThisTick() {
        return excessTick;
    }


    /**
     * Player ticks beyond real time since the session started: each one failed TimerA. Mostly client ticks (which timer
     * mitigation may drop); from a 1.9+ client also packets that are no ticks of its own but tick the player on the
     * server ({@link #onIdlePacket}, {@link #onUseRotation}).
     */
    public long excessTicks() {
        return excessTicks;
    }

    public long evaluatedTicks() {
        return evaluatedTicks;
    }

    /** Largest TimerA lead over real time seen, after catch-up allowance (nanos; negative = always behind). */
    public long maxAheadNanos() {
        return maxAheadNanos;
    }

    /** TimerC lead at the last judged tick (nanos). */
    public long skewLeadNanos() {
        return skewLead;
    }

    /** Largest TimerC lead seen (nanos). */
    public long maxSkewLeadNanos() {
        return maxSkewLeadNanos;
    }

    /** Largest sustained TimerB balance seen (nanos; lowest over {@link #SLOW_WINDOW_NANOS}). */
    public long maxSlowNanos() {
        return maxSlowNanos;
    }

    /** Sliding minimum over a span of arrival time (monotonic queue in a fixed ring). */
    private static final class MinWindow {
        private long span;
        private final long[] at = new long[WINDOW_SIZE];
        private final long[] values = new long[WINDOW_SIZE];
        private int head;
        private int length;

        MinWindow(long span) {
            this.span = span;
        }

        void add(long nanos, long value) {
            while (length > 0 && values[(head + length - 1) % WINDOW_SIZE] >= value) {
                length--;
            }
            if (length == WINDOW_SIZE) {
                head = (head + 1) % WINDOW_SIZE;
                length--;
            }
            int tail = (head + length) % WINDOW_SIZE;
            at[tail] = nanos;
            values[tail] = value;
            length++;
        }

        long min(long nanos) {
            while (length > 1 && nanos - at[head] > span) {
                head = (head + 1) % WINDOW_SIZE;
                length--;
            }
            return values[head];
        }

        boolean isEmpty() {
            return length == 0;
        }

        void restart(long span) {
            this.span = span;
            length = 0;
        }
    }
}
