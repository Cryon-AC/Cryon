package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How cut knockbacks add up to a confirmed flag ({@link KnockbackMisses}). */
class KnockbackMissesTest {

    private static final double SMALL = 0.004D;

    private final CheckSettings s = CheckConfig.defaults().get(CheckType.PREDICTION_A);
    private final KnockbackMisses misses = new KnockbackMisses();
    private long knockback;

    private boolean cut() {
        misses.miss(s, 1.0D, SMALL, true, knockback++);
        return misses.rule.buffer() >= s.threshold;
    }

    private void whole(int n) {
        for (int i = 0; i < n; i++) {
            misses.taken(s);
        }
        knockback += n;
    }

    @Test
    void theSecondCutConfirmsHoweverManyWholeOnesLieBetween() {
        assertTrue(!cut(), "one cut alone");
        whole(900);
        assertTrue(cut(), "the second");
    }

    @Test
    void aCutIsForgottenAfterTheMemory() {
        cut();
        whole(KnockbackMisses.MEMORY + 100);
        assertEquals(0.0D, misses.rule.buffer(), 1.0E-9D);
        assertTrue(!cut(), "a single one again");
    }

    @Test
    void oneCutOverSeveralTicksIsOne() {
        double first = misses.miss(s, 1.0D, SMALL, true, 7L);
        double next = misses.miss(s, 1.0D, SMALL, true, 7L);
        assertEquals(s.threshold / 2.0D, first, 1.0E-9D);
        assertEquals(1.0D, next, 1.0E-9D);
        assertTrue(misses.rule.buffer() < s.threshold);
    }

    @Test
    void roundingAndMissesWithoutAShareWeighAsAnyOther() {
        assertEquals(1.0D, misses.miss(s, 1.0D, 3.0E-5D, true, 1L), 1.0E-9D);
        assertEquals(1.0D, misses.miss(s, 1.0D, SMALL, false, 2L), 1.0E-9D);
        whole(200);
        assertEquals(0.0D, misses.rule.buffer(), 1.0E-9D);
    }
}
