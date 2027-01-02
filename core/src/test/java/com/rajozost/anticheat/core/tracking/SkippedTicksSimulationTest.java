package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.latency.LatencyTracker;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The proof that a 1.9+ client skipped no tick before a flying packet ({@link SkippedTicks}: a bound of 0 that is sure),
 * for a client that skips one tick in ten, over connections whose delay moves in the ways a TCP stream's does.
 */
class SkippedTicksSimulationTest {

    private enum Net {
        STEADY, JITTER_20, JITTER_40, JITTER_120, SPIKES, STEPS, RAMPS, WIFI_BURSTS, STALLS, STALLS_THEN_SLOW, STALLS_MOVES_SLOW,
        STALLS_ALL_THE_TIME, DOWN_JITTER, DOWN_SPIKES, SPIKES_BOTH_WAYS, SERVER_LAG, LOSS_BOTH_WAYS
    }

    private static final double[] FPS = {12, 25, 60, 250};
    private static final int MINUTES = 60;

    /** One simulated connection: spans of one tick and with skipped ticks, and how many of each were called one tick. */
    private static final class Count {
        long one;
        long skipped;
        /** Of {@link #skipped}: a bound of 0 by arrival times alone, the final one 0, and the final one too low. */
        long byArrival;
        long wrong;
        long tooFew;
        /** As the last, with one more tick where the line is not steady ({@code PlayerContext.maySkipBeforeTick}). */
        long stillTooFew;
        /** Of {@link #one}: proven, and the line steady. */
        long steady;
        /** Of {@link #steady}: still 0 for the checks that fail a single tick. */
        long spared;
        /** Of {@link #one}: a final bound of 0. */
        long proven;
        /** Ticks the bound allowed beyond those skipped, over all spans. */
        long more;

        void add(Count c) {
            one += c.one;
            skipped += c.skipped;
            byArrival += c.byArrival;
            wrong += c.wrong;
            tooFew += c.tooFew;
            proven += c.proven;
            more += c.more;
            stillTooFew += c.stillTooFew;
            steady += c.steady;
            spared += c.spared;
        }

        @Override
        public String toString() {
            return String.format(java.util.Locale.ROOT, "%d of %d with a skipped tick called one tick (by arrival times "
                    + "alone %d), %d bounded too low, %d with one more on an unsteady line, %.1f %% of the "
                    + "others proven, %.1f %% steady (%.1f %% by the frames too), %.2f ticks too many per span", wrong,
                    skipped, byArrival, tooFew, stillTooFew, 100.0D * proven / one, 100.0D * steady / one,
                    100.0D * spared / one,
                    (double) more / (one + skipped));
        }
    }

    @Test
    void aSkippedTickIsHardlyEverCalledOneTick() {
        Count all = new Count();
        for (Net net : Net.values()) {
            Count sum = new Count();
            for (double fps : FPS) {
                sum.add(run(net, fps, 10));
            }
            all.add(sum);
            System.out.println("skipped ticks, " + net + ": " + sum);
            assertTrue(sum.wrong <= sum.skipped / 250, net + ": " + sum);
            assertTrue(sum.stillTooFew <= sum.skipped / 5000, net + ": " + sum);
            if (net == Net.STEADY || net == Net.DOWN_JITTER || net == Net.SERVER_LAG) {
                assertTrue(sum.proven >= 0.11D * sum.one, net + ": " + sum);
                assertTrue(net == Net.DOWN_JITTER || sum.steady >= 0.07D * sum.one, net + ": " + sum);
            }
        }
        System.out.println("skipped ticks, all: " + all);
        assertTrue(all.byArrival > 80 * all.wrong, "the lag is what tells them apart: " + all);
    }

    /**
     * Where a frame is about as long as a tick, every tick of a second can come more than the slack late until one frame
     * runs two, the first without a packet. The line itself is steady all the while, or makes the frames look shorter.
     */
    @Test
    void aFrameAsLongAsATickHidesNone() {
        for (Net net : new Net[] {Net.STEADY, Net.SERVER_LAG, Net.DOWN_JITTER, Net.DOWN_SPIKES}) {
            Count sum = new Count();
            for (double fps : new double[] {18, 19, 20, 20.5, 21, 22}) {
                sum.add(run(net, fps, 50));
            }
            System.out.println("skipped ticks at 18-22 fps, " + net + ": " + sum);
            assertEquals(0, sum.stillTooFew, net + ": " + sum);
        }
        Count jitter = new Count();
        for (double fps : new double[] {18, 19, 20, 20.5, 21, 22}) {
            jitter.add(run(Net.JITTER_20, fps, 50));
        }
        System.out.println("skipped ticks at 18-22 fps, JITTER_20: " + jitter);
        assertTrue(jitter.stillTooFew <= jitter.skipped / 5000, jitter.toString());
        Count fast = new Count();
        fast.add(run(Net.STEADY, 60, 50));
        fast.add(run(Net.STEADY, 144, 50));
        System.out.println("skipped ticks at 60 and 144 fps, STEADY: " + fast);
        assertTrue(fast.spared >= 0.98D * fast.steady, "short frames show themselves: " + fast);
    }

    private static Count run(Net net, double fps, int skips) {
        Random r = new Random(net.ordinal() * 31L + (long) fps);
        Uplink up = new Uplink(net, r);
        LatencyTracker latency = new LatencyTracker();
        SkippedTicks ticks = new SkippedTicks();
        Count out = new Count();
        // Transactions on their way to the client: when they arrive, and their id.
        ArrayDeque<double[]> down = new ArrayDeque<>();
        double lastDown = 0;
        double downState = 0;
        double downUntil = 0;
        double serverTick = 0;
        int id = 0;
        double clientTick = 200;
        int sincePosition = 0;
        int skipped = 0;
        int packets = 0;
        for (double now = 100; now < MINUTES * 60_000D; now += 1000 / fps * (0.8 + 0.4 * r.nextDouble())) {
            up.move(now);
            if (now >= downUntil && (net == Net.DOWN_SPIKES || net == Net.SPIKES_BOTH_WAYS)) {
                downState = r.nextDouble() < 0.3 ? 50 + r.nextDouble() * 350 : 0;
                downUntil = now + 100 + r.nextDouble() * 600;
            }
            while (serverTick <= now) {
                short tx = (short) -(1 + id++ % 30_000);
                latency.onTransactionSent(tx, nanos(serverTick));
                double delay = 30 + downState + r.nextDouble() * (net == Net.DOWN_JITTER ? 60 : 5);
                if (net == Net.LOSS_BOTH_WAYS) {
                    delay = lossy(r);
                }
                lastDown = Math.max(lastDown, serverTick + delay);
                down.add(new double[]{lastDown, tx});
                serverTick += net == Net.SERVER_LAG && r.nextDouble() < 0.02 ? 100 + r.nextDouble() * 300 : 50;
            }
            // A frame: the packets that arrived are handled first, then the ticks that are due.
            while (!down.isEmpty() && down.peek()[0] <= now) {
                long ack = nanos(up.send(now, false));
                latency.onTransactionAck((short) down.poll()[1], ack);
                ticks.frame(ack);
            }
            for (; clientTick <= now; clientTick += 50) {
                boolean position = ++sincePosition >= 20;
                if (!position && r.nextDouble() * skips < 1.0D) {
                    skipped++;
                    continue;
                }
                if (position) {
                    sincePosition = 0;
                }
                long at = nanos(up.send(now, true));
                long answered = latency.answeredNanos(at);
                if (latency.ackedSequence() != 0) {
                    ticks.answers();
                }
                if (++packets > SkippedTicks.WINDOW) {
                    int bound = ticks.bound(at);
                    int most = ticks.most(bound, at, answered);
                    boolean steady = ticks.steady(at, answered);
                    if (skipped > 0) {
                        out.skipped++;
                        out.byArrival += bound == 0 ? 1 : 0;
                        out.wrong += most == 0 ? 1 : 0;
                        out.tooFew += most < skipped ? 1 : 0;
                        out.stillTooFew += ticks.mostUnsteady(most, at, answered) < skipped ? 1 : 0;
                    } else {
                        out.one++;
                        out.proven += most == 0 ? 1 : 0;
                        out.steady += most == 0 && steady ? 1 : 0;
                        out.spared += most == 0 && ticks.mostUnsteady(most, at, answered) == 0 ? 1 : 0;
                    }
                    out.more += Math.max(0, most - skipped);
                }
                ticks.record(at, answered);
                skipped = 0;
            }
        }
        return out;
    }

    /** 300 ms with 80 ms of jitter each way and 3 % of the packets sent again: what follows waits for them. */
    private static double lossy(Random r) {
        return 110 + r.nextDouble() * 80 + (r.nextDouble() < 0.03 ? 450 : 0);
    }

    private static long nanos(double ms) {
        return 1_000_000_000L + (long) (ms * 1.0E6D);
    }

    /** The way to the server: a delay that moves, in order, and a stall holds everything until it ends. */
    private static final class Uplink {
        private final Net net;
        private final Random r;
        private double last;
        private double until;
        /** SPIKES, STEPS, WIFI_BURSTS: the extra delay. RAMPS: when the delay began to grow. */
        private double state;
        /** When the running stall ends, or -1. */
        private double stallEnd = -1;

        Uplink(Net net, Random r) {
            this.net = net;
            this.r = r;
        }

        void move(double now) {
            if (now < until) {
                return;
            }
            switch (net) {
                case SPIKES:
                case SPIKES_BOTH_WAYS:
                    state = r.nextDouble() < 0.3 ? 50 + r.nextDouble() * 350 : 0;
                    until = now + 100 + r.nextDouble() * 600;
                    break;
                case STEPS:
                    state = 30 + r.nextDouble() * 120;
                    until = now + 1500 + r.nextDouble() * 4000;
                    break;
                case RAMPS:
                    state = now;
                    until = now + 1200 + r.nextDouble() * 2500;
                    break;
                case WIFI_BURSTS:
                    state = r.nextBoolean() ? 20 + r.nextDouble() * 80 : 0;
                    until = now + 20 + r.nextDouble() * 200;
                    break;
                case STALLS:
                case STALLS_THEN_SLOW:
                case STALLS_MOVES_SLOW:
                case STALLS_ALL_THE_TIME:
                    if (stallEnd < 0 && now > 2000 || net == Net.STALLS_ALL_THE_TIME) {
                        stallEnd = now + 300 + r.nextDouble() * 2700;
                        until = stallEnd;
                    } else {
                        stallEnd = -1;
                        until = now + 3000 + r.nextDouble() * 10_000;
                    }
                    break;
                default:
                    until = Double.MAX_VALUE;
            }
        }

        /** When a packet sent at {@code now} arrives. */
        double send(double now, boolean move) {
            double extra;
            switch (net) {
                case JITTER_20:
                    extra = r.nextDouble() * 20;
                    break;
                case JITTER_40:
                    extra = r.nextDouble() * 40;
                    break;
                case JITTER_120:
                    extra = r.nextDouble() * 120;
                    break;
                case LOSS_BOTH_WAYS:
                    extra = lossy(r) - 30;
                    break;
                case RAMPS:
                    extra = (now - state) * 0.12;
                    break;
                case SPIKES:
                case SPIKES_BOTH_WAYS:
                case STEPS:
                case WIFI_BURSTS:
                    extra = state + r.nextDouble() * 3;
                    break;
                default:
                    extra = stallEnd > now ? stallEnd - now : r.nextDouble() * 3;
            }
            double at = Math.max(last, now + 30 + extra);
            // What a stall held up comes one packet at a time instead of at once.
            boolean slow = net == Net.STALLS_THEN_SLOW || net == Net.STALLS_MOVES_SLOW && move;
            if (slow && last > now + 30) {
                at = Math.max(at, last + 8 + r.nextDouble() * 40);
            }
            last = at;
            return at;
        }
    }
}
