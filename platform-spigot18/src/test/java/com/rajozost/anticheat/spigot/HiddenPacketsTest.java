package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.rajozost.anticheat.core.shield.HiddenPlayers;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** A 1.8.8 server's packets, byte for byte: none about a hidden player goes out, and all about the others do. */
class HiddenPacketsTest {

    private static final int HIDDEN = 300;
    private static final int OTHER = 301;

    private final HiddenPlayers hidden = new HiddenPlayers();
    private PacketSendEvent last;

    HiddenPacketsTest() {
        ModernWire.Api.install(ServerVersion.V_1_8_8);
        hidden.hide(HIDDEN);
    }

    private boolean keptBack(PacketType.Play.Server type, Consumer<ByteBuf> body) {
        ByteBuf buf = Unpooled.buffer();
        ByteBufHelper.writeVarInt(buf, type.getId(ClientVersion.V_1_8));
        body.accept(buf);
        User user = new User(new EmbeddedChannel(new ChannelInboundHandlerAdapter()), ConnectionState.PLAY,
                ClientVersion.V_1_8, new UserProfile(new UUID(1L, 2L), "Viewer"));
        last = new PacketSendEvent(user.getChannel(), user, null, buf, true) {
        };
        last.markForReEncode(false);
        int start = buf.readerIndex();
        boolean kept = HiddenPackets.keepsBack(last, type, hidden);
        assertEquals(kept, last.isCancelled());
        if (type != PacketType.Play.Server.SPAWN_PLAYER && type != PacketType.Play.Server.DESTROY_ENTITIES) {
            assertEquals(start, buf.readerIndex(), "the next reader starts at the beginning");
        }
        return kept;
    }

    private boolean about(PacketType.Play.Server type, int id) {
        return keptBack(type, out -> {
            ByteBufHelper.writeVarInt(out, id);
            out.writeZero(16);
        });
    }

    @Test
    void everyPacketThatBeginsWithTheEntity() {
        for (PacketType.Play.Server type : new PacketType.Play.Server[] {PacketType.Play.Server.ENTITY_MOVEMENT,
                PacketType.Play.Server.ENTITY_RELATIVE_MOVE, PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION,
                PacketType.Play.Server.ENTITY_ROTATION, PacketType.Play.Server.ENTITY_TELEPORT,
                PacketType.Play.Server.ENTITY_HEAD_LOOK, PacketType.Play.Server.ENTITY_VELOCITY,
                PacketType.Play.Server.ENTITY_METADATA, PacketType.Play.Server.ENTITY_EQUIPMENT,
                PacketType.Play.Server.ENTITY_EFFECT, PacketType.Play.Server.REMOVE_ENTITY_EFFECT,
                PacketType.Play.Server.ENTITY_ANIMATION, PacketType.Play.Server.UPDATE_ATTRIBUTES,
                PacketType.Play.Server.USE_BED, PacketType.Play.Server.SPAWN_LIVING_ENTITY}) {
            assertTrue(about(type, HIDDEN), type.getName());
            assertFalse(about(type, OTHER), type.getName());
        }
    }

    @Test
    void theOthersThatNameIt() {
        assertTrue(keptBack(PacketType.Play.Server.ENTITY_STATUS, out -> out.writeInt(HIDDEN).writeByte(2)));
        assertFalse(keptBack(PacketType.Play.Server.ENTITY_STATUS, out -> out.writeInt(OTHER).writeByte(2)));
        assertTrue(keptBack(PacketType.Play.Server.ATTACH_ENTITY, out -> out.writeInt(HIDDEN).writeInt(9).writeByte(0)));
        assertTrue(keptBack(PacketType.Play.Server.ATTACH_ENTITY, out -> out.writeInt(9).writeInt(HIDDEN).writeByte(0)));
        assertFalse(keptBack(PacketType.Play.Server.ATTACH_ENTITY, out -> out.writeInt(9).writeInt(OTHER).writeByte(0)));
        assertTrue(collected(HIDDEN));
        assertFalse(collected(OTHER));
        assertTrue(destroyed(HIDDEN));
        assertFalse(destroyed(HIDDEN, OTHER));
    }

    private boolean collected(int by) {
        return keptBack(PacketType.Play.Server.COLLECT_ITEM, out -> {
            ByteBufHelper.writeVarInt(out, 1000);
            ByteBufHelper.writeVarInt(out, by);
        });
    }

    private boolean destroyed(int... ids) {
        return keptBack(PacketType.Play.Server.DESTROY_ENTITIES, out -> {
            ByteBufHelper.writeVarInt(out, ids.length);
            for (int id : ids) {
                ByteBufHelper.writeVarInt(out, id);
            }
        });
    }

    private boolean spawned(int id, int x) {
        return keptBack(PacketType.Play.Server.SPAWN_PLAYER, out -> {
            ByteBufHelper.writeVarInt(out, id);
            out.writeLong(3L).writeLong(4L).writeInt(x).writeInt(128).writeInt(-64).writeByte(0).writeByte(0)
                    .writeShort(0).writeByte(0x7F);
        });
    }

    @Test
    void itComesBackWhereTheServerCountsItsMovesFrom() {
        assertTrue(spawned(HIDDEN, 320), "the server found it in range again");
        hidden.comesBack(HIDDEN, 311, 130, -70);
        assertTrue(about(PacketType.Play.Server.ENTITY_RELATIVE_MOVE, HIDDEN), "still ahead of the spawn");
        assertTrue(destroyed(HIDDEN));
        assertFalse(spawned(HIDDEN, 320));
        assertTrue(last.needsReEncode());
        WrapperPlayServerSpawnPlayer spawn = new WrapperPlayServerSpawnPlayer(last);
        assertEquals(311 / 32.0D, spawn.getPosition().getX());
        assertEquals(130 / 32.0D, spawn.getPosition().getY());
        assertEquals(-70 / 32.0D, spawn.getPosition().getZ());
        assertFalse(about(PacketType.Play.Server.ENTITY_RELATIVE_MOVE, HIDDEN));
        hidden.hide(HIDDEN);
        hidden.forget(HIDDEN);
        assertFalse(spawned(HIDDEN, 320));
    }
}
