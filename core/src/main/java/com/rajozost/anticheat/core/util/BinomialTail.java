package com.rajozost.anticheat.core.util;

/** How unlikely a count is by chance. O(n), no allocation. */
public final class BinomialTail {

    /** Longest window whose binomial coefficients are read from the table; longer ones are summed. */
    private static final int TABLE = 128;
    /** ln(i!): the windows' binomial coefficients in O(1) (#248). */
    private static final double[] LN_FACTORIAL = new double[TABLE + 1];

    static {
        for (int i = 2; i <= TABLE; i++) {
            LN_FACTORIAL[i] = LN_FACTORIAL[i - 1] + Math.log(i);
        }
    }

    private BinomialTail() {
    }

    /** log10 of P(X >= k) for X ~ Binomial(n, p). 0 when certain. */
    public static double log10(int n, int k, double p) {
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
}
