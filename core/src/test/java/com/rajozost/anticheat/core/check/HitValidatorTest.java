package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HitValidatorTest {

    private static AttackResult hit(double ray, double point, double expansion, double reachExpansion) {
        AttackResult a = new AttackResult();
        a.status = AttackResult.Status.OK;
        a.reachLimit = AttackResult.SURVIVAL_REACH;
        a.minRayDistance = ray;
        a.minPointDistance = point;
        a.requiredExpansion = expansion;
        a.reachExpansion = reachExpansion;
        return a;
    }

    @Test
    void legitHitPasses() {
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(CheckConfig.defaults(), hit(2.9967, 2.5, 0, 0)));
    }

    @Test
    void nearestPointBeyondReachIsRefused() {
        assertEquals(HitValidator.REACH, HitValidator.verdict(CheckConfig.defaults(), hit(3.4, 3.3, 0, 0.3)));
    }

    @Test
    void rayBeyondReachIsRefused() {
        assertEquals(HitValidator.REACH, HitValidator.verdict(CheckConfig.defaults(), hit(3.2, 3.01, 0, 0.1)));
        assertEquals(HitValidator.HITBOX, HitValidator.verdict(CheckConfig.defaults(), hit(3.2, 2.8, 0, 0.1)));
    }

    @Test
    void missingRayIsRefused() {
        assertEquals(HitValidator.HITBOX, HitValidator.verdict(CheckConfig.defaults(),
                hit(Double.POSITIVE_INFINITY, 2.0, 0.2, 0.2)));
    }

    @Test
    void unevaluatedAttacksPass() {
        AttackResult a = hit(5.0, 5.0, 1, 1);
        a.status = AttackResult.Status.NOT_ON_CLIENT;
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(CheckConfig.defaults(), a));
        a.status = AttackResult.Status.DEGRADED;
        a.minPointDistance = Double.NaN;
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(CheckConfig.defaults(), a));
        a.minPointDistance = 2.9D;
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(CheckConfig.defaults(), a));
        a.minPointDistance = 3.3D;
        assertEquals(HitValidator.REACH, HitValidator.verdict(CheckConfig.defaults(), a),
                "a degraded target beyond reach on every position it can be shown at (review 2026-12-20)");
        a.status = AttackResult.Status.OK;
        a.spectatorPossible = true;
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(CheckConfig.defaults(), a));
    }

    private static AttackResult held(double fresh, long floorMs) {
        AttackResult a = hit(2.6, 2.4, 0, 0);
        a.freshRayDistance = fresh;
        a.floorNanos = floorMs * 1_000_000L;
        a.windowNanos = 30_000_000L;
        a.heldNanos = 200_000_000L;
        a.answersHeld = true;
        return a;
    }

    @Test
    void hitOnlyOnPositionsLeftBeyondThePingWindowIsRefused() {
        CheckConfig cfg = CheckConfig.defaults();
        assertEquals(HitValidator.BACKTRACK, HitValidator.verdict(cfg, held(Double.POSITIVE_INFINITY, 20)));
        assertEquals(HitValidator.BACKTRACK, HitValidator.verdict(cfg, held(3.2, 20)));
        // Also connects within the window: allowed.
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(cfg, held(2.95, 20)));
        // Everything was answered before the hit: a lost segment that came in, unless the client holds often.
        AttackResult caughtUp = held(Double.POSITIVE_INFINITY, 20);
        caughtUp.answersHeld = false;
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(cfg, caughtUp));
        caughtUp.heldOften = true;
        assertEquals(HitValidator.BACKTRACK, HitValidator.verdict(cfg, caughtUp));
        // No fresh view (the client was not held back beyond its window): allowed.
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(cfg, held(Double.NaN, 20)));
        // Slow connections are judged too once their fresh view exists (PlayerContext builds it only with a known calm
        // jitter and a window of at least half the floor).
        assertEquals(HitValidator.BACKTRACK, HitValidator.verdict(cfg, held(Double.POSITIVE_INFINITY, 160)));
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(
                cfg.with(CheckType.BACKTRACK_E, new CheckSettings(false, false, 2.5, 0.05, 0)),
                held(Double.POSITIVE_INFINITY, 20)));
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(
                cfg.with(CheckType.BACKTRACK_E, new CheckSettings(true, false, 2.5, 0.05, 0.3)), held(3.2, 20)));
    }

    @Test
    void disabledCheckDoesNotRefuse() {
        CheckSettings off = new CheckSettings(false, true, 2.5, 0.05, 0);
        CheckConfig cfg = CheckConfig.defaults().with(CheckType.HITBOX_A, off);
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(cfg, hit(Double.POSITIVE_INFINITY, 2.0, 0.2, 0.2)));
    }

    @Test
    void verdictsAreFoundBySerial() {
        HitValidator v = new HitValidator(CheckConfig::defaults);
        AttackResult a = hit(3.4, 3.3, 0, 0.3);
        a.serial = 7;
        v.onAttack(null, a);
        AttackResult b = hit(2.5, 2.0, 0, 0);
        b.serial = 8;
        v.onAttack(null, b);
        assertEquals(HitValidator.REACH, v.verdictFor(7));
        assertEquals(HitValidator.ALLOW, v.verdictFor(8));
        assertEquals(HitValidator.UNKNOWN, v.verdictFor(9));
        assertEquals(HitValidator.UNKNOWN, v.verdictFor(7 + 64));
    }

    @Test
    void attackWhileAnswersStalledIsRefused() {
        AttackResult a = hit(2.5, 2.4, 0, 0);
        a.status = AttackResult.Status.NO_ATTACKER_STATE; // a teleport the client never acknowledged
        a.answersStalled = true;
        assertEquals(HitValidator.STALLED, HitValidator.verdict(CheckConfig.defaults(), a));
        a.status = AttackResult.Status.OK;
        assertEquals(HitValidator.STALLED, HitValidator.verdict(CheckConfig.defaults(), a), "no floor, so no window");
        a.floorNanos = 20_000_000L;
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(CheckConfig.defaults(), a), "judged: nothing new to show");
        a = held(Double.POSITIVE_INFINITY, 20);
        a.answersStalled = true;
        assertEquals(HitValidator.STALLED, HitValidator.verdict(CheckConfig.defaults(), a), "the target had left");
        a = hit(2.5, 2.4, 0, 0);
        a.floorNanos = 20_000_000L;
        a.answersStalled = true;
        a.status = AttackResult.Status.NO_ATTACKER_STATE;
        a.answersStalled = false;
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(CheckConfig.defaults(), a));
    }

    @Test
    void answersStallAfterASecondBeyondTheFloor() {
        com.rajozost.anticheat.core.PlayerContext ctx =
                new com.rajozost.anticheat.core.PlayerContext(java.util.UUID.randomUUID(), "p");
        long ms = 1_000_000L;
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.clientTransaction(40 * ms, 0, (short) -1, true); // floor 40 ms
        ctx.serverTransaction(100 * ms, 0, (short) -2, false);
        org.junit.jupiter.api.Assertions.assertFalse(ctx.answersStalled(1_100 * ms));
        org.junit.jupiter.api.Assertions.assertTrue(ctx.answersStalled(1_200 * ms));
        ctx.clientTransaction(1_200 * ms, 0, (short) -2, true);
        org.junit.jupiter.api.Assertions.assertFalse(ctx.answersStalled(1_250 * ms));
    }
}
