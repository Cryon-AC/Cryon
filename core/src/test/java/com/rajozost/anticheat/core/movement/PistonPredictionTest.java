package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * PredictionA through piston pushes: a simulated 1.8.9 client ({@link PlayerPhysics} with {@link PistonMotion}, the
 * pair the piston oracle holds to vanilla) walks between pistons that fire at random, over a connection whose packets
 * arrive one to three ticks late and sometimes split between frames, so each move's {@code S24}, echo and end fall
 * anywhere the transactions allow. Every push tick must be judged and explained; a client that ignores the pushes
 * (anti-piston, a velocity cheat's "pistons" option) or that ignores the moving blocks must fail.
 */
class PistonPredictionTest {

    private static final int RADIUS = 5;
    /** Chance per tick that a piston whose last move has ended fires. */
    static double FIRE = Double.parseDouble(System.getProperty("piston.fire", "0.03"));

    /** A piston of the layout: position, facing, sticky. */
    private static final class Piston {
        final int x;
        final int y;
        final int z;
        final int facing;
        final boolean sticky;
        boolean extended;
        Listed last;

        Piston(int x, int y, int z, int facing, boolean sticky) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.facing = facing;
            this.sticky = sticky;
        }
    }

    /** A move the server made: its events' sequences and the cells' states before it. */
    private static final class Listed {
        final PistonMove move;
        final long startSeq;
        final long echoSeq;
        final long endSeq;
        final Map<Long, Integer> before;

        Listed(PistonMove move, long startSeq, long echoSeq, long endSeq, Map<Long, Integer> before) {
            this.move = move;
            this.startSeq = startSeq;
            this.echoSeq = echoSeq;
            this.endSeq = endSeq;
            this.before = before;
        }
    }

    static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (long) y & 0xFFF;
    }

    /** A grid of states (air outside what was set). */
    static final class Grid implements BlockStates {
        final Map<Long, Integer> cells = new HashMap<>();
        /** The client's world of a 1.7 client (ViaRewind). */
        boolean legacy;

        @Override
        public boolean legacy() {
            return legacy;
        }

        void set(int x, int y, int z, int s) {
            cells.put(key(x, y, z), s);
        }

        @Override
        public int state(int x, int y, int z) {
            Integer s = cells.get(key(x, y, z));
            return s == null ? 0 : s;
        }

        /** {@code g} seen with this grid's version. */
        BlockStates legacy(Grid g) {
            if (!legacy) {
                return g;
            }
            return new BlockStates() {
                @Override
                public int state(int x, int y, int z) {
                    return g.state(x, y, z);
                }

                @Override
                public boolean legacy() {
                    return true;
                }
            };
        }

        Grid copy() {
            Grid g = new Grid();
            g.cells.putAll(cells);
            g.legacy = legacy;
            return g;
        }
    }

    /** The server's side: its world (every move ended at once) and the moves the client may be in the middle of. */
    static final class ServerWorld implements PredictionWorld {
        final Grid real;
        final List<Listed> moves = new ArrayList<>();
        private final List<Listed> listed = new ArrayList<>();
        private long acked;

        ServerWorld(Grid real) {
            this.real = real;
        }

        @Override
        public void at(long ackedSequence) {
            acked = ackedSequence;
            listed.clear();
            for (Listed l : moves) {
                if (acked <= l.endSeq) {
                    listed.add(l);
                }
            }
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public int state(int x, int y, int z) {
            long k = key(x, y, z);
            for (Listed l : listed) {
                Integer b = l.before.get(k);
                if (b != null) {
                    return b;
                }
            }
            return real.state(x, y, z);
        }

        @Override
        public int pistonMoves() {
            return listed.size();
        }

        @Override
        public PistonMove pistonMove(int i) {
            return listed.get(i).move;
        }

        @Override
        public int pistonEvent(int i, int event) {
            Listed l = listed.get(i);
            long seq = event == PISTON_START ? l.startSeq : event == PISTON_ECHO ? l.echoSeq : l.endSeq;
            return acked < seq ? PISTON_NO : acked == seq ? PISTON_MAYBE : PISTON_YES;
        }
    }

    /** A packet to the client: a transaction (move null) or a piston event, arriving before client tick {@code at}. */
    private static final class Packet {
        final long seq;
        final Listed move;
        final int event;
        int at;

        Packet(long seq, Listed move, int event) {
            this.seq = seq;
            this.move = move;
            this.event = event;
        }
    }

    enum Client { LEGIT, NO_PUSH, NO_MOVING_BLOCKS }

    static final class Outcome {
        long judged;
        long failed;
        long pushTicks;
        long pushJudged;
        long moves;
        long notJudgedNearPistons;
        double maxLegitOffset;
        String first = "";
        long pistonNanos;
        long pistonTicks;
        long plainNanos;
        long plainTicks;
        final Map<String, Integer> reasons = new HashMap<>();
    }

    static Outcome run(long seed, int ticks, Client kind) {
        return run(seed, ticks, kind, false);
    }

    /** {@code legacy}: a 1.7.10 client, predicted through {@link LegacyBlocks} over the server's world. */
    static Outcome run(long seed, int ticks, Client kind, boolean legacy) {
        Random r = new Random(seed);
        Grid initial = new Grid();
        for (int x = -RADIUS; x <= RADIUS; x++) {
            for (int z = -RADIUS; z <= RADIUS; z++) {
                initial.set(x, 63, z, 1 << 4);
                if (Math.abs(x) == RADIUS || Math.abs(z) == RADIUS) {
                    initial.set(x, 64, z, 1 << 4);
                    initial.set(x, 65, z, 1 << 4);
                }
            }
        }
        List<Piston> pistons = new ArrayList<>();
        // Pushes the player east along z = 0.
        pistons.add(new Piston(-2, 64, 0, 5, false));
        // A sticky piston under the floor: lifts the floor block under the player and pulls it back.
        pistons.add(new Piston(1, 62, 1, 1, true));
        // A sticky piston pushing a row of two blocks north, and pulling the first back.
        pistons.add(new Piston(2, 64, 3, 2, true));
        initial.set(2, 64, 2, 1 << 4);
        initial.set(2, 64, 1, 5 << 4);
        // A piston pushing down from above the player's head height.
        pistons.add(new Piston(2, 66, -1, 0, false));
        for (Piston p : pistons) {
            initial.set(p.x, p.y, p.z, (p.sticky ? 29 : 33) << 4 | p.facing);
        }
        Grid real = initial.copy();
        ServerWorld server = new ServerWorld(real);
        PredictionWorld judged = legacy ? new LegacyBlocks().of(server) : server;
        Grid clientBase = initial.copy();
        clientBase.legacy = legacy;
        PistonMotion client = new PistonMotion();
        client.reset(clientBase);

        PlayerPhysics p = PlayerPhysicsTest.standing(0.5, 64, 0.5);
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        PlayerPhysics ghost = PlayerPhysicsTest.standing(100.5, 200, 100.5);
        Outcome out = new Outcome();

        List<Packet> packets = new ArrayList<>();
        int next = 0;
        long seq = 0;
        int lastArrival = 0;
        long acked = -1;
        float yaw = r.nextFloat() * 360.0F;
        int forward = 1;
        int strafe = 0;
        boolean jump = false;
        int pushesBefore = 0;
        String lastDesc = "";
        java.util.ArrayDeque<String> history = new java.util.ArrayDeque<>();
        for (int tick = 0; tick < ticks; tick++) {
            // Server tick: a transaction, then the piston events written in it.
            seq++;
            int lag = 1 + r.nextInt(3);
            int at = Math.max(lastArrival, tick + lag);
            Packet tr = new Packet(seq, null, -1);
            tr.at = at;
            packets.add(tr);
            List<Packet> events = new ArrayList<>();
            for (Listed l : server.moves) {
                if (l.echoSeq == seq) {
                    events.add(new Packet(seq, l, PredictionWorld.PISTON_ECHO));
                }
                if (l.endSeq == seq) {
                    events.add(new Packet(seq, l, PredictionWorld.PISTON_END));
                }
            }
            for (Piston pi : pistons) {
                boolean free = pi.last == null || acked > pi.last.endSeq + 1;
                if (free && r.nextDouble() < FIRE) {
                    Listed l = fire(real, pi, seq);
                    if (l != null) {
                        server.moves.add(l);
                        events.add(new Packet(seq, l, PredictionWorld.PISTON_START));
                        out.moves++;
                    }
                }
            }
            // Split frames: the events of this tick may come a frame after its transaction.
            int eventsAt = at + (r.nextDouble() < 0.3 ? 1 : 0);
            for (Packet e : events) {
                e.at = eventsAt;
                packets.add(e);
            }
            lastArrival = events.isEmpty() ? at : eventsAt;

            // Client frame: the packets that arrived, in order.
            while (next < packets.size() && packets.get(next).at <= tick) {
                Packet k = packets.get(next++);
                if (k.move == null) {
                    acked = k.seq;
                } else if (k.event == PredictionWorld.PISTON_START) {
                    client.start(k.move.move);
                } else if (k.event == PredictionWorld.PISTON_ECHO) {
                    client.echo(k.move.move);
                } else {
                    client.placed(k.move.move);
                }
            }
            // Client tick: keys, the move, then the tile entities push.
            if (r.nextDouble() < 0.1) {
                forward = r.nextInt(3) - 1;
                strafe = r.nextInt(3) - 1;
            }
            double dist = Math.sqrt(p.x * p.x + p.z * p.z);
            if (dist > 2.5) {
                yaw = (float) Math.toDegrees(Math.atan2(p.x, -p.z)) + (float) r.nextGaussian() * 20.0F;
                forward = 1;
            } else {
                yaw += (float) (r.nextGaussian() * 15.0);
            }
            jump = r.nextDouble() < 0.05;
            p.yaw = yaw;
            BlockStates seen = kind == Client.NO_MOVING_BLOCKS ? clientBase.legacy(real) : client;
            p.tick(seen, forward, strafe, jump, false);
            boolean uncertain = p.uncertain;

            t.unknown = false;
            t.reset = false;
            t.noJudge = uncertain;
            t.exact = true;
            t.x = p.x;
            t.y = p.y;
            t.z = p.z;
            t.yaw = yaw;
            t.onGround = p.onGround;
            t.sprinting = false;
            t.sneaking = false;
            t.itemUse = 0;
            t.attacks = 0;
            server.at(acked);
            long t0 = System.nanoTime();
            predictor.tick(judged, t);
            long spent = System.nanoTime() - t0;
            if (server.pistonMoves() > 0) {
                out.pistonNanos += spent;
                out.pistonTicks++;
            } else {
                out.plainNanos += spent;
                out.plainTicks++;
            }
            boolean pushed = client.pushes > pushesBefore;
            history.addLast(String.format(java.util.Locale.ROOT, "%n  t%d acked %d pos %.5f %.5f %.5f g %b jump %b "
                            + "pushed %b listed %d judged %b off %.4g tol %.3g %s", tick, acked, p.x, p.y, p.z,
                    p.onGround, jump, pushed, server.pistonMoves(), predictor.judged(), predictor.offset(),
                    predictor.tolerance(), predictor.pistonDebug()));
            if (history.size() > 14) {
                history.removeFirst();
            }
            if (pushed) {
                out.pushTicks++;
            }
            if (predictor.judged()) {
                out.judged++;
                if (pushed) {
                    out.pushJudged++;
                }
                if (predictor.offset() > predictor.tolerance()) {
                    out.failed++;
                    if (out.first.isEmpty()) {
                        StringBuilder m = new StringBuilder();
                        for (int i = 0; i < server.pistonMoves(); i++) {
                            PistonMove mv = server.pistonMove(i);
                            m.append(" [").append(mv.x).append(',').append(mv.y).append(',').append(mv.z)
                                    .append(mv.extending ? " ext" : " ret").append(" blocks ").append(mv.blocks())
                                    .append(" ev ").append(server.pistonEvent(i, 0)).append(server.pistonEvent(i, 1))
                                    .append(server.pistonEvent(i, 2)).append(']');
                        }
                        out.first = "seed " + seed + " tick " + tick + " offset " + predictor.offset() + " acked "
                                + acked + " at " + p.x + " " + p.y + " " + p.z + " pushed " + pushed + " moves" + m
                                + " " + predictor.pistonDebug() + " TEs before last update:" + lastDesc + " predicted "
                                + predictor.predictedX() + " " + predictor.predictedY() + " " + predictor.predictedZ()
                                + " ground " + p.onGround + " jump " + jump + diff(client, server, p) + String.join("", history);
                    }
                } else {
                    out.maxLegitOffset = Math.max(out.maxLegitOffset, predictor.offset());
                }
            } else if (server.pistonMoves() > 0) {
                out.notJudgedNearPistons++;
                String why = predictor.pistonDebug() + (uncertain ? " client-uncertain" : "");
                out.reasons.merge(why, 1, Integer::sum);
            }
            pushesBefore = client.pushes;
            lastDesc = client.describe() + " | packets done " + next + " lastPacket "
                    + (next > 0 ? packets.get(next - 1).seq + "/" + packets.get(next - 1).event : "");
            client.tickAfter(kind == Client.NO_PUSH ? ghost : p);
            if (p.y < 60) {
                break;
            }
        }
        return out;
    }

    private static String diff(BlockStates client, BlockStates server, PlayerPhysics p) {
        StringBuilder b = new StringBuilder(" cells client/server:");
        for (int x = (int) Math.floor(p.x) - 2; x <= (int) Math.floor(p.x) + 2; x++) {
            for (int y = (int) Math.floor(p.y) - 2; y <= (int) Math.floor(p.y) + 2; y++) {
                for (int z = (int) Math.floor(p.z) - 2; z <= (int) Math.floor(p.z) + 2; z++) {
                    int c = client.state(x, y, z);
                    int s = server.state(x, y, z);
                    if (c != s) {
                        b.append(' ').append(x).append(',').append(y).append(',').append(z).append('=')
                                .append(c >>> 4).append(':').append(c & 15).append('/').append(s >>> 4).append(':')
                                .append(s & 15);
                    }
                }
            }
        }
        return b.toString();
    }

    /** The server fires a piston: its move from the server's world, which then holds the end of it. */
    private static Listed fire(Grid real, Piston pi, long seq) {
        int ox = PistonMove.offsetX(pi.facing);
        int oy = PistonMove.offsetY(pi.facing);
        int oz = PistonMove.offsetZ(pi.facing);
        boolean extend = !pi.extended;
        List<int[]> moved = new ArrayList<>();
        if (extend) {
            int x = pi.x + ox;
            int y = pi.y + oy;
            int z = pi.z + oz;
            while (real.state(x, y, z) != 0) {
                int s = real.state(x, y, z);
                if (s >>> 4 == 29 || s >>> 4 == 33 || s >>> 4 == 34 || moved.size() == 12) {
                    return null;
                }
                moved.add(new int[] {x, y, z, s});
                x += ox;
                y += oy;
                z += oz;
            }
            if (Math.abs(x) >= RADIUS || Math.abs(z) >= RADIUS) {
                return null;
            }
        } else if (pi.sticky) {
            int x = pi.x + 2 * ox;
            int y = pi.y + 2 * oy;
            int z = pi.z + 2 * oz;
            int s = real.state(x, y, z);
            if (s != 0 && s >>> 4 != 29 && s >>> 4 != 33 && s >>> 4 != 34) {
                moved.add(new int[] {x, y, z, s});
            }
        }
        int[] flat = new int[moved.size() * 4];
        for (int i = 0; i < moved.size(); i++) {
            System.arraycopy(moved.get(i), 0, flat, i * 4, 4);
        }
        PistonMove move = new PistonMove(pi.x, pi.y, pi.z, pi.facing, extend, pi.sticky, flat);
        Map<Long, Integer> before = new HashMap<>();
        Grid after = real;
        // Cells the move changes, with their state before.
        List<long[]> changes = new ArrayList<>();
        int head = 34 << 4 | pi.facing | (pi.sticky ? 8 : 0);
        int base = (pi.sticky ? 29 : 33) << 4 | pi.facing;
        if (extend) {
            for (int i = moved.size() - 1; i >= 0; i--) {
                int[] b = moved.get(i);
                changes.add(new long[] {b[0] + ox, b[1] + oy, b[2] + oz, b[3]});
            }
            for (int[] b : moved) {
                boolean filled = false;
                for (int[] c : moved) {
                    filled |= c[0] + ox == b[0] && c[1] + oy == b[1] && c[2] + oz == b[2];
                }
                if (!filled) {
                    changes.add(new long[] {b[0], b[1], b[2], 0});
                }
            }
            changes.add(new long[] {pi.x + ox, pi.y + oy, pi.z + oz, head});
            changes.add(new long[] {pi.x, pi.y, pi.z, base | 8});
        } else {
            changes.add(new long[] {pi.x, pi.y, pi.z, base});
            changes.add(new long[] {pi.x + ox, pi.y + oy, pi.z + oz, moved.isEmpty() ? 0 : moved.get(0)[3]});
            if (!moved.isEmpty()) {
                changes.add(new long[] {pi.x + 2 * ox, pi.y + 2 * oy, pi.z + 2 * oz, 0});
            }
        }
        for (long[] c : changes) {
            long k = key((int) c[0], (int) c[1], (int) c[2]);
            if (!before.containsKey(k)) {
                before.put(k, after.state((int) c[0], (int) c[1], (int) c[2]));
            }
        }
        for (long[] c : changes) {
            after.set((int) c[0], (int) c[1], (int) c[2], (int) c[3]);
        }
        pi.extended = extend;
        // The S24 now, the echo with the next flush, the end three ticks later.
        Listed l = new Listed(move, seq, seq + 1, seq + 3, before);
        pi.last = l;
        return l;
    }

    @Test
    void legitClientThroughPistonsIsJudgedAndPasses() {
        legit(false);
    }

    /** The same for a 1.7.10 client: its pistons follow 1.7.10's code (PistonMotion's 1.7 branch). */
    @Test
    void legit17ClientThroughPistonsIsJudgedAndPasses() {
        legit(true);
    }

    @Test
    void client17ThatIgnoresPushesFails() {
        long failed = 0;
        long pushes = 0;
        for (long seed = 1; seed <= 20; seed++) {
            failed += run(seed, 1500, Client.NO_PUSH, true).failed;
            pushes += run(seed, 1500, Client.LEGIT, true).pushTicks;
        }
        System.out.printf("1.7 no push: %d failed ticks, the legit client had %d push ticks%n", failed, pushes);
        assertTrue(failed * 2 >= pushes, "failed " + failed + " against " + pushes + " legit push ticks");
    }

    private static void legit(boolean legacy) {
        Outcome sum = new Outcome();
        for (long seed = 1; seed <= 20; seed++) {
            Outcome o = run(seed, 1500, Client.LEGIT, legacy);
            sum.judged += o.judged;
            sum.failed += o.failed;
            sum.pushTicks += o.pushTicks;
            sum.pushJudged += o.pushJudged;
            sum.moves += o.moves;
            sum.notJudgedNearPistons += o.notJudgedNearPistons;
            sum.maxLegitOffset = Math.max(sum.maxLegitOffset, o.maxLegitOffset);
            o.reasons.forEach((k, v) -> sum.reasons.merge(k, v, Integer::sum));
            if (seed > 5) {
                // After the JIT has warmed up.
                sum.pistonNanos += o.pistonNanos;
                sum.pistonTicks += o.pistonTicks;
                sum.plainNanos += o.plainNanos;
                sum.plainTicks += o.plainTicks;
            }
            if (sum.first.isEmpty()) {
                sum.first = o.first;
            }
        }
        System.out.printf((legacy ? "1.7 " : "") + "legit: %d moves, %d push ticks, %d judged (%d push ticks judged), %d failed, %d not judged "
                        + "with a move listed, max legit offset %.3g%n", sum.moves, sum.pushTicks, sum.judged,
                sum.pushJudged, sum.failed, sum.notJudgedNearPistons, sum.maxLegitOffset);
        System.out.println("not judged with a move listed: " + sum.reasons);
        System.out.printf("cost per tick: %.1f us with a piston move listed (%d ticks), %.1f us without (%d ticks)%n",
                sum.pistonNanos / 1000.0 / Math.max(1, sum.pistonTicks), sum.pistonTicks,
                sum.plainNanos / 1000.0 / Math.max(1, sum.plainTicks), sum.plainTicks);
        assertEquals(0, sum.failed, sum.first);
        assertTrue(sum.pushTicks > 100, "pushes: " + sum.pushTicks);
        assertTrue(sum.pushJudged * 10 >= sum.pushTicks * 9, "push ticks judged " + sum.pushJudged + " of "
                + sum.pushTicks);
    }

    @Test
    void clientThatIgnoresPushesFails() {
        long failed = 0;
        long pushes = 0;
        for (long seed = 1; seed <= 20; seed++) {
            failed += run(seed, 1500, Client.NO_PUSH).failed;
            // The same seed's legit client: the pushes the cheat left out (its keys and pistons run alike until the
            // first push it ignores, so this counts the pushes it would have had, roughly).
            pushes += run(seed, 1500, Client.LEGIT).pushTicks;
        }
        System.out.printf("no push: %d failed ticks, the legit client had %d push ticks%n", failed, pushes);
        assertTrue(failed * 2 >= pushes, "failed " + failed + " against " + pushes + " legit push ticks");
    }

    @Test
    void clientThatIgnoresMovingBlocksFails() {
        long failed = 0;
        for (long seed = 1; seed <= 20; seed++) {
            failed += run(seed, 1500, Client.NO_MOVING_BLOCKS).failed;
        }
        System.out.printf("no moving blocks: %d failed%n", failed);
        assertTrue(failed > 0, "a client walking in the server's world through moving blocks passed");
    }
}
