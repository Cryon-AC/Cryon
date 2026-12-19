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
}
