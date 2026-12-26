package com.rajozost.anticheat.core.tracking;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoatsTest {

    private static final int ID = 7;
    private static final double EPS = 1.0E-6D;

    private final Boats boats = new Boats();
    private final double[] box = new double[6];

    private double x() {
        boats.copyBox(0, box, 0);
        return (box[0] + box[3]) / 2.0D;
    }

    private void tick(long acked) {
        boats.packets(acked);
        boats.tick(false);
    }

    @Test
    void aBoatAtRestIsKnownAndAMoveTakesEightTicks() {
        boats.onSpawn(ID, 32, 64, 32, 1);
        boats.packets(1);
        assertFalse(boats.exact(0), "the spawn may not have come yet");
        boats.tick(false);
        boats.packets(2);
        assertTrue(boats.exact(0));
        assertEquals(1.0D, x(), EPS);
        boats.tick(false);
        boats.onMove(ID, 32, 0, 0, true, 2);
        boats.packets(3);
        assertTrue(boats.exact(0));
        assertEquals(1.0D, x(), EPS);
        boats.tick(false);
        boats.packets(4);
        assertEquals(1.125D, x(), EPS);
        for (int i = 0; i < 8; i++) {
            tick(4);
        }
        assertEquals(2.0D, x(), EPS);
    }

    @Test
    void oneThePlayerRodeIsNeverKnownAgain() {
        boats.onSpawn(ID, 0, 0, 0, 1);
        boats.onAttach(-1, ID, true, 1);
        tick(2);
        boats.onAttach(ID, -1, true, 2);
        boats.onTeleport(ID, 320, 0, 0, true, 2);
        for (int i = 0; i < 20; i++) {
            tick(3);
        }
        assertFalse(boats.exact(0));
        assertTrue(boats.lost(0));
    }

    @Test
    void anotherPlayersIsKnownOnceItStoppedAndHeGotOff() {
        boats.onSpawn(ID, 0, 0, 0, 1);
        boats.onAttach(-1, ID, false, 1);
        tick(2);
        assertTrue(boats.lost(0));
        boats.onAttach(ID, -1, false, 2);
        boats.onMove(ID, 32, 0, 0, true, 2);
        for (int i = 0; i < 9; i++) {
            tick(3);
        }
        assertTrue(boats.exact(0));
        assertEquals(1.0D, x(), EPS);
    }

    @Test
    void removedOnceTheClientHasTo() {
        boats.onSpawn(ID, 0, 0, 0, 1);
        tick(2);
        boats.onDestroy(ID, 2);
        boats.packets(2);
        assertTrue(boats.any());
        assertFalse(boats.exact(0));
        boats.packets(3);
        assertFalse(boats.any());
    }

    /** What the client has, with the packets when it really handled them. */
    private static final class Client {
        double x;
        double motion;
        double velocity;
        double to;
        int steps;
        boolean ground;

        void head(double x) {
            to = x;
            steps = 8;
            motion = velocity;
        }

        void tick() {
            if (steps > 0) {
                x += (to - x) / steps--;
                return;
            }
            x += motion;
            motion *= ground ? 0.5D * 0.99F : 0.99F;
        }
    }

    /**
     * Moves, teleports and velocities at random, handled at any moment the transactions allow: a boat the model knows is
     * where the client has it, one it does not know within the box it gives.
     */
    @Test
    void neverWrongWhateverTheOrder() {
        long exact = 0;
        long all = 0;
        for (int seed = 0; seed < 2000; seed++) {
            Random r = new Random(seed);
            Boats model = new Boats();
            Client client = new Client();
            Deque<Runnable> wire = new ArrayDeque<>();
            Deque<Integer> arrives = new ArrayDeque<>();
            long[] acked = {1};
            int[] place = {0};
            model.onSpawn(ID, 0, 0, 0, 0);
            int busy = 0;
            for (int t = 0; t < 400; t++) {
                long seq = t + 2;
                send(wire, arrives, t, r, () -> acked[0] = seq);
                busy = busy > 0 ? busy - 1 : r.nextInt(40) == 0 ? r.nextInt(20) : 0;
                boolean quiet = t > 300;
                if (!quiet && (busy > 0 || r.nextInt(30) == 0)) {
                    boolean ground = r.nextInt(4) > 0;
                    int act = r.nextInt(busy > 0 ? 1 : 3);
                    if (act == 0) {
                        int d = r.nextInt(21) - 10;
                        int to = place[0] += d;
                        model.onMove(ID, d, 0, 0, ground, seq);
                        send(wire, arrives, t, r, () -> {
                            client.head(to / 32.0D);
                            client.ground = ground;
                        });
                    } else if (act == 1) {
                        int to = place[0] += r.nextInt(3) - 1;
                        model.onTeleport(ID, to, 0, 0, ground, seq);
                        send(wire, arrives, t, r, () -> {
                            client.head(Math.abs(client.x - to / 32.0D) < 0.03125D ? client.x : to / 32.0D);
                            client.ground = ground;
                        });
                    } else {
                        int v = r.nextInt(3) == 0 ? 0 : r.nextInt(1601) - 800;
                        model.onVelocity(ID, v, 0, 0, seq);
                        send(wire, arrives, t, r, () -> client.velocity = client.motion = v / 8000.0D);
                    }
                }
                while (!arrives.isEmpty() && arrives.peek() <= t) {
                    arrives.poll();
                    wire.poll().run();
                }
                model.packets(acked[0]);
                String at = "seed " + seed + " tick " + t;
                all++;
                if (model.exact(0) || !model.lost(0)) {
                    model.copyBox(0, box, 0);
                    assertTrue(client.x - 0.75D >= box[0] - EPS && client.x + 0.75D <= box[3] + EPS, at + ": at "
                            + client.x + ", box " + box[0] + " to " + box[3]);
                }
                exact += model.exact(0) ? 1 : 0;
                model.tick(false);
                client.tick();
            }
        }
        assertTrue(exact * 5 > all * 2, exact + " of " + all);
    }

    private static void send(Deque<Runnable> wire, Deque<Integer> arrives, int t, Random r, Runnable packet) {
        int least = arrives.isEmpty() ? t : Math.max(t, arrives.peekLast());
        wire.add(packet);
        arrives.add(Math.min(t + 3, least + (r.nextInt(4) == 0 ? 1 : 0)));
    }
}
