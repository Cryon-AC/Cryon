package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A sneaking 1.16.2+ client is knocked off the block it stands on, low enough for the edge to hold it in the air: at the
 * top of the arc it hardly moves and sends no position, and once the shift key is up it goes on with all of the
 * knockback behind it.
 */
class KnockedAtEdgeTest {

    /** Stone below 0 and one block of it above, which the client stands on. */
    private static final class World implements PredictionWorld {
        final int protocol;

        World(int protocol) {
            this.protocol = protocol;
        }

        @Override
        public int state(int x, int y, int z) {
            return y < 0 && y >= -4 || x == 0 && y == 0 && z == 0 ? 1 << 4 : 0;
        }

        @Override
        public int protocol() {
            return protocol;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    private static int leftOut;
    private static long failures;

    private static List<String> run(int protocol, int seed, double push) {
        List<String> flags = new ArrayList<>();
        Random random = new Random(seed);
        World world = new World(protocol);
        PredictionChecks checks = new PredictionChecks(CheckConfig::defaults,
                v -> flags.add(protocol + " seed " + seed + " " + v.check.id() + " " + v.detail));
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        player.addTickListener(checks);
        player.addMotionListener(checks);
        player.addTickListener((p, n) -> checks.drain(world));
        player.clientVersion(0L, protocol);
        player.serverJoinGame(0L, 1);
        PlayerPhysics p = new PlayerPhysics();
        p.moveSpeed = 0.1F;
        p.sneaking = true;
        p.crouched = true;
        double x = 1.05D + 0.24D * random.nextDouble();
        double z = 1.05D + 0.24D * random.nextDouble();
        int velX = 1600 + random.nextInt(1600);
        int velY = 800 + random.nextInt(1000);
        int velZ = 1600 + random.nextInt(1600);
        int hit = 15 + random.nextInt(5);
        int up = hit + 5 + random.nextInt(8);
        long nanos = 1_000_000_000L;
        short id = -1;
        double sentX = 0.0D;
        double sentY = 0.0D;
        double sentZ = 0.0D;
        player.clientEntityAction(nanos, ConnectionEvents.ACTION_START_SNEAKING);
        for (int tick = 0; tick < 50; tick++) {
            nanos += 50_000_000L;
            if (tick == hit) {
                player.serverEntityVelocity(nanos, 1, velX, velY, velZ);
                p.motionX = velX / 8000.0D;
                p.motionY = velY / 8000.0D;
                p.motionZ = velZ / 8000.0D;
            }
            player.serverTransaction(nanos, 0, id, false);
            player.clientTransaction(nanos, 0, id--, true);
            if (tick == 0) {
                player.serverPlayerPosLook(nanos, x, 1.0D, z, 0.0F, 0.0F, 0);
                player.clientFlying(nanos, true, x, 1.0D, z, true, 0.0F, 0.0F, false);
                p.place(x, 1.0D, z);
                p.onGround = true;
            }
            if (tick == up) {
                p.sneaking = false;
                player.clientEntityAction(nanos, ConnectionEvents.ACTION_STOP_SNEAKING);
            }
            p.yaw = random.nextFloat() * 360.0F;
            p.tick(world, tick >= hit ? random.nextInt(3) - 1 : 0, 0, false, false);
            p.endPose(world);
            // The pose that slows the next tick's keys down.
            p.crouched = p.sneaking;
            if (tick == up) {
                p.x += push;
            }
            double dx = p.x - sentX;
            double dy = p.y - sentY;
            double dz = p.z - sentZ;
            boolean moved = tick == 0 || dx * dx + dy * dy + dz * dz > Protocols.movementThresholdSquared(protocol);
            player.clientFlying(nanos, moved, p.x, p.y, p.z, true, p.yaw, 0.0F, p.onGround);
            if (moved) {
                sentX = p.x;
                sentY = p.y;
                sentZ = p.z;
            } else if (!p.onGround) {
                leftOut++;
            }
        }
        failures += checks.failures();
        return flags;
    }

    @Test
    void goesOnWithTheKnockbackBehindTheEdge() {
        leftOut = 0;
        failures = 0;
        for (int protocol : new int[] {754, 757, 763, 767, 774}) {
            for (int seed = 0; seed < 200; seed++) {
                assertEquals(new ArrayList<String>(), run(protocol, seed, 0.0D));
            }
            assertEquals(0, failures, protocol + "");
        }
        assertTrue(leftOut > 200, "left out in the air " + leftOut);
    }

    @Test
    void fartherIsStillAFailure() {
        failures = 0;
        for (int seed = 0; seed < 20; seed++) {
            run(767, seed, 1.0D);
        }
        assertTrue(failures >= 20, "failures " + failures);
    }
}
