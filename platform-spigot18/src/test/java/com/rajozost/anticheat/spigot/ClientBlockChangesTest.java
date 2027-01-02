package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.rajozost.anticheat.core.blocks.PlayerBlocks;
import com.rajozost.anticheat.core.blocks.WorldBlocks;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.spigot.engine.legacy.LegacyEngine;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ClientBlockChangesTest {

    private static final int COBBLESTONE = 4;
    private static final int LADDER = 65;
    private static final char[] STONE = new char[4096];
    /** Stone below 64, air above. */
    private static final WorldBlocks.Source FLOOR = new WorldBlocks.Source() {
        @Override
        public char[] section(int x, int y, int z) {
            return y < 4 ? STONE : WorldBlocks.EMPTY;
        }

        @Override
        public int unsent(int x, int y, int z, short[] out) {
            return 0;
        }
    };

    @BeforeAll
    static void api() {
        Arrays.fill(STONE, (char) (1 << 4));
        ModernWire.Api.install(ServerVersion.V_1_8_8);
    }

    /**
     * A click with another item than the server's inventory has: the server answers for the clicked block and the one
     * next to it only, so nothing else may be in doubt, or it stays so.
     */
    @Test
    void aClickTheServerHasAnotherItemForLeavesTheBlocksAroundKnown() {
        User user = new User(new EmbeddedChannel(new ChannelInboundHandlerAdapter()), ConnectionState.PLAY,
                ClientVersion.V_1_8, new UserProfile(new UUID(1L, 2L), "builder"));
        Session session = new Session(user, false, -1, 0.0F, true, new LegacyEngine());
        PlayerBlocks blocks = session.ownBlocks();
        WorldBlocks world = new WorldBlocks(FLOOR, 0);
        world.near(0, 64, 0);
        for (int tick = 1; tick <= 2; tick++) {
            session.context().serverTransaction(tick, 0, (short) -tick, false);
            session.context().clientTransaction(tick, 0, (short) -tick, true);
            blocks.tickBegins(tick, session.context().latency().sentSequence());
        }
        long acked = session.context().latency().ackedSequence();
        ClientBlockChanges.placed(session, LADDER, 0, 63, 0, 1, 8 << 16 | 16 << 8 | 8, COBBLESTONE, 0, 100L);
        blocks.flying(0.0F, 0.0F, 101L);
        blocks.take(world);
        world.harvest(1);
        blocks.drain(world);
        for (int[] at : new int[][] {{1, 64, 0}, {-1, 64, 0}, {0, 64, 1}, {0, 64, -1}, {0, 65, 0}}) {
            assertEquals(0, blocks.state(at[0], at[1], at[2], acked, 101L), at[0] + "," + at[1] + "," + at[2]);
        }
        assertEquals(BlockStates.OR_STATE | COBBLESTONE << 4 << 16, blocks.state(0, 64, 0, acked, 101L));
    }
}
