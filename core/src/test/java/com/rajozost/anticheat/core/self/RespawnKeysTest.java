package com.rajozost.anticheat.core.self;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Sneak and sprint as last sent, across a world change: a 1.16+ client carries them into the new player entity. */
class RespawnKeysTest {

    private static PlayerContext throughWorldChange(int protocol) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
        ctx.clientVersion(0L, protocol);
        ctx.serverJoinGame(0L, 1);
        ctx.serverTransaction(1L, 0, (short) -1, false);
        ctx.clientTransaction(2L, 0, (short) -1, true);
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

    @Test
    void newEntityFrom116KeepsBoth() {
        for (int protocol : new int[] {Protocols.V1_16, 754, Protocols.V1_21_5}) {
            PlayerContext ctx = throughWorldChange(protocol);
            assertEquals(true, ctx.self().sneaking(), "" + protocol);
            assertEquals(true, ctx.self().sprinting(), "" + protocol);
        }
    }
}
