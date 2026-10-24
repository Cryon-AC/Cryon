package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Camera spans are not judged; the first tick after a rotating teleport still aims with the old head yaw. */
class CameraAndTeleportTest {

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<AttackResult> results = new ArrayList<>();
    private short nextTx = -1;

    CameraAndTeleportTest() {
        ctx.addAttackListener((p, a) -> {
            AttackResult copy = new AttackResult();
            copy.status = a.status;
            copy.minRayDistance = a.minRayDistance;
            results.add(copy);
        });
        ctx.serverJoinGame(0, 1);
        // Target 2 blocks along +x (yaw -90 looks along +x), attacker at the origin.
        ctx.serverSpawnPlayer(1, 7, 2 * 32, 64 * 32, 0);
        sync(2);
        ctx.clientFlying(3, true, 0, 64, 0, true, -90F, 0F, true);
        sync(4);
        ctx.clientFlying(5, true, 0, 64, 0, true, -90F, 0F, true);
    }

    private void sync(long t) {
        short id = nextTx--;
        ctx.serverTransaction(t, 0, id, false);
        ctx.clientTransaction(t, 0, id, true);
    }

    @Test
    void attacksWhileLookingThroughAnotherEntityAreNotJudged() {
        ctx.serverCamera(10, 7);
        sync(11);
        // No flying packets while the camera is away; clicks still arrive.
        ctx.clientSwing(12);
        ctx.clientAttack(12, 7);
        ctx.serverCamera(13, 1);
        sync(14);
        ctx.clientFlying(15, true, 0, 64, 0, true, 90F, 0F, true);
        assertEquals(AttackResult.Status.CAMERA, results.get(0).status);

        sync(16);
        ctx.clientFlying(17, true, 0, 64, 0, true, -90F, 0F, true);
        ctx.clientAttack(18, 7);
        ctx.clientFlying(19, false, 0, 0, 0, true, -90F, 0F, true);
        assertEquals(AttackResult.Status.OK, results.get(1).status);
    }

    @Test
    void firstTickAfterRotatingTeleportAimsWithTheOldHeadYaw() {
        // S08 to the same position, turning the player around; answered at once with the new rotation.
        ctx.serverPlayerPosLook(10, 0, 64, 0, 90F, 0F, 0);
        ctx.serverTransaction(10, 0, nextTx, false);
        ctx.clientFlying(12, true, 0, 64, 0, true, 90F, 0F, false);
        ctx.clientTransaction(12, 0, nextTx--, true);
        assertEquals(1, ctx.teleportAnswers());
        // The next tick's mouse-over still uses rotationYawHead from before the teleport.
        ctx.clientAttack(13, 7);
        ctx.clientFlying(14, false, 0, 0, 0, true, 90F, 0F, true);
        AttackResult r = results.get(0);
        assertEquals(AttackResult.Status.OK, r.status);
        assertTrue(r.minRayDistance < 3.0, "the pre-teleport yaw hits: " + r.minRayDistance);
    }

    @Test
    void withoutTeleportTheOldYawIsNotACandidate() {
        ctx.clientFlying(10, true, 0, 64, 0, true, 90F, 0F, true);
        ctx.clientAttack(11, 7);
        ctx.clientFlying(12, false, 0, 0, 0, true, 90F, 0F, true);
        assertFalse(results.get(0).minRayDistance < 3.0);
    }
}
