package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwordBlocking;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KillAuraE, KillAuraJ and KillAuraA's open dig for 1.9+ clients that fight, eat, draw bows, block and dig through
 * ViaVersion: attacks and right clicks fall between the uses as {@code Minecraft.handleKeybinds} puts them, idle ticks
 * send nothing, and the server's flag byte starts and stops uses.
 */
class ModernUseAttackTest {

    private static final int[] RELEASES = {Protocols.V1_9, 340, 404, 498, 754, Protocols.V1_18, 763, Protocols.V1_21,
        Protocols.V1_21_2, Protocols.V1_21_4, Protocols.V1_21_5, Protocols.V1_21_11, Protocols.V26_1};
    private static final int VIA = SwordBlocking.SHIELD_PATCH | SwordBlocking.SWORD_ITEM;
    private static final int TICKS = 6000;

    private static final class Outcome {
        final Map<CheckType, Integer> flags = new EnumMap<>(CheckType.class);
        final List<String> details = new ArrayList<>();
        ModernMovementSimulation sim;
        KillAuraChecks aura;

        int flags(CheckType type) {
            return flags.getOrDefault(type, 0);
        }
    }

    private static Outcome run(int protocol, long seed, Cheat cheat, boolean tickEnd, int swordBlocks, int known) {
        CheckConfig cfg = CheckConfig.defaults();
        Outcome out = new Outcome();
        out.aura = new KillAuraChecks(() -> cfg, v -> {
            out.flags.merge(v.check, 1, Integer::sum);
            if ((v.check == CheckType.KILLAURA_A || v.check == CheckType.KILLAURA_E
                    || v.check == CheckType.KILLAURA_J) && out.details.size() < 4) {
                out.details.add(v.check + " " + v.detail);
            }
        }, new CameraWatch(), known);
        PlayerContext ctx = new PlayerContext(new UUID(protocol, seed), "sim");
        ctx.addListeners(out.aura);
        out.sim = new ModernMovementSimulation(protocol, seed, TICKS, cheat, tickEnd, ctx);
        out.sim.itemUse = true;
        out.sim.clicks = true;
        out.sim.screens = true;
        out.sim.swordBlocks = swordBlocks;
        out.sim.run();
        return out;
    }

    @Test
    void legitFightersOfEveryReleaseFailNothing() {
        List<String> failures = new ArrayList<>();
        long judged = 0;
        long interacts = 0;
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[] {false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                for (int sword : new int[] {VIA, SwordBlocking.SWORD_ITEM}) {
                    // Also with ViaVersion on the proxy: its settings are not known here.
                    for (int known : new int[] {sword, 0}) {
                        for (long seed = 1; seed <= 4; seed++) {
                            Outcome o = run(protocol, seed, Cheat.NONE, tickEnd, sword, known);
                            judged += o.aura.judged(CheckType.KILLAURA_E);
                            interacts += o.aura.judged(CheckType.KILLAURA_J);
                            if (o.flags(CheckType.KILLAURA_A) + o.flags(CheckType.KILLAURA_E)
                                    + o.flags(CheckType.KILLAURA_J) > 0) {
                                failures.add(protocol + (tickEnd ? "+end" : "") + " via " + sword + "/" + known
                                        + " seed " + seed + " " + o.flags + " " + o.details);
                            }
                            assertTrue(o.sim.attacks > 100 && o.sim.uses > 100 && o.sim.digs > 100
                                    && o.sim.interacts > 30, "attacks " + o.sim.attacks + " uses " + o.sim.uses
                                    + " digs " + o.sim.digs + " right clicks " + o.sim.interacts);
                        }
                    }
                }
            }
        }
        assertTrue(failures.isEmpty(), failures.size() + " runs:\n" + String.join("\n", failures));
        assertTrue(judged > 50_000 && interacts > 5_000, "judged " + judged + " attacks, " + interacts + " clicks");
    }

    private static void caught(Cheat cheat, CheckType type, double share) {
        List<String> missed = new ArrayList<>();
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[] {false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                // Two runs: how many hits of one run come while a server packet hides the use varies (0.40-0.83).
                int flags = 0;
                int cheated = 0;
                for (long seed = 7; seed <= 8; seed++) {
                    Outcome o = run(protocol, seed, cheat, tickEnd, VIA, VIA);
                    flags += o.flags(type);
                    cheated += o.sim.cheatTicks;
                }
                assertTrue(cheated > 40, protocol + " cheated " + cheated);
                if (flags < share * cheated) {
                    missed.add(protocol + (tickEnd ? "+end" : "") + ": " + flags + " of " + cheated);
                }
            }
        }
        assertTrue(missed.isEmpty(), type + " on " + cheat + ": " + missed);
    }

    @Test
    void attacksWhileUsingAreKillAuraE() {
        caught(Cheat.HIT_USING, CheckType.KILLAURA_E, 0.4D);
    }

    @Test
    void attacksInTheTickOfAReleaseAreKillAuraE() {
        caught(Cheat.HIT_RELEASING, CheckType.KILLAURA_E, 0.4D);
    }

    @Test
    void attacksInTheMiddleOfADigAreKillAuraA() {
        caught(Cheat.HIT_DIGGING, CheckType.KILLAURA_A, 0.3D);
    }

    /** Auras' "interact" AutoBlock: a right click without its pair, or with a hit point off every box. */
    @Test
    void madeUpRightClicksAreKillAuraJ() {
        for (int protocol : RELEASES) {
            // From 26.1 one packet carries both, and ViaVersion splits it: the pair proves nothing there.
            assertEquals(protocol < Protocols.V26_1 ? 1 : 0, rightClick(protocol, false, 0F, 0F, 0F, true), "alone");
            assertEquals(protocol < Protocols.V26_1 ? 1 : 0, rightClick(protocol, true, 0.3F, 1F, 0F, false), "half");
            assertEquals(1, rightClick(protocol, true, 0F, 0F, 0F, true) + rightClick(protocol, true, 0F, 1F, 0F, true),
                    "the bottom face is one, the middle none");
            assertEquals(0, rightClick(protocol, true, 0.3F, 1F, 0F, true), "vanilla");
        }
    }

    private static int rightClick(int protocol, boolean at, float x, float y, float z, boolean interact) {
        int[] flags = new int[1];
        PlayerContext ctx = new PlayerContext(new UUID(protocol, 1), "t");
        ctx.addListeners(new KillAuraChecks(CheckConfig::defaults,
                v -> flags[0] += v.check == CheckType.KILLAURA_J ? 1 : 0));
        ctx.clientVersion(0, protocol);
        ctx.serverSpawnPlayer(1, 2, 3 * 32, 64 * 32, 0);
        ctx.clientFlying(50_000_000L, true, 0, 64, 0, true, 0F, 0F, true);
        if (at) {
            ctx.clientInteractEntity(90_000_000L, 2, true, x, y, z);
        }
        if (interact) {
            ctx.clientInteractEntity(90_000_000L, 2, false, Float.NaN, Float.NaN, Float.NaN);
        }
        ctx.clientFlying(100_000_000L, true, 0.2, 64, 0, false, 0F, 0F, true);
        return flags[0];
    }

    @Test
    void hitPointsOfEveryPoseAreVanilla() {
        int[] protocols = {Protocols.V1_9, 754, Protocols.V1_21_5, Protocols.V1_21_11};
        for (int protocol : protocols) {
            assertFalse(InteractVector.madeUp(protocol, 0.3F, 1.2F, 0.1F, false), "a side");
            assertFalse(InteractVector.madeUp(protocol, 0.1F, 1.8F, -0.2F, false), "the top");
            assertFalse(InteractVector.madeUp(protocol, 0.1F, 0.0F, -0.2F, false), "the bottom");
            assertFalse(InteractVector.madeUp(protocol, 0.1F, 1.5F, -0.2F, false), "a crouching player's top");
            assertFalse(InteractVector.madeUp(protocol, 0.1F, 0.6F, -0.2F, false), "a swimming player's top");
            assertFalse(InteractVector.madeUp(protocol, 0.4F, 1.2F, 0.1F, false), "a grown box: HitboxD");
            assertFalse(InteractVector.madeUp(protocol, 0.1F, 1.2F, 0.1F, true), "the eye inside the box");
            assertTrue(InteractVector.madeUp(protocol, 0.1F, 1.2F, 0.1F, false), "inside the box");
            assertTrue(InteractVector.madeUp(protocol, 0F, 0.9F, 0F, false), "its middle");
            assertTrue(InteractVector.madeUp(protocol, 120.5F, 64F, -33F, false), "a world position");
            assertTrue(InteractVector.madeUp(protocol, Float.NaN, 1F, 0F, true), "no number");
        }
        assertFalse(InteractVector.madeUp(Protocols.V1_21_11, 0.1F, 1.6F, 0.1F, false), "a crouching player's top, grown");
        assertEquals(InteractVector.madeUp(0.3F, 1.2F, 0.1F, false),
                InteractVector.madeUp(Protocols.V1_8, 0.3F, 1.2F, 0.1F, false), "1.8's box is 0.1 larger");
    }
}
