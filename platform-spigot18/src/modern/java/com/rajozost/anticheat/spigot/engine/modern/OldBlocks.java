package com.rajozost.anticheat.spigot.engine.modern;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.util.Arrays;

/**
 * The 1.8 block ({@code id << 4 | data}) that a 1.8 client is shown for each block state of this server, by {@link
 * ViaClient}: every state is told to it once, as changes of a chunk section.
 */
final class OldBlocks {

    /** The client is told of no block there. */
    static final char NONE = 0xFFFF;
    private static final int SECTION = 4096;

    private OldBlocks() {
    }

    /** Per block state id of the server, which has {@code size}. */
    static char[] read(ViaClient client, int server, int size) {
        char[] old = new char[size];
        Arrays.fill(old, NONE);
        int id = PacketType.Play.Server.MULTI_BLOCK_CHANGE.getId(ClientVersion.getById(server));
        for (int from = 0; from < size; from += SECTION) {
            int count = Math.min(SECTION, size - from);
            ByteBuf packet = Unpooled.buffer(5 * count + 16);
            varLong(packet, id);
            packet.writeLong(0L); // the section at 0, 0, 0
            varLong(packet, count);
            for (int i = 0; i < count; i++) {
                varLong(packet, (long) (from + i) << 12 | i); // x << 8 | z << 4 | y
            }
            if (client.show(packet)) {
                take(packet, old, from);
            }
        }
        return old;
    }

    /** {@code S22}. */
    private static void take(ByteBuf packet, char[] old, int from) {
        varInt(packet);
        packet.skipBytes(8);
        for (int n = varInt(packet); n > 0; n--) {
            int at = packet.readUnsignedByte(); // x << 4 | z
            int y = packet.readUnsignedByte();
            old[from + (at << 4 | y)] = (char) varInt(packet);
        }
    }

    private static void varLong(ByteBuf out, long value) {
        long left = value;
        for (; (left & ~0x7FL) != 0L; left >>>= 7) {
            out.writeByte((int) (left & 0x7FL | 0x80L));
        }
        out.writeByte((int) left);
    }

    static int varInt(ByteBuf in) {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            byte b = in.readByte();
            value |= (b & 0x7F) << shift;
            if (b >= 0) {
                break;
            }
        }
        return value;
    }
}
