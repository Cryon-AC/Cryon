package com.rajozost.anticheat.core.check.shift;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShiftChecksTest {

    private static final long S = 1_000_000_000L;
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final List<Violation> out = new ArrayList<>();
    private final ShiftChecks shift = new ShiftChecks(CheckConfig::defaults, out::add);
    private Random random = new Random(7);
    private long seconds;

    /** One sample of each stream, 10 s apart: aim ~4.5 deg, accuracy ~0.5, cps ~10, ping ~40 ms, plus shifts. */
    private void round(double aim, double accuracy, double cps, double ping) {
        seconds += 10;
        shift.onClientTick(ctx, seconds * S);
        shift.sample(ctx, ShiftChecks.AIM, Math.log(aim) + random.nextGaussian() * 0.2D);
        shift.sample(ctx, ShiftChecks.ACCURACY, accuracy + random.nextGaussian() * 0.08D);
        shift.sample(ctx, ShiftChecks.CLICKS, cps + random.nextGaussian() * 0.8D);
        shift.sample(ctx, ShiftChecks.PING, ping + random.nextGaussian() * 3.0D);
    }

    @Test
    void steadyPlayerNeverFails() {
        // 20 sessions of 2,000 rounds (5.5 h each) of the same play.
        for (int seed = 0; seed < 20; seed++) {
            ShiftChecksTest t = new ShiftChecksTest();
            t.random = new Random(seed);
            for (int i = 0; i < 2000; i++) {
                t.round(4.5D, 0.5D, 10.0D, 40.0D);
            }
            assertTrue(t.out.isEmpty(), () -> t.out.get(0).detail);
        }
    }

    @Test
    void oneMeasurementShiftingAloneIsAChangeOfStyle() {
        for (int i = 0; i < 30; i++) {
            round(4.5D, 0.5D, 10.0D, 40.0D);
        }
        for (int i = 0; i < 30; i++) {
            round(4.5D, 0.5D, 14.0D, 40.0D);
        }
        assertTrue(out.isEmpty());
        assertTrue(shift.maxCusum(ShiftChecks.CLICKS) > ShiftChecks.H);
    }

    @Test
    void auraSwitchedOnShiftsAimAndAccuracyTogether() {
        for (int i = 0; i < 30; i++) {
            round(4.5D, 0.5D, 10.0D, 40.0D);
        }
        assertTrue(out.isEmpty());
        for (int i = 0; i < 10; i++) {
            round(1.5D, 0.8D, 10.0D, 40.0D);
        }
        assertTrue(out.size() >= 1);
        Violation v = out.get(0);
        assertEquals(CheckType.SHIFT_A, v.check);
        assertTrue(v.detail.contains("aim error") && v.detail.contains("accuracy"), v.detail);
        assertTrue(out.size() >= 2 && out.get(out.size() - 1).confirmed, "the second failure confirms");
    }

    @Test
    void nothingIsJudgedBeforeTheStreamsLearnedThePlayer() {
        for (int i = 0; i < ShiftChecks.WARMUP; i++) {
            round(i < 4 ? 4.5D : 1.0D, i < 4 ? 0.5D : 0.95D, 10.0D, 40.0D);
        }
        assertTrue(out.isEmpty());
    }

    @Test
    void cheatThatStaysOnIsRelearnedAfterThreeShifts() {
        for (int i = 0; i < 30; i++) {
            round(4.5D, 0.5D, 10.0D, 40.0D);
        }
        for (int i = 0; i < 200; i++) {
            round(1.5D, 0.8D, 10.0D, 40.0D);
        }
        int failures = out.size();
        for (int i = 0; i < 100; i++) {
            round(1.5D, 0.8D, 10.0D, 40.0D);
        }
        assertEquals(failures, out.size(), "the new level is the player's now");
    }

    /** In-order (TCP) delays of one direction: jitter, and a retransmission of 200-400 ms for a lost packet. */
    private static final class Line {
        final Random r;
        final double oneWay;
        final double jitter;
        final double loss;
        private double t;
        private double up;
        private double down;

        Line(double oneWay, double jitter, double loss, long seed) {
            this.oneWay = oneWay;
            this.jitter = jitter;
            this.loss = loss;
            r = new Random(seed);
        }

        private double delay() {
            double most = 0.0D;
            // Three packets a tick each way, the transaction behind them.
            for (int i = 0; i < 3; i++) {
                double d = oneWay + jitter * (2.0D * r.nextDouble() - 1.0D);
                most = Math.max(most, r.nextDouble() < loss ? d + 200.0D + r.nextInt(201) : d);
            }
            return most;
        }

        /** The last 64 round trips after 10 more seconds, sorted. */
        double[] block() {
            double[] rtt = new double[64];
            for (int i = 0; i < 200; i++) {
                t += 50.0D;
                down = Math.max(down, t + delay());
                // The client's next frame at 100 fps.
                up = Math.max(up, down + 10.0D * r.nextDouble() + delay());
                if (i >= 136) {
                    rtt[i - 136] = up - t;
                }
            }
            java.util.Arrays.sort(rtt);
            return rtt;
        }
    }

    private static final double[][] LINES = {{5, 1, 0}, {30, 5, 0.005}, {75, 15, 0.01}, {150, 40, 0.03}, {40, 30, 0},
            {60, 20, 0.05}, {100, 80, 0.02}};

    private void round(Line line, double hold, double aim, double cps) {
        seconds += 10;
        shift.onClientTick(ctx, seconds * S);
        if (aim > 0.0D) {
            shift.sample(ctx, ShiftChecks.AIM, Math.log(aim) + random.nextGaussian() * 0.2D);
        }
        shift.sample(ctx, ShiftChecks.CLICKS, cps + random.nextGaussian() * 0.8D);
        double[] rtt = line.block();
        shift.ping(ctx, rtt[0] + hold, rtt[16] - rtt[0]);
    }

    /** #345: a player whose click rate comes and goes, on a line whose fastest round trip moves by itself. */
    @Test
    void jitterAndPacketLossAreNoPingShift() {
        for (double[] l : LINES) {
            for (int seed = 0; seed < 20; seed++) {
                ShiftChecksTest t = new ShiftChecksTest();
                t.random = new Random(seed);
                Line line = new Line(l[0], l[1], l[2], seed);
                for (int i = 0; i < 1000; i++) {
                    t.round(line, 0.0D, 0.0D, i / 15 % 2 == 0 ? 7.0D : 12.0D);
                }
                assertTrue(t.out.isEmpty(), () -> java.util.Arrays.toString(l) + ": " + t.out.get(0).detail);
                assertTrue(t.shift.maxCusum(ShiftChecks.CLICKS) > ShiftChecks.H);
            }
        }
    }

    @Test
    void lagSwitchedOnWithAnAimAssistFails() {
        for (double[] l : LINES) {
            if (l[2] > 0.03D) {
                // 5 % loss: the fastest round trip of this line moves by more than the cheat's 80 ms.
                continue;
            }
            for (int seed = 0; seed < 10; seed++) {
                ShiftChecksTest t = new ShiftChecksTest();
                t.random = new Random(seed);
                Line line = new Line(l[0], l[1], l[2], seed);
                for (int i = 0; i < 40; i++) {
                    t.round(line, 0.0D, 4.5D, 10.0D);
                }
                assertTrue(t.out.isEmpty());
                for (int i = 0; i < 12; i++) {
                    t.round(line, 80.0D, 1.5D, 10.0D);
                }
                assertTrue(!t.out.isEmpty() && t.out.get(0).detail.contains("ping floor"), java.util.Arrays.toString(l)
                        + " seed " + seed + ": " + t.shift.summary());
            }
        }
    }

    @Test
    void oneShiftCountsForOneFailureOnly() {
        for (int i = 0; i < 30; i++) {
            round(4.5D, 0.5D, 10.0D, 40.0D);
        }
        // One step of the ping that settles at once, and a click rate that stays up.
        round(4.5D, 0.5D, 16.0D, 100.0D);
        for (int i = 0; i < 5; i++) {
            round(4.5D, 0.5D, 16.0D, 40.0D);
        }
        assertEquals(1, out.size(), out.toString());
    }
}
