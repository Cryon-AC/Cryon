package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;

import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A client whose ticks are known, behind lines that are not: how many ticks it took from one click to the next. */
class TickStreamTest {

    private static final double MS = 1_000_000D;
    private static final int TICKS = 40_000;
    private static final int CLICK_EVERY = 4;

    private static final class Event {
        private final double time;
        private final long number;
        private final Runnable what;

        private Event(double time, long number, Runnable what) {
            this.time = time;
            this.number = number;
            this.what = what;
        }
    }

    private static final class Line implements TickStream.Listener, PlayerContext.TickListener,
            PlayerContext.TransactionListener {

        private final Random r = new Random(11L);
        private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        private final TickStream stream = new TickStream(this);
        private final PriorityQueue<Event> events = new PriorityQueue<>(
                Comparator.<Event>comparingDouble(e -> e.time).thenComparingLong(e -> e.number));
        private long number;
        private final int protocol;
        private final double jitter;
        private final double idle;
        private final double hitches;
        private final long[] truth = new long[TICKS];
        private final long[] counted = new long[TICKS];
        private final boolean[] certain = new boolean[TICKS];
        private int sent;
        private int got;
        /** The longest one was held back, ns. */
        private long waited;
        private double now;
        private double upFree;
        private double downFree;
        private double frame;
        private int inbox;
        private int answered;

        private Line(int protocol, double jitter, double idle, double hitches) {
            this.protocol = protocol;
            this.jitter = jitter;
            this.idle = idle;
            this.hitches = hitches;
        }

        private void at(double time, Runnable what) {
            events.add(new Event(time, number++, what));
        }

        private double late() {
            return 25D - jitter * Math.log(1D - r.nextDouble());
        }

        private long nanos() {
            return (long) ((now + 1000D) * MS);
        }

        private void up(Runnable what) {
            upFree = Math.max(upFree + 0.001D, now + late());
            at(upFree, what);
        }

        private void server(int n) {
            at(13D + 50.005D * (n + 1), () -> server(n + 1)); // it drifts against the client's ticks
            player.serverTransaction(nanos(), 0, (short) (-1 - n % 30_000), false);
            downFree = Math.max(downFree + 0.001D, now + late());
            at(downFree, () -> inbox++);
        }

        /** Frames 7 ms apart; each answers what has come, then runs the ticks that are due. */
        private void frame(long tick) {
            for (; inbox > 0; inbox--) {
                int n = answered++;
                up(() -> player.clientTransaction(nanos(), 0, (short) (-1 - n % 30_000), true));
            }
            long next = tick;
            for (; 50D * next <= now; next++) {
                tick(next);
            }
            long then = next;
            frame = now + 7D + (r.nextDouble() < hitches * 0.007D ? 40D + 120D * r.nextDouble() : 0D);
            at(frame, () -> frame(then));
        }

        private void tick(long tick) {
            if (tick % CLICK_EVERY == 0L) {
                int id = sent++;
                truth[id] = tick;
                up(() -> stream.event(player, 0, id, 0, nanos()));
            }
            if (r.nextDouble() >= idle) {
                float yaw = tick % 360L;
                up(() -> {
                    player.clientFlying(nanos(), false, 0D, 0D, 0D, true, yaw, 0F, true);
                    if (protocol == Protocols.V1_21_11) {
                        player.clientTickEnd(nanos());
                    }
                });
            }
        }

        private void run() {
            player.serverVersion(nanos(), Protocols.V1_21_11);
            player.clientVersion(nanos(), protocol);
            player.serverJoinGame(nanos(), 1);
            player.addListeners(this);
            at(1D, () -> server(0));
            at(2D, () -> frame(1L));
            while (now < 50D * (TICKS - 1)) {
                Event next = events.poll();
                now = Math.max(now, next.time);
                next.what.run();
            }
        }

        @Override
        public void onEvent(PlayerContext player, int kind, long value, int extra, long nanos) {
            got = (int) value;
            waited = Math.max(waited, nanos() - nanos);
            counted[got] = stream.grid().open();
        }

        @Override
        public void onTickClosed(PlayerContext player, boolean idle) {
            TickGrid grid = stream.grid();
            if (got > 0 && counted[got] == grid.last()) {
                certain[got] = true;
                for (long t = Math.max(counted[got - 1], grid.last() - 60L); t <= grid.last(); t++) {
                    certain[got] &= grid.single(t);
                }
            }
        }

        @Override
        public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
            stream.acked(player, sequence, rttNanos, nanos);
        }

        @Override
        public void onClientTick(PlayerContext player, long nanos) {
            stream.tick(player, nanos);
        }

        /** Spans known for certain, and those of them that were wrong: too short, too long. */
        private double[] result() {
            int known = 0;
            int fewer = 0;
            int more = 0;
            for (int i = 1; i <= got; i++) {
                if (certain[i]) {
                    long off = counted[i] - counted[i - 1] - (truth[i] - truth[i - 1]);
                    known++;
                    fewer += off < 0L ? 1 : 0;
                    more += off > 0L ? 1 : 0;
                }
            }
            return new double[]{known / (double) got, fewer / (double) known, more / (double) known};
        }
    }

    /** {@code known}: this share of the spans at least, and no more than {@code wrong} of those counted wrong. */
    private static void line(double jitter, double idle, double known, double wrong) {
        Line line = new Line(Protocols.V1_20, jitter, idle, 0.05D);
        line.run();
        double[] is = line.result();
        String all = String.format("jitter %.1f idle %.2f: known %.3f, too short %.4f, too long %.4f", jitter, idle, is[0],
                is[1], is[2]);
        assertTrue(is[0] >= known, all);
        assertTrue(is[1] + is[2] <= wrong, all);
    }

    @Test
    void aSteadyLineLosesNothing() {
        line(1.5D, 0.05D, 0.98D, 0.003D);
        line(1.5D, 0.3D, 0.9D, 0.006D);
    }

    /** One that moves in every tick is counted exactly, however late its packets come. */
    @Test
    void jitterHidesNoTickOfOneThatMoves() {
        for (double jitter : new double[]{10D, 20D, 40D}) {
            line(jitter, 0D, 0.95D, 0.002D);
        }
        line(60D, 0D, 0.8D, 0.002D);
    }

    @Test
    void mostTicksAreFoundBetweenIdleOnes() {
        line(10D, 0.05D, 0.85D, 0.01D);
        line(20D, 0.05D, 0.75D, 0.01D);
        line(40D, 0.05D, 0.65D, 0.08D);
    }

    /** What is not certain is not said: one that leaves out many ticks, far apart packets on a bad line. */
    @Test
    void whatCannotBeKnownIsNotCertain() {
        Line line = new Line(Protocols.V1_20, 40D, 0.3D, 0.05D);
        line.run();
        assertTrue(line.result()[0] < 0.1D);
    }

    /** A client that ends every tick with a packet is counted by those, and told at once. */
    @Test
    void newClientsAreToldAtOnce() {
        for (int protocol : new int[]{Protocols.V1_8, Protocols.V1_21_11}) {
            Line line = new Line(protocol, 40D, 0D, 0.05D);
            line.run();
            double[] is = line.result();
            assertTrue(is[0] > 0.97D, protocol + " known " + is[0]);
            assertEquals(0D, is[1] + is[2], protocol + " " + is[1]);
            assertEquals(0L, line.waited);
        }
    }
}
