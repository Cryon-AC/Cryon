package com.rajozost.anticheat.core.check.criticals;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.TickGaps;

import java.util.function.Supplier;

/**
 * Criticals the player's fall did not earn. The client's rules, the 1.9+ branches and all measurements:
 * {@code docs/checks/criticals.md}. Every flying packet that is not a teleport answer counts as a tick, so packets a
 * cheat inserts count here as they do for the server.
 */
public final class CriticalsChecks extends CheckFamily implements PlayerContext.TickListener,
        PlayerContext.TransactionListener, AttackListener {

    private static final double TICK_MS = FallTimer.TICK_MS;
    static final int ATTACK_WINDOW_TICKS = 8;
    /** Ticks after an attack that still count as combat for CriticalsC. */
    static final int COMBAT_TICKS = 40;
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
    private static final long MS = 1_000_000L;

    private long tick;
    private long lastAttackTick = Long.MIN_VALUE / 2;

    /** The last position sent, for the way down. */
    private boolean sentValid;
    private double sentY;
    private long unansweredBefore;
    private long answersBefore;

    /** CriticalsD: the last held tick next to a fight, waiting for an attack within {@link #ATTACK_WINDOW_TICKS}. */
    private long evidenceTick;
    private String evidence;
    private boolean counted;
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

    private final SubCheck lagCriticals = sub(CheckType.CRITICALS_D);
    private final FallTimer timer = new FallTimer(sub(CheckType.CRITICALS_C));

    public CriticalsChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.CRITICALS_C, CheckType.CRITICALS_D);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        tick++;
        if (evidence != null) {
            expireEvidence(player);
        }
        boolean attacked = player.clicks().attacksThisTick() > 0;
        if (attacked) {
            lastAttackTick = tick;
        }
        boolean unsure = unsure(player);
        boolean skips = player.skipsTicks();
        if (!skips) {
            lag(player, nanos, unsure, true, true);
        } else if (!player.tickStatusOnly()) {
            // The translator's idle packets come from its own clock: no ticks for D.
            gaps.onTick(true, player.protocol(), player.self(), player.clicks().attacksThisTick(), unsure);
            lag(player, nanos, unsure, gaps.adjacent(), gaps.adjacentInOpenAir() || player.spans().slidOn());
        }
        if (unsure) {
            sentValid = false;
        } else {
            if (player.self().positionExact()) {
                sentValid = true;
                sentY = player.self().y();
            }
            if (attacked) {
                judgeEvidence(player);
            }
        }
        if (!skips || !player.tickStatusOnly()) {
            timer.onTick(player, nanos, attacked, tick - lastAttackTick <= COMBAT_TICKS,
                    !skips || player.spans().skippedBeforeTick() == 0);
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

    /**
     * {@code adjacent}: this packet came in the tick right after the previous one (always, unless ticks are skipped);
     * {@code likely}: it probably did, enough for the ticks that are no critical (one that did not only raises their
     * share of held ticks).
     */
    private void lag(PlayerContext player, long nanos, boolean unsure, boolean adjacent, boolean likely) {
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
        if (unsure || previous == Long.MIN_VALUE || !(adjacent || likely && !falling)) {
            return;
        }
        double margin = lagCriticals.settings().margin;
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
            evidenceTick = tick;
            evidence = String.format("%s; held in %.0f%% of %d ticks in the air, %.0f%% on the ground", detail,
                    airRate * 100.0D, airTicksD, groundRate * 100.0D);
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

    /** Resolves an old report before this tick can refresh it or replace the preceding attack. */
    private void expireEvidence(PlayerContext player) {
        if (tick - evidenceTick <= ATTACK_WINDOW_TICKS) {
            return;
        }
        if (evidenceTick - lastJudgedAttack <= ATTACK_WINDOW_TICKS && !counted) {
            lagCriticals.failWeighted(player, 2.0D, 1.0D, evidence);
            counted = true;
        }
        evidence = null;
    }

    /** Prefers the next attack. An attack can fail CriticalsD only once, including reports after it. */
    private void judgeEvidence(PlayerContext player) {
        lastJudgedAttack = tick;
        counted = evidence != null;
        if (counted) {
            lagCriticals.failWeighted(player, 2.0D, 1.0D, evidence);
            evidence = null;
        } else {
            lagCriticals.pass();
        }
    }

    /** Air phases with an attack measured by CriticalsC. */
    public long airPhases() {
        return timer.falls();
    }

    /** Latest median slowness of air phases (1.0 = real time), NaN before the first were judged. */
    public double airMedian() {
        return timer.airMedian();
    }

    public double groundMedian() {
        return timer.groundMedian();
    }
}
