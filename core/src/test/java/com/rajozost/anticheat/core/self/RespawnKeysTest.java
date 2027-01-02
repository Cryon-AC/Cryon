package com.rajozost.anticheat.core.self;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Sneak and sprint as last sent, across a world change: a 1.16+ client carries them into the new player entity. */
class RespawnKeysTest {

    private static final int HELD = InputKeys.FORWARD | InputKeys.SHIFT;

    private static PlayerContext throughWorldChange(int protocol) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
        ctx.clientVersion(0L, protocol);
        ctx.serverJoinGame(0L, 1);
        ctx.serverTransaction(1L, 0, (short) -1, false);
        ctx.clientTransaction(2L, 0, (short) -1, true);
        ctx.clientFlying(3L, true, 0.5D, 64.0D, 0.5D, true, 0.0F, 0.0F, true);
        ctx.clientEntityAction(3L, ConnectionEvents.ACTION_START_SNEAKING);
        ctx.clientEntityAction(3L, ConnectionEvents.ACTION_START_SPRINTING);
        ctx.serverRespawn(4L);
        ctx.serverTransaction(5L, 0, (short) -2, false);
        ctx.clientTransaction(6L, 0, (short) -2, true);
        return ctx;
    }

    @Test
    void newEntityBefore116StartsWithNeither() {
        for (int protocol : new int[] {47, Protocols.V1_9, Protocols.V1_16 - 1}) {
            PlayerContext ctx = throughWorldChange(protocol);
            assertEquals(false, ctx.self().sneaking(), "" + protocol);
            assertEquals(false, ctx.self().sprinting(), "" + protocol);
        }
    }

    /** The new entity ticked before the client answered anything written after the S07: its start repeats the old one's. */
    @Test
    void startRepeatedAfterTheS07IsTheNewEntitys() {
        for (int action : new int[] {ConnectionEvents.ACTION_START_SPRINTING, ConnectionEvents.ACTION_START_SNEAKING}) {
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
            ctx.serverJoinGame(0L, 1);
            ctx.serverTransaction(1L, 0, (short) -1, false);
            ctx.clientTransaction(2L, 0, (short) -1, true);
            ctx.clientEntityAction(3L, action);
            ctx.serverRespawn(4L);
            ctx.clientEntityAction(5L, action);
            ctx.serverTransaction(6L, 0, (short) -2, false);
            ctx.clientTransaction(7L, 0, (short) -2, true);
            assertEquals(action == ConnectionEvents.ACTION_START_SPRINTING, ctx.self().sprinting());
            assertEquals(action == ConnectionEvents.ACTION_START_SNEAKING, ctx.self().sneaking());
        }
    }

    /** The stop of a sprint that the old or the new entity began: the tick it comes with may still move as sprinting. */
    @Test
    void theTickOfTheNextActionIsStillUnsure() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
        ctx.serverJoinGame(0L, 1);
        ctx.serverRespawn(4L);
        ctx.clientEntityAction(5L, ConnectionEvents.ACTION_START_SPRINTING);
        answered(ctx);
        ctx.clientFlying(8L, true, 0.5D, 64.0D, 0.5D, true, 0.0F, 0.0F, true);
        assertEquals(true, ctx.self().keysUnsureLastTick());
        ctx.clientEntityAction(9L, ConnectionEvents.ACTION_STOP_SPRINTING);
        ctx.clientEntityAction(9L, ConnectionEvents.ACTION_START_SNEAKING);
        assertEquals(false, ctx.self().keysUnsure());
        ctx.clientFlying(9L, true, 0.5D, 64.0D, 0.6D, true, 0.0F, 0.0F, true);
        assertEquals(true, ctx.self().keysUnsureLastTick());
        ctx.clientFlying(10L, true, 0.5D, 64.0D, 0.7D, true, 0.0F, 0.0F, true);
        assertEquals(false, ctx.self().keysUnsureLastTick());
    }

    /** A modern server's own client, which held forward and shift and sprinted, up to a respawn that keeps {@code kept}. */
    private static PlayerContext modern(int protocol, int kept) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
        ctx.serverVersion(0L, protocol);
        ctx.clientVersion(0L, protocol);
        ctx.serverJoinGame(0L, 1);
        ctx.serverTransaction(1L, 0, (short) -1, false);
        ctx.clientTransaction(2L, 0, (short) -1, true);
        ctx.clientFlying(3L, true, 0.5D, 64.0D, 0.5D, true, 0.0F, 0.0F, true);
        ctx.clientInput(3L, HELD);
        ctx.clientEntityAction(3L, ConnectionEvents.ACTION_START_SNEAKING);
        ctx.clientEntityAction(3L, ConnectionEvents.ACTION_START_SPRINTING);
        ctx.serverRespawnKeeps(4L, kept);
        ctx.serverRespawn(4L);
        return ctx;
    }

    private static PlayerContext answered(PlayerContext ctx) {
        ctx.serverTransaction(6L, 0, (short) -2, false);
        ctx.clientTransaction(7L, 0, (short) -2, true);
        return ctx;
    }

    private static void assertKeys(PlayerContext ctx, boolean known, int keys, boolean sneaking, boolean sprinting) {
        assertEquals(known, ctx.keys().inputReported());
        assertEquals(keys, ctx.keys().inputKeys());
        assertEquals(sneaking, ctx.self().sneaking());
        assertEquals(sprinting, ctx.self().sprinting());
    }

    @Test
    void modernServerSaysWhatARespawnKeeps() {
        for (int protocol : new int[] {Protocols.V1_21_6, Protocols.V1_21_11}) {
            // A world change (KEEP_ALL_DATA), a death, and one with keepInventory.
            assertKeys(answered(modern(protocol, 3)), true, HELD, true, true);
            assertKeys(answered(modern(protocol, 0)), true, 0, false, false);
            assertKeys(answered(modern(protocol, ConnectionEvents.RESPAWN_KEEPS_ATTRIBUTES)), true, 0, false, false);
        }
    }

    /** A 1.8.8 server: ViaVersion's respawn packet keeps everything. */
    private static PlayerContext onLegacy(int protocol, boolean keysKnown) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
        ctx.clientVersion(0L, protocol);
        ctx.serverJoinGame(0L, 1);
        ctx.serverTransaction(1L, 0, (short) -1, false);
        ctx.clientTransaction(2L, 0, (short) -1, true);
        ctx.clientFlying(3L, true, 0.5D, 64.0D, 0.5D, true, 0.0F, 0.0F, true);
        if (keysKnown) {
            ctx.clientInput(3L, HELD);
        }
        ctx.clientEntityAction(3L, ConnectionEvents.ACTION_START_SNEAKING);
        ctx.serverRespawn(4L);
        return ctx;
    }

    /** 1.21.2-1.21.5 count as sneaking on, but have sent no keys ({@code lastSentInput} starts empty). */
    @Test
    void before1216EveryNewPlayerSendsItsKeysAgain() {
        for (int protocol : new int[] {Protocols.V1_21_2, Protocols.V1_21_5}) {
            assertKeys(answered(modern(protocol, 3)), true, 0, true, true);
            assertKeys(answered(onLegacy(protocol, true)), true, 0, true, false);
        }
        assertKeys(answered(onLegacy(Protocols.V1_21_6, true)), true, HELD, true, false);
    }

    /** ViaVersion forgets with every respawn packet that a 1.21.6+ client sneaks, and sends no stop for the key. */
    @Test
    void theShiftKeyTellsWhereViaVersionForgot() {
        PlayerContext ctx = answered(onLegacy(Protocols.V1_21_6, true));
        ctx.clientInput(8L, InputKeys.FORWARD);
        assertEquals(false, ctx.self().sneaking());
        // Without its keys (ViaVersion on the proxy) it is open whether it still sneaks.
        ctx = answered(onLegacy(Protocols.V1_21_6, false));
        assertEquals(false, ctx.self().sneaking());
        assertEquals(true, ctx.self().keysUnsure());
        // A start after the packet was written is one ViaVersion still knows.
        ctx = onLegacy(Protocols.V1_21_6, false);
        ctx.clientEntityAction(5L, ConnectionEvents.ACTION_START_SNEAKING);
        answered(ctx);
        assertEquals(true, ctx.self().sneaking());
        assertEquals(false, ctx.self().keysUnsure());
    }

    /** Up to 1.21.5 a new player that never ticked hands on its own pressed key, not the last sent state. */
    @Test
    void aSecondRespawnBeforeATickForgetsTheSneak() {
        for (int protocol : new int[] {Protocols.V1_16, Protocols.V1_21_5}) {
            PlayerContext ctx = onLegacy(protocol, false);
            ctx.serverRespawn(5L);
            answered(ctx);
            assertEquals(false, ctx.self().sneaking(), "" + protocol);
            assertEquals(true, ctx.self().keysUnsure(), "" + protocol);
        }
    }

    /** Of two respawns on the way one kept nothing. */
    @Test
    void everyRespawnOnTheWayMustKeepThem() {
        PlayerContext ctx = modern(Protocols.V1_21_11, 0);
        ctx.serverRespawnKeeps(5L, 3);
        ctx.serverRespawn(5L);
        assertKeys(answered(ctx), true, 0, false, false);
        // The next one alone.
        ctx.clientInput(8L, HELD);
        ctx.serverRespawnKeeps(9L, 3);
        ctx.serverRespawn(9L);
        ctx.serverTransaction(10L, 0, (short) -3, false);
        ctx.clientTransaction(11L, 0, (short) -3, true);
        assertEquals(HELD, ctx.keys().inputKeys());
    }

    /** Keys sent between the respawn packet and the client's answer are the old player's or the new one's. */
    @Test
    void keysOnTheWayAreOpenUntilTheNextOnes() {
        PlayerContext ctx = modern(Protocols.V1_21_11, 0);
        ctx.clientInput(5L, InputKeys.SHIFT);
        assertKeys(answered(ctx), false, InputKeys.SHIFT, true, false);
        assertEquals(true, ctx.self().keysUnsure());
        ctx.clientInput(8L, InputKeys.FORWARD);
        assertEquals(true, ctx.keys().inputReported());
        // None held: the new player starts with none too.
        ctx = modern(Protocols.V1_21_11, 0);
        ctx.clientInput(5L, 0);
        ctx.clientEntityAction(5L, ConnectionEvents.ACTION_STOP_SNEAKING);
        assertKeys(answered(ctx), true, 0, false, false);
        // The same keys once more: only a new player sends them again.
        ctx = modern(Protocols.V1_21_11, 0);
        ctx.clientInput(5L, HELD);
        assertKeys(answered(ctx), true, HELD, true, false);
    }

    /** The old player's last keys, then the same ones from the new player, which another respawn replaces meanwhile. */
    @Test
    void theSameKeysAfterUnsureOnesMayBeOfThePlayerBefore() {
        for (int protocol : new int[] {Protocols.V1_21_2, Protocols.V1_21_5, Protocols.V1_21_11}) {
            PlayerContext ctx = modern(protocol, 0);
            ctx.clientInput(5L, InputKeys.FORWARD);
            answered(ctx);
            assertEquals(false, ctx.keys().inputReported(), "" + protocol);
            ctx.serverRespawnKeeps(9L, 0);
            ctx.serverRespawn(9L);
            ctx.clientInput(10L, InputKeys.FORWARD);
            ctx.serverTransaction(11L, 0, (short) -3, false);
            ctx.clientTransaction(12L, 0, (short) -3, true);
            assertEquals(false, ctx.keys().inputReported(), "" + protocol);
            ctx.clientInput(13L, 0);
            assertEquals(true, ctx.keys().inputReported(), "" + protocol);
        }
    }

    /** The keys of the first new player are not the second one's, whether they came before or after its packet. */
    @Test
    void keysBetweenTwoRespawnsAreOpenUntilTheNextOnes() {
        for (int protocol : new int[] {Protocols.V1_21_2, Protocols.V1_21_5, Protocols.V1_21_6}) {
            for (int second = 0; second < 2; second++) {
                PlayerContext ctx = modern(protocol, 0);
                if (second == 0) {
                    ctx.clientInput(5L, HELD);
                }
                ctx.serverRespawnKeeps(5L, 0);
                ctx.serverRespawn(5L);
                if (second == 1) {
                    ctx.clientInput(5L, HELD);
                }
                answered(ctx);
                assertEquals(false, ctx.keys().inputReported(), protocol + " " + second);
                ctx.clientInput(8L, InputKeys.FORWARD);
                assertEquals(true, ctx.keys().inputReported(), protocol + " " + second);
                assertEquals(InputKeys.FORWARD, ctx.keys().inputKeys(), protocol + " " + second);
            }
        }
    }

    @Test
    void newEntityFrom116KeepsBoth() {
        for (int protocol : new int[] {Protocols.V1_16, 754, Protocols.V1_21_5}) {
            PlayerContext ctx = throughWorldChange(protocol);
            assertEquals(true, ctx.self().sneaking(), "" + protocol);
            assertEquals(true, ctx.self().sprinting(), "" + protocol);
        }
    }
}
