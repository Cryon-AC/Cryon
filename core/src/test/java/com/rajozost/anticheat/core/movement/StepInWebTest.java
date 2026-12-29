package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A 1.8 client sinks through a cobweb and pushes against a trapdoor on the floor. It moves too little to send where it
 * is, and in the tick it comes down on the floor it also steps up onto the trapdoor: only from the corner between the
 * two, somewhere within the 0.03 blocks it did not tell of.
 */
class StepInWebTest {

    private static final double FLOOR = 64.0D;

    /** Stone up to {@link #FLOOR}, a cobweb above it at (0, 0) and closed trapdoors south of it. */
    private static final class World implements PredictionWorld {
        @Override
        public int state(int x, int y, int z) {
            return y < 64 ? y < 60 ? 0 : 1 << 4 : y > 64 ? 0 : z == 1 ? 96 << 4 : x == 0 && z == 0 ? 30 << 4 : 0;
        }

        @Override
        public int protocol() {
            return 47;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    private int stepped;
    private long failures;

    /** {@code higher}: how much more than a trapdoor's height the client rises, which it cannot. */
    private List<String> run(int seed, double higher) {
        List<String> flags = new ArrayList<>();
        Random random = new Random(seed);
        World world = new World();
        PredictionChecks checks = new PredictionChecks(CheckConfig::defaults,
                v -> flags.add("seed " + seed + " " + v.check.id() + " " + v.detail));
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        player.addListeners(checks);
        player.addTickListener((p, n) -> checks.drain(world));
        player.clientVersion(0L, 47);
        player.serverJoinGame(0L, 1);
        PlayerPhysics p = new PlayerPhysics();
        p.moveSpeed = 0.1F;
        double x = 0.4D + 0.2D * random.nextDouble();
        double y = FLOOR + 0.02D + 0.1D * random.nextDouble();
        double z = 0.66D + 0.04D * random.nextDouble();
        long nanos = 1_000_000_000L;
        short id = -1;
        double[] sent = new double[3];
        int since = 0;
        int push = random.nextInt(20);
        for (int tick = 0; tick < 60; tick++) {
            nanos += 50_000_000L;
            player.serverTransaction(nanos, 0, id, false);
            player.clientTransaction(nanos, 0, id--, true);
            if (tick == 0) {
                player.serverPlayerPosLook(nanos, x, y, z, 0.0F, 0.0F, 0);
                player.clientFlying(nanos, true, x, y, z, true, 0.0F, 0.0F, false);
                p.place(x, y, z);
                sent = new double[] {x, y, z};
                continue;
            }
            p.yaw = 60.0F * random.nextFloat() - 30.0F;
            double before = p.y;
            p.tick(world, tick > push ? 1 : 0, 0, false, false);
            boolean step = p.y > before + 0.1D;
            if (step) {
                p.y += higher;
            }
            double dx = p.x - sent[0];
            double dy = p.y - sent[1];
            double dz = p.z - sent[2];
            since++;
            boolean moved = dx * dx + dy * dy + dz * dz > 9.0E-4D || since >= 20;
            stepped += step && since > 1 ? 1 : 0;
            player.clientFlying(nanos, moved, p.x, p.y, p.z, true, p.yaw, 0.0F, p.onGround);
            if (moved) {
                sent = new double[] {p.x, p.y, p.z};
                since = 0;
            }
        }
        failures += checks.failures();
        return flags;
    }

    @Test
    void stepsUpFromTheCornerItDidNotTellOf() {
        for (int seed = 0; seed < 1_000; seed++) {
            assertEquals(new ArrayList<String>(), run(seed, 0.0D));
        }
        assertEquals(0, failures);
        assertTrue(stepped > 500, "steps after a position left out " + stepped);
    }

    @Test
    void higherThanTheStepIsAFailure() {
        // Most of these ticks are not judged: a block clipped a move whose start is not known exactly.
        for (int seed = 0; seed < 200; seed++) {
            run(seed, 0.2D);
        }
        assertTrue(failures >= 20, "failures " + failures);
    }
}
