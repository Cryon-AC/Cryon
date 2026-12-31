package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LowPrecisionVelocityTest {

    /** What the listeners of a client of {@code protocol} get for an entity velocity of the server. */
    private static double[] taken(int protocol, int x, int y, int z) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
        ctx.clientVersion(0L, protocol);
        ctx.serverJoinGame(0L, 5);
        double[] taken = new double[3];
        ctx.addListeners(new PlayerContext.MotionListener() {
            @Override
            public void onServerVelocity(PlayerContext player, double vx, double vy, double vz) {
                taken[0] = vx;
                taken[1] = vy;
                taken[2] = vz;
            }
        });
        ctx.serverEntityVelocity(1L, 5, x, y, z);
        return taken;
    }

    /** Measured on a real 1.21.9+ client: a knockback of 0.385 up moved it 0.38497223. */
    @Test
    void theRealClientsKnockback() {
        double[] taken = taken(Protocols.V1_21_9, 2027, 3080, 5858);
        assertEquals(0.38497223D, taken[1], 5.0E-9D);
    }

    @Test
    void olderClientsTakeTheShort() {
        for (int protocol : new int[] {Protocols.V1_8, Protocols.V1_9, Protocols.V1_21_5, 772}) {
            assertArrayEquals(new double[] {2027 / 8000.0D, 3080 / 8000.0D, -5858 / 8000.0D},
                    taken(protocol, 2027, 3080, -5858), 0.0D, Protocols.name(protocol));
        }
    }

    /** The client's {@code LpVec3.write} and {@code read}, bit for bit, on every size of knockback a short holds. */
    @Test
    void sameAsThePacket() {
        Random r = new Random(1);
        for (int i = 0; i < 200_000; i++) {
            int bound = 1 << (1 + r.nextInt(15));
            int x = r.nextInt(2 * bound) - bound;
            int y = r.nextInt(2 * bound) - bound;
            int z = r.nextInt(2 * bound) - bound;
            assertArrayEquals(packet(x / 8000.0D, y / 8000.0D, z / 8000.0D), taken(Protocols.V1_21_11, x, y, z), 0.0D);
        }
        assertArrayEquals(new double[3], taken(Protocols.V1_21_11, 0, 0, 0), 0.0D);
    }

    /** From what arrived: how far the vector that was sent may be from it. */
    @Test
    void noVectorIsRoundedFurther() {
        Random r = new Random(2);
        double most = 0.0D;
        for (int i = 0; i < 1_000_000; i++) {
            double size = i % 3 == 0 ? 1.0D + r.nextInt(3) + 1.0E-6D * r.nextGaussian() : 3.0D * r.nextDouble();
            double x = size * (r.nextBoolean() ? 1.0D : -1.0D);
            double y = size * (2.0D * r.nextDouble() - 1.0D);
            double z = size * (2.0D * r.nextDouble() - 1.0D);
            double scale = LowPrecisionVelocity.scale(x, y, z);
            float ax = (float) LowPrecisionVelocity.component(x, scale);
            float ay = (float) LowPrecisionVelocity.component(y, scale);
            float az = (float) LowPrecisionVelocity.component(z, scale);
            double off = Math.sqrt((ax - x) * (ax - x) + (ay - y) * (ay - y) + (az - z) * (az - z));
            double limit = LowPrecisionVelocity.rounding(ax, ay, az);
            assertTrue(off <= limit + 1.0E-6D, x + " " + y + " " + z + " is off " + off + ", over " + limit);
            most = Math.max(most, off / limit);
        }
        assertTrue(most > 0.9D, "no more than it takes: " + most);
    }

    private static double[] packet(double x, double y, double z) {
        double most = Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z)));
        if (most < 3.051944088384301E-5D) {
            return new double[3];
        }
        long scale = (long) Math.ceil(most);
        long markers = (scale & 3L) != scale ? scale & 3L | 4L : scale;
        long buffer = markers | pack(x / scale) << 3 | pack(y / scale) << 18 | pack(z / scale) << 33;
        long read = buffer & 3L;
        if ((buffer & 4L) == 4L) {
            read |= scale >> 2 << 2;
        }
        return new double[] {unpack(buffer >> 3) * read, unpack(buffer >> 18) * read, unpack(buffer >> 33) * read};
    }

    private static long pack(double value) {
        return Math.round((value * 0.5D + 0.5D) * 32766.0D);
    }

    private static double unpack(long value) {
        return Math.min((double) (value & 32767L), 32766.0D) * 2.0D / 32766.0D - 1.0D;
    }
}
