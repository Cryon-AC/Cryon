package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.geometry.Aabb;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review 2026-12-20: a target whose reconstruction lost updates (DEGRADED) was never judged, however far away. ReachB
 * now judges it on the box of every position the client can show.
 */
class DegradedTargetTest {

    private static final int TARGET = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final HitValidator validator = new HitValidator(CheckConfig::defaults);
    private final List<AttackResult.Status> statuses = new ArrayList<>();
    private long t = 10;

    DegradedTargetTest() {
        ctx.addAttackListener(new CombatChecks(CheckConfig::defaults, raised::add));
        ctx.addAttackListener(validator);
        ctx.addAttackListener((p, a) -> statuses.add(a.status));
        ctx.serverJoinGame(0, 1);
        ctx.serverPlayerPosLook(0, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(1, true, 0.5, 64, 0.5, true, -90F, 0F, false);
    }

    /**
     * Spawns the target {@code x} blocks east and moves it 300 times in 0.3 s without the client answering: {@code away}
     * a quarter block east every other update, otherwise an eighth east and back.
     */
    private void degrade(double x, boolean away) {
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.serverSpawnPlayer(2, TARGET, (int) Math.round((0.5 + x) * 32), 64 * 32, 16);
        ctx.serverTransaction(2, 0, (short) -2, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        ctx.clientTransaction(3, 0, (short) -2, true);
        tick();
        for (int i = 0; i < 300; i++) {
            int dx = i % 2 == 0 ? (away ? 8 : 4) : (away ? 0 : -4);
            ctx.serverEntityRelativeMove(t++, TARGET, dx, 0, 0, true);
        }
        ctx.serverTransaction(t++, 0, (short) -3, false);
        tick();
        assertTrue(ctx.entities().get(TARGET).degraded());
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, -90F, 0F, true);
    }

    private long attack() {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, TARGET);
        long serial = ctx.attackSerial();
        tick();
        return serial;
    }

    @Test
    void aFarDegradedTargetIsRefusedAndFailsReachB() {
        degrade(10.0D, true);
        TrackedPlayer target = ctx.entities().get(TARGET);
        Aabb hull = new Aabb();
        assertTrue(target.hullBox(hull));
        assertTrue(hull.minX <= 10.5D - 0.3D && hull.maxX >= 10.5D + 0.3D + 300 * 8 / 32.0D / 2.0D, hull.toString());
        long serial = attack();
        assertEquals(AttackResult.Status.DEGRADED, statuses.get(statuses.size() - 1));
        assertEquals(HitValidator.REACH, validator.verdictFor(serial));
        assertTrue(raised.stream().anyMatch(v -> v.check == CheckType.REACH_B), raised.toString());
        assertTrue(ctx.lastAttackPointExcess() > 5.0D, "at arrival: " + ctx.lastAttackPointExcess());
    }

    @Test
    void aNearDegradedTargetIsAllowed() {
        degrade(2.0D, false);
        long serial = attack();
        assertEquals(AttackResult.Status.DEGRADED, statuses.get(statuses.size() - 1));
        assertEquals(HitValidator.ALLOW, validator.verdictFor(serial));
        assertTrue(raised.isEmpty(), raised.toString());
    }
}
