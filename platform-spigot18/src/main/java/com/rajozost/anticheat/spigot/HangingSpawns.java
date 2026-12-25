package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import io.netty.buffer.ByteBuf;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * The spawns of what hangs on a wall, read from the raw 1.8 packets without moving the reader index: a painting's
 * {@code S10} and an item frame's {@code S0E}.
 */
final class HangingSpawns {

    /** {@code S0E} type of an item frame. */
    static final int ITEM_FRAME = 71;
    /** The pictures of a 1.8 client ({@code EntityPainting.EnumArt}): {@code width << 4 | height} in blocks. */
    private static final Map<String, Integer> SIZES = new HashMap<>();

    static {
        size(1, 1, "Kebab", "Aztec", "Alban", "Aztec2", "Bomb", "Plant", "Wasteland");
        size(2, 1, "Pool", "Courbet", "Sea", "Sunset", "Creebet");
        size(1, 2, "Wanderer", "Graham");
        size(2, 2, "Match", "Bust", "Stage", "Void", "SkullAndRoses", "Wither");
        size(4, 2, "Fighters");
        size(4, 3, "Skeleton", "DonkeyKong");
        size(4, 4, "Pointer", "Pigscene", "BurningSkull");
    }

    private HangingSpawns() {
    }

    private static void size(int width, int height, String... titles) {
        for (String title : titles) {
            SIZES.put(title, width << 4 | height);
        }
    }

    /** {@code S10}: var-int entity id, the picture's title, its block as a long (x 26 bits, y 12, z 26), byte facing. */
    static void painting(ByteBuf buf, ConnectionEvents sink, long now) {
        int at = buf.readerIndex();
        int entityId = varInt(buf, at);
        at += varIntSize(buf, at);
        int length = varInt(buf, at);
        at += varIntSize(buf, at);
        Integer size = SIZES.get(buf.toString(at, length, StandardCharsets.UTF_8));
        long block = buf.getLong(at + length);
        sink.serverSpawnHanging(now, entityId, size == null ? -1 : size >> 4, size == null ? -1 : size & 15,
                (int) (block >> 38), (int) (block << 26 >> 52), (int) (block << 38 >> 38),
                buf.getUnsignedByte(at + length + 8));
    }

    /**
     * {@code S0E} of an item frame, from its x on ({@code at}): int x, y, z (1/32), two angle bytes, and the facing as
     * the data int.
     */
    static void itemFrame(ByteBuf buf, int at, int entityId, ConnectionEvents sink, long now) {
        sink.serverSpawnHanging(now, entityId, 0, 0, buf.getInt(at) >> 5, buf.getInt(at + 4) >> 5,
                buf.getInt(at + 8) >> 5, buf.getInt(at + 14));
    }

    private static int varInt(ByteBuf buf, int at) {
        int value = 0;
        int shift = 0;
        byte part;
        do {
            part = buf.getByte(at++);
            value |= (part & 0x7F) << shift;
            shift += 7;
        } while (part < 0 && shift < 35);
        return value;
    }

    private static int varIntSize(ByteBuf buf, int at) {
        int size = 1;
        while (buf.getByte(at + size - 1) < 0 && size < 5) {
            size++;
        }
        return size;
    }
}
