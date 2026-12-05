package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;

import java.util.function.Supplier;

/**
 * ReachA, ReachB, HitboxA, HitboxB and BacktrackE for one player. Runs on the player's network thread as an {@link AttackListener}.
 *
 * <p>All four use {@link AttackResult}, which already holds the most favourable legitimate interpretation of the
 * attack, so a legitimate client fails none of them; any legitimate failure is a model bug, not a threshold to raise.
 * Attacks that could not be evaluated (status other than OK) and attacks while the client may be in spectator mode
 * are skipped without changing buffers.
 *
 * <h2>Reach or hitbox</h2>
 * A hit whose look ray enters the vanilla box only beyond reach, while the box's nearest point is within reach, is
 * explained equally well by longer reach and by a grown box (Hitboxes): the client ray-traces the grown box against the
 * unchanged 3.0. Only two kinds of hit tell them apart: a nearest point beyond reach needs longer reach (a box grown
 * around the target is never nearer than reach when it is hit within reach), and a ray that misses the box needs a
 * grown box. Such an ambiguous hit therefore goes to ReachA only if the player made a hit that only reach explains
 * within the last {@link #REACH_EVIDENCE_ATTACKS} evaluated attacks, and to HitboxB otherwise. The check it does not
 * go to leaves its buffer unchanged.
 */
public final class CombatChecks implements AttackListener {

    /** Magnitude at which a failed attack gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT = 0.25D;
    /**
     * How many evaluated attacks a hit that only longer reach explains keeps ambiguous hits attributed to ReachA. Reach
     * cheats in the corpus make such hits about as often as ambiguous ones; a Hitboxes cheat never makes them.
     */
    static final int REACH_EVIDENCE_ATTACKS = 20;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final double[] buffers = new double[CheckType.values().length];
    private final int[] violations = new int[CheckType.values().length];
    private final long[] failedAttacks = new long[CheckType.values().length];
    private long evaluatedAttacks;
    /** {@link #evaluatedAttacks} at the latest hit whose nearest point was beyond reach; far in the past if none. */
    private long lastReachOnlyAttack = Long.MIN_VALUE / 2;

    public CombatChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        if (a.status != AttackResult.Status.OK || a.spectatorPossible) {
            return;
        }
        evaluatedAttacks++;
        CheckConfig cfg = config.get();

        double pointExcess = a.minPointDistance - a.reachLimit;
        if (pointExcess > 0) {
            lastReachOnlyAttack = evaluatedAttacks;
        }
        boolean rayHits = a.minRayDistance != Double.POSITIVE_INFINITY;
        // Ray hits only beyond reach, nearest point within: longer reach or a grown box (see class comment).
        boolean ambiguous = rayHits && a.minRayDistance > a.reachLimit && pointExcess <= 0;
        boolean reachShown = evaluatedAttacks - lastReachOnlyAttack <= REACH_EVIDENCE_ATTACKS;

        // ReachA: only defined when some legitimate ray hits the box; a miss is HitboxA's evidence.
        if (rayHits && !(ambiguous && !reachShown)) {
            double excess = a.minRayDistance - a.reachLimit;
            judge(player, cfg, CheckType.REACH_A, excess, a, excess > 0 ? String.format(
                    "ray %.3f > %.1f (vanilla rotation %.3f)", a.minRayDistance, a.reachLimit,
                    a.vanillaRayDistance) : null);
        }

        // HitboxB: judged on hits a ray reaches, unless they are ReachA's; a miss is HitboxA's.
        if (rayHits && !(ambiguous && reachShown)) {
            double grow = ambiguous ? a.reachExpansion : 0.0D;
            judge(player, cfg, CheckType.HITBOX_B, grow, a, grow > 0 ? String.format(
                    "hitbox must grow %.3f to be hit within %.1f (ray %.3f, nearest point %.3f)", grow,
                    a.reachLimit, a.minRayDistance, a.minPointDistance) : null);
        }

        judge(player, cfg, CheckType.REACH_B, pointExcess, a, pointExcess > 0 ? String.format(
                "nearest point %.3f > %.1f", a.minPointDistance, a.reachLimit) : null);

        judge(player, cfg, CheckType.HITBOX_A, a.requiredExpansion, a, a.requiredExpansion > 0 ? String.format(
                "hitbox must grow %.3f to be hit (ray %s)", a.requiredExpansion,
                a.minRayDistance == Double.POSITIVE_INFINITY ? "misses" : String.format("%.3f", a.minRayDistance))
                : null);

        // BacktrackE: a hit that connects only on the client's held-back view of the target.
        double held = HitValidator.backtrackExcess(a);
        if (held == held && a.minRayDistance <= a.reachLimit) {
            judge(player, cfg, CheckType.BACKTRACK_E, held, a, held > 0 ? String.format(
                    "hit where the target was %.0fms+ ago: view held %.0fms over the %.0fms floor (window +%.0fms), "
                            + "ray %.3f on the held view, %s on its positions within the window",
                    (a.windowNanos + a.floorNanos) / 1e6, a.heldNanos / 1e6, a.floorNanos / 1e6, a.windowNanos / 1e6,
                    a.minRayDistance, a.freshRayDistance == Double.POSITIVE_INFINITY ? "misses"
                            : String.format("%.3f", a.freshRayDistance)) : null);
        }
    }

    /** A Reach or Hitbox alert names Backtrack too when the client's view was held back at least this long. */
    static final long HELD_NOTE_NANOS = 50_000_000L;

    private void judge(PlayerContext player, CheckConfig cfg, CheckType type, double magnitude, AttackResult a,
                       String detail) {
        CheckSettings s = cfg.get(type);
        if (!s.enabled) {
            return;
        }
        int i = type.ordinal();
        if (!(magnitude > s.margin)) {
            buffers[i] = Math.max(0.0D, buffers[i] - s.decay);
            return;
        }
        failedAttacks[i]++;
        if (detail != null && type != CheckType.BACKTRACK_E && a.heldNanos >= HELD_NOTE_NANOS) {
            // Reach with Backtrack: the client's view of the target was held back when it hit (the owner 2026-11-18).
            detail += a.freshRayDistance == a.freshRayDistance
                    ? String.format(" + Backtrack: view held %.0fms, ray %s on the target's fresh position",
                    a.heldNanos / 1e6, a.freshRayDistance == Double.POSITIVE_INFINITY ? "misses"
                            : String.format("%.3f", a.freshRayDistance))
                    : String.format(" + Backtrack: view held %.0fms", a.heldNanos / 1e6);
        }
        double weight = 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT);
        buffers[i] = Math.min(2.0D * s.threshold, buffers[i] + weight);
        boolean confirmed = buffers[i] >= s.threshold;
        if (confirmed) {
            violations[i]++;
        }
        // Every failed attack is reported (owner requirement: each reach hit is shown); only confirmed ones count
        // as violations for punishment.
        sink.onViolation(new Violation(type, player.uuid(), player.name(), (int) failedAttacks[i], confirmed,
                buffers[i], magnitude, detail, player.latency().medianRttNanos()));
    }

    public double buffer(CheckType type) {
        return buffers[type.ordinal()];
    }

    /** Failed attacks that left the buffer at or above the threshold (confirmed violations). */
    public int violations(CheckType type) {
        return violations[type.ordinal()];
    }

    /** Attacks that failed this check, whether or not they raised a violation. */
    public long failedAttacks(CheckType type) {
        return failedAttacks[type.ordinal()];
    }

    public long evaluatedAttacks() {
        return evaluatedAttacks;
    }
}
