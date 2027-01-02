package com.rajozost.anticheat.replay;

import java.io.IOException;
import java.io.OutputStream;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Gzip, one complete member per piece: a file of several is an ordinary {@code .gz}, one compressor serves any number of
 * files at once, and a file cut off by a crash is readable up to its last whole piece. Not thread-safe.
 */
final class GzipMembers {

    private static final byte[] HEADER = {0x1f, (byte) 0x8b, 8, 0, 0, 0, 0, 0, 0, 0};

    private final Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
    private final CRC32 crc = new CRC32();
    private final byte[] buffer = new byte[16 * 1024];

    /** Writes the first {@code length} bytes of {@code piece} as one member; returns its size. */
    int write(byte[] piece, int length, OutputStream out) throws IOException {
        int size = HEADER.length + 8;
        out.write(HEADER);
        deflater.reset();
        deflater.setInput(piece, 0, length);
        deflater.finish();
        while (!deflater.finished()) {
            int n = deflater.deflate(buffer);
            out.write(buffer, 0, n);
            size += n;
        }
        crc.reset();
        crc.update(piece, 0, length);
        littleEndian((int) crc.getValue(), 0);
        littleEndian(length, 4);
        out.write(buffer, 0, 8);
        return size;
    }

    void end() {
        deflater.end();
    }

    private void littleEndian(int value, int at) {
        for (int i = 0; i < 4; i++) {
            buffer[at + i] = (byte) (value >>> 8 * i);
        }
    }
}
