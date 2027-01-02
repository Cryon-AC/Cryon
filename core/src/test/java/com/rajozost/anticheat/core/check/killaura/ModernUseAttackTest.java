package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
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
 * AutoBlockC, AutoBlockD and KillAuraA's open dig for 1.9+ clients that fight, eat, draw bows, block and dig through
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
        return run(0, protocol, seed, cheat, tickEnd, swordBlocks, known);
    }

    private static Outcome run(int server, int protocol, long seed, Cheat cheat, boolean tickEnd, int swordBlocks,
                               int known) {
        return run(server, protocol, seed, cheat, tickEnd, swordBlocks, known, false);
    }

    private static Outcome run(int server, int protocol, long seed, Cheat cheat, boolean tickEnd, int swordBlocks,
                               int known, boolean guards) {
        CheckConfig cfg = CheckConfig.defaults();
        Outcome out = new Outcome();
        out.aura = new KillAuraChecks(() -> cfg, v -> {
            out.flags.merge(v.check, 1, Integer::sum);
            if ((v.check == CheckType.KILLAURA_A || v.check == CheckType.AUTOBLOCK_C
                    || v.check == CheckType.AUTOBLOCK_D) && out.details.size() < 4) {
                out.details.add(v.check + " " + v.detail);
            }
        }, new CameraWatch(), known);
        PlayerContext ctx = new PlayerContext(new UUID(protocol, seed), "sim");
        ctx.addListeners(out.aura);
        out.sim = new ModernMovementSimulation(protocol, seed, TICKS, cheat, tickEnd, ctx);
        out.sim.server = server;
        out.sim.itemUse = true;
        out.sim.guards = guards;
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
                            judged += o.aura.judged(CheckType.AUTOBLOCK_C);
                            interacts += o.aura.judged(CheckType.AUTOBLOCK_D);
                            if (o.flags(CheckType.KILLAURA_A) + o.flags(CheckType.AUTOBLOCK_C)
                                    + o.flags(CheckType.AUTOBLOCK_D) > 0) {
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
    void attacksWhileUsingAreAutoBlockC() {
        caught(Cheat.HIT_USING, CheckType.AUTOBLOCK_C, 0.4D);
    }

    /** No ViaVersion in between: the server's use byte, not the shared flags, starts and stops the client's use. */
    @Test
    void onAServerOfTheirOwnReleaseTheSameHolds() {
        ownRelease(false);
    }

    /** A shield in the other hand: sure from the server's byte on. */
    @Test
    void hitsFromBehindAShieldOnAModernServerAreAutoBlockC() {
        ownRelease(true);
    }

    private static void ownRelease(boolean guards) {
        long judged = 0;
        for (int protocol : new int[] {Protocols.V1_21, Protocols.V1_21_4, Protocols.V1_21_11, Protocols.V26_1}) {
            boolean tickEnd = Protocols.sendsTickEnd(protocol);
            int flags = 0;
            int cheated = 0;
            for (long seed = 1; seed <= 6; seed++) {
                Outcome legit = run(protocol, protocol, seed, Cheat.NONE, tickEnd, 0, 0, guards);
                assertEquals(0, legit.flags(CheckType.KILLAURA_A) + legit.flags(CheckType.AUTOBLOCK_C)
                        + legit.flags(CheckType.AUTOBLOCK_D), protocol + " seed " + seed + " " + legit.details);
                judged += legit.aura.judged(CheckType.AUTOBLOCK_C);
                Outcome cheat = run(protocol, protocol, seed, Cheat.HIT_USING, tickEnd, 0, 0, guards);
                flags += cheat.flags(CheckType.AUTOBLOCK_C);
                cheated += cheat.sim.cheatTicks;
            }
            System.out.printf("Hits while using on %d (shield %s): %d of %d%n", protocol, guards, flags, cheated);
            assertTrue(flags >= 0.4D * cheated, protocol + ": " + flags + " of " + cheated);
        }
        assertTrue(judged > 5_000, "judged " + judged);
    }

    @Test
    void attacksInTheTickOfAReleaseAreAutoBlockC() {
        caught(Cheat.HIT_RELEASING, CheckType.AUTOBLOCK_C, 0.4D);
    }

    @Test
    void attacksInTheMiddleOfADigAreKillAuraA() {
        caught(Cheat.HIT_DIGGING, CheckType.KILLAURA_A, 0.3D);
    }

    /** Auras' "interact" AutoBlock: a right click without its pair, or with a hit point off every box. */
    @Test
    void madeUpRightClicksAreAutoBlockD() {
        for (int protocol : RELEASES) {
            // From 26.1 one packet carries both, and ViaVersion splits it: the pair proves nothing there.
            assertEquals(protocol < Protocols.V26_1 ? 1 : 0, rightClick(protocol, false, 0F, 0F, 0F, true), "alone");
            assertEquals(protocol < Protocols.V26_1 ? 1 : 0, rightClick(protocol, true, 0.3F, 1F, 0F, false), "half");
            assertEquals(1, rightClick(protocol, true, 0F, 0F, 0F, true) + rightClick(protocol, true, 0F, 1F, 0F, true),
                    "the bottom face is one, the middle none");
            assertEquals(0, rightClick(protocol, true, 0.3F, 1F, 0F, true), "vanilla");
        }
    }

    /** A 1.20.5+ server's {@code scale} attribute: the hit point is on the box of that size, on no other. */
    @Test
    void aScaledPlayersHitPointsAreOnItsOwnBox() {
        for (int protocol : new int[]{Protocols.V1_21_5, Protocols.V1_21_11}) {
            assertEquals(0, clickOnScaled(protocol, 0.5, true, 0.15F, 0.7F, 0.1F), "a side of the half box");
            assertEquals(0, clickOnScaled(protocol, 0.5, true, 0.1F, 0.9F, 0.1F), "its top");
            assertEquals(0, clickOnScaled(protocol, 2.0, true, 0.6F, 2.5F, 0.1F), "a side of the double box");
            assertEquals(1, clickOnScaled(protocol, 2.0, true, 0.3F, 1.0F, 0.1F), "the usual side is inside it");
            assertEquals(1, clickOnScaled(protocol, 0.5, true, 0F, 0.4F, 0F), "the middle of the half box");
            assertEquals(1, clickOnScaled(protocol, 0.5, false, Float.NaN, 0.4F, 0F), "no number");
            assertEquals(0, clickOnScaled(protocol, 0.5, false, 0.3F, 1.0F, 0.1F), "the box before the attribute");
            assertEquals(0, clickOnScaled(protocol, 0.5, false, 0.15F, 0.7F, 0.1F), "the box after it");
        }
    }

    /** One right click at the point on a player whose scale the client has ({@code processed}) or may not have yet. */
    private static int clickOnScaled(int protocol, double scale, boolean processed, float x, float y, float z) {
        int[] flags = new int[1];
        PlayerContext ctx = new PlayerContext(new UUID(protocol, 1), "t");
        ctx.serverVersion(0, protocol);
        ctx.addListeners(new KillAuraChecks(CheckConfig::defaults,
                v -> flags[0] += v.check == CheckType.AUTOBLOCK_D ? 1 : 0));
        ctx.clientVersion(0, protocol);
        ctx.serverEntitySpawn(1, 2, -1, 5, 64, 0);
        ctx.serverEntityAttribute(2, 2, ConnectionEvents.ATTRIBUTE_SCALE, scale);
        ctx.serverTransaction(3, 0, (short) -1, false);
        if (processed) {
            ctx.clientTransaction(40_000_000L, 0, (short) -1, true);
        }
        ctx.clientFlying(50_000_000L, true, 0, 64, 0, true, 0F, 0F, true);
        ctx.clientFlying(100_000_000L, true, 0.2, 64, 0, false, 0F, 0F, true);
        ctx.clientInteractEntity(140_000_000L, 2, true, x, y, z);
        ctx.clientInteractEntity(140_000_000L, 2, false, Float.NaN, Float.NaN, Float.NaN);
        ctx.clientFlying(150_000_000L, true, 0.4, 64, 0, false, 0F, 0F, true);
        return flags[0];
    }

    private static int rightClick(int protocol, boolean at, float x, float y, float z, boolean interact) {
        int[] flags = new int[1];
        PlayerContext ctx = new PlayerContext(new UUID(protocol, 1), "t");
        ctx.addListeners(new KillAuraChecks(CheckConfig::defaults,
                v -> flags[0] += v.check == CheckType.AUTOBLOCK_D ? 1 : 0));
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
            assertFalse(InteractVector.madeUp(protocol, 0.3F, 1.2F, 0.1F, 0.0D, false), "a side");
            assertFalse(InteractVector.madeUp(protocol, 0.1F, 1.8F, -0.2F, 0.0D, false), "the top");
            assertFalse(InteractVector.madeUp(protocol, 0.1F, 0.0F, -0.2F, 0.0D, false), "the bottom");
            assertFalse(InteractVector.madeUp(protocol, 0.1F, 1.5F, -0.2F, 0.0D, false), "a crouching player's top");
            assertFalse(InteractVector.madeUp(protocol, 0.1F, 0.6F, -0.2F, 0.0D, false), "a swimming player's top");
            assertFalse(InteractVector.madeUp(protocol, 0.4F, 1.2F, 0.1F, 0.0D, false), "a grown box: HitboxD");
            assertFalse(InteractVector.madeUp(protocol, 0.1F, 1.2F, 0.1F, 0.0D, true), "the eye inside the box");
            assertTrue(InteractVector.madeUp(protocol, 0.1F, 1.2F, 0.1F, 0.0D, false), "inside the box");
            assertTrue(InteractVector.madeUp(protocol, 0F, 0.9F, 0F, 0.0D, false), "its middle");
            assertTrue(InteractVector.madeUp(protocol, 120.5F, 64F, -33F, 0.0D, false), "a world position");
            assertTrue(InteractVector.madeUp(protocol, Float.NaN, 1F, 0F, 0.0D, true), "no number");
        }
        assertFalse(InteractVector.madeUp(Protocols.V1_21_11, 0.1F, 1.6F, 0.1F, 0.0D, false), "a crouching player's top, grown");
        assertTrue(InteractVector.madeUp(Protocols.V1_8, 0.3F, 1.2F, 0.1F, 0.0D, false), "1.8's box is 0.1 larger");
    }

    /** A modern server tells pose and scale: the point lies on the surface of exactly that box. */
    @Test
    void hitPointsFollowTheTargetsPoseAndScale() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.clientVersion(0, Protocols.V1_21_5);
        ctx.serverEntitySpawn(1, 2, -1, 3D, 64D, 0D);
        TrackedPlayer target = ctx.entities().get(2);
        assertFalse(madeUp(target, 0.3F, 1.2F, 0.1F), "the standing box before any pose");

        ctx.serverEntityAttribute(2, 2, ConnectionEvents.ATTRIBUTE_SCALE, 2.0D / 3.0D);
        assertFalse(madeUp(target, -0.2F, 0.75F, -0.19F), "either box until the client has the packet");
        answer(ctx, 1);
        assertFalse(madeUp(target, -0.2F, 0.75F, -0.19F), "its side");
        assertFalse(madeUp(target, 0.1F, 1.2F, -0.19F), "its top");
        assertTrue(madeUp(target, 0.1F, 0.6F, -0.1F), "its middle");
        assertFalse(madeUp(target, 0.3F, 1.0F, 0.1F), "outside: HitboxD");

        ctx.serverEntityAttribute(3, 2, ConnectionEvents.ATTRIBUTE_SCALE, 2.0D);
        answer(ctx, 2);
        assertFalse(madeUp(target, 0.6F, 3.4F, 0.1F), "a large player's side");
        assertTrue(madeUp(target, 0.3F, 1.2F, 0.1F), "the unscaled side is inside");
        ctx.serverEntityPose(4, 2, ConnectionEvents.POSE_DYING);
        answer(ctx, 3);
        assertFalse(madeUp(target, 0.1F, 0.15F, 0F), "a dying one's box has one size");
        assertTrue(madeUp(target, 0F, 0.1F, 0F), "its middle");
        assertTrue(madeUp(target, 120.5F, 64F, -33F), "a world position");
        assertTrue(madeUp(target, Float.NaN, 1F, 0F), "no number");
    }

    private static boolean madeUp(TrackedPlayer target, float x, float y, float z) {
        return InteractVector.madeUp(Protocols.V1_21_5, target, x, y, z, 0.0D, false);
    }

    private static void answer(PlayerContext ctx, int id) {
        ctx.serverTransaction(10L * id, 0, (short) -id, false);
        ctx.clientTransaction(10L * id + 1, 0, (short) -id, true);
        ctx.clientFlying(10L * id + 2, true, 0, 64, 0, true, id, 0F, true);
    }
}
