package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;

import org.junit.jupiter.api.Test;

/**
 * Without a Knockback item only the first attack of a tick slows the player (it stops the sprint), so a tick with
 * eight attacks is searched with 0 or 1 slowdowns, not 0 to 8: a client flooding attacks cannot multiply the search.
 * Nor can one with a Knockback item that also changes its Depth Strider boots all the time.
 */
class AttackSlowdownBoundTest {

    private static final class World implements com.rajozost.anticheat.core.movement.PredictionWorld {
        boolean knockback;
        boolean water;
        int strider;

        @Override
        public int state(int x, int y, int z) {
            return y < 0 ? 1 << 4 : water && y < 3 ? 9 << 4 : 0;
        }

        @Override
        public int depthStrider() {
            return strider;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public boolean knockbackItem() {
            return knockback;
        }
    }

    private static long worstTick(boolean knockback) {
        World world = new World();
        world.knockback = knockback;
        PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> { });
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addHealthListener(checks);
        ctx.addTickListener((p, n) -> checks.drain(world));
        ctx.serverJoinGame(0L, 1);
        long nanos = 1_000_000_000L;
        double x = 0.5;
        for (int i = 0; i < PredictionChecks.KNOCKBACK_SETTLE + 100; i++) {
            if (i > PredictionChecks.KNOCKBACK_SETTLE + 10) {
                for (int a = 0; a < 8; a++) {
                    ctx.clientAttack(nanos, 2);
                }
                // A move no input explains: every input is tried.
                x += 1.0;
            }
            ctx.clientFlying(nanos, true, x, 0.0, 0.5, true, 0.0F, 0.0F, true);
            nanos += 50_000_000L;
        }
        return checks.maxSimulations();
    }

    /** A client that changes between {@code levels} of Depth Strider boots all the time and answers nothing. */
    private static double swim(int protocol, int... levels) {
        World world = new World();
        world.knockback = true;
        world.water = true;
        PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> { });
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addHealthListener(checks);
        ctx.addTickListener((p, n) -> checks.drain(world));
        ctx.clientVersion(0L, protocol);
        ctx.serverJoinGame(0L, 1);
        long nanos = 1_000_000_000L;
        double x = 0.5;
        Random random = new Random(5);
        for (int i = 0; i < 400; i++) {
            world.strider = levels[i / 5 % levels.length];
            for (int a = 0; a < 8; a++) {
                ctx.clientAttack(nanos, 2);
            }
            x += random.nextDouble() * 0.4;
            ctx.clientFlying(nanos, true, x, 0.4 + random.nextDouble() * 0.4, 0.5, true, 0.0F, 0.0F, false);
            nanos += 50_000_000L;
        }
        return checks.simulationsPerTick();
    }

    @Test
    void changingDepthStriderBootsIsBounded() {
        for (int protocol : new int[] {47, 340, 498, 754, 767, 774}) {
            // On average: the starts around a slack have a budget of their own, and one tick a cap (WorstTickTest).
            double one = swim(protocol, 3);
            double all = swim(protocol, 0, 1, 2, 3);
            assertTrue(one > 0 && all <= 3 * one, protocol + ": one level " + one + ", every level " + all);
        }
    }

    @Test
    void eightAttacksWithoutKnockbackSearchLikeOne() {
        long without = worstTick(false);
        long with = worstTick(true);
        assertTrue(without > 0, "searched");
        assertTrue(without * 4 <= with, "without Knockback " + without + ", with " + with);
    }
}
