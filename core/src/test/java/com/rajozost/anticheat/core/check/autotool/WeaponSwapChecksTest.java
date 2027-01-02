package com.rajozost.anticheat.core.check.autotool;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.sim.SwapSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AutoToolC and D, and PacketOrderC on a modern server, on {@link SwapSimulation}: weapons taken out for one hit, and items
 * for one right click.
 */
class WeaponSwapChecksTest {

    private static final int[] VERSIONS = {Protocols.V1_9, Protocols.V1_20, Protocols.V1_21, Protocols.V1_21_11};

    private final List<Violation> raised = new ArrayList<>();
    private long judged;

    /** Fights of 5 minutes; returns in how many of them {@code check} was confirmed. */
    private int fights(int runs, String check, Consumer<SwapSimulation.Config> tweak) {
        int caught = 0;
        for (int seed = 0; seed < runs; seed++) {
            SwapSimulation.Config c = new SwapSimulation.Config();
            c.seed = seed;
            c.ticks = 6000;
            c.fps = new double[]{30D, 60D, 144D, 240D}[seed % 4];
            c.jitter = seed % 3 * 2D;
            c.protocol = VERSIONS[seed / 4 % 4];
            tweak.accept(c);
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
            boolean[] confirmed = new boolean[1];
            WeaponSwapChecks checks = new WeaponSwapChecks(CheckConfig::defaults, v -> {
                raised.add(v);
                confirmed[0] |= v.confirmed && v.check.id().equals(check);
            });
            ctx.addListeners(checks);
            ctx.addListeners(new PacketOrderChecks(CheckConfig::defaults, v -> {
                raised.add(v);
                confirmed[0] |= v.confirmed && v.check.id().equals(check);
            }));
            new SwapSimulation(c, ctx).run();
            judged += c.uses ? checks.judgedUses() : checks.judged();
            caught += confirmed[0] ? 1 : 0;
        }
        return caught;
    }

    private int macro(int runs, int ticks, Consumer<SwapSimulation.Config> tweak) {
        return macro(runs, ticks, "AutoToolC", tweak);
    }

    private int macro(int runs, int ticks, String check, Consumer<SwapSimulation.Config> tweak) {
        return fights(runs, ticks == 0 ? "PacketOrderC" : check, c -> {
            c.macroMin = c.macroMax = ticks;
            tweak.accept(c);
        });
    }

    /** Rockets, wind charges or pearls, by the key or the wheel. */
    private int items(int runs, int ticks, Consumer<SwapSimulation.Config> tweak) {
        return macro(runs, ticks, "AutoToolD", c -> {
            c.uses = true;
            c.onBlocks = c.seed % 3 == 0;
            tweak.accept(c);
        });
    }

    /** Slot keys and wheels at every pace, as even as the steadiest hand (6 ms). */
    @Test
    void steadyHandsNeverFlag() {
        for (double back : new double[]{10D, 25D, 40D, 50D, 75D, 100D, 150D, 200D}) {
            fights(16, "", c -> {
                c.weapon = 1 + (int) (c.seed % 4);
                c.lead = c.seed % 3 * 10D;
                c.leadSpread = 6D;
                c.back = back;
                c.backSpread = 6D;
                c.swordHits = 0.2D;
            });
            fights(16, "", c -> {
                c.weapon = 1 + (int) (c.seed % 4);
                c.lead = 5D + c.seed % 3 * 10D;
                c.leadSpread = 6D;
                c.back = back;
                c.backSpread = 6D;
                c.wheelBack = 6D + c.seed % 2 * 6D;
                c.wheelTo = c.seed % 5 < 2 ? 6D : 0D;
            });
        }
        assertEquals(new ArrayList<Violation>(), raised);
        assertTrue(judged > 40_000L, "judged " + judged);
    }

    private static void anyHand(SwapSimulation.Config c) {
        Random r = new Random(c.seed * 31L + 7L);
        c.fps = 15D + r.nextInt(300);
        c.jitter = r.nextDouble() * (r.nextInt(3) == 0 ? 25D : 5D);
        c.hitches = r.nextInt(3) == 0 ? r.nextDouble() : 0.05D;
        c.sword = r.nextInt(9);
        c.weapon = (c.sword + 1 + r.nextInt(8)) % 9;
        c.first = r.nextInt(4) == 0 ? (c.weapon + 1) % 9 : -1;
        c.first = c.first == c.sword ? -1 : c.first;
        c.pause = 250D + r.nextInt(500);
        c.swordHits = r.nextDouble() * 0.8D;
        c.lead = r.nextInt(100) - 20;
        c.leadSpread = 6D + r.nextInt(20);
        c.back = 5D + r.nextInt(240);
        c.backSpread = 6D + r.nextInt(12);
        c.wheelTo = r.nextBoolean() ? 6D + r.nextInt(10) : 0D;
        c.wheelBack = r.nextBoolean() ? 6D + r.nextInt(10) : 0D;
        c.onAttackButton = r.nextInt(5) == 0;
        c.heldKey = r.nextInt(5) == 0 ? 30D + r.nextInt(60) : 0D;
        c.misses = r.nextDouble() * 0.4D;
        c.still = r.nextInt(3) == 0;
    }

    /** Hands drawn at random: slots, stun slams, a held sword key, the weapon on the attack button, bad connections. */
    @Test
    void anyHandNeverFlags() {
        fights(600, "", WeaponSwapChecksTest::anyHand);
        assertEquals(new ArrayList<Violation>(), raised);
        assertTrue(judged > 100_000L, "judged " + judged);
    }

    /** 1.21.9+: the weapon's slot on the attack button and the sword's key held down put it away 2 ticks later, always. */
    @Test
    void theWeaponOnTheAttackButtonIsNoMacro() {
        fights(16, "", c -> {
            c.protocol = Protocols.V1_21_11;
            c.onAttackButton = true;
            c.heldKey = 33D;
            c.weapon = 1 + (int) (c.seed % 8);
            c.ticks = 24_000;
        });
        assertEquals(new ArrayList<Violation>(), raised);
        assertTrue(judged > 15_000L, "judged " + judged);
    }

    /** A plugin that gives the sword's slot back after each hit is not the player's hand. */
    @Test
    void theServersOwnSlotIsNotJudged() {
        fights(16, "", c -> {
            c.serverSlot = true;
            c.back = 400D;
            c.jitter = 0.1D;
        });
        assertEquals(new ArrayList<Violation>(), raised);
    }

    /** The same number of ticks after every hit; in the next tick, where a wheel cannot be every time. */
    @Test
    void macrosAreCaught() {
        for (int ticks = 3; ticks <= 5; ticks++) {
            // A slow frame can put the clock of a client that leaves out ticks off by one.
            int caught = macro(16, ticks, c -> c.ticks = 9000);
            assertTrue(caught >= 15, ticks + " ticks: " + caught);
        }
        assertEquals(16, macro(16, 1, c -> c.weapon = 3));
        assertEquals(16, macro(16, 1, c -> {
            c.weapon = 8 - (int) (c.seed % 3);
            c.sword = 3;
        }));
        // To the slot beside it, every hit with the weapon.
        assertTrue(macro(16, 1, c -> {
            c.swordHits = 0D;
            c.ticks = 9000;
        }) >= 15);
        // 2 ticks, the sword hitting in between.
        assertTrue(macro(16, 2, c -> {
            c.swordHits = 0.6D;
            c.ticks = 18_000;
        }) >= 15);
    }

    @Test
    void stunSlamMacrosAreCaught() {
        for (int ticks : new int[]{2, 3, 4}) {
            int caught = macro(16, ticks, c -> {
                c.first = 2;
                c.ticks = 12_000;
            });
            assertTrue(caught >= 15, ticks + " ticks: " + caught);
        }
    }

    /** All in the tick of the hit is PacketOrderC's: the weapon out, its hit and back, and an axe and a mace. */
    @Test
    void sameTickMacrosAreCaughtByPacketOrder() {
        assertEquals(16, macro(16, 0, c -> c.ticks = 1200));
        assertEquals(16, macro(16, 0, c -> {
            c.first = 2;
            c.ticks = 1200;
        }));
    }

    private static void spear(SwapSimulation.Config c) {
        c.protocol = Protocols.V1_21_11;
        c.spear = true;
        c.stabSwings = c.seed % 2 == 0;
    }

    /** A spear stabs whatever it aims at, and so sends its slot with every click. */
    @Test
    void spearsAreWeapons() {
        fights(200, "", c -> {
            anyHand(c);
            spear(c);
        });
        assertEquals(new ArrayList<Violation>(), raised);
        assertTrue(judged > 20_000L, "judged " + judged);
        assertEquals(16, macro(16, 1, c -> {
            spear(c);
            c.weapon = 3 + (int) (c.seed % 4);
        }));
        assertTrue(macro(16, 4, c -> {
            spear(c);
            c.ticks = 9000;
        }) >= 15);
        assertEquals(16, macro(16, 0, c -> {
            spear(c);
            c.ticks = 1200;
        }));
    }

    /** Items for a right click, by the same steady and random hands. */
    @Test
    void handsWithItemsNeverFlag() {
        for (double back : new double[]{10D, 25D, 40D, 50D, 75D, 100D, 150D, 200D}) {
            items(24, -1, c -> {
                c.weapon = 1 + (int) (c.seed % 4);
                c.lead = c.seed % 3 * 10D;
                c.leadSpread = 6D;
                c.back = back;
                c.backSpread = 6D;
                c.swordHits = 0.2D;
                c.wheelBack = c.seed / 4 % 3 * 6D;
                c.wheelTo = c.seed % 5 < 2 ? 6D : 0D;
            });
        }
        items(400, -1, WeaponSwapChecksTest::anyHand);
        assertEquals(new ArrayList<Violation>(), raised);
        assertTrue(judged > 60_000L, "judged " + judged);
    }

    @Test
    void itemMacrosAreCaught() {
        // In the next tick, as most modules do.
        assertEquals(16, items(16, 1, c -> c.weapon = 3 + (int) (c.seed % 4)));
        for (int ticks = 3; ticks <= 5; ticks++) {
            int caught = items(16, ticks, c -> c.ticks = 9000);
            assertTrue(caught >= 15, ticks + " ticks: " + caught);
        }
        assertEquals(16, items(16, 0, c -> c.ticks = 1200));
    }
}
