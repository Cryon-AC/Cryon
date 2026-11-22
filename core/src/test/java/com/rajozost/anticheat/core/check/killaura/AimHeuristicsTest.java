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

/** AimA-E on hand-written combat rotations; the target stands 2 blocks east of the player. */
class AimHeuristicsTest {

    private static final int TARGET = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;
    private float yaw;

    AimHeuristicsTest() {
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

    private void tick(float turn) {
        yaw += turn;
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, yaw, 0F, true);
    }

    private void attackTick(float turn) {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, TARGET);
        tick(turn);
    }

    private long failures(CheckType type) {
        return checks.failures(type);
    }

    @Test
    void linearEasingFailsAimA() {
        attackTick(0.0F);
        float[] turns = {10.0F, 8.5F, 7.0F, 5.5F, 4.0F, 2.5F};
        for (float d : turns) {
            tick(-d);
        }
        assertTrue(failures(CheckType.AIM_A) >= 1, raised.toString());
    }

    @Test
    void exponentialEasingFailsAimB() {
        attackTick(0.0F);
        float d = 30.0F;
        for (int i = 0; i < 7; i++) {
            tick(-d);
            d *= 0.6F;
        }
        assertTrue(failures(CheckType.AIM_B) >= 1, raised.toString());
    }

    @Test
    void repeatedTurnsFailAimD() {
        attackTick(0.0F);
        for (int i = 0; i < 14; i++) {
            tick(i % 2 == 0 ? 2.5F : -2.5F);
        }
        assertTrue(failures(CheckType.AIM_D) >= 1, raised.toString());
    }

    @Test
    void humanLikeTurnsPass() {
        Random random = new Random(1);
        double step = 0.15D * 8.0D * Math.pow(0.5D * 0.6D + 0.2D, 3.0D);
        for (int i = 0; i < 2000; i++) {
            if (i % 4 == 0) {
                ctx.clientSwing(t++);
                ctx.clientAttack(t++, TARGET);
            }
            int counts = (int) Math.round(random.nextGaussian() * 40.0D);
            tick((float) (counts * step));
        }
        for (CheckType type : new CheckType[]{CheckType.AIM_A, CheckType.AIM_B, CheckType.AIM_C, CheckType.AIM_D,
                CheckType.AIM_E}) {
            assertEquals(0, failures(type), type.id() + " " + raised);
        }
    }
}
