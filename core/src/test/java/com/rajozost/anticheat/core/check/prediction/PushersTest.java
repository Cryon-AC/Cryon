package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Random;
import java.util.UUID;

/** What other players may have pushed a modern server's client by, against a client that shows them as vanilla does. */
class PushersTest {

    private static final int SELF = 7;
    private static final double[] NOBODY = {0.0D, 0.0D, 0.0D, 0.0D};

    private final Pushers pushers = new Pushers();
    private final PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
    private final double[] way = new double[6];
    private boolean known;
    private long nanos = 1_000_000_000L;
    private short transaction = -1;
    private double lastX = 0.5D;
    private double lastZ = 0.5D;
    private double[] put;

    private void joins(int protocol) {
        player.serverVersion(0L, Math.max(protocol, Protocols.V1_20_5));
        player.clientVersion(0L, protocol);
        player.serverJoinGame(0L, SELF);
        player.addTickListener((p, n) -> {
            double x = p.self().x();
            double z = p.self().z();
            way[0] = Math.min(lastX, x) - 0.3D;
            way[1] = 64.0D;
            way[2] = Math.min(lastZ, z) - 0.3D;
            way[3] = Math.max(lastX, x) + 0.3D;
            way[4] = 65.8D;
            way[5] = Math.max(lastZ, z) + 0.3D;
            known = pushers.tick(p, new double[] {lastX, 64.0D, lastZ}, put, 2.0e-4D, way);
            lastX = x;
            lastZ = z;
        });
    }

    private short ping() {
        player.serverTransaction(nanos, 0, transaction, false);
        return transaction--;
    }

    private void moves(short answered, double x, double z) {
        player.clientTransaction(nanos + 1L, 0, answered, true);
        player.clientFlying(nanos + 2L, true, x, 64.0D, z, false, 0.0F, 0.0F, true);
        nanos += 50_000_000L;
    }

    private void range(double... wanted) {
        assertTrue(known);
        assertEquals(wanted[0], pushers.minX, 1.0e-9D);
        assertEquals(wanted[1], pushers.maxX, 1.0e-9D);
        assertEquals(wanted[2], pushers.minZ, 1.0e-9D);
        assertEquals(wanted[3], pushers.maxZ, 1.0e-9D);
    }

    @Test
    void onlyWhoIsInTheWay() {
        joins(Protocols.V1_21_11);
        player.serverEntitySpawn(nanos, 1, -1, 0.9D, 64.0D, 0.5D);
        for (int i = 0; i < 10; i++) {
            moves(ping(), 0.5D, 0.5D);
        }
        // 0.4 away along x: up to 0.05 x sqrt(0.4) away from it, or nothing at all in a team that does not collide.
        assertTrue(known);
        assertEquals(-0.05D * Math.sqrt(0.4D), pushers.minX, 1.0e-4D);
        assertEquals(0.0D, pushers.maxX, 0.0D);
        assertTrue(pushers.minZ > -1.0e-3D && pushers.maxZ < 1.0e-3D);
        moves(ping(), 0.2D, 0.5D);
        moves(ping(), 0.2D, 0.5D);
        range(NOBODY);
        assertFalse(pushers.any());
    }

    /** TriggerBotC's, which nobody sees: the client that has it collides with it all the same, until it hears that it went. */
    @Test
    void whoOnlyThisClientIsShownPushesIt() {
        joins(Protocols.V1_21_11);
        for (int i = 0; i < 10; i++) {
            moves(ping(), 0.5D, 0.5D);
        }
        range(NOBODY);
        player.decoys().onSpawn(9, 29, 64 * 32, 16, player.latency().sentSequence());
        for (int i = 0; i < 3; i++) {
            moves(ping(), 0.5D, 0.5D);
        }
        assertTrue(known);
        assertEquals(-0.05D * Math.sqrt(0.40625D), pushers.minX, 1.0e-4D);
        player.decoys().onDestroy(9, player.latency().sentSequence());
        moves(ping(), 0.5D, 0.5D);
        moves(ping(), 0.5D, 0.5D);
        range(NOBODY);
    }

    /** Its next tick has the new size, and may come before the player's own. */
    @Test
    void whoGrowsPushesAtOnce() {
        joins(Protocols.V1_21_11);
        player.serverEntitySpawn(nanos, 1, -1, 1.2D, 64.0D, 0.5D);
        for (int i = 0; i < 10; i++) {
            moves(ping(), 0.5D, 0.5D);
        }
        range(NOBODY);
        player.serverEntityAttribute(nanos, 1, ConnectionEvents.ATTRIBUTE_SCALE, 1.5D);
        moves(ping(), 0.5D, 0.5D);
        assertTrue(known);
        assertEquals(-0.05D * Math.sqrt(0.7D), pushers.minX, 1.0e-4D);
    }

    @Test
    void alsoFromWhereATeleportPutTheClient() {
        joins(Protocols.V1_21_11);
        player.serverEntitySpawn(nanos, 1, -1, 0.9D, 64.0D, 0.5D);
        for (int i = 0; i < 10; i++) {
            moves(ping(), 3.5D, 0.5D);
        }
        range(NOBODY);
        put = new double[] {0.5D, 64.0D, 0.5D};
        moves(ping(), 0.5D, 0.5D);
        assertTrue(known);
        assertEquals(-0.05D * Math.sqrt(0.4D), pushers.minX, 1.0e-4D);
    }

    @Test
    void notKnownWithACrowd() {
        joins(Protocols.V1_21_11);
        for (int i = 0; i < Pushers.MOST; i++) {
            player.serverEntitySpawn(nanos, 21 + i, -1, 0.9D, 64.0D, 0.5D);
        }
        for (int i = 0; i < 10; i++) {
            moves(ping(), 0.5D, 0.5D);
        }
        assertTrue(known);
        assertEquals(Pushers.MOST * -0.05D * Math.sqrt(0.4D), pushers.minX, 1.0e-2D);
        player.serverEntitySpawn(nanos, 20, -1, 0.9D, 64.0D, 0.5D);
        for (int i = 0; i < 10; i++) {
            moves(ping(), 0.5D, 0.5D);
        }
        assertFalse(known);
    }

    @Test
    void notKnownOffAVehicleUntilItIsPlaced() {
        joins(Protocols.V1_21_11);
        player.serverEntitySpawn(nanos, 1, -1, 0.9D, 64.0D, 0.5D);
        player.serverAttachEntity(nanos, 1, 50);
        moves(ping(), 0.5D, 0.5D);
        player.serverAttachEntity(nanos, 1, -1);
        moves(ping(), 0.5D, 0.5D);
        moves(ping(), 0.5D, 0.5D);
        assertFalse(known, "it is where its vehicle was, which nobody knows");
        player.serverEntityPosition(nanos, 1, 0.9D, 64.0D, 0.5D, true, true);
        for (int i = 0; i < 8; i++) {
            moves(ping(), 0.5D, 0.5D);
        }
        assertTrue(known);
        assertTrue(pushers.minX < -0.03D);
    }

    @Test
    void theClientsOwnPushIsAlwaysInTheRange() {
        for (int protocol : new int[] {763, Protocols.V1_21, Protocols.V1_21_11}) {
            for (int seed = 0; seed < 12; seed++) {
                new PushersTest().fight(protocol, new Random(seed), false, "protocol " + protocol + " seed " + seed);
                new PushersTest().fight(protocol, new Random(seed), true, "mob, protocol " + protocol + " seed " + seed);
            }
        }
    }

    private void spawns(int id, boolean mob, double x, double z) {
        player.serverEntitySpawn(nanos, id, mob ? ConnectionEvents.SPAWN_OTHER : -1, x, 64.0D, z);
        if (mob) {
            player.serverEntityBody(nanos, id, x, 64.0D, z, 0.3D, 1.8D);
            player.serverEntityPushes(nanos, id);
        }
    }

    @Test
    void whatMayStandInTheWayIsNoPusher() {
        joins(Protocols.V1_21_11);
        spawns(1, true, 0.9D, 0.5D);
        player.serverEntityBody(nanos, 1, 0.9D, 64.0D, 0.5D, 0.5D, 1.0D);
        for (int i = 0; i < 10; i++) {
            moves(ping(), 0.5D, 0.5D);
        }
        range(NOBODY);
        assertFalse(player.bodies().free(0.2D, 64.0D, 0.2D, 0.8D, 65.8D, 0.8D, 65.8D, player.latency().sentSequence()));
    }

    /**
     * Two others, who grow and shrink, walk after the client on a line that holds everything back some ticks. {@code mob}:
     * one of them is no player.
     */
    private void fight(int protocol, Random r, boolean mob, String what) {
        joins(protocol);
        double[][] at = {{1.5D, 0.5D}, {0.5D, 1.5D}};
        double[][] shown = {{1.5D, 0.5D}, {0.5D, 1.5D}};
        double[][] goal = {{1.5D, 0.5D}, {0.5D, 1.5D}};
        int[] left = new int[2];
        for (int i = 0; i < 2; i++) {
            spawns(i + 1, mob && i == 1, at[i][0], at[i][1]);
        }
        double[] scale = {1.0D, 1.0D};
        Deque<double[]> scales = new ArrayDeque<>();
        Deque<double[][]> line = new ArrayDeque<>();
        Deque<Short> pings = new ArrayDeque<>();
        int delay = 1 + r.nextInt(5);
        boolean first = r.nextBoolean();
        double x = 0.5D;
        double z = 0.5D;
        double[] motion = new double[2];
        int pushed = 0;
        double wide = 0.0D;
        for (int t = 0; t < 600; t++) {
            double[][] sent = new double[2][];
            for (int i = 0; i < 2; i++) {
                if (r.nextInt(3) > 0) {
                    int dx = (int) Math.round(Math.max(-0.3D, Math.min(0.3D, x - at[i][0])) * r.nextDouble() * 4096.0D);
                    int dz = (int) Math.round(Math.max(-0.3D, Math.min(0.3D, z - at[i][1])) * r.nextDouble() * 4096.0D);
                    at[i][0] = (Math.round(at[i][0] * 4096.0D) + dx) / 4096.0D;
                    at[i][1] = (Math.round(at[i][1] * 4096.0D) + dz) / 4096.0D;
                    player.serverEntityDelta(nanos, i + 1, dx, 0, dz, true);
                    sent[i] = at[i].clone();
                }
                if (protocol >= Protocols.V1_20_5 && r.nextInt(10) == 0) {
                    scale[i] = scale[i] == 1.0D ? 0.5D + r.nextDouble() : 1.0D;
                    player.serverEntityAttribute(nanos, i + 1, ConnectionEvents.ATTRIBUTE_SCALE, scale[i]);
                }
            }
            line.add(sent);
            scales.add(scale.clone());
            pings.add(ping());
            if (t < delay) {
                nanos += 50_000_000L;
                continue;
            }
            double[][] read = line.poll();
            double[] sizes = scales.poll();
            for (int i = 0; i < 2; i++) {
                if (read[i] != null) {
                    goal[i] = read[i];
                    left[i] = 3;
                }
            }
            if (first) {
                show(shown, goal, left);
                push(shown, sizes, x, z, motion);
            }
            double[] took = motion;
            motion = new double[2];
            x += took[0] + (r.nextDouble() - 0.5D) * 0.4D;
            z += took[1] + (r.nextDouble() - 0.5D) * 0.4D;
            if (!first) {
                show(shown, goal, left);
                push(shown, sizes, x, z, motion);
            }
            moves(pings.poll(), x, z);
            if (t < delay + 3) {
                continue; // where they were before is not known yet
            }
            assertTrue(known, what);
            assertTrue(took[0] >= pushers.minX - 1.0e-6D && took[0] <= pushers.maxX + 1.0e-6D
                            && took[1] >= pushers.minZ - 1.0e-6D && took[1] <= pushers.maxZ + 1.0e-6D,
                    () -> what + ": " + took[0] + " " + took[1] + " not in " + pushers.minX + " to " + pushers.maxX
                            + ", " + pushers.minZ + " to " + pushers.maxZ);
            if (took[0] != 0.0D || took[1] != 0.0D) {
                pushed++;
                wide += Math.hypot(pushers.maxX - pushers.minX, pushers.maxZ - pushers.minZ) * 0.5D;
            }
        }
        assertTrue(pushed > 200, what + " pushed " + pushed);
        assertTrue(wide / pushed < 0.06D, what + " range " + wide / pushed);
    }

    /** A tick of the others: each goes on its way. */
    private static void show(double[][] shown, double[][] goal, int[] left) {
        for (int i = 0; i < 2; i++) {
            if (left[i] > 0) {
                shown[i][0] += (goal[i][0] - shown[i][0]) / left[i];
                shown[i][1] += (goal[i][1] - shown[i][1]) / left[i];
                left[i]--;
            }
        }
    }

    /** The others push the client's player at {@code x, z} ({@code Entity.push}). */
    private static void push(double[][] shown, double[] sizes, double x, double z, double[] motion) {
        for (int i = 0; i < shown.length; i++) {
            double dx = x - shown[i][0];
            double dz = z - shown[i][1];
            double d = Math.max(Math.abs(dx), Math.abs(dz));
            if (d >= 0.3D + 0.3D * sizes[i] || d < 0.01F) {
                continue;
            }
            double root = Math.sqrt(d);
            double push = Math.min(1.0D, 1.0D / root) / root * 0.05F;
            motion[0] += dx * push;
            motion[1] += dz * push;
        }
    }
}
