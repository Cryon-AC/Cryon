package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AttackGeometryTest {

    /** Target 2.5 blocks straight ahead (+z, yaw 0), feet level with the attacker. */
    private static TrackedPlayer target() {
        return new TrackedPlayer(2, 0, 0, 80, 0);
    }

    private static AttackResult evaluate(float prevYaw, float prevPitch, float curYaw, float curPitch) {
        AttackResult r = new AttackResult();
        new AttackGeometry().evaluate(0.0D, 0.0D, 0.0D, true, false, false,
                prevYaw, prevPitch, curYaw, curPitch, prevYaw, prevPitch, target(), AttackResult.SURVIVAL_REACH, r);
        return r;
    }

    /**
     * Review 2026-12-06 (B2): the current yaw with the previous pitch is a rotation no client held. Head yaw 90
     * (vanilla) and current yaw 0 (mouse-delay fix), both with the live pitch -60, miss; only the mix would hit.
     */
    @Test
    void mixedRotationsAreNotTried() {
        AttackResult r = evaluate(90.0F, 0.0F, 0.0F, -60.0F);
        assertEquals(Double.POSITIVE_INFINITY, r.minRayDistance);
        assertTrue(r.requiredExpansion > 0.0D);
    }

    @Test
    void realRotationsStillHit() {
        assertTrue(evaluate(0.0F, -60.0F, 0.0F, 0.0F).minRayDistance <= AttackResult.SURVIVAL_REACH); // vanilla
        assertTrue(evaluate(90.0F, 0.0F, 0.0F, 0.0F).minRayDistance <= AttackResult.SURVIVAL_REACH); // delay fix
    }
}
