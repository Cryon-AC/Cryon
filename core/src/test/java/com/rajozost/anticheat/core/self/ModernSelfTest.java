package com.rajozost.anticheat.core.self;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.PlayerEvents;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What a modern server tells its client about itself: attributes, motion, flags and the item in use. */
class ModernSelfTest {

    private static final int SELF = 1;
    private final List<String> told = new ArrayList<>();
    private long now;

    private PlayerContext player(int server, int client) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
        ctx.serverVersion(0L, server);
        ctx.clientVersion(0L, client);
        ctx.serverJoinGame(0L, SELF);
        ctx.addListeners(new Told());
        return ctx;
    }

    private void answered(PlayerContext ctx, int id) {
        ctx.serverTransaction(++now, 0, (short) -id, false);
        ctx.clientTransaction(++now, 0, (short) -id, true);
    }

    @Test
    void everyAttributeStartsPlainAndChangesWithTheAnswer() {
        PlayerContext ctx = player(Protocols.V1_21_11, Protocols.V1_21_11);
        for (int a = 0; a < ConnectionEvents.ATTRIBUTES; a++) {
            assertEquals(ModernSelf.plain(a), ctx.modernSelf().attribute(a).applied());
        }
        answered(ctx, 1);
        ctx.serverEntityAttribute(++now, SELF, ConnectionEvents.ATTRIBUTE_GRAVITY, 0.02D);
        assertEquals(0.08D, ctx.modernSelf().attribute(ConnectionEvents.ATTRIBUTE_GRAVITY).applied());
        assertFalse(ctx.modernSelf().attribute(ConnectionEvents.ATTRIBUTE_GRAVITY).sure());
        answered(ctx, 2);
        assertEquals(0.02D, ctx.modernSelf().attribute(ConnectionEvents.ATTRIBUTE_GRAVITY).applied());
        assertTrue(ctx.modernSelf().attribute(ConnectionEvents.ATTRIBUTE_GRAVITY).sure());
        assertFalse(ctx.modernSelf().onAttribute(ConnectionEvents.ATTRIBUTES, 1.0D, 1L));
    }

    /** 0.1 is not a value of the 1.21.9+ packing: a server of that age has rounded it already, an older one has not. */
    @Test
    void itsMotionIsTakenAsExactAsTheClientReadsIt() {
        PlayerContext ctx = player(Protocols.V1_21_11, Protocols.V1_21_11);
        ctx.serverOwnMotion(++now, false, 0.1D, 0.42D, -0.3D);
        ctx.serverOwnMotion(++now, true, 0.1D, 0.2D, -0.3D);
        ctx.serverOwnMotion(++now, true, 0.0D, 0.0D, 0.0D);
        assertEquals(Arrays.asList("velocity 0.1 0.42 -0.3", "push 0.1 0.2 -0.3"), told);
        assertEquals(2L, ctx.serverMotions());
        assertEquals(ctx.latency().sentSequence(), ctx.serverMotionSeq());

        told.clear();
        player(Protocols.V1_21, Protocols.V1_21_11).serverOwnMotion(++now, false, 0.1D, 0.42D, -0.3D);
        assertFalse(told.contains("velocity 0.1 0.42 -0.3"));
    }

    /** Bit 0x10 of the shared flags is the swim there, not the item in use, which has a byte of its own. */
    @Test
    void aSwimIsNoItemInUse() {
        PlayerContext ctx = player(Protocols.V1_21_11, Protocols.V1_21_11);
        ctx.serverSelfFlags(++now, ConnectionEvents.FLAG_SWIMMING | 8);
        assertFalse(ctx.hand().serverUsesItem());
        ctx.serverSelfUse(++now, ConnectionEvents.USE_FLAG_USING | ConnectionEvents.USE_FLAG_OFF_HAND);
        assertTrue(ctx.hand().serverUsesItem());
        ctx.serverSelfUse(++now, ConnectionEvents.USE_FLAG_SPIN);
        assertFalse(ctx.hand().serverUsesItem());
        assertEquals(Arrays.asList("flags 24", "use 3", "using true", "use 4", "using false"), told);

        told.clear();
        ctx = player(Protocols.V1_8, Protocols.V1_21_11);
        ctx.serverSelfFlags(++now, 0x10);
        assertTrue(ctx.hand().serverUsesItem());
        assertEquals(Arrays.asList("flags 16", "using true"), told);
    }

    private final class Told implements PlayerEvents.MotionListener, PlayerEvents.ItemUseListener {
        @Override
        public void onServerVelocity(PlayerContext player, double x, double y, double z) {
            told.add("velocity " + x + " " + y + " " + z);
        }

        @Override
        public void onServerExplosion(PlayerContext player, double x, double y, double z) {
            told.add("push " + x + " " + y + " " + z);
        }

        @Override
        public void onServerSelfFlags(PlayerContext player, int flags) {
            told.add("flags " + flags);
        }

        @Override
        public void onServerSelfUse(PlayerContext player, int flags) {
            told.add("use " + flags);
        }

        @Override
        public void onItemUse(PlayerContext player, int kind) {
        }

        @Override
        public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        }

        @Override
        public void onServerUseFlag(PlayerContext player, boolean using) {
            told.add("using " + using);
        }
    }
}
