package com.rajozost.anticheat.core.util;

/** How likely chance alone gives at least so many. No allocation. */
public final class Chance {

    /** Binomial coefficients of up to this many are O(1). */
    private static final int TABLE = 300;
    /** ln(i!) for i up to {@link #TABLE}. */
    private static final double[] LN_FACTORIAL = new double[TABLE + 1];

    static {
        for (int i = 2; i <= TABLE; i++) {
            LN_FACTORIAL[i] = LN_FACTORIAL[i - 1] + Math.log(i);
        }
    }

    private Chance() {
    }

    /** log10 of P(X >= k) for X ~ Binomial(n, p): of {@code n}, each with chance {@code p}. 0 when certain. O(n). */
    public static double log10Binomial(int n, int k, double p) {
        if (k <= 0 || p >= 1.0D) {
            return 0.0D;
        }
        if (p <= 0.0D) {
            return Double.NEGATIVE_INFINITY;
        }
        // Terms from i = k upwards, scaled by the first: t(i+1) = t(i) * (n - i) / (i + 1) * p / (1 - p).
        double lnFirst = lnChoose(n, k) + k * Math.log(p) + (n - k) * Math.log1p(-p);
        double sum = 1.0D;
        double term = 1.0D;
        double ratio = p / (1.0D - p);
        for (int i = k; i < n; i++) {
            term *= (double) (n - i) / (i + 1) * ratio;
            sum += term;
        }
        return Math.min(0.0D, (lnFirst + Math.log(sum)) / Math.log(10.0D));
    }

    /**
     * The same where the chance itself is only known from {@code hits} and {@code misses} seen before, a prior of both
     * included (X beta-binomial): few of them leave room for a much higher one. O(n).
     */
    public static double log10BetaBinomial(int n, int k, double hits, double misses) {
        if (k <= 0) {
            return 0.0D;
        }
        double lnFirst = lnChoose(n, k);
        for (int i = 0; i < n; i++) {
            lnFirst += Math.log((i < k ? hits + i : misses + i - k) / (hits + misses + i));
        }
        // Terms from i = k upwards, scaled by the first, as above.
        double sum = 1.0D;
        double term = 1.0D;
        for (int i = k; i < n; i++) {
            term *= (double) (n - i) / (i + 1) * (hits + i) / (misses + n - i - 1);
            sum += term;
        }
        return Math.min(0.0D, (lnFirst + Math.log(sum)) / Math.log(10.0D));
    }

    private static double lnChoose(int n, int k) {
        if (n <= TABLE) {
            return LN_FACTORIAL[n] - LN_FACTORIAL[k] - LN_FACTORIAL[n - k];
        }
        double r = 0.0D;
        for (int i = 1; i <= k; i++) {
            r += Math.log((double) (n - k + i) / i);
        }
        return r;
    }

    /** P(X >= k) for X Poisson: where {@code expected} are usual. O(k). */
    public static double poisson(long k, double expected) {
        double term = Math.exp(-expected);
        double fewer = 0.0D;
        for (int i = 0; i < k; i++) {
            fewer += term;
            term *= expected / (i + 1);
        }
        return 1.0D - fewer;
    }

    /** P(X >= k) for X negative binomial: failures before the {@code r}th success, each with chance {@code p}. O(k). */
    public static double negativeBinomial(int k, double r, double p) {
        double term = Math.pow(p, r);
        double fewer = 0.0D;
        for (int i = 0; i < k; i++) {
            fewer += term;
            term *= (i + r) / (i + 1) * (1.0D - p);
        }
        return Math.max(0.0D, 1.0D - fewer);
    }
}
