package com.rajozost.anticheat.core.check.autopot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoPotA/B on hand-written tick sequences. */
class AutoPotChecksTest {

    private static final long MS = 1_000_000L;
    private static final int USE_ITEM_FACE = 255;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final AutoPotChecks checks = new AutoPotChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;
    private float yaw;
    private float pitch = 10F;

    AutoPotChecksTest() {
        ctx.addFlagListener(checks);
        ctx.addPlaceListener(checks);
        ctx.addDigListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverGameMode(0, 0);
        for (int i = 0; i < 3; i++) {
            tick();
        }
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, yaw, pitch, true);
        t += 50 * MS;
    }

    private long count(CheckType type) {
        return raised.stream().filter(v -> v.check == type && v.confirmed).count();
    }

    @Test
    void vanillaSwitchUseSwitchOverTicksPasses() {
        for (int i = 0; i < 20; i++) {
            ctx.clientHeldItemChange(t, 3);
            ctx.clientBlockPlace(t, USE_ITEM_FACE);
            tick();
            ctx.clientHeldItemChange(t, 0);
            ctx.clientAttack(t, 7);
            tick();
            ctx.clientDigging(t, ConnectionEvents.DIG_DROP_ITEM);
            ctx.clientBlockPlace(t, USE_ITEM_FACE);
            tick();
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(60, checks.ticksJudged());
    }

    @Test
    void switchBackAfterUseInOneTickFailsAndSecondIsConfirmed() {
        for (int i = 0; i < 2; i++) {
            ctx.clientHeldItemChange(t, 3);
            ctx.clientBlockPlace(t, USE_ITEM_FACE);
            ctx.clientHeldItemChange(t, 0);
            tick();
            assertEquals(i + 1, checks.failures(CheckType.AUTOPOT_A));
            assertEquals(i, count(CheckType.AUTOPOT_A), raised.toString());
        }
    }

    @Test
    void dropAfterUseInOneTickFails() {
        ctx.clientBlockPlace(t, USE_ITEM_FACE);
        ctx.clientDigging(t, ConnectionEvents.DIG_DROP_ITEM);
        tick();
        assertEquals(1, checks.failures(CheckType.AUTOPOT_A), raised.toString());
    }

    @Test
    void switchAfterAttackInOneTickFails() {
        ctx.clientAttack(t, 7);
        ctx.clientHeldItemChange(t, 4);
        tick();
        assertEquals(1, checks.failures(CheckType.AUTOPOT_A), raised.toString());
    }

    @Test
    void creativeIsNotJudged() {
        ctx.serverGameMode(t, 1);
        ctx.clientBlockPlace(t, USE_ITEM_FACE);
        ctx.clientHeldItemChange(t, 0);
        tick();
        assertTrue(raised.isEmpty(), raised.toString());
    }

    /** One tick at the ground, then the use and the camera's own rotation again. */
    private void silentThrow(float backOffset) {
        float oldPitch = pitch;
        pitch = 90F;
        tick();
        ctx.clientBlockPlace(t, USE_ITEM_FACE);
        pitch = oldPitch + backOffset;
        tick();
        tick();
        tick();
    }

    @Test
    void silentRotationForAUseFailsAndSecondIsConfirmed() {
        silentThrow(0F);
        assertEquals(1, checks.failures(CheckType.AUTOPOT_B));
        assertEquals(0, count(CheckType.AUTOPOT_B));
        silentThrow(0F);
        assertEquals(2, checks.failures(CheckType.AUTOPOT_B));
        assertEquals(1, count(CheckType.AUTOPOT_B), raised.toString());
    }

    @Test
    void handFlickDownAndBackElsewherePasses() {
        for (int i = 0; i < 10; i++) {
            silentThrow(i % 2 == 0 ? 6F : -6F);
        }
        assertEquals(0, checks.failures(CheckType.AUTOPOT_B), raised.toString());
        assertEquals(10, checks.usesJudged());
    }

    @Test
    void lookingDownAndStayingPasses() {
        pitch = 90F;
        tick();
        ctx.clientBlockPlace(t, USE_ITEM_FACE);
        tick();
        assertEquals(0, checks.failures(CheckType.AUTOPOT_B));
    }

    @Test
    void forcedRotationIsNotJudged() {
        ctx.serverPlayerPosLook(t, 0.5, 64, 0.5, 0F, 90F, 0);
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 90F, false);
        t += 50 * MS;
        ctx.clientBlockPlace(t, USE_ITEM_FACE);
        tick();
        assertEquals(0, checks.failures(CheckType.AUTOPOT_B));
    }

    @Test
    void distanceWrapsYaw() {
        assertEquals(2F, AutoPotChecks.distance(179F, 0F, -179F, 0F), 1e-4);
        assertEquals(30F, AutoPotChecks.distance(0F, 30F, 10F, 0F), 1e-4);
    }
}
