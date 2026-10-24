package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;

import java.util.function.Supplier;

/**
 * ReachA, ReachB and HitboxA for one player. Runs on the player's network thread as an {@link AttackListener}.
 *
 * <p>All three use {@link AttackResult}, which already holds the most favourable legitimate interpretation of the
 * attack, so a legitimate client fails none of them; any legitimate failure is a model bug, not a threshold to raise.
 * Attacks that could not be evaluated (status other than OK) and attacks while the client may be in spectator mode
 * are skipped without changing buffers.
 */
public final class CombatChecks implements AttackListener {

    /** Magnitude at which a failed attack gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT = 0.25D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final double[] buffers = new double[CheckType.values().length];
    private final int[] violations = new int[CheckType.values().length];
    private final long[] failedAttacks = new long[CheckType.values().length];
    private long evaluatedAttacks;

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

        // ReachA: only defined when some legitimate ray hits the box; a miss is HitboxA's evidence.
        if (a.minRayDistance != Double.POSITIVE_INFINITY) {
            double excess = a.minRayDistance - a.reachLimit;
            judge(player, cfg, CheckType.REACH_A, excess, a, excess > 0 ? String.format(
                    "ray %.3f > %.1f (vanilla rotation %.3f)", a.minRayDistance, a.reachLimit,
                    a.vanillaRayDistance) : null);
        }

        double pointExcess = a.minPointDistance - a.reachLimit;
        judge(player, cfg, CheckType.REACH_B, pointExcess, a, pointExcess > 0 ? String.format(
                "nearest point %.3f > %.1f", a.minPointDistance, a.reachLimit) : null);

        judge(player, cfg, CheckType.HITBOX_A, a.requiredExpansion, a, a.requiredExpansion > 0 ? String.format(
                "hitbox must grow %.3f to be hit (ray %s)", a.requiredExpansion,
                a.minRayDistance == Double.POSITIVE_INFINITY ? "misses" : String.format("%.3f", a.minRayDistance))
                : null);
    }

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
