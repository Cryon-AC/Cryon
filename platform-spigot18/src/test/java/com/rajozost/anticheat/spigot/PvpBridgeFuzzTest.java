package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.anchoraura.AnchorAuraChecks;
import com.rajozost.anticheat.core.check.autotool.WeaponSwapChecks;
import com.rajozost.anticheat.core.check.autototem.AutoTotemChecks;
import com.rajozost.anticheat.core.check.crystalaura.CrystalAuraChecks;
import com.rajozost.anticheat.core.sim.AnchorSimulation;
import com.rajozost.anticheat.core.sim.CrystalSimulation;
import com.rajozost.anticheat.core.sim.SwapSimulation;
import com.rajozost.anticheat.core.sim.TotemSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.SimulatedClient;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Fights with end crystals, respawn anchors, totems and maces as packets through the modern bridges ({@link ModernEncoder}),
 * with what a server does to such a fight ({@link PvpEvents}): the player changes world in the middle of it, crystals
 * leave its sight and come back, and it places with the off hand. A legit player is never flagged for them, and a stream
 * with lost, repeated and swapped events throws nothing and does not grow the session. {@code docs/FUZZ.md}.
 */
class PvpBridgeFuzzTest {

    /** Connections for each of the four fights; {@code -Dpvp.fuzz.seeds=<n>} for a sweep. */
    private static final int SEEDS = Integer.getInteger("pvp.fuzz.seeds", 12);
    private static final int TICKS = 6_000;
    /** Hits and places after a sight, anchors, totems and weapon swaps the checks judged in legit fights. */
    private final long[] judged = new long[5];
    private boolean module;
    private static final int[] CLIENTS = {754, Protocols.V1_18_2, Protocols.V1_20_5, Protocols.V1_21,
            Protocols.V1_21_2, Protocols.V1_21_5, Protocols.V1_21_11, Protocols.V26_1, Protocols.V26_4};

    @Test
    void legitFightsAreNotFlaggedAcrossWorldChangesAndOffhandClicks() {
        Map<String, Integer> flags = new TreeMap<>();
        Map<String, String> failures = new TreeMap<>();
        int[] done = new int[PvpEvents.KINDS];
        for (int fight = 0; fight < 4; fight++) {
            for (int seed = 0; seed < SEEDS; seed++) {
                run(fight, seed, false, TICKS, flags, failures, done);
            }
        }
        assertEquals("{}", failures.toString());
        assertEquals("{}", flags.toString());
        for (int i = 0; i < judged.length; i++) {
            assertTrue(judged[i] > 50L * SEEDS, "only " + judged[i] + " judged of kind " + i);
        }
        for (int kind = 0; kind < done.length; kind++) {
            assertTrue(done[kind] > SEEDS, "only " + done[kind] + " of kind " + kind);
        }
    }

    /** World changes and crystals sent again do not hide a module, or the ones above would show nothing. */
    @Test
    void aModuleIsStillFlagged() {
        for (int fight = 0; fight < 4; fight++) {
            int caught = 0;
            for (int seed = 0; seed < 4; seed++) {
                Map<String, Integer> flags = new TreeMap<>();
                Map<String, String> failures = new TreeMap<>();
                module = true;
                try {
                    run(fight, seed, false, 2 * TICKS, flags, failures, new int[PvpEvents.KINDS]);
                } finally {
                    module = false;
                }
                assertEquals("{}", failures.toString());
                caught += flags.isEmpty() ? 0 : 1;
            }
            assertEquals(4, caught, "fight " + fight);
        }
    }

    /** MaceKill as packets: PacketOrderF by the client's own tick ends, TimerA for one that sends none. */
    @Test
    void aMadeUpFallIsFlagged() {
        for (int protocol : new int[]{Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_11, Protocols.V26_4}) {
            Set<CheckType> confirmed = EnumSet.noneOf(CheckType.class);
            ModernWire wire = new ModernWire(protocol, Protocols.V1_21_11, SimulatedClient.SELF, v -> {
                if (v.confirmed) {
                    confirmed.add(v.check);
                }
            });
            ModernEncoder encoder = new ModernEncoder(wire, protocol, protocol, false);
            SwapSimulation.Config c = new SwapSimulation.Config();
            c.seed = protocol;
            c.protocol = protocol;
            c.ticks = 400;
            c.fakeFall = 5;
            new SwapSimulation(c, encoder.events()).run();
            encoder.finish();
            assertTrue(confirmed.contains(CheckType.TIMER_A), protocol + ": " + confirmed);
            assertEquals(Protocols.sendsTickEnd(protocol), confirmed.contains(CheckType.PACKETORDER_F),
                    protocol + ": " + confirmed);
        }
    }

    @Test
    void brokenStreamsNeitherThrowNorGrowTheSession() {
        Map<String, String> failures = new TreeMap<>();
        List<String> grown = new ArrayList<>();
        for (int fight = 0; fight < 4; fight++) {
            for (int seed = 0; seed < SEEDS; seed++) {
                long shorter = run(fight, 1_000 + seed, true, TICKS, new TreeMap<>(), failures, new int[PvpEvents.KINDS]);
                if (seed < 2) {
                    long longer = run(fight, 1_000 + seed, true, 4 * TICKS, new TreeMap<>(), failures,
                            new int[PvpEvents.KINDS]);
                    if (longer > shorter + shorter / 10 + 2_000L) {
                        grown.add("fight " + fight + ", seed " + seed + ": " + shorter + " -> " + longer);
                    }
                }
            }
        }
        assertEquals("{}", failures.toString());
        assertEquals("[]", grown.toString());
    }

    /** Plays one fight; returns the size of what the session holds after a broken one. */
    private long run(int fight, long seed, boolean broken, int ticks, Map<String, Integer> flags,
                            Map<String, String> failures, int[] done) {
        Random r = new Random(seed * 31L + fight);
        int protocol = CLIENTS[r.nextInt(CLIENTS.length)];
        String name = "fight " + fight + ", seed " + seed + ", client " + protocol;
        // AnchorSimulation does not say where its clicks met the block, which InteractF judges.
        ModernWire wire = new ModernWire(protocol, Protocols.V1_21_11, SimulatedClient.SELF, v -> {
            if (v.check == CheckType.CRYSTALAURA_A || v.check == CheckType.ANCHORAURA_A
                    || v.check == CheckType.AUTOTOTEM_A || v.check == CheckType.AUTOTOOL_C
                    || v.check == CheckType.PACKETORDER_F || v.check == CheckType.TIMER_A
                    || v.check == CheckType.INTERACT_F && fight != 1) {
                flags.merge(v.check + " " + name + ": " + v.detail, 1, Integer::sum);
            }
        });
        ModernEncoder encoder = new ModernEncoder(wire, protocol, seed, false);
        PvpEvents events = new PvpEvents(encoder.events(), r.nextLong(), broken);
        try {
            play(fight, r, protocol, ticks, events.sink());
            encoder.finish();
        } catch (Throwable e) {
            StringBuilder at = new StringBuilder(e.toString());
            for (Throwable c = e; c != null; c = c.getCause()) {
                at.append(" <- ").append(c).append(c.getStackTrace().length == 0 ? "" : " " + c.getStackTrace()[0]);
            }
            failures.put(name, at.toString());
        }
        if (!broken) {
            judged[0] += wire.session.check(CrystalAuraChecks.class).judged(true);
            judged[1] += wire.session.check(CrystalAuraChecks.class).judged(false);
            judged[2] += wire.session.check(AnchorAuraChecks.class).judged();
            judged[3] += wire.session.check(AutoTotemChecks.class).judged();
            judged[4] += wire.session.check(WeaponSwapChecks.class).judged();
        }
        for (int i = 0; i < done.length; i++) {
            done[i] += events.done[i];
        }
        return broken ? SimulatedClient.units(wire.session) : 0L;
    }

    /** Fast hands on ordinary lines; {@code docs/checks/crystalaura.md} has the edges of what a hand may do. */
    private void play(int fight, Random r, int protocol, int ticks, ConnectionEvents sink) {
        double fps = 30D + r.nextInt(211);
        double oneWay = 4D + r.nextInt(70);
        double jitter = r.nextDouble() * 4D;
        if (fight == 0) {
            CrystalSimulation.Config c = new CrystalSimulation.Config();
            c.seed = r.nextLong();
            c.protocol = protocol;
            c.ticks = ticks;
            c.fps = fps;
            c.oneWay = oneWay;
            c.jitter = jitter;
            c.hand = CrystalSimulation.Hand.values()[r.nextInt(5)];
            c.offhand = r.nextInt(3) == 0;
            c.cps = 7D + r.nextInt(8);
            c.spread = 6D + r.nextInt(16);
            c.swing = r.nextInt(3) == 0 ? 20D + r.nextInt(60) : 0D;
            c.aura = module ? CrystalSimulation.Aura.FULL : CrystalSimulation.Aura.NONE;
            new CrystalSimulation(c, sink).run();
        } else if (fight == 1) {
            AnchorSimulation.Config c = new AnchorSimulation.Config();
            c.seed = r.nextLong();
            c.protocol = protocol;
            c.ticks = ticks;
            c.fps = fps;
            c.oneWay = oneWay;
            c.jitter = jitter;
            c.gap = 65D + r.nextInt(80);
            c.delayMin = module ? 0 : -1;
            c.delayMax = c.delayMin;
            new AnchorSimulation(c, sink).run();
        } else if (fight == 2) {
            TotemSimulation.Config c = new TotemSimulation.Config();
            c.seed = r.nextLong();
            c.protocol = protocol;
            c.ticks = 2 * ticks;
            c.fps = fps;
            c.oneWay = oneWay;
            c.jitter = jitter;
            c.hand = r.nextBoolean() ? TotemSimulation.Hand.REACT : TotemSimulation.Hand.SCREEN;
            c.reaction = 170D + r.nextInt(120);
            c.hotbar = r.nextInt(3) == 0;
            c.delayMin = module ? 0 : -1;
            c.delayMax = c.delayMin;
            new TotemSimulation(c, sink).run();
        } else {
            SwapSimulation.Config c = new SwapSimulation.Config();
            c.seed = r.nextLong();
            c.protocol = protocol;
            c.ticks = 2 * ticks;
            c.fps = fps;
            c.oneWay = oneWay;
            c.jitter = jitter;
            c.weapon = 3;
            c.back = 30D + r.nextInt(120);
            c.wheelBack = r.nextBoolean() ? 8D : 0D;
            c.macroMin = module ? 1 : -1;
            c.macroMax = c.macroMin;
            new SwapSimulation(c, sink).run();
        }
    }
}
