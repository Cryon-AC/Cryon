package com.rajozost.anticheat.replay;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkBytesTest {

    /** Any mix of writes to buffers that share a pool comes back byte for byte, from any offset. */
    @Test
    void comesBackAsWritten() {
        Random random = new Random(1);
        ArrayDeque<byte[]> pool = new ArrayDeque<>();
        ChunkBytes[] ring = {new ChunkBytes(pool), new ChunkBytes(pool), new ChunkBytes(pool)};
        byte[][] expected = new byte[ring.length][0];
        for (int round = 0; round < 300; round++) {
            int i = round % ring.length;
            ring[i].reset();
            assertEquals(0, ring[i].size());
            expected[i] = write(ring[i], random);
            for (int k = 0; k < ring.length; k++) {
                check(ring[k], expected[k], random);
            }
        }
        assertTrue(pool.size() < 20, "chunks are reused, " + pool.size() + " idle");
    }

    private static byte[] write(ChunkBytes out, Random random) {
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        int writes = random.nextInt(60);
        for (int i = 0; i < writes; i++) {
            if (random.nextBoolean()) {
                int v = random.nextInt(256);
                out.write(v);
                expected.write(v);
            } else {
                // Also exactly a chunk, so the next write starts on a chunk's edge.
                byte[] b = new byte[random.nextInt(20) == 0 ? ChunkBytes.CHUNK : random.nextInt(1500)];
                random.nextBytes(b);
                int off = b.length == ChunkBytes.CHUNK || b.length == 0 ? 0 : random.nextInt(b.length);
                out.write(b, off, b.length - off);
                expected.write(b, off, b.length - off);
            }
        }
        return expected.toByteArray();
    }

    private static void check(ChunkBytes bytes, byte[] expected, Random random) {
        assertEquals(expected.length, bytes.size());
        int from = random.nextInt(expected.length + 1);
        byte[] got = new byte[expected.length - from + 3];
        bytes.copyTo(from, got, 3);
        assertArrayEquals(Arrays.copyOfRange(expected, from, expected.length), Arrays.copyOfRange(got, 3, got.length));
    }
}
