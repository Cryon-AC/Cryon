package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.CrystalSimulation;
import com.rajozost.anticheat.core.sim.CrystalSimulation.Aura;
import com.rajozost.anticheat.core.sim.CrystalSimulation.Hand;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BadPacketsC and U on a modern server: clicks on end crystals the client was not sent yet or does not have any more. */
class MissingTargetTest {

    private static final int[] VERSIONS = {Protocols.V1_9, Protocols.V1_16_2, Protocols.V1_20, Protocols.V1_21,
            Protocols.V1_21_2, Protocols.V1_21_11};
    private static final int CRYSTAL = 100;
    private static final long MS = 1_000_000L;

    private static BadPacketsChecks attach(PlayerContext player) {
        BadPacketsChecks checks = new BadPacketsChecks(CheckConfig::defaults, v -> { });
        checks.addTargetListeners(player);
        player.addListeners(new PlayerContext.CrystalListener() { // as CrystalAuraA, always there on such a server
            @Override
            public void onCrystalSpawn(PlayerContext p, int entityId, int fixedX, int fixedY, int fixedZ) {
            }
        });
        return checks;
    }

    /** Failures of C and of U in so many fights of 5 minutes, and the hits on crystals. */
    private static long[] fights(int runs, Consumer<CrystalSimulation.Config> tweak) {
        long[] failures = new long[3];
        IntStream.range(0, runs).parallel().forEach(seed -> {
            Random r = new Random(seed);
            CrystalSimulation.Config c = new CrystalSimulation.Config();
            c.seed = seed;
            c.oneWay = 5D + r.nextInt(120);
            c.jitter = new double[]{0.3D, 1.5D, 4D, 8D}[r.nextInt(4)];
            c.fps = new double[]{12D, 30D, 60D, 144D, 240D}[r.nextInt(5)];
            c.hand = Hand.values()[seed % Hand.values().length];
            c.protocol = VERSIONS[seed % VERSIONS.length];
            c.optimizer = seed % 4 == 0;
            tweak.accept(c);
            PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
            BadPacketsChecks checks = attach(player);
            CrystalSimulation sim = new CrystalSimulation(c, player);
            sim.run();
            synchronized (failures) {
                failures[2] += sim.hits;
                failures[0] += checks.failures(CheckType.BADPACKETS_C);
                failures[1] += checks.failures(CheckType.BADPACKETS_U);
            }
        });
        return failures;
    }

    @Test
    void handsNeverFlag() {
        long[] failures = fights(42, c -> { });
        assertEquals(0L, failures[0], "C");
        assertEquals(0L, failures[1], "U");
        assertTrue(failures[2] > 10_000L, "hits " + failures[2]);
    }

    @Test
    void anAuraThatGuessesTheNextIdIsCaught() {
        long caught = fights(1, c -> {
            c.aura = Aura.FULL;
            c.predict = 1;
            c.oneWay = 60D;
        })[0];
        assertTrue(caught >= 2L, "caught " + caught);
    }

    /** A module that hits the crystal it stored once more after its client removed it. */
    @Test
    void aStoredCrystalIsCaughtOnceItIsGone() {
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        BadPacketsChecks checks = attach(player);
        long now = 1_000L * MS;
        player.serverVersion(now, Protocols.V1_21_11);
        player.clientVersion(now, Protocols.V1_21_11);
        player.serverJoinGame(now, 1);
        player.clientFlying(now, true, 0.5D, 64D, 0.5D, true, -90F, 30F, true);
        short ping = -1;
        for (int tick = 0; tick < 12; tick++) {
            now += 50L * MS;
            if (tick == 2 || tick == 8) { // 8: it comes into view again
                player.serverEntitySpawn(now, CRYSTAL, ConnectionEvents.SPAWN_END_CRYSTAL, 3.5D, 64D, 0.5D);
            } else if (tick == 4) {
                player.serverDestroyEntities(now, new int[] {CRYSTAL});
            }
            player.serverTransaction(now, 0, ping, false);
            player.clientTransaction(now + 20L * MS, 0, ping--, true);
            if (tick >= 3) {
                player.clientAttack(now + 21L * MS, CRYSTAL);
                player.clientSwing(now + 21L * MS);
            }
            player.clientFlying(now + 22L * MS, false, 0, 0, 0, false, 0F, 0F, true);
            player.clientTickEnd(now + 22L * MS);
            assertEquals(Math.max(0, Math.min(tick, 7) - 3), checks.failures(CheckType.BADPACKETS_U), "tick " + tick);
        }
        assertEquals(0L, checks.failures(CheckType.BADPACKETS_C));
    }
}
