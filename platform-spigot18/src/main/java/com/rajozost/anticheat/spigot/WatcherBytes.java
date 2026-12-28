package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import io.netty.buffer.ByteBuf;

import java.util.List;

/** One byte of the metadata a 1.8 server sends of an entity, by its watcher index. */
final class WatcherBytes {

    /** The flag byte (2 sneaking, 8 sprinting, 16 eating/blocking). */
    static final int FLAGS = 0;
    /** The size of a slime or magma cube. */
    static final int SLIME_SIZE = 16;
    /** An animal's or villager's age, below 0 for a baby; not 0 for a baby zombie. */
    static final int BABY = 12;
    /** {@link #peek}: an entry before it cannot be skipped by its size (an item stack). */
    static final int DECODE = -2;

    private static final int END = 0x7F;

    private WatcherBytes() {
    }

    /** The byte in an {@code S1C}, 0-255, or -1; {@code used}: the event's last wrapper, whose list counts if it has one. */
    static int of(PacketSendEvent event, Object used, int index) {
        if (used instanceof WrapperPlayServerEntityMetadata) {
            return find(((WrapperPlayServerEntityMetadata) used).getEntityMetadata(), index);
        }
        int value = peek((ByteBuf) event.getByteBuf(), index);
        return value == DECODE ? find(new WrapperPlayServerEntityMetadata(event).getEntityMetadata(), index) : value;
    }

    /** The byte in decoded metadata, 0-255, or -1. */
    static int find(List<EntityData<?>> data, int index) {
        if (data == null) {
            return -1;
        }
        for (int i = 0; i < data.size(); i++) {
            EntityData<?> d = data.get(i);
            if (d.getIndex() == index && d.getValue() instanceof Byte) {
                return (Byte) d.getValue() & 0xFF;
            }
        }
        return -1;
    }

    /**
     * The byte in a 1.8 {@code S1C} without decoding it (no allocation, the reader index stays): var-int entity id, then
     * entries of a header byte (type &lt;&lt; 5 | index) and a value, ended by 0x7F. -1 if it has none, or {@link #DECODE}.
     */
    static int peek(ByteBuf buf, int index) {
        int start = buf.readerIndex();
        try {
            varInt(buf);
            while (buf.isReadable()) {
                int header = buf.readUnsignedByte();
                if (header == END) {
                    return -1;
                }
                if (header == index) {
                    return buf.readUnsignedByte(); // type 0, a byte
                }
                int type = header >> 5;
                int size = type == 0 ? 1 : type == 1 ? 2 : type == 2 || type == 3 ? 4 : type == 6 || type == 7 ? 12
                        : type == 4 ? varInt(buf) : -1;
                if (size < 0) {
                    return DECODE;
                }
                buf.skipBytes(size);
            }
            return -1;
        } finally {
            buf.readerIndex(start);
        }
    }

    private static int varInt(ByteBuf buf) {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            byte part = buf.readByte();
            value |= (part & 0x7F) << shift;
            if (part >= 0) {
                break;
            }
        }
        return value;
    }
}
