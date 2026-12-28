package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.DoubleUnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AimH's third rule (a turning speed with a ceiling); one opponent stands 2 blocks east, another 2 blocks west. */
class TurnSpeedTest {

    private static final int EAST = 7;
    private static final int WEST = 8;
    private static final float EAST_YAW = -90.0F;
    private static final float WEST_YAW = 90.0F;
    private static final long TICK = 50_000_000L;
    /** Ticks on one opponent before the other is attacked. */
    private static final int STAY = 40;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final SubCheck rule = new SubCheck(CheckType.AIM_H, CheckConfig::defaults, raised::add);
    private final TurnSpeedCheck check = new TurnSpeedCheck(rule);
    private AimTick aim = AimTick.first();
    private final Random random = new Random(5);
    private int attacked = -1;
    private long now = TICK;
    private float yaw = EAST_YAW;
    private float pitch;

    TurnSpeedTest() {
        ctx.addTickListener((player, nanos) -> {
            aim = aim.next(player, nanos, 0, false, attacked >= 0, attacked, -1);
            check.onTick(aim);
            attacked = -1;
        });
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, EAST, 80, 64 * 32, 16);
        ctx.serverSpawnPlayer(2, WEST, -48, 64 * 32, 16);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        tick();
    }

    private void tick() {
        now += TICK;
        ctx.clientFlying(now, true, 0.5, 64, 0.5, true, yaw, pitch, true);
    }

    /** Fights both in turn: {@code turn} gives the degrees to turn in a tick from the degrees left. */
    private void fight(int changes, DoubleUnaryOperator turn) {
        for (int i = 0; i < changes; i++) {
            boolean east = i % 2 == 1;
            for (int t = 0; t < STAY; t++) {
                attacked = t % 5 == 0 ? east ? EAST : WEST : -1;
                double left = (east ? EAST_YAW : WEST_YAW) - yaw;
                yaw += (float) (Math.signum(left) * turn.applyAsDouble(Math.abs(left)) + random.nextGaussian());
                pitch = (float) random.nextGaussian();
                tick();
            }
        }
    }

    @Test
    void constantSpeedFails() {
        fight(60, left -> Math.min(left, 6.0D * (0.7D + 0.6D * random.nextDouble())));
        assertTrue(raised.stream().anyMatch(v -> v.confirmed), "lowest: " + check.lowest());
    }

    /** The turns of one odd minute fail once: the small ones after it are not judged together with them again. */
    @Test
    void turnsThatFailedAreNotJudgedAgain() {
        for (int i = 0; i < 30 && raised.isEmpty(); i++) {
            fight(2, left -> Math.min(left, 6.0D * (0.7D + 0.6D * random.nextDouble())));
        }
        for (int t = 0; t < 2000; t++) {
            attacked = t % 3 == 0 ? EAST : -1;
            yaw = EAST_YAW + (float) (2.0D * random.nextGaussian());
            tick();
        }
        assertEquals(1, raised.size(), raised.toString());
    }

    @Test
    void handThatFlicksPasses() {
        fight(200, left -> left * (0.1D + 0.15D * random.nextDouble()));
        assertTrue(rule.judged > 20, "judged: " + rule.judged);
        assertEquals(0, raised.size(), raised.toString());
    }

    /** A hand that follows an opponent round and round lags behind him by a share: farther off is faster, no ceiling. */
    @Test
    void handThatFollowsACircleStrafePasses() {
        double[] lag = new double[1];
        fight(200, left -> {
            lag[0] = 10.0D + 25.0D * random.nextDouble();
            return Math.min(left, 0.15D * lag[0] + 0.1D * left);
        });
        assertEquals(0, raised.size(), "lowest: " + check.lowest());
    }

    @Test
    void shakingHandOnAStandingOpponentSaysNothing() {
        for (int t = 0; t < 10_000; t++) {
            attacked = t % 3 == 0 ? EAST : -1;
            yaw = EAST_YAW + (float) (2.0D * random.nextGaussian());
            pitch = (float) (2.0D * random.nextGaussian());
            tick();
        }
        assertEquals(Double.POSITIVE_INFINITY, check.lowest());
        assertEquals(0, raised.size(), raised.toString());
    }

    @Test
    void turnsAfterTheFightSayNothing() {
        attacked = EAST;
        tick();
        for (int t = 0; t < 10_000; t++) {
            yaw += 3.0F + random.nextFloat();
            tick();
        }
        assertEquals(0, rule.judged);
    }
}
