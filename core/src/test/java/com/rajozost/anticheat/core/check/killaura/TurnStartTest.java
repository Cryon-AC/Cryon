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

/** AimH's second rule (a turn onto a player that starts at full speed); the target stands 2 blocks east. */
class TurnStartTest {

    private static final int TARGET = 7;
    /** Yaw that looks at the target's centre. */
    private static final float ON_TARGET = -90.0F;
    private static final long TICK = 50_000_000L;
    /** A turn whose first tick covers 57 % of it and the second 52 % of the rest. */
    private static final double[] FULL = {30.0D, 12.0D, 7.0D, 4.0D};

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.AIM_H) {
            raised.add(v);
        }
    });
    private final Random random = new Random(5);
    private long now = TICK;
    private float yaw = ON_TARGET;

    TurnStartTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        tick();
        tick();
    }

    private void tick() {
        tick(TICK);
    }

    private void tick(long nanos) {
        now += nanos;
        ctx.clientFlying(now, true, 0.5, 64, 0.5, true, yaw, 0.0F, true);
    }

    /** Looks away from the target, for longer than a flick, then onto it by the given turns (degrees), then attacks it. */
    private void move(long nanos, double... turns) {
        double total = 0.0D;
        for (double turn : turns) {
            total += turn;
        }
        yaw = (float) (ON_TARGET - total);
        for (int i = 0; i <= TurnStartCheck.FLICK_TICKS; i++) {
            tick();
        }
        for (double turn : turns) {
            yaw += (float) turn;
            tick(nanos);
        }
        tick();
        ctx.clientSwing(now + 1);
        ctx.clientAttack(now + 2, TARGET);
        tick();
    }

    /** An aura that closes a random share of the angle left every tick, to within 2 degrees. */
    private void aura(double min, double max) {
        double left = 40.0D + random.nextDouble() * 60.0D;
        double[] turns = new double[40];
        int n = 0;
        while (left > 2.0D) {
            double share = min + random.nextDouble() * (max - min);
            turns[n++] = left * share;
            left -= left * share;
        }
        move(TICK, java.util.Arrays.copyOf(turns, n));
    }

    /** A hand: it starts inside the first tick, is fastest in the second and slows down. */
    private void hand() {
        double total = 40.0D + random.nextDouble() * 60.0D;
        double first = 0.02D + random.nextDouble() * 0.23D;
        double second = 0.45D + random.nextDouble() * 0.2D;
        move(TICK, total * first, total * second, total * (1.0D - first - second));
    }

    @Test
    void randomShareEveryTickFails() {
        for (int i = 0; i < 40; i++) {
            aura(0.2D, 0.6D);
        }
        assertTrue(raised.stream().anyMatch(v -> v.confirmed), "most: " + checks.mostFullStarts());
    }

    @Test
    void handPasses() {
        for (int i = 0; i < 200; i++) {
            hand();
        }
        assertEquals(200, checks.judgedStarts());
        assertEquals(0, checks.mostFullStarts());
        assertEquals(0, raised.size(), raised.toString());
    }

    @Test
    void handThatStartsAtFullSpeedNowAndThenPasses() {
        for (int i = 0; i < 10 * TurnStartCheck.WINDOW; i++) {
            if (i % TurnStartCheck.WINDOW < TurnStartCheck.LIMIT - 1) {
                move(TICK, FULL);
            } else {
                hand();
            }
        }
        assertEquals(TurnStartCheck.LIMIT - 1, checks.mostFullStarts());
        assertEquals(0, raised.size(), raised.toString());
        // One more in the window fails.
        for (int i = 0; i < TurnStartCheck.LIMIT; i++) {
            move(TICK, FULL);
        }
        assertTrue(raised.size() > 0);
    }

    @Test
    void flickOfTwoTicksSaysNothing() {
        // legit-hitflick-delta002: a hand's flick of 70 degrees, 92 % of them in the first tick.
        for (int i = 0; i < 50; i++) {
            move(TICK, 64.6D, 5.5D);
        }
        assertEquals(0, checks.judgedStarts());
    }

    @Test
    void quickFlickWithACorrectionSaysNothing() {
        // 100 ms of movement from the start of a tick, then a correction: fastest at once, but over with the second tick.
        for (int i = 0; i < 50; i++) {
            move(TICK, 30.0D, 22.0D, 4.0D);
        }
        assertEquals(0, checks.judgedStarts());
    }

    /** A hand that hitflicks knows the way back and makes it in a tick or two: KnockbackDisplaceD weighs it. */
    @Test
    void hitflicksSayNothing() {
        for (int i = 0; i < 50; i++) {
            yaw = ON_TARGET - 85.0F;
            tick();
            tick();
            yaw = ON_TARGET - 1.5F;
            tick();
            yaw = ON_TARGET;
            ctx.clientSwing(now + 1);
            ctx.clientAttack(now + 2, TARGET);
            for (int k = 0; k < 8; k++) {
                tick();
            }
        }
        assertEquals(0, checks.judgedStarts());
    }

    @Test
    void followingAPlayerSaysNothing() {
        for (int i = 0; i < 50; i++) {
            move(TICK, 11.0D, 7.0D, 5.0D, 3.0D);
        }
        assertEquals(0, checks.judgedStarts());
    }

    @Test
    void lowFrameRateSaysNothing() {
        // 30 frames per second: the ticks run 33 and 67 ms apart, with the mouse of one frame or of two.
        for (int i = 0; i < 50; i++) {
            move(33_000_000L, FULL);
        }
        assertEquals(0, checks.judgedStarts());
    }

    @Test
    void turnThatEndsBesideThePlayerSaysNothing() {
        for (int i = 0; i < 50; i++) {
            move(TICK, FULL);
            yaw = ON_TARGET + 60.0F;
            tick();
            tick();
            // Turned at full speed again, but away from the player that is attacked next.
            for (double turn : FULL) {
                yaw += (float) turn;
                tick();
            }
            tick();
        }
        assertEquals(50, checks.judgedStarts());
    }

    @Test
    void teleportDropsTheMove() {
        assertEquals(1, judgedWithTeleport(false));
        assertEquals(0, new TurnStartTest().judgedWithTeleport(true));
    }

    /** One turn at full speed onto the target, by hand or with a server rotation after its first tick. */
    private long judgedWithTeleport(boolean teleport) {
        yaw = ON_TARGET - 53.0F;
        tick();
        tick();
        for (int i = 0; i < FULL.length; i++) {
            yaw += (float) FULL[i];
            if (teleport && i == 1) {
                ctx.serverPlayerPosLook(now + 1, 0.5, 64.0, 0.5, yaw, 0.0F, 0);
                ctx.clientFlying(now + 2, true, 0.5, 64, 0.5, true, yaw, 0.0F, false);
            }
            tick();
        }
        tick();
        ctx.clientSwing(now + 1);
        ctx.clientAttack(now + 2, TARGET);
        tick();
        return checks.judgedStarts();
    }

    /** A hand fitted to the movement times of the real traces, against a strafing player: never near the limit. */
    @Test
    void simulatedHandsPassAtEveryFrameRate() {
        for (double fps : new double[]{25.0D, 30.0D, 60.0D, 140.0D, 240.0D}) {
            for (int seed = 1; seed <= 4; seed++) {
                AuraSimulation.Profile p = new AuraSimulation.Profile();
                p.fps = fps;
                int most = simulate(p, seed, new ArrayList<>());
                assertTrue(most < TurnStartCheck.LIMIT, most + " at " + fps + " fps, seed " + seed);
            }
        }
    }

    /** The closed bypass (#243): a new random share every tick, towards a point that wanders over the player. */
    @Test
    void simulatedSmoothingWithARandomShareAndAWanderingPointFails() {
        for (int seed = 1; seed <= 4; seed++) {
            AuraSimulation.Profile p = new AuraSimulation.Profile();
            p.aura = true;
            p.shareMin = 0.3D;
            p.shareMax = 0.6D;
            p.point = AuraSimulation.Point.WANDER;
            p.missShare = 0.15D;
            p.inset = 0.1D;
            List<Violation> confirmed = new ArrayList<>();
            int most = simulate(p, seed, confirmed);
            assertTrue(most >= TurnStartCheck.LIMIT && confirmed.size() > 0, "most " + most + ", seed " + seed);
        }
    }

    /** Ten minutes of fights: the most turns at full speed in a window; AimH's confirmed violations go to the list. */
    private static int simulate(AuraSimulation.Profile p, long seed, List<Violation> confirmed) {
        p.durationMs = 600_000.0D;
        KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.AIM_H && v.confirmed) {
                confirmed.add(v);
            }
        });
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.addListeners(checks);
        new AuraSimulation(p, seed).run(ctx);
        return checks.mostFullStarts();
    }
}
