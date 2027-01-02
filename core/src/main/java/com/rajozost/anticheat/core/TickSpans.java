package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.IdleSkips;
import com.rajozost.anticheat.core.tracking.SkipClock;
import com.rajozost.anticheat.core.tracking.SkippedTicks;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * How many ticks a client ran between its flying packets. A 1.8.9 client ends every tick with one; a 1.9+ client skips
 * those of idle ticks ({@link SkippedTicks} bounds them), and a teleport answer may hide one ({@link
 * PlayerContext#answersHideTicks}). The entities follow such ticks as optional ones.
 */
public final class TickSpans {

    /** {@link #tickGap} when nothing bounds the ticks the span may hold ({@link #unprovenSpans}). */
    private static final int UNBOUNDED_GAP = 1 << 16;
    /** {@link #likelyGap}: more ticks than this are no delayed packet but a player who stopped. */
    private static final int SLIDE_GAP = 2;
    /** Share of a tick's move the next one keeps on normal ground: 0.6 (slipperiness) times 0.91. */
    private static final double GROUND_FRICTION = 0.546D;

    private final PlayerContext player;
    private final LatencyTracker latency;
    private final SelfState self;
    private final TeleportQueue teleports;
    private final EntityUpdates world;
    /**
     * Ticks covered before the last tick-ending flying packet: {@link #skippedBeforeTick}, also while that is unknown.
     */
    private int covered;
    /** Ticks a client that skips idle ticks may have run without a flying packet ({@link #coverSkippedTicks}). */
    private final SkippedTicks skippedTicks = new SkippedTicks();
    /** Ticks the client may have run without a flying packet before the last one (0: its span was one tick). */
    private int skippedBeforeTick;
    /** {@link #maySkipBeforeTick()}. */
    private int maySkipBeforeTick;
    /** {@link #provenOneTick()}. */
    private boolean provenOneTick;
    /** {@link #oneTick}. */
    private boolean oneTick;
    /** The tick's position proves that no tick was skipped before it ({@link MoveProof#movedTooFarForSkip}). */
    private boolean movedEveryTick;
    /**
     * {@link #likelyGap}: whether the last tick-ending flying packet moved the player too far for it to skip the next.
     */
    private boolean sliding;
    private boolean slidBefore;
    /**
     * Tick-ending flying packets still to come whose spans are not proven one tick: a client named one that skips ticks
     * after the join (its ViaVersion is on a proxy) was followed as one that never does, so neither the bounds nor what
     * the checks remember of its last ticks can be trusted before {@link SkippedTicks} has its window.
     */
    private int unprovenSpans;
    /** Acknowledged sequence at the last simulated entity tick: where a skipped tick since then can start. */
    private long ackedAtEntityTick;
    /**
     * Teleport answers matched by the previous tick-ending flying packet ({@link PlayerContext#teleportedAfterPick}).
     */
    private long answersAtTickEnd;
    /** The acknowledged sequence from which on a tick may be hidden: at the first teleport answer since then. */
    private long ackedAtAnswer;
    private final TickEnds ends;

    TickSpans(PlayerContext player, LatencyTracker latency, SelfState self, TeleportQueue teleports,
            EntityUpdates world, TickEnds ends) {
        this.player = player;
        this.latency = latency;
        this.self = self;
        this.teleports = teleports;
        this.world = world;
        this.ends = ends;
    }

    // ---- at a packet -------------------------------------------------------------------------------------------

    /** The client's version was named after its first packets: it was followed as one that never skips a tick. */
    void versionChanged() {
        unprovenSpans = SkippedTicks.WINDOW;
    }

    /** The client's own tick end ({@link TickEnds}): the first tick without a flying packet ran here. */
    void onEnd() {
        if (ends.unseen() == 1 && teleports.answers() == answersAtTickEnd) {
            ackedAtAnswer = latency.ackedSequence();
        }
    }

    /** A teleport was answered. */
    void onAnswer(long nanos) {
        skippedTicks.answered(nanos, latency.answeredNanos(nanos));
        if (teleports.answers() - 1L == answersAtTickEnd) {
            ackedAtAnswer = latency.ackedSequence();
        } else if (teleports.answeredTwice() && !player.skipsTicks() && !player.answersHideTicks()) {
            // The tick after the first one ended there too, in the air with no motion yet: this may be its packet.
            ackedAtAnswer = latency.ackedSequence();
            coverHiddenTicks(1);
        }
    }

    /**
     * A flying packet ends a tick: covers the ticks the client may have run since the previous one, before this tick's
     * mouse-over and so before its clicks and attacks are resolved. {@code moved}: its position proves there were none.
     * Returns the bound they are held to (the skip clock's, or infinity).
     */
    double onTick(long nanos, boolean moved, boolean hasLook, float yaw, float pitch) {
        movedEveryTick = moved;
        if (!player.skipsTicks()) {
            int hidden = hiddenTicks();
            if (hidden > 0) {
                coverHiddenTicks(hidden);
            }
            covered = hidden;
            skippedBeforeTick = hidden;
            maySkipBeforeTick = hidden;
            oneTick = hidden == 0;
            provenOneTick = oneTick;
            return hidden > 0 ? Double.POSITIVE_INFINITY : 0.0D;
        }
        long answered = latency.answeredNanos(nanos);
        if (latency.ackedSequence() != 0) {
            skippedTicks.answers();
        }
        int skipped = moved ? 0 : mostTicksSince(nanos, 0L);
        boolean anchored = moved || skippedTicks.anchored();
        int most = moved ? 0 : skippedTicks.mostUnsteady(skipped, nanos, answered);
        provenOneTick = moved || skipped == 0 && unprovenSpans == 0 && skippedTicks.room(nanos, answered) == 0
                && !skippedTicks.longFrames(nanos);
        double allowance = moved ? 0.0D : allowance(nanos);
        skippedTicks.arrive(nanos, answered);
        coverSkippedTicks(skipped, allowance);
        if (!hasLook || yaw != self.yaw() || pitch != self.pitch() || player.protocol() < Protocols.V1_17) {
            skippedTicks.record(nanos, answered);
        }
        // else: a tick with two position-and-look packets, its own and one for a use that ViaVersion cancelled
        // (tickMaybeUse); a tick alone sends a look only when it turned. Counting both would hide a skipped tick.
        covered = skipped;
        skippedBeforeTick = skipped;
        maySkipBeforeTick = most;
        if (unprovenSpans > 0) {
            unprovenSpans--;
            skippedBeforeTick = UNBOUNDED_GAP;
            maySkipBeforeTick = UNBOUNDED_GAP;
        }
        oneTick = anchored && skippedBeforeTick == 0;
        return allowance;
    }

    int covered() {
        return covered;
    }

    /** Attacks are resolved now, before a flying packet: what they may be told of their tick, for a client that skips. */
    void beforeTickEnd(long nanos) {
        movedEveryTick = false;
        skippedBeforeTick = gapAt(nanos, 0L);
        maySkipBeforeTick = Math.max(1, skippedBeforeTick);
        oneTick = false;
        provenOneTick = false;
    }

    /** The tick's move, before it is applied to the player's own state. */
    void onMove(boolean hasPos, double x, double z) {
        slidBefore = sliding;
        sliding = hasPos && self.hasPosition() && slides(x - self.x(), z - self.z());
    }

    /** The entities have run this tick. */
    void entitiesTicked() {
        ackedAtEntityTick = latency.ackedSequence();
        if (player.skipsTicks()) {
            world.settleClock(skippedTicks.now(), skippedTicks.floor());
        }
    }

    /** The tick ended, before its listeners. */
    void endTick() {
        answersAtTickEnd = teleports.answers();
    }

    /** Teleport answers matched by the previous tick-ending flying packet. */
    long answersAtTickEnd() {
        return answersAtTickEnd;
    }

    /** The skip clock's bound for a packet arriving now: a tick more where {@link #frameRanTwo}. */
    double allowance(long nanos) {
        return skippedTicks.allowance(nanos, latency.answeredNanos(nanos))
                + (frameRanTwo(nanos) ? SkippedTicks.TICK_NANOS : 0.0D);
    }

    /**
     * The client may have run up to {@code count} ticks without a flying packet since the last simulated entity tick
     * ({@link SkippedTicks}): the entities follow them as optional ticks over the acknowledged sequences since then, so
     * an attack after a gap is judged against every view such ticks can have given, never dropped.
     */
    void coverSkippedTicks(int count, double allowance) {
        if (count <= 0) {
            return;
        }
        long acked = latency.ackedSequence();
        long from = Math.min(ackedAtEntityTick, acked);
        world.skippedTicks(from, acked, count, allowance);
    }

    /**
     * As above, up to a packet arriving at {@code nanos} that ends no tick: the next flying packet counts its span
     * again.
     */
    void coverSkippedTicksUntil(long nanos) {
        coverSkippedTicks(mostTicksSince(nanos, 0L), allowance(nanos));
    }

    /**
     * The most ticks since the last tick-ending flying packet that a teleport answer hid
     * ({@link PlayerContext#answersHideTicks}), or, where the client's own tick ends are read, those without one.
     */
    int hiddenTicks() {
        if (ends.read()) {
            return Math.min(ends.unseen(), UNBOUNDED_GAP);
        }
        long answered = teleports.answers() - answersAtTickEnd;
        return answered == 0L || !player.answersHideTicks() ? 0 : (int) Math.min(answered, UNBOUNDED_GAP);
    }

    /**
     * Up to {@code count} ticks since {@link #ackedAtAnswer} that no flying packet ended for this model: each teleport
     * answer of a 1.21.2+ client may have hidden the one after it ({@link PlayerContext#answersHideTicks}).
     */
    void coverHiddenTicks(int count) {
        long acked = latency.ackedSequence();
        long from = Math.min(ackedAtAnswer, acked);
        world.hiddenTicks(from, acked, count);
    }

    private boolean slides(double dx, double dz) {
        double most = Protocols.movementThreshold(player.protocol()) / GROUND_FRICTION;
        return dx * dx + dz * dz > most * most;
    }

    // ---- what a check may ask ----------------------------------------------------------------------------------

    /**
     * Ticks the client may have run without a flying packet before the last tick-ending one ({@link SkippedTicks}
     * bound, 0 when its move proves none): 0 means that packet's span was one tick. Always 0 for a client that ends
     * every tick with one, but after a teleport answer that hides a tick ({@link PlayerContext#answersHideTicks}).
     * Never 0 where the delay fell since every earlier packet, so that arrival times cannot tell
     * ({@link SkippedTicks#most}: the burst after a long stall). It is a measurement all the same, wrong for about one
     * span with a skipped tick in 5,000; {@link #tickCertain} cannot err.
     */
    public int skippedBeforeTick() {
        return skippedBeforeTick;
    }

    /**
     * {@link #skippedBeforeTick} for checks that fail a single tick: at least one more, unless the move itself proves
     * that none was skipped ({@link #movedEveryTick}) or the line is steady enough for the bound to hold
     * ({@link SkippedTicks#mostUnsteady}). On a line that loses packets both ways the bound is a tick too low for one
     * span with a skipped tick in 300; this one for 4 of 396,000 on 16 simulated networks
     * ({@code SkippedTicksSimulationTest}).
     */
    public int maySkipBeforeTick() {
        return maySkipBeforeTick;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks, for a client that skips idle ticks
     * ({@link PlayerContext#skipsTicks}) or a tick with a {@link PlayerContext#clientUseRotation} before it: the tick's
     * position is farther from the last sent one than a tick after a skipped one can move ({@link IdleSkips}), so the
     * client sent a flying packet for every tick since. A tick without this proof may still follow the previous one
     * directly.
     */
    public boolean movedEveryTick() {
        return movedEveryTick;
    }

    /**
     * Whether everything the client sent since the previous tick-ending flying packet certainly lies in the last one's
     * tick, whatever the network did: the client ends every tick with a flying packet, or this one moved it further
     * than a tick after a skipped one can ({@link #movedEveryTick}).
     */
    public boolean tickCertain() {
        return !player.skipsTicks() && ends.unseen() == 0 || movedEveryTick && skippedBeforeTick == 0;
    }

    /**
     * True when the ticks the client may have run without a flying packet are known within limits: always for one that
     * ends every tick with one, else once a window of flying packets bounds them ({@link SkippedTicks#anchored}).
     */
    boolean skippedTicksBounded() {
        return !player.skipsTicks() || skippedTicks.anchored() && unprovenSpans == 0
                && skippedBeforeTick < UNBOUNDED_GAP;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: the most ticks beyond one that the span since the
     * previous tick-ending flying packet may hold, for checks that count ticks; 0 when it is one tick
     * ({@link #skippedBeforeTick}). Always 0 for a client that ends every tick with a flying packet (1.8; 1.21.2+ with
     * {@link PlayerContext#clientTickEnd}, but where {@link PlayerContext#answersHideTicks}). One skipped tick may show
     * in the gaps of many packets: a check that adds them up, or leaves a span out for one, counts them with a
     * {@link SkipClock}.
     */
    public int tickGap() {
        return skippedBeforeTick;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: the span since the previous tick-ending flying packet
     * was certainly one tick: {@link #tickGap} is 0 and measured against a full second of packets
     * ({@link SkippedTicks#anchored}).
     */
    public boolean oneTick() {
        return oneTick;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: {@link #skippedBeforeTick} is 0, and no packet of the last
     * second leaves room for a skipped tick when all of them came late ({@link SkippedTicks#room}), nor are the client's
     * frames about as long as a tick ({@link SkippedTicks#longFrames}).
     */
    public boolean provenOneTick() {
        return provenOneTick;
    }

    /**
     * Between tick-ending flying packets: for a packet arriving at {@code nanos}, the most ticks beyond its own the
     * client may have run since the last tick-ending flying packet ({@link #tickGap} as a flying packet arriving then
     * would get it). 0 for a client that ends every tick with a flying packet.
     */
    public int tickGapAt(long nanos) {
        return gapAt(nanos, 0L);
    }

    /**
     * Between tick-ending flying packets: the most ticks the client may have ended since the last one when it clicked
     * in a window at {@code nanos}. Up to 1.12.2 a click is part of a tick, which has not ended; from 1.13 it comes
     * between ticks, so one more may have ({@link Protocols#windowClicksInTick}). 0 for a client that ends every tick
     * with a flying packet.
     */
    public int ticksEndedBeforeClick(long nanos) {
        return gapAt(nanos, Protocols.windowClicksInTick(player.protocol()) ? 0L : SkippedTicks.TICK_NANOS);
    }

    private int gapAt(long nanos, long more) {
        return player.skipsTicks() && unprovenSpans > 0 ? UNBOUNDED_GAP : mostTicksSince(nanos, more);
    }

    /** {@link #tickGapAt}, with room for {@code more} nanoseconds of ticks since the packet's own. */
    int mostTicksSince(long nanos, long more) {
        if (!player.skipsTicks()) {
            return 0;
        }
        int most = skippedTicks.most(skippedTicks.bound(nanos + more), nanos, latency.answeredNanos(nanos));
        return most == 0 && frameRanTwo(nanos) ? 1 : most;
    }

    /**
     * One of the client's frames ran two ticks, the second an idle one, before a packet arriving at {@code nanos}: they
     * may be that long ({@link SkippedTicks#longFrames}), and an action came right behind the last tick's packet, as in
     * no other case. No packet came late enough to tell.
     */
    private boolean frameRanTwo(long nanos) {
        return player.order().behindLastTick() >= 0 && skippedTicks.longFrames(nanos);
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: {@link #tickGap}, but 0 instead of up to
     * {@value #SLIDE_GAP} while the player slid on from its last sent move. A tick without a packet moves less than the
     * threshold ({@code LocalPlayer.sendPosition}), and with the keys let go a tick keeps {@value #GROUND_FRICTION} of
     * the last one's move on normal ground (more on ice and in the air). Only keys against the motion stop a player
     * faster, so this is no proof for one tick: it is for checks that judge how a player's hits are timed over many of
     * them, where a client that delays its packets at every hit would otherwise always seem to have skipped a tick
     * there.
     */
    public int likelyGap() {
        return slidBefore && skippedBeforeTick <= SLIDE_GAP ? 0 : skippedBeforeTick;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: the player slid on into this tick from its last sent
     * move, so it probably sent every tick since ({@link #likelyGap}), however long the packet took.
     */
    public boolean slidOn() {
        return slidBefore;
    }

    /** As {@link #likelyGap}, for a packet arriving at {@code nanos} ({@link #tickGapAt}). */
    public int likelyGapAt(long nanos) {
        int gap = tickGapAt(nanos);
        return sliding && gap <= SLIDE_GAP ? 0 : gap;
    }

    /** The earliest {@link SkippedTicks#clock} of the last second's flying packets, for {@link #skippedSince}. */
    public double skipClockFloor() {
        return skippedTicks.floor();
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: the most ticks the client may have run without a flying
     * packet between an earlier one and this one. {@code gaps} is the sum of {@link #tickGap} from that packet to this
     * one, both counted, {@code floor} the {@link #skipClockFloor} at that packet. The sum counts a delay again in
     * every span it reaches into; the clock counts it once.
     */
    public long skippedSince(long gaps, double floor) {
        if (gaps == 0L) {
            return gaps;
        }
        double ticks = (skippedTicks.now() - floor + SkippedTicks.SLACK_NANOS) / SkippedTicks.TICK_NANOS;
        return Math.max(0L, Math.min(gaps, (long) ticks));
    }

    /** The tick-ending flying packets of a client that skips idle ticks ({@link SkipClock}). */
    public SkippedTicks skippedTicks() {
        return skippedTicks;
    }
}
