package com.rajozost.anticheat.core.check.lag.lift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** The client's own ticks are not always known, as after a freeze. That is not the same as ticks that came on time. */
class MissingMeasurementsTest {

    private static final double UNKNOWN = -1.0D;

    private final float[] scratch = new float[HitPhases.CAPACITY];
    private final Moods moods = new Moods(scratch);

    private HitPhases block(double keepAlives, double answers, double ticks, double ticksErrorSq) {
        HitPhases block = new HitPhases(scratch);
        for (double[] errors : block.errorSq) {
            Arrays.fill(errors, UNKNOWN);
        }
        set(block, HitPhases.KEEP_ALIVES, keepAlives, 1.0D);
        set(block, HitPhases.ANSWERS, answers, 1.0D);
        set(block, HitPhases.TICKS, ticks, ticksErrorSq);
        return block;
    }

    private static void set(HitPhases block, int kind, double lift, double errorSq) {
        block.lift[kind][HitPhases.DURING] = lift;
        block.errorSq[kind][HitPhases.DURING] = errorSq;
    }

    /** A 1.12 player whose frames take 8 ms longer in fights failed, as most of its blocks had no ticks. */
    @Test
    void framesAreNoHoldWhereTheTicksAreNotKnown() {
        PhaseEvidence during = new PhaseEvidence(HitPhases.DURING, moods);
        for (int i = 0; i < 60; i++) {
            boolean known = i % 4 == 0;
            during.add(block(3.6D, 8.1D, known ? 8.4D : 0.0D, known ? 1.0D : UNKNOWN));
        }
        assertEquals(0.0D, during.best(4.0D).sigmasAbove(4.0D), during.toString());
    }

    /** Nor does a player whose frames never took longer hide a hold behind them. */
    @Test
    void aHoldCountsWithoutTheTicks() {
        PhaseEvidence during = new PhaseEvidence(HitPhases.DURING, moods);
        for (int i = 0; i < 60; i++) {
            during.add(block(20.0D, 20.0D, 0.0D, UNKNOWN));
        }
        LiftEvidence best = during.best(4.0D);
        assertTrue(best.sigmasAbove(4.0D) > 6.0D, during.toString());
        assertTrue(Double.isNaN(during.ownShare(best)));
    }

    /** Fights with a freeze in them made a FakeLag a Backtrack. */
    @Test
    void onlyFightsWithKnownTicksTellWhoseThePacketsAre() {
        FightOdds.Row row = new FightOdds.Row();
        row.count(true, 50.0D, Double.NaN);
        assertTrue(Double.isNaN(row.ownShare()));
        row.count(true, 50.0D, 48.0D);
        row.count(true, 50.0D, Double.NaN);
        assertEquals(0.96D, row.ownShare(), 1e-9D);
        assertEquals(50.0D, row.ms(), 1e-9D);
    }
}
