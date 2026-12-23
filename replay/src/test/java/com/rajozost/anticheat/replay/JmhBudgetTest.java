package com.rajozost.anticheat.replay;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link JmhBudget} on the CI run that failed main 67f73630 without a slower check: the base, and the head measured
 * twice, in JMH's own units (ms per trace set, ns per op).
 */
class JmhBudgetTest {

    private static final String JAVA = "17";
    private static final String[] ROWS = {"none", "all", "Prediction", "Combat", "HitValidator", "BacktrackWait",
            "BacktrackStep", "Lag", "Wall", "KillAura", "lag=0", "lag=1"};
    private static final double[] BASE = {86.275, 702.165, 495.541, 81.649, 79.473, 87.713, 85.519, 86.995, 86.520,
            128.337, 22.998, 1614.323};
    private static final double[] BASE_ERROR = {1.411, 30.973, 8.025, 0.885, 1.454, 2.069, 1.436, 0.942, 1.913, 2.073,
            0.625, 38.061};
    private static final double[] HEAD = {78.258, 682.170, 499.827, 81.496, 80.054, 86.360, 85.731, 86.245, 86.985,
            129.965, 23.095, 1566.375};
    private static final double[] HEAD_ERROR = {0.952, 13.723, 7.040, 1.111, 1.494, 3.568, 1.080, 2.163, 1.199, 1.581,
            0.284, 73.112};
    private static final double[] AGAIN = {85.842, 762.225, 529.636, 89.499, 87.810, 93.418, 88.842, 87.085, 91.256,
            137.462, 23.974, 1688.536};
    private static final double[] AGAIN_ERROR = {3.091, 12.023, 5.170, 2.774, 1.471, 5.814, 4.657, 2.557, 3.843, 2.049,
            0.339, 13.172};
    private static final double BYTES = 403.3;

    @Test
    void theRunThatFailedWithoutASlowerCheckPasses() {
        assertEquals(Collections.emptyList(), over(HEAD, HEAD_ERROR, "", 1.0));
    }

    /** The second measurement of the same head, on a runner that had become about 5 % slower, fails nothing alone. */
    @Test
    void aTimeOverOnlyOnceIsNoise() {
        List<String> second = over(AGAIN, AGAIN_ERROR, "", 1.0);
        assertEquals(Collections.singletonList("HitValidator time"), second);
        assertEquals(Collections.emptyList(), JmhBudget.confirmed(over(HEAD, HEAD_ERROR, "", 1.0), second));
        assertEquals(Collections.emptyList(), JmhBudget.confirmed(second, over(HEAD, HEAD_ERROR, "", 1.0)));
    }

    @Test
    void aFamilyTwelvePercentSlowerFails() {
        for (String row : new String[] {"Prediction", "Combat", "HitValidator", "BacktrackStep", "Wall", "KillAura",
                "lag=0"}) {
            List<String> first = over(HEAD, HEAD_ERROR, row, 1.12);
            assertEquals(Collections.singletonList(row + " time"), first);
            assertEquals(first, JmhBudget.confirmed(first, over(AGAIN, AGAIN_ERROR, row, 1.12)));
        }
    }

    /** Dividing by a row of the same run hid this: the shared context slower, every row with it. */
    @Test
    void everythingSlowerFails() {
        Map<String, double[]> head = run(BASE, BASE_ERROR, "", 1.0);
        for (double[] v : head.values()) {
            v[0] *= 1.12;
        }
        assertEquals(ROWS.length, JmhBudget.over(head, stored(), JAVA).size());
    }

    @Test
    void allocationIsExactAndNeedsNoSecondRun() {
        Map<String, double[]> head = run(HEAD, HEAD_ERROR, "", 1.0);
        head.get("Wall")[1] = BYTES * 1.10 + 1.9;
        assertEquals(Collections.emptyList(), JmhBudget.over(head, stored(), JAVA));
        head.get("Wall")[1] = BYTES * 1.10 + 2.1;
        List<String> over = JmhBudget.over(head, stored(), JAVA);
        assertEquals(Collections.singletonList("Wall alloc"), over);
        assertEquals(over, JmhBudget.confirmed(over, Collections.<String>emptyList()));
    }

    /** The committed file holds no times: they are another machine's. */
    @Test
    void withoutAStoredTimeOnlyAllocationIsJudged() {
        Properties stored = stored();
        for (String row : ROWS) {
            stored.remove(JmhBudget.key(JAVA, row, "nanos"));
        }
        Map<String, double[]> head = run(HEAD, HEAD_ERROR, "Wall", 3.0);
        head.get("Lag")[1] = 2 * BYTES;
        assertEquals(Collections.singletonList("Lag alloc"), JmhBudget.over(head, stored, JAVA));
    }

    @Test
    void modernMovementTimeMayRiseHalf() {
        String row = JmhBudget.FORKED + "tick client=legit protocol=340";
        Properties stored = new Properties();
        stored.setProperty(JmhBudget.key(JAVA, row, "nanos"), "10000");
        Map<String, double[]> head = new LinkedHashMap<>();
        head.put(row, new double[] {14900, 0, 100});
        assertTrue(JmhBudget.over(head, stored, JAVA).isEmpty());
        head.put(row, new double[] {15100, 0, 100});
        assertEquals(Arrays.asList(row + " time"), JmhBudget.over(head, stored, JAVA));
    }

    private static List<String> over(double[] times, double[] errors, String slowed, double factor) {
        return JmhBudget.over(run(times, errors, slowed, factor), stored(), JAVA);
    }

    private static Map<String, double[]> run(double[] times, double[] errors, String slowed, double factor) {
        Map<String, double[]> run = new LinkedHashMap<>();
        for (int i = 0; i < ROWS.length; i++) {
            run.put(ROWS[i], new double[] {times[i] * (ROWS[i].equals(slowed) ? factor : 1.0), BYTES, errors[i]});
        }
        return run;
    }

    private static Properties stored() {
        Properties stored = new Properties();
        for (int i = 0; i < ROWS.length; i++) {
            stored.setProperty(JmhBudget.key(JAVA, ROWS[i], "nanos"), Double.toString(BASE[i]));
            stored.setProperty(JmhBudget.key(JAVA, ROWS[i], "error"), Double.toString(BASE_ERROR[i]));
            stored.setProperty(JmhBudget.key(JAVA, ROWS[i], "alloc"), Double.toString(BYTES));
        }
        return stored;
    }
}
