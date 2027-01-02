package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.sight.BlockView;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The hit gate for a hit that went to the server before the flying packet of its tick, which may come much later. */
class EarlyHitGateTest {

    private static final long MS = 1_000_000L;
    /** Three blocks in front of the attacker, in the middle of its look and at the edge of a wall two blocks before it. */
    private static final int TARGET = 42;
    private static final int PEEKING = 44;

    private final WallChecks checks = new WallChecks(CheckConfig::defaults, v -> { });
    private final HitValidator validator = new HitValidator(CheckConfig::defaults);
    private final PlayerContext ctx = new PlayerContext(new UUID(0, 1), "attacker");
    private int wallMaxZ = 5;
    private final BlockView blocks = (x, y, z, acked) -> x == 2 && y >= 60 && y <= 70 && z >= -5 && z <= wallMaxZ;
    private float yaw = -90F;
    private long now;

    EarlyHitGateTest() {
        ctx.addListeners(checks);
        ctx.addListeners(validator);
        ctx.serverJoinGame(now, 1);
        ctx.serverPlayerPosLook(now, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(now += MS, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.serverTransaction(now += MS, 0, (short) -1, false);
        ctx.serverSpawnPlayer(now, TARGET, 112, 64 * 32, 16);
        ctx.serverSpawnPlayer(now, PEEKING, 112, 64 * 32, 38);
        ctx.serverTransaction(now, 0, (short) -2, false);
        ctx.clientTransaction(now += MS, 0, (short) -1, true);
        ctx.clientTransaction(now, 0, (short) -2, true);
        // Well past the join teleport's grace period.
        for (int i = 0; i < 80; i++) {
            tick();
        }
    }

    private void tick() {
        ctx.clientFlying(now += 50 * MS, true, 0.5, 64, 0.5, true, yaw, 0F, true);
    }

    private void lookAt(double x, double z) {
        yaw = (float) -Math.toDegrees(Math.atan2(x - 0.5, z - 0.5));
        tick();
        tick();
    }

    /** As {@code HitHoldBridge} does it: the hit connects as the client last aimed, so it goes on at once. */
    private void attack(int target) {
        ctx.clientSwing(now += MS);
        ctx.clientAttack(now, target);
        assertTrue(validator.passes(ctx.attackIfIdle()));
        checks.onEarlyAttack(ctx, ctx.attackIfIdle());
    }

    private int gate(int target) {
        return checks.refuseHit(target, blocks, now, WallChecks.NEVER);
    }

    @Test
    void aWallBeforeTheWholeTargetRefusesItBeforeTheTickIsOver() {
        attack(TARGET);
        assertEquals(HitGate.WALL, gate(TARGET));
        tick();
        assertEquals(HitGate.WALL, gate(TARGET));
    }

    @Test
    void howItWasAimedCountsOnlyOnceTheClientSaidIt() {
        wallMaxZ = 0;
        lookAt(3.5, 1.2);
        attack(PEEKING);
        assertEquals(HitGate.ALLOW, gate(PEEKING), "it may have turned in this tick");
        tick();
        assertEquals(HitGate.AIM, gate(PEEKING));
    }

    /** Twice the same attack is one: what its tick's end tells replaces what was known before. */
    @Test
    void aHitPastTheWallLandsBothTimes() {
        wallMaxZ = 0;
        lookAt(3.5, 1.2);
        attack(PEEKING);
        yaw = (float) -Math.toDegrees(Math.atan2(3.0, 1.1));
        tick();
        assertEquals(HitGate.ALLOW, gate(PEEKING));
    }

    /** A hit on what its answers have not reached is judged on the fresh view, at the end of its tick. */
    @Test
    void aClientWithLateAnswersWaits() {
        for (int i = 0; i < 40; i++) {
            ctx.serverTransaction(now, 0, (short) (-10 - i), false);
            tick();
        }
        ctx.clientSwing(now += MS);
        ctx.clientAttack(now, TARGET);
        assertNull(ctx.attackIfIdle());
    }
}
