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

import java.util.function.Supplier;

/**
 * CriticalsA, CriticalsB (packet criticals) and CriticalsD (lag criticals) for one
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
    private static final long NO_CLOCK = Long.MIN_VALUE;
    /** CriticalsD: least time (ms) between an attack and its tick's flying packet that is a split. */
    static final double SPLIT_MS = 25.0D;
    /** CriticalsD: least time (ms) an answer stands alone, a tick after the last flying packet, that is silent. */
    static final double SILENT_MS = 25.0D;
    /** CriticalsD: an attack this soon (ms) after a flying packet was sent after that tick (KillAura's business). */
    static final double AFTER_TICK_MS = 5.0D;
    /** CriticalsD: judged ticks in the air and on the ground kept for the held rates. */
    static final int AIR_WINDOW_D = 40;
    static final int GROUND_WINDOW_D = 40;
    /** CriticalsD: fewest judged ticks in the air before a held rate is judged. */
    static final int MIN_AIR_TICKS_D = 10;
    /** CriticalsD: the ground rate starts from one held tick in ten. */
    static final double GROUND_PRIOR_HELD = 1.0D;
    static final double GROUND_PRIOR_TICKS = 10.0D;
    /** CriticalsD: least share of held ticks in the air, and how many times the ground's share it must be. */
    static final double MIN_AIR_RATE = 0.2D;
    static final double HELD_RATIO = 1.5D;
    /** CriticalsD: how far above the ground's share the held ticks in the air must be, in binomial deviations. */
    static final double HELD_SIGMAS = 3.0D;
    /**
     * CriticalsA, a client that skips idle ticks: the most time from the last position to a step. Packet criticals send
     * their steps in one burst. A vanilla reminder comes 20 ticks after the last position, about a second; a client that
     * froze runs at most 10 of them at once ({@code Minecraft.runTick}), so never less than half a second.
     */
    static final long SKIP_STEP_NANOS = 450_000_000L;

    private static final int A = 0;
    private static final int B = 1;
    private static final int D = 2;
    private static final CheckType[] TYPES = {CheckType.CRITICALS_A, CheckType.CRITICALS_B, CheckType.CRITICALS_D};
    private static final long MS = 1_000_000L;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private long tick;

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

    private final Evidence[] evidence = {new Evidence(), new Evidence(), new Evidence()};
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

    private final SubCheck[] checks = SubCheck.of(TYPES);

    public CriticalsChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tick++;
        if (pending != 0) {
            expireEvidence(player);
        }
        boolean attacked = player.attacksThisTick() > 0;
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
        double chance = groundRate * airTicksD
                + HELD_SIGMAS * Math.sqrt(airTicksD * groundRate * (1.0D - groundRate));
        if (airRate >= MIN_AIR_RATE && lastHeldRatio >= HELD_RATIO && airHeld >= chance) {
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
        for (int i = 0; i < evidence.length; i++) {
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
        for (int i = 0; i < evidence.length; i++) {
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
        return evidence[index(type)].unattached;
    }

    /** Largest CriticalsD ratio of held ticks in the air to held ticks on the ground, NaN before the first. */
    public double maxHeldRatio() {
        return maxHeldRatio;
    }
}
