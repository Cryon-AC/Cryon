package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.CrystalSimulation;
import com.rajozost.anticheat.core.sim.CrystalSimulation.Aura;
import com.rajozost.anticheat.core.sim.CrystalSimulation.Hand;
import com.rajozost.anticheat.core.sim.SwapSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BadPacketsC, K and U on a modern server: clicks on end crystals the client was not sent yet or does not have any more,
 * and clicks after the movement packet of their tick.
 */
class ModernPacketsTest {

    private static final int[] VERSIONS = {Protocols.V1_9, Protocols.V1_16_2, Protocols.V1_20, Protocols.V1_21,
            Protocols.V1_21_2, Protocols.V1_21_11};
    private static final int CRYSTAL = 100;
    private static final long MS = 1_000_000L;

    private static BadPacketsChecks attach(PlayerContext player) {
        BadPacketsChecks checks = new BadPacketsChecks(CheckConfig::defaults, v -> { });
        player.addListeners(checks);
        player.addListeners(new PlayerContext.CrystalListener() { // as CrystalAuraA, always there on such a server
            @Override
            public void onCrystalSpawn(PlayerContext p, int entityId, int fixedX, int fixedY, int fixedZ) {
            }
        });
        return checks;
    }

    /** Failures of C, U and K in so many fights of 5 minutes, and the hits on crystals. */
    private static long[] fights(int runs, Consumer<CrystalSimulation.Config> tweak) {
        long[] failures = new long[4];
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
                failures[2] += checks.failures(CheckType.BADPACKETS_K);
                failures[3] += sim.hits;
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
        assertEquals(0L, failures[2], "K");
        assertTrue(failures[3] > 10_000L, "hits " + failures[3]);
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

    /** It turns, lets the look out with the tick's movement packet and clicks then, as modules commonly do. */
    @Test
    void anAuraThatClicksAfterItsTurnIsCaught() {
        for (int protocol : VERSIONS) {
            long[] failures = fights(1, c -> {
                c.aura = Aura.FULL;
                c.late = true;
                c.aimError = 1D;
                c.hitDelayMin = 5;
                c.hitDelayMax = 15;
                c.placeDelayMin = 5;
                c.placeDelayMax = 15;
                c.protocol = protocol;
            });
            assertTrue(failures[2] > failures[3] / 2L, protocol + ": " + failures[2] + " for " + failures[3] + " hits");
        }
    }

    /** A plugin that shows something else under the id of a crystal it took away. */
    @Test
    void anIdShownAsSomethingElsePasses() {
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        BadPacketsChecks checks = attach(player);
        long now = 1_000L * MS;
        player.serverVersion(now, Protocols.V1_21_11);
        player.clientVersion(now, Protocols.V1_21_11);
        player.serverJoinGame(now, 1);
        player.clientFlying(now, true, 0.5D, 64D, 0.5D, true, -90F, 30F, true);
        player.serverEntitySpawn(now, CRYSTAL, ConnectionEvents.SPAWN_END_CRYSTAL, 3.5D, 64D, 0.5D);
        player.serverDestroyEntities(now, new int[] {CRYSTAL});
        player.serverEntitySpawn(now, CRYSTAL, ConnectionEvents.SPAWN_OTHER, 3.5D, 64D, 0.5D);
        player.serverTransaction(now, 0, (short) -1, false);
        player.clientTransaction(now + 20L * MS, 0, (short) -1, true);
        player.clientAttack(now + 21L * MS, CRYSTAL);
        assertEquals(0L, checks.failures(CheckType.BADPACKETS_U));
        assertEquals(0L, checks.failures(CheckType.BADPACKETS_C));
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

    /** Fights of 5 minutes with items taken out for a click; how many were confirmed for a click after its tick. */
    private static long confirmedAfterTheirTick(int runs, Consumer<SwapSimulation.Config> tweak) {
        return IntStream.range(0, runs).parallel().filter(seed -> {
            Random r = new Random(seed * 131L + 5L);
            SwapSimulation.Config c = new SwapSimulation.Config();
            c.seed = seed;
            c.ticks = 6000;
            c.protocol = seed % 2 == 0 ? Protocols.V1_21_11 : Protocols.V1_21_4;
            c.fps = 25D + r.nextInt(250);
            c.uses = seed % 3 == 0;
            c.onBlocks = seed % 2 == 0;
            c.weapon = 1 + seed % 8;
            tweak.accept(c);
            PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
            boolean[] confirmed = new boolean[1];
            player.addListeners(new BadPacketsChecks(CheckConfig::defaults,
                    v -> confirmed[0] |= v.confirmed && v.check == CheckType.BADPACKETS_K));
            new SwapSimulation(c, player).run();
            return confirmed[0];
        }).count();
    }

    /** Cart, spear and totem macros that run when a tick has ended, whatever delays they draw. */
    @Test
    void macrosThatClickWhenATickHasEndedAreCaught() {
        assertEquals(0L, confirmedAfterTheirTick(48, c -> {
            c.jitter = c.seed % 3 * 20D;
            c.hitches = 1D;
            c.frameSpread = 0.3D;
        }));
        assertEquals(24L, confirmedAfterTheirTick(24, c -> {
            c.afterTick = true;
            c.macroMin = (int) (c.seed % 3);
            c.macroMax = c.macroMin + 3;
        }));
        assertEquals(24L, confirmedAfterTheirTick(24, c -> { // most clicks are the player's own
            c.afterTick = true;
            c.macroMin = 1;
            c.macroMax = 4;
            c.swordHits = 0.95D;
            c.uses = false;
        }));
    }

    /** 26.4 sends no swing with a stab. */
    @Test
    void aStabAloneAfterItsTickIsCaught() {
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        BadPacketsChecks checks = attach(player);
        long now = 1_000L * MS;
        player.serverVersion(now, Protocols.V26_4);
        player.clientVersion(now, Protocols.V26_4);
        player.serverJoinGame(now, 1);
        player.clientFlying(now, true, 0.5D, 64D, 0.5D, true, -90F, 0F, true);
        short ping = -1;
        for (int tick = 0; tick < 200; tick++) {
            boolean stabs = tick % 25 == 24;
            boolean late = tick >= 100;
            now += 50L * MS;
            player.serverTransaction(now, 0, ping, false);
            player.clientTransaction(now + 20L * MS, 0, ping--, true);
            if (stabs && !late) {
                player.clientHiddenAttack(now + 21L * MS, ConnectionEvents.STAB);
            }
            player.clientFlying(now + 22L * MS, false, 0, 0, 0, false, 0F, 0F, true);
            player.clientTickEnd(now + 22L * MS);
            if (stabs && late) {
                player.clientHiddenAttack(now + 22L * MS, ConnectionEvents.STAB);
            }
            if (!late) {
                assertEquals(0L, checks.failures(CheckType.BADPACKETS_K));
            }
        }
        assertEquals(3L, checks.failures(CheckType.BADPACKETS_K)); // the last one's tick has not ended
    }
}
