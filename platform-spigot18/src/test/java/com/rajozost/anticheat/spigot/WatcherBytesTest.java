package com.rajozost.anticheat.spigot;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The raw read of one byte in a 1.8 {@code S1C}. */
class WatcherBytesTest {

    /** Entity 300: a short (index 1), a float (6), a string (2), {@code before}, a slime's size 4, the end. */
    private static ByteBuf packet(int... before) {
        ByteBuf buf = Unpooled.buffer();
        buf.writeByte(0x1C).writeByte(0xAC).writeByte(0x02);
        buf.writeByte(1 << 5 | 1).writeShort(16);
        buf.writeByte(3 << 5 | 6).writeFloat(16.0F);
        buf.writeByte(4 << 5 | 2).writeByte(3).writeByte('a').writeByte(16).writeByte('c');
        for (int b : before) {
            buf.writeByte(b);
        }
        buf.writeByte(16).writeByte(4).writeByte(0x7F);
        buf.readByte();
        return buf;
    }

    @Test
    void findsTheByteOfItsIndexAndLeavesTheBufferAlone() {
        ByteBuf buf = packet(0, 0x82);
        assertEquals(4, WatcherBytes.peek(buf, WatcherBytes.SLIME_SIZE));
        assertEquals(0x82, WatcherBytes.peek(buf, WatcherBytes.FLAGS));
        assertEquals(1, buf.readerIndex());
    }

    @Test
    void missingIsMinusOneAndAnItemNeedsDecoding() {
        assertEquals(-1, WatcherBytes.peek(packet(), WatcherBytes.FLAGS));
        assertEquals(WatcherBytes.DECODE, WatcherBytes.peek(packet(5 << 5 | 10), WatcherBytes.SLIME_SIZE));
    }
}
