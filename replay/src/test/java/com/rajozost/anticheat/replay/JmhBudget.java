package com.rajozost.anticheat.replay;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * What {@code :replay:jmhBudget} fails on ({@code BenchMain}, docs/PERFORMANCE.md "JMH"): a measurement against stored
 * values. A row is {time in ns, bytes, the time's error in ns}.
 *
 * <p>Times are compared as measured, so they are only stored in a file for one machine (CI: the base commit, measured
 * first in the same job). They used to be divided by {@code ReplayBench family=none} of their own run; when that one row
 * was measured 10 % slow in the base, every other row of an unchanged head was 7-22 % over budget.
 */
final class JmhBudget {

    /** Maximum rise over the budget: 10 %. */
    static final double TOLERANCE = 0.10D;
    /** Maximum rise of {@code ModernMovementBench}'s time: the same code differs by up to 48 % between two forks. */
    static final double FORKED_TOLERANCE = 0.50D;
    /** Allocation noise allowed on top of {@link #TOLERANCE}, in bytes. */
    static final double ALLOC_SLACK = 2.0D;
    /** The benchmark whose time depends on the fork: judged by its work. */
    static final String FORKED = "ModernMovementBench.";
    private static final String TIME = " time";

    private JmhBudget() {
    }

    /** The rows over budget, as {@code <row> time} and {@code <row> alloc}; a row without a stored value never is. */
    static List<String> over(Map<String, double[]> measured, Properties stored, String java) {
        List<String> over = new ArrayList<>();
        for (Map.Entry<String, double[]> e : measured.entrySet()) {
            String id = e.getKey();
            double[] v = e.getValue();
            String nanos = stored.getProperty(key(java, id, "nanos"));
            String alloc = stored.getProperty(key(java, id, "alloc"));
            double budgetError = Double.parseDouble(stored.getProperty(key(java, id, "error"), "0"));
            if (nanos != null && overTime(v[0], v[2], Double.parseDouble(nanos), budgetError,
                    id.startsWith(FORKED) ? FORKED_TOLERANCE : TOLERANCE)) {
                over.add(id + TIME);
            }
            if (alloc != null && v[1] > Double.parseDouble(alloc) * (1.0D + TOLERANCE) + ALLOC_SLACK) {
                over.add(id + " alloc");
            }
        }
        return over;
    }

    static boolean anyTime(List<String> over) {
        return over.stream().anyMatch(o -> o.endsWith(TIME));
    }

    /** What is left after a second measurement: a time only if it was over both times. Allocation is exact. */
    static List<String> confirmed(List<String> first, List<String> second) {
        List<String> over = new ArrayList<>(first);
        over.removeIf(o -> o.endsWith(TIME) && !second.contains(o));
        return over;
    }

    /** More than {@code tolerance} over the budget; a run too noisy to tell that apart gets its error on top. */
    private static boolean overTime(double time, double error, double budget, double budgetError, double tolerance) {
        return time - unresolved(time, error) > (budget + unresolved(budget, budgetError)) * (1.0D + tolerance);
    }

    private static double unresolved(double time, double error) {
        return error > time * TOLERANCE ? error : 0.0D;
    }

    static String key(String java, String id, String what) {
        return java + "." + id + "." + what;
    }
}
