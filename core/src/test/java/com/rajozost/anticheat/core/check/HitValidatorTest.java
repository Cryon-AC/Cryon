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
        a.status = AttackResult.Status.DEGRADED;
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(CheckConfig.defaults(), a));
        a.status = AttackResult.Status.OK;
        a.spectatorPossible = true;
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(CheckConfig.defaults(), a));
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
}
