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

import org.junit.jupiter.api.Test;

/**
 * A sneaking client digs the block it stands on right after a teleport: the edge holds the first tick where it stood,
 * as if no key were down, and the next one falls with the motion of the keys.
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

    private static List<String> run(int protocol, int seed, double push) {
        List<String> flags = new ArrayList<>();
        Random random = new Random(seed);
        World client = new World(protocol);
        World seen = new World(protocol);
        PredictionChecks checks = new PredictionChecks(CheckConfig::defaults,
                v -> flags.add(protocol + " seed " + seed + " " + v.check.id() + " " + v.detail));
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        player.addTickListener(checks);
        player.addMotionListener(checks);
        player.addTickListener((p, n) -> checks.drain(seen));
        player.clientVersion(0L, protocol);
        player.serverJoinGame(0L, 1);
        PlayerPhysics p = new PlayerPhysics();
        p.moveSpeed = 0.1F;
        p.sneaking = true;
        p.crouched = true;
        long nanos = 1_000_000_000L;
        short id = -1;
        player.clientEntityAction(nanos, ConnectionEvents.ACTION_START_SNEAKING);
        for (int tick = 0; tick < 80; tick++) {
            nanos += 50_000_000L;
            player.serverTransaction(nanos, 0, id, false);
            player.clientTransaction(nanos, 0, id--, true);
            if (tick % 40 == 0) {
                player.serverPlayerPosLook(nanos, 0.5D, 0.0D, 0.5D, 0.0F, 0.0F, 0);
                player.clientFlying(nanos, true, 0.5D, 0.0D, 0.5D, true, 0.0F, 0.0F, false);
                p.place(0.5D, 0.0D, 0.5D);
                p.motionX = p.motionY = p.motionZ = 0.0D;
                p.onGround = true;
            }
            boolean falls = tick >= 40;
            client.under = falls ? 0 : 1 << 4;
            seen.under = falls ? 1 << 4 | BlockStates.OR_AIR : 1 << 4;
            p.yaw = random.nextFloat() * 360.0F;
            p.tick(client, falls ? 1 : 0, falls ? random.nextInt(3) - 1 : 0, false, false);
            p.endPose(client);
            if (tick == 41) {
                p.x += push;
            }
            player.clientFlying(nanos, true, p.x, p.y, p.z, true, p.yaw, 0.0F, p.onGround);
        }
        judged += checks.judged();
        return flags;
    }

    @Test
    void fallsWithTheMotionOfTheKeys() {
        for (int protocol : new int[] {47, 340, 498, 754, 767, 774}) {
            for (int seed = 0; seed < 20; seed++) {
                assertEquals(new ArrayList<String>(), run(protocol, seed, 0.0D));
            }
        }
        assertTrue(judged > 6000, "judged " + judged);
    }

    @Test
    void fartherIsStillAFailure() {
        for (int protocol : new int[] {47, 340, 498, 754, 767, 774}) {
            assertTrue(!run(protocol, 1, 0.3D).isEmpty(), protocol + "");
        }
    }
}
