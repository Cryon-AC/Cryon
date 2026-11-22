package com.rajozost.anticheat.core.check.killaura;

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

/** KillAuraI: the target stands 2 blocks east of the player; yaw -90 is on it, -50 is off it. */
class TriggerTest {

    private static final int TARGET = 7;
    private static final float ON = -90.0F;
    private static final float OFF = -50.0F;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;

    TriggerTest() {
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.addFlagListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addPlaceListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        tick(0.0F);
        tick(0.0F);
    }

    private void tick(float yaw) {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, yaw, 0F, true);
    }

    /** One tick: a click (hit if the crosshair was on the target at the end of the last tick), then the new yaw. */
    private void tick(float yaw, boolean click, boolean hit) {
        if (click) {
            ctx.clientSwing(t++);
            if (hit) {
                ctx.clientAttack(t++, TARGET);
            }
        }
        tick(yaw);
    }

    @Test
    void triggerbotFails() {
        // The crosshair sweeps across the target: 4 ticks on, 4 off. The bot clicks only on target, every tick.
        float last = 0.0F;
        for (int i = 0; i < 240; i++) {
            float yaw = (i / 4) % 2 == 0 ? ON : OFF;
            tick(yaw, last == ON, true);
            last = yaw;
        }
        assertTrue(checks.failures(CheckType.KILLAURA_I) > 0, raised.toString());
        assertTrue(checks.violations(CheckType.KILLAURA_I) > 0);
    }

    @Test
    void humanWhoClicksThroughMissesPasses() {
        // Same sweep, clicks every other tick whether on target or not: off-target clicks swing into the air.
        float last = 0.0F;
        for (int i = 0; i < 240; i++) {
            float yaw = (i / 4) % 2 == 0 ? ON : OFF;
            tick(yaw, i % 2 == 0, last == ON);
            last = yaw;
        }
        assertEquals(0, checks.failures(CheckType.KILLAURA_I), raised.toString());
    }

    @Test
    void stillTargetAllHitsPasses() {
        // On target the whole time: 50 hits in a row are a human on a still target, not a triggerbot.
        for (int i = 0; i < 200; i++) {
            tick(ON, i % 2 == 0, true);
        }
        assertEquals(0, checks.failures(CheckType.KILLAURA_I), raised.toString());
    }
}
