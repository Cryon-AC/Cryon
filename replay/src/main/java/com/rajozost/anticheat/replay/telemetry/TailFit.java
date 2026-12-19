package com.rajozost.anticheat.replay.telemetry;

/**
 * Peaks over threshold: a generalized Pareto distribution fitted to the exceedances of the largest legit values over
 * a threshold, and the level that legit play would pass at a chosen rate. Fitted with probability-weighted moments
 * (Hosking and Wallis 1987), which stay stable for the small, bounded tails anticheat measurements have
 * ({@code xi < 0}: a hard ceiling at {@code u - sigma / xi}).
 */
public final class TailFit {

    /** Fewer exceedances than this give no fit. */
    public static final int MIN_EXCEEDANCES = 10;

    /** The threshold (largest value not in the tail). */
    public final double u;
    /** Exceedances over {@link #u} used. */
    public final int k;
    public final double xi;
    public final double sigma;

    private TailFit(double u, int k, double xi, double sigma) {
        this.u = u;
        this.k = k;
        this.xi = xi;
        this.sigma = sigma;
    }

    /**
     * Fits the tail of {@code ascending} (the largest values seen, ascending) out of {@code n} values in all. Uses the
     * top 10 % of {@code n} (at least {@link #MIN_EXCEEDANCES}), at most all kept values but the smallest, which is
     * the threshold. Null when there are too few values.
     */
    public static TailFit fit(double[] ascending, long n) {
        int size = ascending.length;
        if (size < MIN_EXCEEDANCES + 1) {
            return null;
        }
        int k = (int) Math.min(size - 1L, Math.max(MIN_EXCEEDANCES, Math.round(0.1D * n)));
        double u = ascending[size - k - 1];
        double[] y = new double[k];
        for (int i = 0; i < k; i++) {
            y[i] = ascending[size - k + i] - u;
        }
        double a0 = 0.0D;
        double a1 = 0.0D;
        for (int j = 0; j < k; j++) {
            a0 += y[j];
            a1 += (1.0D - (j + 1 - 0.35D) / k) * y[j];
        }
        a0 /= k;
        a1 /= k;
        if (a0 <= 0.0D) {
            // Every tail value equals the threshold (a discrete measurement): no spread above it.
            return new TailFit(u, k, 0.0D, 0.0D);
        }
        double d = a0 - 2.0D * a1;
        double xi = d > 0.0D ? 2.0D - a0 / d : Double.NaN;
        double sigma = d > 0.0D ? 2.0D * a0 * a1 / d : Double.NaN;
        if (Double.isNaN(xi) || xi >= 0.5D || !(sigma > 0.0D)) {
            // Outside the range PWM handles: an exponential tail with the same mean.
            xi = 0.0D;
            sigma = a0;
        }
        return new TailFit(u, k, xi, sigma);
    }

    /** P(value > u + y | value > u). */
    public double survival(double y) {
        if (y <= 0.0D) {
            return 1.0D;
        }
        if (sigma <= 0.0D) {
            return 0.0D;
        }
        if (Math.abs(xi) < 1e-9) {
            return Math.exp(-y / sigma);
        }
        double base = 1.0D + xi * y / sigma;
        return base <= 0.0D ? 0.0D : Math.pow(base, -1.0D / xi);
    }

    /**
     * The level the tail passes with probability {@code p} per tail value: {@code u} when {@code p >= 1} (the data
     * allow no level below the threshold), the upper end point at most when {@code xi < 0}.
     */
    public double level(double p) {
        if (p >= 1.0D || sigma <= 0.0D) {
            return u;
        }
        if (p <= 0.0D) {
            return xi < 0.0D ? endPoint() : Double.POSITIVE_INFINITY;
        }
        if (Math.abs(xi) < 1e-9) {
            return u - sigma * Math.log(p);
        }
        return u + sigma / xi * (Math.pow(p, -xi) - 1.0D);
    }

    /** The highest value the fitted tail allows ({@code xi < 0}), else infinity. */
    public double endPoint() {
        return xi < 0.0D ? u - sigma / xi : Double.POSITIVE_INFINITY;
    }

    /**
     * The level legit sessions pass at most {@code ratePerHour} times per player hour: with {@code k} tail values
     * among all sessions, {@code k * survival(x - u) = ratePerHour * hours}.
     */
    public double levelForRate(double ratePerHour, double hours) {
        return level(ratePerHour * hours / k);
    }
}
