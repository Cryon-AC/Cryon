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

/**
 * KillAuraD's first rule in fights with a zoom that turns by a fraction of the mouse step: at a low sensitivity that is
 * less than any sensitivity's own step, but still the player's mouse.
 */
class ZoomedTurnsTest {

    private static final int TARGET = 7;
    private static final float[] LOW = {0.05F, 0.1F, 0.15F, 0.2F, 0.3F};

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private final Random random = new Random(11);
    private long nanos = 1;
    private float yaw;
    private float pitch;

    ZoomedTurnsTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(1, TARGET, 80, 64 * 32, 16);
        ctx.serverTransaction(1, 0, (short) -1, false);
        ctx.clientTransaction(1, 0, (short) -1, true);
        tick(false);
    }

    private void tick(boolean attack) {
        nanos += 50_000_000L;
        if (attack) {
            ctx.clientSwing(nanos - 1);
            ctx.clientAttack(nanos - 1, TARGET);
        }
        ctx.clientFlying(nanos, true, 0.5D, 64.0D, 0.5D, true, yaw, pitch, true);
    }

    /** Whole counts of {@code step} degrees each, back towards the horizon and north. */
    private void mouse(double step, int most) {
        yaw = (float) (yaw + step * ((random.nextInt(most) + 1) * (yaw > 0.0F ? -1 : 1)));
        pitch = (float) (pitch + step * ((random.nextInt(most) + 1) * (pitch > 0.0F ? -1 : 1)));
    }

    /** Calm turns, then fights: {@code turn} makes those of every second one. */
    private void play(float sensitivity, Runnable turn) {
        float f = sensitivity * 0.6F + 0.2F;
        double step = 0.15D * (f * f * f * 8.0F);
        for (int i = 0; i < 200; i++) {
            mouse(step, 40);
            tick(false);
        }
        for (int fight = 0; fight < 20; fight++) {
            for (int i = 0; i < 40; i++) {
                if (fight % 2 == 1 && i >= 10 && i < 30) {
                    turn.run();
                } else {
                    mouse(step, 40);
                }
                tick(i % 3 == 0);
            }
        }
    }

    @Test
    void zoomedMousePasses() {
        for (float s : LOW) {
            for (int divisor : new int[] {4, 8}) {
                float f = s * 0.6F + 0.2F;
                double step = 0.15D * (f * f * f * 8.0F) / divisor;
                play(s, () -> mouse(step, 40 * divisor));
                assertEquals(0, checks.failures(CheckType.KILLAURA_D), s + " / " + divisor + ": " + raised);
            }
        }
    }

    @Test
    void anglesOfNoMouseStillFail() {
        for (float s : LOW) {
            long before = checks.failures(CheckType.KILLAURA_D);
            play(s, () -> {
                yaw = (float) (random.nextGaussian() * 3.0D);
                pitch = (float) (random.nextGaussian() * 3.0D);
            });
            long failed = checks.failures(CheckType.KILLAURA_D) - before;
            System.out.println("random angles, sensitivity " + s + ": " + failed + " of 10 fights failed");
            assertTrue(failed >= 8, s + ": " + failed + " of 10 fights failed");
        }
    }
}
