package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType.Play.Server;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.rajozost.anticheat.core.shield.HiddenPlayers;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** As {@link HiddenPacketsTest}, with the packets only a modern server has. */
class ModernHiddenPacketsTest {

    private static final int HIDDEN = 300;
    private static final int OTHER = 301;

    private final HiddenPlayers hidden = new HiddenPlayers();
    private PacketSendEvent last;

    ModernHiddenPacketsTest() {
        ModernWire.Api.install(ServerVersion.V_1_21_11);
        hidden.hide(HIDDEN);
    }

    private boolean keptBack(Server type, Consumer<ByteBuf> body) {
        ClientVersion version = ServerVersion.V_1_21_11.toClientVersion();
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(version));
        body.accept(buf);
        User user = new User(new EmbeddedChannel(new ChannelInboundHandlerAdapter()), ConnectionState.PLAY, version,
                new UserProfile(new UUID(1L, 2L), "Viewer"));
        last = new PacketSendEvent(user.getChannel(), user, null, buf, true) {
        };
        last.markForReEncode(false);
        boolean kept = HiddenPackets.keepsBack(last, type, hidden);
        assertEquals(kept, last.isCancelled());
        return kept;
    }

    private boolean about(Server type, int id) {
        return keptBack(type, out -> {
            ByteBufHelper.writeVarInt(out, id);
            out.writeZero(64);
        });
    }

    @Test
    void everyPacketThatBeginsWithTheEntity() {
        for (Server type : new Server[] {Server.ENTITY_RELATIVE_MOVE, Server.ENTITY_RELATIVE_MOVE_AND_ROTATION,
                Server.ENTITY_ROTATION, Server.ENTITY_TELEPORT, Server.ENTITY_POSITION_SYNC, Server.ENTITY_HEAD_LOOK,
                Server.ENTITY_VELOCITY, Server.ENTITY_METADATA, Server.ENTITY_EQUIPMENT, Server.ENTITY_EFFECT,
                Server.REMOVE_ENTITY_EFFECT, Server.ENTITY_ANIMATION, Server.UPDATE_ATTRIBUTES, Server.HURT_ANIMATION,
                Server.DAMAGE_EVENT}) {
            assertTrue(HiddenPackets.names(type), type.getName());
            assertTrue(about(type, HIDDEN), type.getName());
            assertFalse(about(type, OTHER), type.getName());
        }
    }

    @Test
    void theSpawnGoesOutAsTheServerWroteIt() {
        assertTrue(about(Server.SPAWN_ENTITY, HIDDEN));
        assertFalse(about(Server.SPAWN_ENTITY, OTHER));
        hidden.comesBack(HIDDEN);
        assertTrue(about(Server.ENTITY_RELATIVE_MOVE, HIDDEN), "still ahead of the spawn");
        assertFalse(about(Server.SPAWN_ENTITY, HIDDEN));
        assertFalse(last.needsReEncode());
        assertFalse(about(Server.ENTITY_RELATIVE_MOVE, HIDDEN));
    }

    @Test
    void theRestIsNotLookedInto() {
        assertFalse(HiddenPackets.names(Server.CHUNK_DATA));
        assertFalse(about(Server.CHUNK_DATA, HIDDEN));
    }
}
