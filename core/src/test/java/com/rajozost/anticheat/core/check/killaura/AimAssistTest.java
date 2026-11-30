package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AimF (no overshoot) and AimG (sensitivity only changes in fights); the target stands 2 blocks east. */
class AimAssistTest {

    private static final int TARGET = 7;
    /** Yaw that looks at the target's centre. */
    private static final float ON_TARGET = -90.0F;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;
    private float yaw = ON_TARGET;
    private float pitch;

    AimAssistTest() {
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.addFlagListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addPlaceListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        tick();
        tick();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, yaw, pitch, true);
    }

    private void attackTick() {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, TARGET);
        tick();
    }

    /** Turns 20 degrees off the target, then slowly back to 2 degrees off its centre; or on through its far edge. */
    private void acquire(boolean overshoot) {
        attackTick();
        yaw = ON_TARGET + 20.0F;
        tick();
        for (int i = 0; i < 6; i++) {
            yaw -= 3.0F;
            tick();
        }
        if (overshoot) {
            for (int i = 0; i < 4; i++) {
                yaw -= 5.0F;
                tick();
            }
        }
        for (int i = 0; i < 9; i++) {
            tick();
        }
    }

    @Test
    void crosshairThatAlwaysStopsFailsAimF() {
        for (int i = 0; i < OvershootCheck.WINDOW; i++) {
            acquire(false);
        }
        assertTrue(checks.failures(CheckType.AIM_F) >= 1, raised.toString());
    }

    @Test
    void crosshairThatSometimesOvershootsPassesAimF() {
        for (int i = 0; i < 3 * OvershootCheck.WINDOW; i++) {
            acquire(i % 3 == 0);
        }
        assertEquals(0, checks.failures(CheckType.AIM_F), raised.toString());
        assertTrue(checks.judged(CheckType.AIM_F) >= 3 * OvershootCheck.WINDOW);
    }

    private static double step(double sensitivity) {
        double f = sensitivity * 0.6D + 0.2D;
        return 0.15D * f * f * f * 8.0D;
    }

    /** Pitch changes of 1-6 whole steps, up and down; attacks every 5 ticks if {@code fight}. */
    private void mouse(Random random, double step, int ticks, boolean fight) {
        for (int i = 0; i < ticks; i++) {
            int counts = 1 + random.nextInt(6);
            double next = pitch + (pitch > 20.0F ? -1 : pitch < -20.0F ? 1 : random.nextBoolean() ? 1 : -1)
                    * counts * step;
            pitch = (float) next;
            if (fight && i % 5 == 0) {
                attackTick();
            } else {
                tick();
            }
        }
    }

    @Test
    void sensitivityThatChangesOnlyInFightsFailsAimG() {
        Random random = new Random(3);
        mouse(random, step(0.5D), 120, false);
        mouse(random, step(0.6D), 200, true);
        mouse(random, step(0.5D), 30, false);
        assertTrue(checks.failures(CheckType.AIM_G) >= 1, raised.toString());
    }

    @Test
    void sameSensitivityInFightsPassesAimG() {
        Random random = new Random(4);
        mouse(random, step(0.5D), 120, false);
        mouse(random, step(0.5D), 200, true);
        mouse(random, step(0.5D), 30, false);
        assertTrue(checks.judged(CheckType.AIM_G) >= 1);
        assertEquals(0, checks.failures(CheckType.AIM_G), raised.toString());
    }
}
