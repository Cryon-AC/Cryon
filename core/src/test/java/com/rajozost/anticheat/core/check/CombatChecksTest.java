package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CombatChecksTest {

    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final List<Violation> raised = new ArrayList<>();
    private final CombatChecks checks = new CombatChecks(CheckConfig::defaults, raised::add);

    private static AttackResult hit(double ray, double point, double expansion) {
        AttackResult a = new AttackResult();
        a.minRayDistance = ray;
        a.vanillaRayDistance = ray;
        a.minPointDistance = point;
        a.requiredExpansion = expansion;
        return a;
    }

    @Test
    void oneFarHitNeverFlags() {
        checks.onAttack(player, hit(5.0, 4.9, 0));
        assertEquals(2, raised.size(), "ReachA and ReachB report the hit");
        assertTrue(raised.stream().noneMatch(v -> v.confirmed), "but a single hit is never confirmed");
        assertEquals(0, checks.violations(CheckType.REACH_A));
        assertEquals(1, checks.failedAttacks(CheckType.REACH_A));
        assertEquals(2.0, checks.buffer(CheckType.REACH_A), 1e-12);
    }

    @Test
    void repeatedReachFlagsAndLegitHitsDecay() {
        checks.onAttack(player, hit(3.2, 3.1, 0));
        checks.onAttack(player, hit(3.2, 2.9, 0));
        assertEquals(1, checks.violations(CheckType.REACH_A));
        assertEquals(0, checks.violations(CheckType.REACH_B));
        double before = checks.buffer(CheckType.REACH_A);
        checks.onAttack(player, hit(2.5, 2.4, 0));
        assertEquals(before - CheckConfig.DEFAULT_SETTINGS.decay, checks.buffer(CheckType.REACH_A), 1e-12);
        assertEquals("ReachA", raised.get(0).check.id());
        assertTrue(raised.stream().anyMatch(v -> v.check == CheckType.REACH_A && v.confirmed));
    }

    @Test
    void exactlyAtTheLimitPasses() {
        for (int i = 0; i < 10; i++) {
            checks.onAttack(player, hit(3.0, 3.0, 0));
        }
        assertTrue(raised.isEmpty());
    }

    @Test
    void creativeReachIsSix() {
        for (int i = 0; i < 10; i++) {
            AttackResult a = hit(5.5, 5.4, 0);
            a.reachLimit = AttackResult.CREATIVE_REACH;
            checks.onAttack(player, a);
        }
        assertTrue(raised.isEmpty());
    }

    @Test
    void missedRayIsHitboxNotReachA() {
        for (int i = 0; i < 3; i++) {
            checks.onAttack(player, hit(Double.POSITIVE_INFINITY, 2.0, 0.4));
        }
        assertEquals(0, checks.failedAttacks(CheckType.REACH_A));
        assertEquals(3, checks.failedAttacks(CheckType.HITBOX_A));
        assertEquals(3, raised.size());
        assertEquals(2, checks.violations(CheckType.HITBOX_A));
    }

    @Test
    void unevaluatedAndSpectatorAttacksAreSkipped() {
        AttackResult unknown = hit(9, 9, 1);
        unknown.status = AttackResult.Status.DEGRADED;
        AttackResult spectator = hit(9, 9, 1);
        spectator.spectatorPossible = true;
        for (int i = 0; i < 5; i++) {
            checks.onAttack(player, unknown);
            checks.onAttack(player, spectator);
        }
        assertEquals(0, checks.evaluatedAttacks());
        assertTrue(raised.isEmpty());
    }

    @Test
    void disabledCheckDoesNothing() {
        CheckConfig cfg = CheckConfig.defaults().with(CheckType.REACH_A,
                CheckConfig.DEFAULT_SETTINGS.withEnabled(false));
        CombatChecks c = new CombatChecks(() -> cfg, raised::add);
        for (int i = 0; i < 5; i++) {
            c.onAttack(player, hit(4.0, 2.9, 0));
        }
        assertEquals(0, c.failedAttacks(CheckType.REACH_A));
        assertTrue(raised.isEmpty());
    }

    private static AttackResult grazing(double ray, double point, double reachExpansion) {
        AttackResult a = hit(ray, point, 0);
        a.reachExpansion = reachExpansion;
        return a;
    }

    @Test
    void longRayWithNearPointIsHitboxBWithoutReachEvidence() {
        // Hitboxes 0.07: the ray enters the vanilla box at 3.05, but the box's nearest point is within 3.0.
        for (int i = 0; i < 5; i++) {
            checks.onAttack(player, grazing(3.05, 2.7, 0.03));
        }
        assertEquals(0, checks.failedAttacks(CheckType.REACH_A));
        assertEquals(0, checks.failedAttacks(CheckType.REACH_B));
        assertEquals(5, checks.failedAttacks(CheckType.HITBOX_B));
        assertTrue(checks.violations(CheckType.HITBOX_B) > 0);
    }

    @Test
    void longRayGoesToReachAAfterAHitOnlyReachExplains() {
        checks.onAttack(player, grazing(3.2, 3.1, 0.15));
        checks.onAttack(player, grazing(3.1, 2.95, 0.05));
        assertEquals(2, checks.failedAttacks(CheckType.REACH_A));
        assertEquals(0, checks.failedAttacks(CheckType.HITBOX_B));
        for (int i = 0; i < CombatChecks.REACH_EVIDENCE_ATTACKS; i++) {
            checks.onAttack(player, hit(2.5, 2.4, 0));
        }
        checks.onAttack(player, grazing(3.1, 2.95, 0.05));
        assertEquals(2, checks.failedAttacks(CheckType.REACH_A), "the reach evidence has expired");
        assertEquals(1, checks.failedAttacks(CheckType.HITBOX_B));
    }
}
