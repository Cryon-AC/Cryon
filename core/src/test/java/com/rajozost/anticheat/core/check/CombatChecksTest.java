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
        assertEquals(1, checks.heldReports(), "MisplaceB's report waits: the hit is Reach's");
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
        assertEquals(before - CheckConfig.REACH_SETTINGS.decay, checks.buffer(CheckType.REACH_A), 1e-12);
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
        unknown.status = AttackResult.Status.NOT_ON_CLIENT;
        AttackResult degraded = hit(9, 2.9, 1);
        degraded.status = AttackResult.Status.DEGRADED;
        AttackResult spectator = hit(9, 9, 1);
        spectator.spectatorPossible = true;
        for (int i = 0; i < 5; i++) {
            checks.onAttack(player, unknown);
            checks.onAttack(player, degraded);
            checks.onAttack(player, spectator);
        }
        assertEquals(0, checks.evaluatedAttacks());
        assertTrue(raised.isEmpty());
    }

    /** Review 2026-12-20: a degraded target is judged by ReachB alone, on the box of every position it can be shown at. */
    @Test
    void degradedTargetBeyondReachFailsOnlyReachB() {
        AttackResult degraded = hit(9, 3.4, 1);
        degraded.status = AttackResult.Status.DEGRADED;
        checks.onAttack(player, degraded);
        assertEquals(1, raised.size(), raised.toString());
        assertEquals(CheckType.REACH_B, raised.get(0).check);
        assertEquals(0, checks.evaluatedAttacks());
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

    /** Clean hits until the reports held for an undecided owner are out ({@code CombatChecks.hold}). */
    private void releaseHeld(CombatChecks c) {
        for (int i = 0; i <= CombatChecks.REACH_EVIDENCE_ATTACKS; i++) {
            c.onAttack(player, hit(2.5, 2.4, 0));
        }
        assertEquals(0, c.heldReports());
    }

    /** Review 2026-12-20: a reach cheat's first ambiguous hits are held, then left to Reach once a reach-only hit comes. */
    @Test
    void heldHitboxReportsOfAReachCheatAreLeftToReach() {
        for (int i = 0; i < 3; i++) {
            checks.onAttack(player, grazing(3.1, 2.95, 0.05));
        }
        assertEquals(3, checks.heldReports());
        for (int i = 0; i < 3; i++) {
            checks.onAttack(player, grazing(3.2, 3.1, 0.15)); // nearest point beyond reach: only Reach explains it
        }
        releaseHeld(checks);
        assertTrue(checks.violations(CheckType.REACH_B) > 0);
        assertTrue(raised.stream().noneMatch(v -> v.check.family().equals("Hitbox")), raised.toString());
        assertTrue(checks.quietConfirmations(CheckType.HITBOX_B) + checks.failedAttacks(CheckType.HITBOX_B) > 0);
    }

    private static final long S = 1_000_000_000L;

    private long hitboxReports() {
        return raised.stream().filter(v -> v.check.family().equals("Hitbox")).count();
    }

    /** A fight's last hits: held Hitbox reports go out after {@code HOLD_NANOS} without an attack. */
    @Test
    void heldReportsGoOutAfterTheTimeoutWithoutAttacks() {
        checks.onClientTick(player, S);
        for (int i = 0; i < 3; i++) {
            checks.onAttack(player, grazing(3.1, 2.95, 0.05));
        }
        checks.onClientTick(player, S + CombatChecks.HOLD_NANOS - 1);
        assertEquals(3, checks.heldReports());
        checks.onClientTick(player, S + CombatChecks.HOLD_NANOS);
        assertEquals(0, checks.heldReports());
        assertEquals(3, hitboxReports());
    }

    /**
     * Grim benchmark 2026-12-21 (sim-reach-3.4-mob-spider): a reach cheat's first ambiguous hits were held, a reach-only
     * hit came and reported, and the timeout released the Hitbox reports just before ReachA confirmed. They now wait for
     * the reporting owner, so the cheat alerts in one family.
     */
    @Test
    void heldReportsWaitPastTheTimeoutWhileTheOwnerReports() {
        checks.onClientTick(player, S);
        for (int i = 0; i < 3; i++) {
            checks.onAttack(player, grazing(3.1, 2.95, 0.05));
        }
        checks.onClientTick(player, 4 * S);
        checks.onAttack(player, grazing(3.2, 3.1, 0.15)); // reach-only: reported, not yet confirmed
        assertTrue(raised.stream().anyMatch(v -> v.check == CheckType.REACH_A && !v.confirmed));
        checks.onClientTick(player, S + CombatChecks.HOLD_NANOS + S);
        assertEquals(0, hitboxReports(), "the owner names the cheat: still held");
        checks.onAttack(player, grazing(3.2, 3.1, 0.15)); // ReachA confirms
        assertTrue(raised.stream().anyMatch(v -> v.check == CheckType.REACH_A && v.confirmed));
        checks.onClientTick(player, S + 2 * CombatChecks.HOLD_NANOS);
        assertEquals(0, checks.heldReports());
        assertEquals(0, hitboxReports(), raised.toString());
    }

    /** The wait is bounded: an owner that reports but never confirms leaves them to their own name at twice the hold. */
    @Test
    void heldReportsGoOutAtTwiceTheTimeoutWhenTheOwnerNeverConfirms() {
        checks.onClientTick(player, S);
        for (int i = 0; i < 3; i++) {
            checks.onAttack(player, grazing(3.1, 2.95, 0.05));
        }
        checks.onClientTick(player, 2 * S);
        checks.onAttack(player, grazing(3.2, 3.1, 0.15));
        checks.onClientTick(player, S + 2 * CombatChecks.HOLD_NANOS - 1);
        assertEquals(0, hitboxReports());
        checks.onClientTick(player, S + 2 * CombatChecks.HOLD_NANOS);
        assertEquals(3, hitboxReports(), "no detection is lost");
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
        assertTrue(raised.isEmpty(), "a reach cheat's first long rays look the same: the reports wait");
        releaseHeld(checks);
        assertTrue(checks.violations(CheckType.HITBOX_B) > 0);
        assertTrue(raised.stream().allMatch(v -> v.check == CheckType.HITBOX_B), raised.toString());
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

    /** A confirmed reach cheat whose long hits are often reach-only keeps its ambiguous ones while it catches. */
    @Test
    void reachKeepsLongRaysWhileItCatchesAndOftenShowsReach() {
        for (int i = 0; i < 3; i++) {
            checks.onAttack(player, grazing(3.2, 3.1, 0.15));
        }
        for (int i = 0; i < CombatChecks.REACH_EVIDENCE_ATTACKS; i++) {
            checks.onAttack(player, hit(2.5, 2.4, 0));
        }
        checks.onAttack(player, grazing(3.1, 2.95, 0.05));
        assertEquals(4, checks.failedAttacks(CheckType.REACH_A));
        assertEquals(0, checks.failedAttacks(CheckType.HITBOX_B));
        for (int i = 0; i < CombatAttribution.CATCHING_EVENTS; i++) {
            checks.onAttack(player, hit(2.5, 2.4, 0));
        }
        checks.onAttack(player, grazing(3.1, 2.95, 0.05));
        assertEquals(4, checks.failedAttacks(CheckType.REACH_A), "no longer catching");
        assertEquals(1, checks.failedAttacks(CheckType.HITBOX_B));
    }

    private static AttackResult aimed(int interpretations) {
        AttackResult a = hit(2.5, 2.4, 0);
        a.reachInterpretations = interpretations;
        return a;
    }

    @Test
    void hitsSharingOneInterpretationNeverFlagHitboxC() {
        for (int i = 0; i < 300; i++) {
            // Some hits allow every interpretation, some only a few, all include bit 4 (current yaw, vanilla trig).
            checks.onAttack(player, aimed(i % 3 == 0 ? 0xFF : i % 3 == 1 ? 0xF0 : 0x30));
        }
        assertEquals(0, checks.failedAttacks(CheckType.HITBOX_C));
        assertTrue(raised.isEmpty());
    }

    @Test
    void hitsOnlyAnotherInterpretationExplainsFlagHitboxC() {
        checks.onAttack(player, aimed(0xF0));
        checks.onAttack(player, aimed(0x0F));
        checks.onAttack(player, aimed(0x0F));
        assertEquals(2, checks.failedAttacks(CheckType.HITBOX_C));
        assertEquals(0, checks.violations(CheckType.HITBOX_C));
        checks.onAttack(player, aimed(0x0F));
        releaseHeld(checks);
        assertEquals(1, checks.violations(CheckType.HITBOX_C), "the third edge hit confirms");
        assertTrue(raised.stream().allMatch(v -> v.check == CheckType.HITBOX_C));
    }

    @Test
    void aClientThatSwitchesInterpretationSettlesAfterTwoBlocks() {
        for (int i = 0; i < CombatChecks.INTERPRETATION_BLOCK; i++) {
            checks.onAttack(player, aimed(0x10));
        }
        // Switched to another trig table: ruled out by the previous block until a full block has passed.
        for (int i = 0; i < CombatChecks.INTERPRETATION_BLOCK; i++) {
            checks.onAttack(player, aimed(0x20));
        }
        long settled = checks.failedAttacks(CheckType.HITBOX_C);
        for (int i = 0; i < CombatChecks.INTERPRETATION_BLOCK; i++) {
            checks.onAttack(player, aimed(0x20));
        }
        assertEquals(settled, checks.failedAttacks(CheckType.HITBOX_C));
    }

    @Test
    void growthWithinAForgivingHitboxAMarginCountsForHitboxC() {
        CheckConfig cfg = CheckConfig.defaults().with(CheckType.HITBOX_A, new CheckSettings(true, true, 2.01, 0.01, 0.05));
        CombatChecks c = new CombatChecks(() -> cfg, raised::add);
        for (int i = 0; i < 3; i++) {
            c.onAttack(player, hit(Double.POSITIVE_INFINITY, 2.0, 0.03));
        }
        releaseHeld(c);
        assertEquals(0, c.failedAttacks(CheckType.HITBOX_A));
        assertEquals(3, c.failedAttacks(CheckType.HITBOX_C));
        assertEquals(1, c.violations(CheckType.HITBOX_C));
    }
}
