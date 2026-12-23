package com.rajozost.anticheat.core.check.criticals;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.TickGaps;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * CriticalsA, CriticalsB (packet criticals), CriticalsC (timer criticals) and CriticalsD (lag criticals) for one
 * player. Runs as a {@link PlayerContext.TickListener}: every flying packet that is not a teleport answer is one call,
 * so packets a cheat inserts into a tick each count as a tick here, as they do for the server. See
 * {@code docs/checks/criticals.md}.
 *
 * <h2>CriticalsA: a position the client would not have sent</h2>
 * {@code onUpdateWalkingPlayer} includes the position only when it moved more than {@code sqrt(9.0E-4)} from the last
 * position it sent, or 20 ticks after it (client reference M2). The comparison is on the same doubles that go on the
 * wire, so a position packet within that distance of the previous one, fewer than {@link #FORCED_SEND_TICKS} ticks
 * later, was not made by a 1.8.9 client. Packet criticals need such steps: offsets like 1.1E-5 or 1.0E-6 that give
 * the server a fall without fall damage.
 *
 * <h2>CriticalsB: back at ground height without landing</h2>
 * A client moving down onto the height it last stood at is stopped there by that surface, and
 * {@code onGround = isCollidedVertically && motionY < 0} is then true. A packet with {@code onGround=false} at exactly
 * the last ground height, below the previous position and near the ground spot, only happens if the surface is gone
 * and the fall ended on that height to the {@link #GROUND_EPSILON} by chance. Packet criticals ("0.0625, 0") return
 * to the ground height in the air.
 *
 * <p>A and B only fail when an attack is at most {@link #ATTACK_WINDOW_TICKS} ticks away (a "max delay" of 300 ms is
 * six ticks); evidence for one attack counts once. Not judged while a teleport is unanswered, in the tick after a
 * teleport answer (the teleport zeroes the motion, so that tick stays at the teleport height in the air), or while
 * possibly riding.
 *
 * <h2>CriticalsC: slower ticks on the way down while fighting</h2>
 * Timer criticals (Slinky) slow the client's timer on the way down after a jump (longer falls, more critical hits),
 * then may speed it up on the ground to pay the time back ("boost"). TimerB only sees the net balance, which the boost
 * brings back towards zero, and TimerA allows up to 550 ms of catch-up after a client fell behind, which is what the
 * boost looks like. The client processes packets every frame whatever its timer, so the client clock lower bound of
 * the timer checks (write time of the latest answered transaction) runs in real time. For each jump with an attack,
 * the time from the top of the jump (the last tick before the first one going down) to the landing tick, divided by
 * 50 ms per tick, is the fall's slowness: only the way down, so the normal way up does not dilute it. Time is the
 * lower of clock progress and arrival time progress (see {@link #slowness}). Ground stretches in combat are measured
 * the same way. CriticalsC fails when the median of the last {@link #PHASES} falls is at least {@code margin} slower
 * than real time and than the median ground stretch: lag spikes and the vanilla slow-down after a freeze are in a few
 * falls, or on the ground too.
 *
 * <h2>CriticalsD: an attack let through while the movement was held</h2>
 * The server gives a critical when the last position it got was falling. Lag criticals (Slinky "Packets", "entirely lag
 * based") hold the client's flying packets once it falls and let the attacks through, so the server still sees the
 * fall when the client has landed. Two 1.8.9 facts make that visible. (1) {@code clickMouse} runs in {@code runTick}
 * shortly before the world tick that sends the flying packet, so an attack is followed by its tick's flying packet
 * within a millisecond and nothing else in between: transaction answers are sent from the scheduled tasks at the
 * start of a frame, before its ticks. (2) {@code runGameLoop} updates the timer, answers the transactions, then runs
 * the ticks that are due: a client that answered more than a tick after its last flying packet ticks right after the
 * answer. A tick is held when its attack is followed by its flying packet {@link #SPLIT_MS} (+ {@code margin}) or
 * more later or with an answer in between ("split"), or when an answer came more than a tick after the last flying
 * packet and the next tick followed it {@link #SILENT_MS} (+ {@code margin}) or more later ("silent"). A frozen client
 * answers in the frame that runs its late ticks; a stalled uplink delivers the answer and the tick behind it together.
 * A lost packet does split ticks (TCP holds what follows until it is resent), but on the way down and elsewhere alike:
 * a held tick on the way down (a critical; "air" below, the way up counts with the ground) fails, next to an attack,
 * when the share of held ticks in the air is at least
 * {@link #MIN_AIR_RATE}, {@link #HELD_RATIO} times the share on the ground and {@link #HELD_SIGMAS} deviations above
 * it: a few lost packets in the air by chance are none. Not around teleports or riding.
 *
 * <h2>1.9+ clients (ViaVersion)</h2>
 * The server's critical rule is its own (1.8), so only the client's send rule differs ({@code LocalPlayer.sendPosition},
 * {@code docs/CLIENT-1.9.md}):
 * <ul>
 *   <li>A: the release's move threshold ({@link Protocols#movementThresholdSquared}: 0.03, from 1.18.2 0.0002). A client
 *   that skips idle ticks ({@link PlayerContext#skipsTicks}) still sends its position after 20 ticks, also those it
 *   ran without a packet, so its reminder is told by time ({@link #tooSoon}). For the others a use-item rotation that
 *   may have been its tick's only packet counts as a tick ({@link PlayerContext#useTicks}).</li>
 *   <li>B: unchanged (a landing is the same collision and onGround on every release).</li>
 *   <li>C: 1.8 and 1.7 only.</li>
 *   <li>D: for a client that skips idle ticks a tick is judged only when the fall proves it came right after the
 *   previous packet ({@link TickGaps#adjacent}): an attack in an idle tick is followed by the next tick's packet. The
 *   translator's idle packets are no ticks. Ground ticks cannot be proven, so the ground share is the prior alone.
 *   1.21.2+ clients whose translator ends every tick are judged as 1.8.</li>
 * </ul>
 */
public final class CriticalsChecks implements PlayerContext.TickListener, PlayerContext.TransactionListener,
        AttackListener {

    static final double TICK_MS = 50.0D;
    /** {@code onUpdateWalkingPlayer}: squared distance the position must exceed to be sent. */
    static final double MIN_SENT_MOVE_SQ = 9.0E-4D;
    /** The client sends its position at least every 20 ticks; one tick of slack for the counter's order. */
    static final int FORCED_SEND_TICKS = 19;
    static final int ATTACK_WINDOW_TICKS = 8;
    static final double GROUND_EPSILON = 1.0E-9D;
    /** Horizontal distance (blocks) from the last ground position within which CriticalsB judges. */
    static final double GROUND_RADIUS = 1.0D;
    /** Air phases and ground stretches kept for CriticalsC. */
    static final int PHASES = 10;
    /** Fewest ticks in a phase for CriticalsC: shorter ones are mostly clock quantization. */
    static final int MIN_PHASE_TICKS = 5;
    /** A jump is about 12 ticks; longer air phases are falls, not criticals. */
    static final int MAX_AIR_TICKS = 40;
    /** Ground stretches longer than this are cut: the end is what matters, right before the next jump. */
    static final int MAX_GROUND_TICKS = 40;
    /** Ticks after an attack that still count as combat for CriticalsC. */
    static final int COMBAT_TICKS = 40;
    /** Most clock progress credited per tick of a phase, so one stall moves a phase but not the median. */
    static final double MAX_RATIO = 3.0D;
    /** A jump falls for about 6 ticks plus the landing tick; shorter falls are mostly clock quantization. */
    static final int MIN_FALL_TICKS = 4;
    private static final long NO_FALL = Long.MIN_VALUE;
    private static final long NO_CLOCK = Long.MIN_VALUE;
    /** The clock moves in steps of one transaction (one per server tick), so it may be short by up to one step. */
    static final long CLOCK_STEP_NANOS = 50_000_000L;
    /** Fewest ground stretches before their median replaces real time (1.0) as the baseline. */
    static final int MIN_GROUND_PHASES = 3;
    /** CriticalsC: tick intervals (the fall's included) the client's frame time is read from. */
    static final int FRAME_TICKS = 24;
    /**
     * CriticalsC: widest spread (share of a frame) of the two heaps of tick intervals a frame grid makes. The halves of
     * one heap spread at least 0.29 of the distance between them (even jitter), usually 0.35 or more.
     */
    static final double GRID_SPREAD = 0.25D;
    /** CriticalsC: how far (share of a frame) the lower heap may lie from a multiple of the frame. */
    static final double GRID_OFFSET = 0.2D;
    /** CriticalsC: longest frame (ms): the frame limit's lowest setting is 10 fps. Longer silences are held packets. */
    static final double MAX_FRAME_MS = 110.0D;
    /** CriticalsC: how many deviations of the intervals a tick on time may come later than a frame. */
    static final double GRID_SIGMAS = 3.0D;
    /**
     * CriticalsC: least deviation (ms) of tick intervals whose heaps the line's jitter blurred that may be frames. High
     * frame rates stay below it up to about 25 ms of jitter.
     */
    static final double BLURRED_SPREAD_MS = 11.0D;
    /** CriticalsC: skewness of the intervals from which a few of them were two frames, or none, instead of one. */
    static final double FRAME_SKEW = 0.8D;
    /** CriticalsD: least time (ms) between an attack and its tick's flying packet that is a split. */
    static final double SPLIT_MS = 25.0D;
    /** CriticalsD: least time (ms) an answer stands alone, a tick after the last flying packet, that is silent. */
    static final double SILENT_MS = 25.0D;
    /** CriticalsD: an attack this soon (ms) after a flying packet was sent after that tick (KillAura's business). */
    static final double AFTER_TICK_MS = 5.0D;
    /** CriticalsD: judged ticks in the air and on the ground kept for the held rates. */
    static final int AIR_WINDOW_D = 40;
    static final int GROUND_WINDOW_D = 120;
    /** CriticalsD: fewest judged ticks in the air before a held rate is judged. */
    static final int MIN_AIR_TICKS_D = 10;
    /** CriticalsD: the ground rate starts from one held tick in ten. */
    static final double GROUND_PRIOR_HELD = 1.0D;
    static final double GROUND_PRIOR_TICKS = 10.0D;
    /** CriticalsD: least share of held ticks in the air, and how many times the ground's share it must be. */
    static final double MIN_AIR_RATE = 0.2D;
    static final double HELD_RATIO = 1.5D;
    /** CriticalsD: how far above the ground's share the held ticks in the air must be, in deviations of the difference. */
    static final double HELD_SIGMAS = 3.5D;
    /**
     * CriticalsD: the same at the line's rate, for a share below {@link #MOST_AIR_RATE}. Legit bots on lossy lines come to
     * 3.9 and hold at most 40 %; a hold on every fall holds about half of the ticks or more.
     */
    static final double LINE_SIGMAS = 4.0D;
    static final double MOST_AIR_RATE = 0.45D;
    /** CriticalsD: fewest held ticks in the air: at a ground share near 0 the deviations say nothing of three or four. */
    static final int MIN_AIR_HELD_D = 6;
    /**
     * CriticalsA, a client that skips idle ticks: the most time from the last position to a step. Packet criticals send
     * their steps in one burst. A vanilla reminder comes 20 ticks after the last position, about a second; a client that
     * froze runs at most 10 of them at once ({@code Minecraft.runTick}), so never less than half a second.
     */
    static final long SKIP_STEP_NANOS = 450_000_000L;

    private static final int A = 0;
    private static final int B = 1;
    private static final int C = 2;
    private static final int D = 3;
    private static final int[] EVIDENCE = {A, B, D};
    private static final CheckType[] TYPES = {CheckType.CRITICALS_A, CheckType.CRITICALS_B, CheckType.CRITICALS_C,
            CheckType.CRITICALS_D};
    private static final long MS = 1_000_000L;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private long tick;
    private long lastAttackTick = Long.MIN_VALUE / 2;

    // A and B.
    private boolean sentValid;
    private double sentX;
    private double sentY;
    private double sentZ;
    private int ticksSinceSent;
    private long sentNanos;
    /** Client clock (write time of the latest answered transaction) at the last position, or {@link #NO_CLOCK}. */
    private long sentClock = NO_CLOCK;
    private long useTicks;
    private boolean groundValid;
    private double groundX;
    private double groundY;
    private double groundZ;
    private long unansweredBefore;
    private long answersBefore;

    // A, B and D have independent eight-tick windows. A burst is dated by its last report.
    private static final class Evidence {
        long tick;
        String detail;
        boolean counted;
        long unattached;
    }

    private final Evidence[] evidence = {new Evidence(), new Evidence(), null, new Evidence()};
    private int pending;
    private long lastJudgedAttack = Long.MIN_VALUE / 2;

    // D.
    private long lastFlyingNanos = Long.MIN_VALUE;
    /** The server gives a critical: in the air and down since the ground, by the last flying packet. */
    private boolean fell;
    private long firstAttackNanos = Long.MIN_VALUE;
    private long lastAnswerNanos = Long.MIN_VALUE;
    private long silentAnswerNanos = Long.MIN_VALUE;
    private final boolean[] airWindow = new boolean[AIR_WINDOW_D];
    private int airNextD;
    private int airTicksD;
    private int airHeld;
    private final boolean[] groundWindow = new boolean[GROUND_WINDOW_D];
    private int groundNextD;
    private int groundTicksD;
    private int groundHeld;
    private double lastHeldRatio = Double.NaN;
    private double maxHeldRatio = Double.NaN;
    private final TickGaps gaps = new TickGaps();

    // C.
    private boolean clockStarted;
    private boolean wasOnGround = true;
    private long phaseStartClock;
    private long phaseStartNanos;
    private int phaseTicks;
    private boolean phaseAttacked;
    private boolean phaseUsable;
    private final double[] sorted = new double[PHASES];
    private final double[] air = new double[PHASES];
    private int airCount;
    private int airNext;
    private final double[] ground = new double[PHASES];
    private int groundCount;
    private int groundNext;
    private long airPhases;
    private double lastAirMedian = Double.NaN;
    private double maxExcess = Double.NaN;
    private boolean hasLastY;
    private double lastY;
    private long lastClock;
    private long lastNanos;
    private long fallStartNanos;
    private long fallStartClock = NO_FALL;
    private int fallTicks;
    private double lastGroundMedian = Double.NaN;
    /** The last tick intervals (ms), for {@link #frameExplains}. */
    private final double[] steps = new double[FRAME_TICKS];
    private int stepNext;
    /** How late the fall's last tick came against the least late one before it, and the most it was (ms). */
    private double fallLate;
    private double fallRise;
    private long frameFalls;

    private final SubCheck[] checks = SubCheck.of(TYPES);

    public CriticalsChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
        Arrays.fill(steps, TICK_MS);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tick++;
        if (pending != 0) {
            expireEvidence(player);
        }
        boolean attacked = player.attacksThisTick() > 0;
        if (attacked) {
            lastAttackTick = tick;
        }
        boolean unsure = unsure(player);
        boolean skips = player.skipsTicks();
        if (!skips) {
            lag(player, nanos, unsure, true);
        } else if (!player.tickStatusOnly()) {
            // The translator's idle packets come from its own clock: no ticks for D.
            gaps.onTick(true, player.protocol(), player.self(), player.attacksThisTick(), unsure);
            lag(player, nanos, unsure, gaps.adjacent());
        }
        packets(player, nanos, attacked, unsure, skips);
        if (!Protocols.newerThan18(player.protocol())) {
            timer(player, nanos, attacked);
        }
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        // Attacks are resolved by the flying packet that ends their tick, right before onClientTick.
        if (firstAttackNanos == Long.MIN_VALUE || attack.arrivalNanos < firstAttackNanos) {
            firstAttackNanos = attack.arrivalNanos;
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        lastAnswerNanos = nanos;
        if (silentAnswerNanos == Long.MIN_VALUE && lastFlyingNanos != Long.MIN_VALUE
                && nanos - lastFlyingNanos > (long) (TICK_MS * MS)) {
            // The first answer more than a tick after the last flying packet: the client's next tick was due.
            silentAnswerNanos = nanos;
        }
    }

    private boolean unsure(PlayerContext player) {
        long unanswered = player.unansweredTeleports();
        long answers = player.teleportAnswers();
        boolean unsure = player.pendingTeleports() > 0 || unanswered != unansweredBefore || answers != answersBefore
                || !player.self().hasPosition()
                || player.riding().possiblyRiding(player.selfEntityId(), player.latency().ackedSequence());
        unansweredBefore = unanswered;
        answersBefore = answers;
        return unsure;
    }

    // ---- D -----------------------------------------------------------------------------------------------------

    /** {@code adjacent}: this packet came in the tick right after the previous one (always, unless ticks are skipped). */
    private void lag(PlayerContext player, long nanos, boolean unsure, boolean adjacent) {
        long attackNanos = firstAttackNanos;
        long silentNanos = silentAnswerNanos;
        long answerNanos = lastAnswerNanos;
        long previous = lastFlyingNanos;
        boolean falling = fell;
        firstAttackNanos = Long.MIN_VALUE;
        silentAnswerNanos = Long.MIN_VALUE;
        lastFlyingNanos = nanos;
        SelfState self = player.self();
        if (self.onGround()) {
            fell = false;
        } else if (sentValid && self.positionExact() && self.y() < sentY) {
            fell = true;
        }
        falling |= fell;
        if (unsure || previous == Long.MIN_VALUE || !adjacent) {
            return;
        }
        double margin = config.get().get(CheckType.CRITICALS_D).margin;
        boolean judged = false;
        boolean split = false;
        boolean silent = false;
        long next = attackNanos != Long.MIN_VALUE ? Math.min(attackNanos, nanos) : nanos;
        if (attackNanos != Long.MIN_VALUE && (attackNanos - previous) / 1e6 >= AFTER_TICK_MS) {
            judged = true;
            split = answerNanos > attackNanos || (nanos - attackNanos) / 1e6 >= SPLIT_MS + margin;
        }
        if (silentNanos != Long.MIN_VALUE) {
            judged = true;
            silent = (next - silentNanos) / 1e6 >= SILENT_MS + margin;
        }
        if (!judged) {
            return;
        }
        boolean held = split || silent;
        if (!falling) {
            groundHeld += (held ? 1 : 0) - (groundWindow[groundNextD] ? 1 : 0);
            groundWindow[groundNextD] = held;
            groundNextD = (groundNextD + 1) % groundWindow.length;
            groundTicksD = Math.min(groundWindow.length, groundTicksD + 1);
            return;
        }
        airHeld += (held ? 1 : 0) - (airWindow[airNextD] ? 1 : 0);
        airWindow[airNextD] = held;
        airNextD = (airNextD + 1) % airWindow.length;
        airTicksD = Math.min(airWindow.length, airTicksD + 1);
        if (!held || airTicksD < MIN_AIR_TICKS_D) {
            return;
        }
        // Lost packets and stalls split ticks in the air and on the ground alike; a lag critical only in the air.
        double airRate = airHeld / (double) airTicksD;
        double groundRate = (groundHeld + GROUND_PRIOR_HELD) / (groundTicksD + GROUND_PRIOR_TICKS);
        lastHeldRatio = airRate / groundRate;
        maxHeldRatio = Double.isNaN(maxHeldRatio) ? lastHeldRatio : Math.max(maxHeldRatio, lastHeldRatio);
        // Both shares are samples of the line's own rate, so the deviation is that of their difference.
        double samples = 1.0D / airTicksD + 1.0D / (groundTicksD + GROUND_PRIOR_TICKS);
        double excess = airRate - groundRate;
        if (airRate >= MIN_AIR_RATE && lastHeldRatio >= HELD_RATIO && airHeld >= MIN_AIR_HELD_D
                && excess >= HELD_SIGMAS * Math.sqrt(groundRate * (1.0D - groundRate) * samples)
                && (airRate >= MOST_AIR_RATE || excess >= LINE_SIGMAS * lineDeviation(samples))) {
            // Lost packets often split a tick. Format diagnostics only when the rates support evidence.
            String detail;
            if (split) {
                double ms = (nanos - attackNanos) / 1e6;
                detail = answerNanos > attackNanos
                        ? String.format("answered the server between an attack and its tick (%.0f ms apart)", ms)
                        : String.format("attack sent %.0f ms ahead of its tick", ms);
            } else {
                detail = String.format("answered %.0f ms after its last tick, then sent no tick for %.0f ms",
                        (silentNanos - previous) / 1e6, (next - silentNanos) / 1e6);
            }
            evidence(D, String.format("%s; held in %.0f%% of %d ticks in the air, %.0f%% on the ground", detail,
                    airRate * 100.0D, airTicksD, groundRate * 100.0D));
        }
    }

    /**
     * CriticalsD: the deviation of the difference of two shares at the rate of all ticks together. A ground share that
     * is low by chance has too small a deviation of its own.
     */
    private double lineDeviation(double samples) {
        double line = (airHeld + groundHeld + GROUND_PRIOR_HELD) / (airTicksD + groundTicksD + GROUND_PRIOR_TICKS);
        return Math.sqrt(line * (1.0D - line) * samples);
    }

    // ---- A and B -----------------------------------------------------------------------------------------------

    private void packets(PlayerContext player, long nanos, boolean attacked, boolean unsure, boolean skips) {
        SelfState self = player.self();
        if (unsure) {
            // The client compares with the last position it sent, which a teleport answer or riding does not update
            // the way this tracker sees it: start over from the next position. A teleport also zeroes the motion,
            // so the first tick after it stays at the teleport height with onGround=false (found on a real setback).
            sentValid = false;
            groundValid = false;
            return;
        }
        // A client that skips idle ticks counts them too; a use rotation may have been a tick's only packet (1.21+).
        long uses = player.useTicks();
        ticksSinceSent += 1 + (int) Math.min(FORCED_SEND_TICKS, uses - useTicks)
                + (skips ? player.skippedBeforeTick() : 0);
        useTicks = uses;
        if (ticksSinceSent > FORCED_SEND_TICKS + 1) {
            ticksSinceSent = FORCED_SEND_TICKS + 1;
        }
        if (self.positionExact()) {
            double x = self.x();
            double y = self.y();
            double z = self.z();
            if (sentValid) {
                double dx = x - sentX;
                double dy = y - sentY;
                double dz = z - sentZ;
                double sq = dx * dx + dy * dy + dz * dz;
                if (sq <= Protocols.movementThresholdSquared(player.protocol()) && (skips ? tooSoon(nanos)
                        : ticksSinceSent <= FORCED_SEND_TICKS)) {
                    evidence(A, skips
                            ? String.format("position sent after moving %.2g blocks, %.0f ms after the last",
                                    Math.sqrt(sq), (nanos - sentNanos) / 1e6)
                            : String.format("position sent after moving %.2g blocks, %d ticks after the last",
                                    Math.sqrt(sq), ticksSinceSent));
                }
                if (!self.onGround() && groundValid && dy < 0.0D && Math.abs(y - groundY) <= GROUND_EPSILON
                        && horizontal(x - groundX, z - groundZ) <= GROUND_RADIUS) {
                    evidence(B, String.format("fell %.4f blocks back to the ground height in the air", -dy));
                }
            }
            sentValid = true;
            sentX = x;
            sentY = y;
            sentZ = z;
            sentNanos = nanos;
            LatencyTracker latency = player.latency();
            sentClock = latency.ackedSequence() == 0 ? NO_CLOCK : latency.lastAckNanos() - latency.lastRttNanos();
            ticksSinceSent = 0;
            if (self.onGround()) {
                groundValid = true;
                groundX = x;
                groundY = y;
                groundZ = z;
            }
        }
        if (attacked) {
            judgeEvidence(player);
        }
    }

    /**
     * A client that skips idle ticks cannot have run the 20 ticks to its position reminder since its last position. Two
     * proofs, either is enough: it had answered a transaction the server wrote at {@link #sentClock} before it sent
     * that position, so all of them ran after that (whatever the network delayed); or the position just before came
     * within the limit and the skipped-tick bound leaves no room for them (any ping).
     */
    private boolean tooSoon(long nanos) {
        return sentClock != NO_CLOCK && nanos - sentClock <= SKIP_STEP_NANOS
                || nanos - sentNanos <= SKIP_STEP_NANOS && ticksSinceSent <= FORCED_SEND_TICKS;
    }

    private void evidence(int i, String detail) {
        Evidence e = evidence[i];
        if (e.detail == null) {
            pending++;
        }
        e.tick = tick;
        e.detail = detail;
    }

    /** Resolve old reports before this tick can refresh them or replace the preceding attack. */
    private void expireEvidence(PlayerContext player) {
        for (int i : EVIDENCE) {
            Evidence e = evidence[i];
            if (e.detail != null && tick - e.tick > ATTACK_WINDOW_TICKS) {
                if (e.tick - lastJudgedAttack > ATTACK_WINDOW_TICKS) {
                    e.unattached++;
                } else if (!e.counted) {
                    judge(player, i, 2.0D, 1.0D, e.detail);
                    e.counted = true;
                }
                e.detail = null;
                pending--;
            }
        }
    }

    /** Prefer the next attack. An attack can fail each check only once, including reports after it. */
    private void judgeEvidence(PlayerContext player) {
        lastJudgedAttack = tick;
        for (int i : EVIDENCE) {
            Evidence e = evidence[i];
            e.counted = e.detail != null;
            if (e.counted) {
                judge(player, i, 2.0D, 1.0D, e.detail);
                e.detail = null;
            } else {
                decay(i);
            }
        }
        pending = 0;
    }

    private static double horizontal(double dx, double dz) {
        return Math.sqrt(dx * dx + dz * dz);
    }

    // ---- C -----------------------------------------------------------------------------------------------------

    private void timer(PlayerContext player, long nanos, boolean attacked) {
        LatencyTracker latency = player.latency();
        boolean onGround = player.self().onGround();
        if (latency.ackedSequence() == 0) {
            return;
        }
        long clock = latency.lastAckNanos() - latency.lastRttNanos();
        boolean usable = player.pendingTeleports() == 0
                && !player.riding().possiblyRiding(player.selfEntityId(), latency.ackedSequence());
        SelfState self = player.self();
        boolean descending = self.positionExact() && hasLastY && self.y() < lastY;
        if (self.positionExact()) {
            lastY = self.y();
            hasLastY = true;
        }
        long previousClock = lastClock;
        long previousNanos = lastNanos;
        lastClock = clock;
        lastNanos = nanos;
        double step = clockStarted ? (nanos - previousNanos) / 1e6D : TICK_MS;
        steps[stepNext] = step;
        stepNext = (stepNext + 1) % FRAME_TICKS;
        if (!clockStarted) {
            clockStarted = true;
            startPhase(clock, nanos, onGround);
            return;
        }
        if (onGround != wasOnGround) {
            late(step);
            endPhase(player, clock, nanos);
            startPhase(clock, nanos, onGround);
            return;
        }
        if (!onGround && descending && fallTicks == 0) {
            // The fall starts after the previous tick (the top of the jump): only the way down is measured.
            fallStartClock = previousClock;
            fallStartNanos = previousNanos;
            fallLate = 0.0D;
            fallRise = 0.0D;
        }
        if (!onGround && fallStartClock != NO_FALL) {
            fallTicks++;
            late(step);
        }
        phaseTicks++;
        phaseAttacked |= attacked;
        phaseUsable &= usable;
        if (onGround && phaseTicks > MAX_GROUND_TICKS) {
            // Keep only the ground ticks right before the next jump.
            startPhase(clock, nanos, true);
        }
    }

    /** A tick of the fall that came {@code step} ms after the one before it. */
    private void late(double step) {
        fallLate = Math.max(0.0D, fallLate + step - TICK_MS);
        fallRise = Math.max(fallRise, fallLate);
    }

    private void startPhase(long clock, long nanos, boolean onGround) {
        wasOnGround = onGround;
        phaseStartClock = clock;
        phaseStartNanos = nanos;
        phaseTicks = 0;
        phaseAttacked = false;
        phaseUsable = true;
        fallStartClock = NO_FALL;
        fallTicks = 0;
    }

    private void endPhase(PlayerContext player, long clock, long nanos) {
        // The phase ends with this tick: its ticks are the ones since the start, this one included.
        int ticks = phaseTicks + 1;
        boolean combat = phaseAttacked || tick - lastAttackTick <= COMBAT_TICKS;
        if (!phaseUsable || !combat || ticks < MIN_PHASE_TICKS) {
            return;
        }
        double ratio = slowness(clock - phaseStartClock, nanos - phaseStartNanos, ticks);
        if (wasOnGround) {
            ground[groundNext] = ratio;
            groundNext = (groundNext + 1) % PHASES;
            groundCount = Math.min(PHASES, groundCount + 1);
            return;
        }
        // The way down: from the top of the jump to the landing tick, which is one more tick.
        int falling = fallTicks + 1;
        if (ticks > MAX_AIR_TICKS || !phaseAttacked || fallStartClock == NO_FALL || falling < MIN_FALL_TICKS) {
            return;
        }
        ratio = slowness(clock - fallStartClock, nanos - fallStartNanos, falling);
        if (ratio > 1.0D && frameExplains(fallRise)) {
            // Ticks on time that waited for the client's next frame look like this too.
            ratio = 1.0D;
            frameFalls++;
        }
        air[airNext] = ratio;
        airNext = (airNext + 1) % PHASES;
        airCount = Math.min(PHASES, airCount + 1);
        airPhases++;
        if (airCount < PHASES) {
            return;
        }
        double airMedian = median(air, airCount);
        double groundMedian = groundCount >= MIN_GROUND_PHASES ? median(ground, groundCount) : 1.0D;
        lastAirMedian = airMedian;
        lastGroundMedian = groundMedian;
        CheckSettings s = config.get().get(CheckType.CRITICALS_C);
        double excess = Math.min(airMedian - 1.0D, airMedian - groundMedian);
        maxExcess = Double.isNaN(maxExcess) ? excess : Math.max(maxExcess, excess);
        if (excess >= s.margin) {
            double weight = 1.0D + Math.min(1.0D, (excess - s.margin) / Math.max(0.05D, s.margin));
            judge(player, C, weight, excess * 100.0D, String.format(
                    "ticks on the way down %.0f%% slower (median of %d jumps), ground %.0f%%",
                    (airMedian - 1.0D) * 100.0D, airCount, (groundMedian - 1.0D) * 100.0D));
        } else {
            decay(C);
        }
    }

    /**
     * Whether the frames of a client on time explain that a fall came {@code rise} ms late. A tick runs in the first
     * frame after it is due, so it is late by less than a frame, and the tick intervals of a client whose frames do not
     * divide 50 ms are {@code k} and {@code k + 1} frames: two heaps a frame apart, the lower one at a multiple of it.
     * A slow timer comes later with every tick, whatever the frames: further than one.
     *
     * <p>Jitter near the frame time blurs the heaps, but not what is left of them. Two heaps {@code f} apart deviate by
     * at most {@code f / 2}, so the frame is at least twice the deviation. And jitter is even to both sides: a long tail
     * is the odd tick of two frames where most took one, so the frame is just under 50 ms; a short one the odd frame with
     * two ticks, so it is over 50 ms, {@code 50 + deviation^2 / 50}.
     */
    private boolean frameExplains(double rise) {
        double least = Double.POSITIVE_INFINITY;
        double most = Double.NEGATIVE_INFINITY;
        for (double step : steps) {
            least = Math.min(least, step);
            most = Math.max(most, step);
        }
        double middle = (least + most) / 2.0D;
        double longSum = 0.0D;
        double shortSum = 0.0D;
        double squares = 0.0D;
        int longs = 0;
        for (double step : steps) {
            squares += step * step;
            if (step > middle) {
                longSum += step;
                longs++;
            } else {
                shortSum += step;
            }
        }
        int shorts = FRAME_TICKS - longs;
        if (longs == 0) {
            return false;
        }
        double low = shortSum / shorts;
        double frame = longSum / longs - low;
        double jitter = Math.sqrt(Math.max(0.0D, squares - shortSum * low - longSum * (low + frame)) / FRAME_TICKS);
        double multiple = low / frame;
        if (frame <= MAX_FRAME_MS && jitter <= frame * GRID_SPREAD
                && Math.abs(multiple - Math.rint(multiple)) <= GRID_OFFSET) {
            return rise <= frame + GRID_SIGMAS * jitter;
        }
        double mean = (longSum + shortSum) / FRAME_TICKS;
        double cubes = 0.0D;
        for (double step : steps) {
            cubes += (step - mean) * (step - mean) * (step - mean);
        }
        double spread = Math.sqrt(Math.max(0.0D, squares / FRAME_TICKS - mean * mean));
        if (spread < BLURRED_SPREAD_MS || 2.0D * spread > MAX_FRAME_MS) {
            return false;
        }
        double skew = cubes / FRAME_TICKS / (spread * spread * spread);
        return rise <= (skew >= FRAME_SKEW ? TICK_MS
                : skew <= -FRAME_SKEW ? TICK_MS + spread * spread / TICK_MS : 2.0D * spread);
    }

    /**
     * Arrival time, capped by the clock lower bound plus one transaction step. Arrival times are exact but follow
     * uplink holds and clumps; the clock is not affected by those, but moves in steps of one transaction and jumps
     * ahead when the server writes an extra transaction after a burst (a hit), which legit falls with attacks hit
     * often. A slow timer stretches both, network effects rarely both at once.
     */
    private static double slowness(long clockNanos, long arrivalNanos, int ticks) {
        double ms = Math.min(clockNanos + CLOCK_STEP_NANOS, arrivalNanos) / 1e6;
        return Math.min(MAX_RATIO, Math.max(0.0D, ms / (ticks * TICK_MS)));
    }

    private double median(double[] values, int count) {
        System.arraycopy(values, 0, sorted, 0, count);
        Arrays.sort(sorted, 0, count);
        return count % 2 == 1 ? sorted[count / 2] : (sorted[count / 2 - 1] + sorted[count / 2]) / 2.0D;
    }

    // ---- buffers -----------------------------------------------------------------------------------------------

    private void decay(int i) {
        checks[i].pass(config.get().get(TYPES[i]));
    }

    private void judge(PlayerContext player, int i, double weight, double magnitude, String detail) {
        CheckSettings s = config.get().get(TYPES[i]);
        if (!s.enabled) {
            return;
        }
        checks[i].failWeighted(player, s, sink, weight, magnitude, detail);
    }

    private static int index(CheckType type) {
        for (int i = 0; i < TYPES.length; i++) {
            if (TYPES[i] == type) {
                return i;
            }
        }
        throw new IllegalArgumentException(type.id() + " is not a criticals check");
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        // CriticalsE needs the prediction: PredictionChecks judges it.
        return type.family().equals("Criticals") && type != CheckType.CRITICALS_E;
    }

    public double buffer(CheckType type) {
        return checks[index(type)].buffer();
    }

    public int violations(CheckType type) {
        return checks[index(type)].violations();
    }

    public long failures(CheckType type) {
        return checks[index(type)].failures();
    }

    /** CriticalsA/B/D evidence with no attack near it (not judged). */
    public long unattached(CheckType type) {
        int i = index(type);
        return i == C ? 0 : evidence[i].unattached;
    }

    /** Air phases with an attack measured by CriticalsC. */
    public long airPhases() {
        return airPhases;
    }

    /** Falls slower than real time that the client's frame time explains. */
    public long frameFalls() {
        return frameFalls;
    }

    /** Latest median slowness of air phases (1.0 = real time), NaN before {@link #PHASES} were measured. */
    public double airMedian() {
        return lastAirMedian;
    }

    /** Largest CriticalsC excess judged (share slower than real time and the ground), NaN before the first. */
    public double maxExcess() {
        return maxExcess;
    }

    public double groundMedian() {
        return lastGroundMedian;
    }

    /** Largest CriticalsD ratio of held ticks in the air to held ticks on the ground, NaN before the first. */
    public double maxHeldRatio() {
        return maxHeldRatio;
    }
}
