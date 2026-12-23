package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

/**
 * A sneaking client digs the block it stands on right after a teleport: the edge holds the first tick where it stood,
 * as if no key were down, and the next one falls with the motion of the keys. A 1.9+ client that is held there at the
 * edge of another block sends nothing for it, and goes on with what is left of its motion.
 */
class DugUnderSneakTest {

    /** Stone below 0; the cell under the player gone for the client, either for the checks. */
    private static final class World implements PredictionWorld {
        final int protocol;
        int under = 1 << 4;

        World(int protocol) {
            this.protocol = protocol;
        }

        @Override
        public int state(int x, int y, int z) {
            return y >= 0 || y < -4 ? 0 : x == 0 && z == 0 && y == -1 ? under : 1 << 4;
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

    private static long judged;
    private static long failures;

    private static PlayerContext player(int protocol, PredictionChecks checks, World seen) {
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        player.addTickListener(checks);
        player.addMotionListener(checks);
        player.addTickListener((p, n) -> checks.drain(seen));
        player.clientVersion(0L, protocol);
        player.serverJoinGame(0L, 1);
        return player;
    }

    private static List<String> run(int protocol, int seed, double push, boolean silent) {
        List<String> flags = new ArrayList<>();
        // Small seeds next to each other start alike.
        Random random = new Random(seed * 1_000_000_007L);
        World client = new World(protocol);
        World seen = new World(protocol);
        PredictionChecks checks = new PredictionChecks(CheckConfig::defaults,
                v -> flags.add(protocol + " seed " + seed + " " + v.check.id() + " " + v.detail));
        PlayerContext player = player(protocol, checks, seen);
        int walk = 41 + random.nextInt(4);
        int dug = 40 + random.nextInt(6);
        int back = random.nextBoolean() ? 80 : dug + 1 + random.nextInt(4);
        PlayerPhysics p = new PlayerPhysics();
        p.moveSpeed = 0.1F;
        p.sneaking = true;
        p.crouched = true;
        double sentX = 0.0D;
        double sentZ = 0.0D;
        boolean sentGround = true;
        int sinceSent = 0;
        long nanos = 1_000_000_000L;
        short id = -1;
        player.clientEntityAction(nanos, ConnectionEvents.ACTION_START_SNEAKING);
        for (int tick = 0; tick < 80; tick++) {
            nanos += 50_000_000L;
            // Answered 15 ms before the tick, in a frame of its own: at 20 fps a tick could hide in each (SkippedTicks).
            player.serverTransaction(nanos - 15_000_000L, 0, id, false);
            player.clientTransaction(nanos - 15_000_000L, 0, id--, true);
            if (tick % 40 == 0) {
                double x = silent && tick == 40 ? 0.3D * random.nextDouble() : 0.5D;
                player.serverPlayerPosLook(nanos, x, 0.0D, 0.5D, 0.0F, 0.0F, 0);
                player.clientFlying(nanos, true, x, 0.0D, 0.5D, true, 0.0F, 0.0F, false);
                p.place(x, 0.0D, 0.5D);
                p.motionX = p.motionY = p.motionZ = 0.0D;
                p.onGround = true;
            }
            boolean falls = tick >= 40;
            // Dug while it stands at the edge, and given back again: the checks only know that it may be gone.
            client.under = falls && (!silent || tick >= dug && tick < back) ? 0 : 1 << 4;
            seen.under = falls ? 1 << 4 | BlockStates.OR_AIR : 1 << 4;
            boolean still = silent && falls;
            p.yaw = still ? -90.0F : random.nextFloat() * 360.0F;
            // To the edge, there without keys, and away from it.
            int forward = !falls || silent && tick >= walk && tick < 55 ? 0 : silent && tick >= 55 ? -1 : 1;
            p.tick(client, forward, falls && !silent ? random.nextInt(3) - 1 : 0, false, false);
            p.endPose(client);
            if (tick == 41) {
                p.x += push;
            }
            double dx = p.x - sentX;
            double dz = p.z - sentZ;
            boolean moved = !still || ++sinceSent >= 20 || p.y != 0.0D
                    || dx * dx + dz * dz > Protocols.movementThresholdSquared(protocol);
            if (moved || p.onGround != sentGround || tick == 40) {
                player.clientFlying(nanos, moved, p.x, p.y, p.z, !still || tick == 40, p.yaw, 0.0F, p.onGround);
                sentGround = p.onGround;
            }
            if (moved) {
                sentX = p.x;
                sentZ = p.z;
                sinceSent = 0;
            }
        }
        judged += checks.judged();
        failures += checks.failures();
        return flags;
    }

    @Test
    void fallsWithTheMotionOfTheKeys() {
        for (int protocol : new int[] {47, 340, 498, 754, 767, 774}) {
            for (int seed = 0; seed < 20; seed++) {
                assertEquals(new ArrayList<String>(), run(protocol, seed, 0.0D, false));
            }
        }
        assertTrue(judged > 6000, "judged " + judged);
    }

    @Test
    void heldInATickItDoesNotSend() {
        failures = 0;
        for (int protocol : new int[] {340, 498, 754, 767, 774}) {
            for (int seed = 45; seed < 65; seed++) {
                assertEquals(new ArrayList<String>(), run(protocol, seed, 0.0D, true));
            }
            assertEquals(0, failures, protocol + "");
        }
    }

    @Test
    void fartherIsStillAFailure() {
        for (int protocol : new int[] {47, 340, 498, 754, 767, 774}) {
            assertTrue(!run(protocol, 1, 0.3D, false).isEmpty(), protocol + "");
        }
    }
}
