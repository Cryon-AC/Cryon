package com.rajozost.anticheat.core.version;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ProtocolsTest {

    @Test
    void namesEveryRelease() {
        assertEquals("1.7.6-1.7.10", Protocols.name(5));
        assertEquals("1.8.x", Protocols.name(47));
        assertEquals("1.12.2", Protocols.name(340));
        assertEquals("1.16.4-1.16.5", Protocols.name(754));
        assertEquals("1.21.4", Protocols.name(769));
        assertEquals("26.4.1", Protocols.name(779));
        assertEquals("protocol 9999", Protocols.name(9999));
        assertEquals("an unknown version", Protocols.name(Protocols.UNKNOWN));
    }

    @Test
    void everyListedNumberIsFoundInOrder() {
        int previous = -1;
        for (int p = 0; p < 1000; p++) {
            if (Protocols.known(p)) {
                assertTrue(p > previous);
                previous = p;
                assertFalse(Protocols.name(p).startsWith("protocol "), "" + p);
            }
        }
        assertEquals(779, previous);
    }

    @Test
    void families() {
        assertTrue(Protocols.legacy(4));
        assertTrue(Protocols.legacy(5));
        assertFalse(Protocols.legacy(47));
        assertFalse(Protocols.newerThan18(47));
        assertTrue(Protocols.newerThan18(Protocols.V1_9));
        assertTrue(Protocols.newerThan18(100_000));
        assertFalse(Protocols.newerThan18(Protocols.UNKNOWN));
    }

    /** Boundaries read from the decompiled vanilla clients (docs/CLIENT-1.9.md); 1.8 and 1.7 keep their facts. */
    @Test
    void clientFactsChangeAtTheReleasesThatChangedThem() {
        assertEquals((double) 0.1F, Protocols.pickBorder(47));
        assertEquals((double) 0.1F, Protocols.pickBorder(5));
        assertEquals(0.0D, Protocols.pickBorder(107));
        assertEquals((double) (1.62F - 0.08F), Protocols.sneakEyeHeight(47));
        assertEquals((double) (1.62F - 0.08F), Protocols.sneakEyeHeight(404));
        assertEquals((double) 1.27F, Protocols.sneakEyeHeight(477));
        assertFalse(Protocols.swims(340));
        assertTrue(Protocols.swims(393));
        assertFalse(Protocols.flyingShiftStands(404));
        assertTrue(Protocols.flyingShiftStands(477));
        assertTrue(Protocols.picksWithHeadYaw(47));
        assertTrue(Protocols.picksWithHeadYaw(210));
        assertFalse(Protocols.picksWithHeadYaw(315));
        assertEquals(0, Protocols.lookFormula(340));
        assertEquals(1, Protocols.lookFormula(393));
        assertEquals(1, Protocols.lookFormula(773));
        assertEquals(2, Protocols.lookFormula(774));
        assertEquals(2, Protocols.lookFormula(777));
        assertEquals(3, Protocols.lookFormula(778));
        assertEquals(0.03D, Protocols.movementThreshold(47));
        assertEquals(0.03D, Protocols.movementThreshold(757));
        assertEquals(2.0E-4D, Protocols.movementThreshold(758));
        assertFalse(Protocols.skipsTicks(47, false));
        assertFalse(Protocols.skipsTicks(5, false));
        assertTrue(Protocols.skipsTicks(107, true));
        assertTrue(Protocols.skipsTicks(767, true));
        assertFalse(Protocols.skipsTicks(768, true));
        assertTrue(Protocols.skipsTicks(768, false));
        assertFalse(Protocols.skipsTicks(Protocols.UNKNOWN, false));
    }

    @Test
    void packetFactsChangeAtTheReleasesThatChangedThem() {
        assertTrue(Protocols.windowClicksInTick(47));
        assertTrue(Protocols.windowClicksInTick(340));
        assertFalse(Protocols.windowClicksInTick(393));
        assertTrue(Protocols.clickCarriesCounter(754));
        assertFalse(Protocols.clickCarriesCounter(755));
        assertFalse(Protocols.translatorAnswersClicks(765));
        assertTrue(Protocols.translatorAnswersClicks(766));
        assertTrue(Protocols.translatorAnswersClicks(769));
        assertFalse(Protocols.translatorAnswersClicks(770));
        assertTrue(Protocols.readsAcceptedTransactions(5));
        assertTrue(Protocols.readsAcceptedTransactions(754));
        assertFalse(Protocols.readsAcceptedTransactions(755));
        assertTrue(Protocols.itemUseStopsSprint(404));
        assertFalse(Protocols.itemUseStopsSprint(477));
        assertFalse(Protocols.swingDroppedInWindow(578));
        assertTrue(Protocols.swingDroppedInWindow(735));
        assertFalse(Protocols.ridingTeleportConfirmedByTranslator(767));
        assertTrue(Protocols.ridingTeleportConfirmedByTranslator(768));
    }

    @Test
    void teleportRotationPerRelease() {
        // 1.7.10 echoes the S08; 1.8.9 % 360; 1.9-1.19.2 clamp then % 360; 1.19.3-1.21.1 as sent; 1.21.2+ % 360 then clamp.
        assertEquals(450.0F, Protocols.teleportYaw(5, 450.0F), 0.0F);
        assertEquals(95.0F, Protocols.teleportPitch(5, 95.0F), 0.0F);
        assertEquals(90.0F, Protocols.teleportYaw(47, 450.0F), 0.0F);
        assertEquals(95.0F, Protocols.teleportPitch(47, 95.0F), 0.0F);
        assertEquals(40.0F, Protocols.teleportPitch(47, 400.0F), 0.0F);
        assertEquals(90.0F, Protocols.teleportYaw(340, 450.0F), 0.0F);
        assertEquals(90.0F, Protocols.teleportPitch(340, 95.0F), 0.0F);
        assertEquals(90.0F, Protocols.teleportPitch(340, 400.0F), 0.0F);
        assertEquals(-90.0F, Protocols.teleportYaw(760, -450.0F), 0.0F);
        assertEquals(450.0F, Protocols.teleportYaw(761, 450.0F), 0.0F);
        assertEquals(95.0F, Protocols.teleportPitch(761, 95.0F), 0.0F);
        assertEquals(400.0F, Protocols.teleportPitch(767, 400.0F), 0.0F);
        assertEquals(450.0F, Protocols.teleportYaw(768, 450.0F), 0.0F);
        assertEquals(90.0F, Protocols.teleportPitch(768, 95.0F), 0.0F);
        assertEquals(40.0F, Protocols.teleportPitch(768, 400.0F), 0.0F);
        assertEquals(-90.0F, Protocols.teleportPitch(779, -100.0F), 0.0F);
    }

    /** ViaVersion's serverbound enums: PLAYER_INPUT moved with the packets added before it. */
    @Test
    void playerInputIdPerRelease() {
        assertEquals(-1, Protocols.playerInputPacketId(47));
        assertEquals(-1, Protocols.playerInputPacketId(5));
        assertEquals(-1, Protocols.playerInputPacketId(767));
        assertEquals(0x28, Protocols.playerInputPacketId(768));
        assertEquals(0x29, Protocols.playerInputPacketId(769));
        assertEquals(0x29, Protocols.playerInputPacketId(770));
        for (int p = 771; p <= 774; p++) {
            assertEquals(0x2A, Protocols.playerInputPacketId(p), "protocol " + p);
        }
        for (int p = 775; p <= 779; p++) {
            assertEquals(0x2B, Protocols.playerInputPacketId(p), "protocol " + p);
        }
        assertEquals(-1, Protocols.playerInputPacketId(780));
        assertEquals(-1, Protocols.playerInputPacketId(Protocols.UNKNOWN));
    }

    @Test
    void theWorldOfAnOlderClientHas256Blocks() {
        assertTrue(Protocols.seesHeight(Protocols.V1_17, -64) && Protocols.seesHeight(Protocols.V1_17, 319));
        assertTrue(Protocols.seesHeight(Protocols.V1_16_4, 1) && Protocols.seesHeight(Protocols.V1_16_4, 255));
        assertFalse(Protocols.seesHeight(Protocols.V1_16_4, 0) || Protocols.seesHeight(Protocols.V1_16_4, 256));
    }

    /** ViaVersion's {@code ServerboundPackets1_14} to {@code 1_20_5}. */
    @Test
    void sneakIdPerRelease() {
        int[][] ids = {{47, -1}, {404, -1}, {477, 0x1B}, {498, 0x1B}, {578, 0x1B}, {735, 0x1C}, {736, 0x1C}, {751, 0x1C}, {754, 0x1C}, {755, 0x1B}, {756, 0x1B}, {758, 0x1B}, {759, 0x1D}, {760, 0x1E}, {761, 0x1D}, {762, 0x1E}, {763, 0x1E}, {764, 0x21},
                {765, 0x22}, {766, 0x25}, {767, 0x25}, {768, -1}, {Protocols.UNKNOWN, -1}};
        for (int[] release : ids) {
            assertEquals(release[1], Protocols.sneakPacketId(release[0]), "protocol " + release[0]);
        }
    }

    /** As above, CLIENT_TICK_END. */
    @Test
    void tickEndIdPerRelease() {
        assertEquals(-1, Protocols.tickEndPacketId(47));
        assertEquals(-1, Protocols.tickEndPacketId(767));
        for (int p = 768; p <= 770; p++) {
            assertEquals(0x0B, Protocols.tickEndPacketId(p), "protocol " + p);
        }
        for (int p = 771; p <= 774; p++) {
            assertEquals(0x0C, Protocols.tickEndPacketId(p), "protocol " + p);
        }
        for (int p = 775; p <= 779; p++) {
            assertEquals(0x0D, Protocols.tickEndPacketId(p), "protocol " + p);
        }
        assertEquals(-1, Protocols.tickEndPacketId(780));
        assertEquals(-1, Protocols.tickEndPacketId(Protocols.UNKNOWN));
    }
}
