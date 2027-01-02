package com.rajozost.anticheat.core.check.automine;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.PathBotSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AutoMineD and E on a bot that follows a path and digs ({@link PathBotSimulation}), with a random offset of up to a degree
 * and without, and on hands.
 */
class BotLookTest {

    private static final int[] RELEASES = {5, Protocols.V1_8, 340, 763, 774};
    private static final long TICK = 50_000_000L;
    private static final double STEP = PathBotSimulation.STEP;

    private static final class Client {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final AutoMineChecks checks = new AutoMineChecks(CheckConfig::defaults, v -> { });

        Client(int protocol) {
            ctx.addListeners(checks);
            ctx.clientVersion(0, protocol);
        }

        PathBotSimulation bot(long seed, double offset) {
            return new PathBotSimulation(seed, offset, ctx);
        }

        long failures(CheckType type) {
            return checks.failures(type);
        }

        boolean confirmed(CheckType type) {
            return checks.violations(type) > 0;
        }
    }

    @Test
    void aBotOnItsWayIsReported() {
        for (int protocol : RELEASES) {
            Client client = new Client(protocol);
            client.bot(1L, 1.0D).walk(60);
            assertTrue(client.confirmed(CheckType.AUTOMINE_D), "protocol " + protocol);
        }
    }

    @Test
    void aBotThatDigsIsReported() {
        for (int protocol : RELEASES) {
            Client client = new Client(protocol);
            client.bot(2L, 1.0D).dig(30);
            assertTrue(client.confirmed(CheckType.AUTOMINE_D), "protocol " + protocol);
        }
    }

    /** Without the offset its look rests while it digs, but on its way it goes to the very middle of each next block. */
    @Test
    void aBotWithoutTheOffsetIsReportedOnItsWay() {
        for (int protocol : RELEASES) {
            Client client = new Client(protocol);
            client.bot(3L, 0.0D).walk(60);
            assertTrue(client.confirmed(CheckType.AUTOMINE_E), "protocol " + protocol);
        }
    }

    /** A vehicle turns its rider's look, and so does the server. */
    @Test
    void aLookThatSomethingElseTurnsSaysNothing() {
        Client client = new Client(Protocols.V1_8);
        PathBotSimulation bot = client.bot(4L, 1.0D);
        client.ctx.serverAttachEntity(bot.nanos(), 1, 9);
        bot.walk(60);
        assertEquals(0, client.failures(CheckType.AUTOMINE_D));
        assertEquals(0, client.failures(CheckType.AUTOMINE_E));
    }

    /** A hand that clicks as fast as it can shakes the mouse, sideways alone if it lies so on the table. */
    @Test
    void aHandThatShakesFromItsClicksPasses() {
        Client client = new Client(Protocols.V1_8);
        client.ctx.serverJoinGame(0, 1);
        Random random = new Random(5L);
        for (int i = 0; i < 4_000; i++) {
            long at = (i + 1) * TICK;
            if (i % 2 == 0) {
                client.ctx.clientSwing(at);
            }
            double yaw = STEP * ((i % 2 == 0 ? 2 : -2) + random.nextInt(3));
            client.ctx.clientFlying(at, true, 0.5D, 64.0D, 0.5D, true, (float) yaw, 5.0F, true);
        }
        assertEquals(0, client.failures(CheckType.AUTOMINE_D));
    }

    /** Put down in the middle of a block, it walks straight on with a mouse of very fine steps that trembles. */
    @Test
    void aHandThatStartedInTheMiddlePasses() {
        Client client = new Client(Protocols.V1_8);
        client.ctx.serverJoinGame(0, 1);
        Random random = new Random(6L);
        for (int i = 0; i < 4_000; i++) {
            float yaw = 0.02F * (random.nextInt(5) - 2);
            client.ctx.clientFlying((i + 1) * TICK, true, 0.5D, 64.0D, 0.5D + 0.215D * i, true, yaw, 5.0F, true);
        }
        assertEquals(0, client.failures(CheckType.AUTOMINE_E));
    }

    /**
     * A hand that walks along a tunnel with small movements of the mouse, most of them sideways: each goes on for a few
     * ticks, slower at its ends, and one in four of its ticks has a step up or down.
     */
    @Test
    void aHandThatWalksPasses() {
        for (long seed = 1; seed <= 20; seed++) {
            Client client = new Client(Protocols.V1_8);
            client.ctx.serverJoinGame(0, 1);
            Random random = new Random(seed);
            float yaw = 0.0F;
            float pitch = 5.0F;
            int left = 0;
            double speed = 0.0D;
            for (int i = 0; i < 12_000; i++) {
                if (left-- <= 0) {
                    left = 2 + random.nextInt(8);
                    speed = random.nextInt(3) == 0 ? 0.0D : 8.0D * random.nextGaussian();
                }
                yaw += (float) (Math.rint(speed * (0.4D + 0.6D * random.nextDouble())) * STEP);
                if (speed != 0.0D && random.nextInt(4) == 0) {
                    pitch += (float) ((random.nextInt(3) - 1) * STEP);
                }
                client.ctx.clientFlying((i + 1) * TICK, true, 0.5D, 64.0D, 0.5D + 0.215D * i, true, yaw, pitch, true);
            }
            assertEquals(0, client.failures(CheckType.AUTOMINE_D), "seed " + seed);
            assertEquals(0, client.failures(CheckType.AUTOMINE_E), "seed " + seed);
        }
    }
}
