package com.rajozost.anticheat.core.check.criticals;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.self.SelfState;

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
 * A lost packet does split ticks (TCP holds what follows until it is resent), but in the air and on the ground alike:
 * a held tick in the air (a critical) fails, next to an attack, when the share of held ticks in the air is at least
 * {@link #MIN_AIR_RATE} and {@link #HELD_RATIO} times the share on the ground. Not around teleports or riding.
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
    /** The clock moves in steps of one transaction (one per server tick), so it may be short by up to one step. */
    static final long CLOCK_STEP_NANOS = 50_000_000L;
    /** Fewest ground stretches before their median replaces real time (1.0) as the baseline. */
    static final int MIN_GROUND_PHASES = 3;
    /** CriticalsD: least time (ms) between an attack and its tick's flying packet that is a split. */
    static final double SPLIT_MS = 25.0D;
    /** CriticalsD: least time (ms) an answer stands alone, a tick after the last flying packet, that is silent. */
    static final double SILENT_MS = 25.0D;
    /** CriticalsD: an attack this soon (ms) after a flying packet was sent after that tick (KillAura's business). */
    static final double AFTER_TICK_MS = 5.0D;
    /** CriticalsD: judged ticks in the air and on the ground kept for the held rates. */
    static final int AIR_WINDOW_D = 20;
    static final int GROUND_WINDOW_D = 40;
    /** CriticalsD: fewest judged ticks in the air before a held rate is judged. */
    static final int MIN_AIR_TICKS_D = 10;
    /** CriticalsD: the ground rate starts from one held tick in ten. */
    static final double GROUND_PRIOR_HELD = 1.0D;
    static final double GROUND_PRIOR_TICKS = 10.0D;
    /** CriticalsD: least share of held ticks in the air, and how many times the ground's share it must be. */
    static final double MIN_AIR_RATE = 0.25D;
    static final double HELD_RATIO = 1.5D;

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
    private boolean groundValid;
    private double groundX;
    private double groundY;
    private double groundZ;
    private long unansweredBefore;
    private long answersBefore;
    private long evidenceTick = Long.MIN_VALUE / 2;
    private final boolean[] evidence = new boolean[4];
    private String evidenceDetail;
    private final long[] unattached = new long[4];

    // D.
    private long lastFlyingNanos = Long.MIN_VALUE;
    private boolean lastFlyingAir;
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

    // C.
    private boolean clockStarted;
    private boolean wasOnGround = true;
    private long phaseStartClock;
    private long phaseStartNanos;
    private int phaseTicks;
    private boolean phaseAttacked;
    private boolean phaseUsable;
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

    private final double[] buffers = new double[4];
    private final int[] violations = new int[4];
    private final long[] failures = new long[4];

    public CriticalsChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tick++;
        boolean attacked = player.attacksThisTick() > 0;
        if (attacked) {
            lastAttackTick = tick;
        }
        boolean unsure = unsure(player);
        lag(player, nanos, unsure);
        packets(player, attacked, unsure);
        timer(player, nanos, attacked);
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

    private void lag(PlayerContext player, long nanos, boolean unsure) {
        long attackNanos = firstAttackNanos;
        long silentNanos = silentAnswerNanos;
        long answerNanos = lastAnswerNanos;
        long previous = lastFlyingNanos;
        boolean air = lastFlyingAir;
        firstAttackNanos = Long.MIN_VALUE;
        silentAnswerNanos = Long.MIN_VALUE;
        lastFlyingNanos = nanos;
        lastFlyingAir = !player.self().onGround();
        if (unsure || previous == Long.MIN_VALUE) {
            return;
        }
        double margin = config.get().get(CheckType.CRITICALS_D).margin;
        boolean judged = false;
        String detail = null;
        if (attackNanos != Long.MIN_VALUE && (attackNanos - previous) / 1e6 >= AFTER_TICK_MS) {
            judged = true;
            double split = (nanos - attackNanos) / 1e6;
            if (answerNanos > attackNanos) {
                detail = String.format("answered the server between an attack and its tick (%.0f ms apart)", split);
            } else if (split >= SPLIT_MS + margin) {
                detail = String.format("attack sent %.0f ms ahead of its tick", split);
            }
        }
        if (silentNanos != Long.MIN_VALUE) {
            judged = true;
            // The first packet of the next tick: its attack, or the flying packet.
            long next = attackNanos != Long.MIN_VALUE ? Math.min(attackNanos, nanos) : nanos;
            double silent = (next - silentNanos) / 1e6;
            if (detail == null && silent >= SILENT_MS + margin) {
                detail = String.format("answered %.0f ms after its last tick, then sent no tick for %.0f ms",
                        (silentNanos - previous) / 1e6, silent);
            }
        }
        if (!judged) {
            return;
        }
        boolean held = detail != null;
        if (!air) {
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
        if (airRate >= MIN_AIR_RATE && lastHeldRatio >= HELD_RATIO) {
            evidence(D, String.format("%s; held in %.0f%% of %d ticks in the air, %.0f%% on the ground", detail,
                    airRate * 100.0D, airTicksD, groundRate * 100.0D));
        }
    }

    // ---- A and B -----------------------------------------------------------------------------------------------

    private void packets(PlayerContext player, boolean attacked, boolean unsure) {
        SelfState self = player.self();
        if (unsure) {
            // The client compares with the last position it sent, which a teleport answer or riding does not update
            // the way this tracker sees it: start over from the next position. A teleport also zeroes the motion,
            // so the first tick after it stays at the teleport height with onGround=false (found on a real setback).
            sentValid = false;
            groundValid = false;
            return;
        }
        ticksSinceSent++;
        if (self.positionExact()) {
            double x = self.x();
            double y = self.y();
            double z = self.z();
            if (sentValid) {
                double dx = x - sentX;
                double dy = y - sentY;
                double dz = z - sentZ;
                double sq = dx * dx + dy * dy + dz * dz;
                if (sq <= MIN_SENT_MOVE_SQ && ticksSinceSent <= FORCED_SEND_TICKS) {
                    evidence(A, String.format("position sent after moving %.2g blocks, %d ticks after the last",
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
            ticksSinceSent = 0;
            if (self.onGround()) {
                groundValid = true;
                groundX = x;
                groundY = y;
                groundZ = z;
            }
        }
        judgeEvidence(player, attacked);
    }

    private void evidence(int i, String detail) {
        evidenceTick = tick;
        if (!evidence[i]) {
            evidence[i] = true;
            evidenceDetail = evidenceDetail == null ? detail : evidenceDetail + "; " + detail;
        }
    }

    /**
     * Evidence counts once, for the next attack, or for an attack before it when none follows within the window.
     * Cheat packets come before the attack they are for; the window also covers a delayed attack.
     */
    private void judgeEvidence(PlayerContext player, boolean attacked) {
        boolean open = evidence[A] || evidence[B] || evidence[D];
        if (!open) {
            if (attacked) {
                for (int i : EVIDENCE) {
                    decay(i);
                }
            }
            return;
        }
        boolean expired = tick - evidenceTick > ATTACK_WINDOW_TICKS;
        if (!attacked && !expired) {
            return;
        }
        if (attacked || evidenceTick - lastAttackTick <= ATTACK_WINDOW_TICKS) {
            for (int i : EVIDENCE) {
                if (evidence[i]) {
                    judge(player, i, 2.0D, 1.0D, evidenceDetail);
                }
            }
        } else {
            // Out of combat: not a critical. Kept for diagnostics only.
            for (int i : EVIDENCE) {
                if (evidence[i]) {
                    unattached[i]++;
                }
            }
        }
        evidence[A] = false;
        evidence[B] = false;
        evidence[D] = false;
        evidenceDetail = null;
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
        if (!clockStarted) {
            clockStarted = true;
            startPhase(clock, nanos, onGround);
            return;
        }
        if (onGround != wasOnGround) {
            endPhase(player, clock, nanos);
            startPhase(clock, nanos, onGround);
            return;
        }
        if (!onGround && descending && fallTicks == 0) {
            // The fall starts after the previous tick (the top of the jump): only the way down is measured.
            fallStartClock = previousClock;
            fallStartNanos = previousNanos;
        }
        if (!onGround && fallStartClock != NO_FALL) {
            fallTicks++;
        }
        phaseTicks++;
        phaseAttacked |= attacked;
        phaseUsable &= usable;
        if (onGround && phaseTicks > MAX_GROUND_TICKS) {
            // Keep only the ground ticks right before the next jump.
            startPhase(clock, nanos, true);
        }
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
     * Arrival time, capped by the clock lower bound plus one transaction step. Arrival times are exact but follow
     * uplink holds and clumps; the clock is not affected by those, but moves in steps of one transaction and jumps
     * ahead when the server writes an extra transaction after a burst (a hit), which legit falls with attacks hit
     * often. A slow timer stretches both, network effects rarely both at once.
     */
    private static double slowness(long clockNanos, long arrivalNanos, int ticks) {
        double ms = Math.min(clockNanos + CLOCK_STEP_NANOS, arrivalNanos) / 1e6;
        return Math.min(MAX_RATIO, Math.max(0.0D, ms / (ticks * TICK_MS)));
    }

    private static double median(double[] values, int count) {
        double[] sorted = Arrays.copyOf(values, count);
        Arrays.sort(sorted);
        return count % 2 == 1 ? sorted[count / 2] : (sorted[count / 2 - 1] + sorted[count / 2]) / 2.0D;
    }

    // ---- buffers -----------------------------------------------------------------------------------------------

    private void decay(int i) {
        buffers[i] = Math.max(0.0D, buffers[i] - config.get().get(TYPES[i]).decay);
    }

    private void judge(PlayerContext player, int i, double weight, double magnitude, String detail) {
        CheckSettings s = config.get().get(TYPES[i]);
        if (!s.enabled) {
            return;
        }
        failures[i]++;
        buffers[i] = Math.min(2.0D * s.threshold, buffers[i] + weight);
        boolean confirmed = buffers[i] >= s.threshold;
        if (confirmed) {
            violations[i]++;
        }
        sink.onViolation(new Violation(TYPES[i], player.uuid(), player.name(), (int) failures[i], confirmed,
                buffers[i], magnitude, detail, player.latency().medianRttNanos()));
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
        return buffers[index(type)];
    }

    public int violations(CheckType type) {
        return violations[index(type)];
    }

    public long failures(CheckType type) {
        return failures[index(type)];
    }

    /** CriticalsA/B/D evidence with no attack near it (not judged). */
    public long unattached(CheckType type) {
        int i = index(type);
        return i == C ? 0 : unattached[i];
    }

    /** Air phases with an attack measured by CriticalsC. */
    public long airPhases() {
        return airPhases;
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
