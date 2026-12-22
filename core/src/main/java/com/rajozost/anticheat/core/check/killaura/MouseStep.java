package com.rajozost.anticheat.core.check.killaura;

/**
 * The player's mouse step: the angle one mouse count turns the camera. In 1.8.9
 * ({@code EntityRenderer.updateCameraAndRender}, {@code Entity.setAngles}) every frame adds
 * {@code 0.15 * (float) (counts * f1)} degrees with {@code f1 = f * f * f * 8} and {@code f = sensitivity * 0.6 + 0.2},
 * rounded to float. So the rotation between two ticks is a whole number of steps {@code 0.15 * f1}, up to the float
 * rounding of the angle in each frame. Sensitivity 0 to 200 % gives steps from 0.0096 to 1.2 degrees.
 *
 * <p>The step is estimated from pitch changes outside combat (pitch stays within +-90 degrees, so its float rounding
 * is tiny): the largest step that nearly every sample is a whole multiple of, refined by least squares, unless a
 * smaller step that is itself one of the samples fits more of them.
 */
public final class MouseStep {

    static final double MIN_STEP = 0.15D * 0.064D * 0.999D;
    static final double MAX_STEP = 0.15D * 8.0D * 1.001D;
    /**
     * Float rounding allowed in one tick's pitch change: half an ulp of a pitch near 90 degrees per frame in which the
     * mouse moved, for about 80 such frames. The real corpus stays below a sixth of it.
     */
    public static final double PITCH_TOLERANCE = 3.0e-4D;
    /** Yaw is unbounded, so its rounding grows with its magnitude: this many ulps of the larger yaw. */
    static final int YAW_TOLERANCE_ULPS = 64;
    static final int CAPACITY = 32;
    static final int MIN_SAMPLES = 24;
    static final double MIN_FIT = 0.95D;
    private static final int MAX_DIVISOR = 64;
    private static final int BASES = 3;
    /** {@link #commonStep} tries the smallest value divided by at most this many steps. */
    private static final int MAX_COMMON_DIVISOR = 2048;

    private final double[] samples = new double[CAPACITY];
    /** Scratch for {@link #smallest}. */
    private final double[] bases = new double[BASES];
    private int count;
    private int next;
    private int addedSinceFit;
    private double step;
    private double stepError;
    private int changes;
    private int fits;

    /** The estimated step in degrees, or 0 if unknown. */
    public double step() {
        return step;
    }

    public boolean known() {
        return step > 0.0D;
    }

    /** Bound on the error of {@link #step()} (of the samples' fit). */
    double stepError() {
        return stepError;
    }

    /** Counts the times the step was replaced by a different one (sensitivity changed), not refined. */
    public int changes() {
        return changes;
    }

    /** Counts the successful fits (a step was found or refined). */
    public int fits() {
        return fits;
    }

    /** Adds the magnitude of a pitch change seen outside combat (larger than the tolerance). */
    public void add(double magnitude) {
        samples[next] = magnitude;
        next = (next + 1) % CAPACITY;
        if (count < CAPACITY) {
            count++;
        }
        addedSinceFit++;
    }

    int samples() {
        return count;
    }

    /**
     * Re-fits the step when enough new samples arrived: the largest step that the samples fit, so an estimate that
     * fell to a fraction of the real step while odd samples were in the window (a zoom that scales the mouse) recovers
     * once they are gone. Keeps the old step if nothing fits, so a period of smoothed camera movement does not erase
     * it.
     */
    public void update() {
        if (count < MIN_SAMPLES || addedSinceFit < CAPACITY / 4) {
            return;
        }
        addedSinceFit = 0;
        search();
    }

    /** Distance in degrees from {@code delta} to the nearest whole multiple of {@code step / divisor}. */
    double residual(double delta, int divisor) {
        double s = step / divisor;
        double k = Math.rint(delta / s);
        return Math.abs(delta - k * s);
    }

    /** Tolerance for {@code delta}: the rounding allowance plus the estimate's error times the number of steps. */
    double tolerance(double delta, double rounding) {
        return rounding + Math.abs(delta) / step * stepError;
    }

    private void search() {
        double best = 0.0D;
        double bestError = 0.0D;
        int bestFit = 0;
        boolean bestObserved = false;
        double[] bases = smallest(BASES, this.bases);
        for (double base : bases) {
            if (!(base > 0.0D)) {
                continue;
            }
            int maxDivisor = Math.min(MAX_DIVISOR, (int) Math.floor(base / MIN_STEP));
            for (int n = 1; n <= maxDivisor; n++) {
                double candidate = base / n;
                if (candidate > MAX_STEP || candidate <= best) {
                    continue;
                }
                double refined = leastSquares(candidate);
                if (!(refined > 0.0D)) {
                    continue;
                }
                double err = error(refined);
                int fit = fitCount(refined, err);
                if (fit >= MIN_FIT * count) {
                    // Larger divisors give smaller steps; the first fit is the largest for this base. A larger step
                    // from a later base replaces a smaller one that fits more samples only if the smaller one was
                    // never seen as a sample itself (a zoom's fraction of the step): a real one-step change left out
                    // of twice the step (0.95 of 32 allows one) must not lock the estimate onto the double.
                    if (best <= 0.0D || fit >= bestFit || !bestObserved) {
                        best = refined;
                        bestError = err;
                        bestFit = fit;
                        bestObserved = n == 1;
                    }
                    break;
                }
            }
        }
        if (best > 0.0D) {
            if (known() && Math.abs(best - step) > PITCH_TOLERANCE) {
                changes++;
            }
            step = best;
            stepError = bestError;
            fits++;
        }
    }

    /** Least-squares step given the multiples implied by {@code guess}, iterated twice. */
    private double leastSquares(double guess) {
        double s = guess;
        for (int iteration = 0; iteration < 2; iteration++) {
            double num = 0.0D;
            double den = 0.0D;
            for (int i = 0; i < count; i++) {
                double k = Math.rint(samples[i] / s);
                if (k < 1.0D) {
                    continue;
                }
                double fitError = Math.abs(samples[i] - k * s);
                if (fitError > PITCH_TOLERANCE + k * s * 1e-3D) {
                    // Not a multiple of this guess; leave it out of the fit.
                    continue;
                }
                num += k * samples[i];
                den += k * k;
            }
            if (den == 0.0D) {
                return 0.0D;
            }
            s = num / den;
        }
        return s >= MIN_STEP && s <= MAX_STEP ? s : 0.0D;
    }

    /** Bound on the least-squares error: twice the rounding allowance over the root of the summed squared multiples. */
    private double error(double s) {
        double den = 0.0D;
        for (int i = 0; i < count; i++) {
            double k = Math.rint(samples[i] / s);
            den += k * k;
        }
        return den == 0.0D ? Double.POSITIVE_INFINITY : 2.0D * PITCH_TOLERANCE / Math.sqrt(den);
    }

    private int fitCount(double s, double err) {
        int fit = 0;
        for (int i = 0; i < count; i++) {
            double k = Math.rint(samples[i] / s);
            if (k >= 1.0D && Math.abs(samples[i] - k * s) <= PITCH_TOLERANCE + k * err) {
                fit++;
            }
        }
        return fit;
    }

    /**
     * True if all {@code n} values (positive angle changes, each with its own rounding allowance) are whole multiples
     * of one step between {@link #MIN_STEP} and {@link #MAX_STEP}: the changes a mouse makes at some sensitivity. The
     * smallest value fixes the candidate steps; each further value, in ascending order, must fit within its rounding
     * plus the candidate's remaining error, and refines the candidate by least squares. Random angles of an aura fit
     * with a chance of roughly {@code (2 * rounding / step)^(n - 1)} per candidate, so a handful of values settles it.
     */
    static boolean commonStep(double[] values, double[] rounding, int n) {
        return commonStep(values, rounding, n, new double[n], new double[n]);
    }

    /** {@link #commonStep(double[], double[], int)} sorting into the given scratch arrays (at least {@code n} long). */
    static boolean commonStep(double[] values, double[] rounding, int n, double[] v, double[] r) {
        if (n == 0) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            // Insertion sort, ascending by value.
            int j = i;
            while (j > 0 && v[j - 1] > values[i]) {
                v[j] = v[j - 1];
                r[j] = r[j - 1];
                j--;
            }
            v[j] = values[i];
            r[j] = rounding[i];
        }
        int maxDivisor = Math.min(MAX_COMMON_DIVISOR, (int) Math.floor((v[0] + r[0]) / MIN_STEP));
        for (int k = 1; k <= maxDivisor; k++) {
            if (v[0] / k > MAX_STEP) {
                continue;
            }
            if (fitsProgressively(v, r, n, k)) {
                return true;
            }
        }
        return false;
    }

    private static boolean fitsProgressively(double[] v, double[] r, int n, int k) {
        double num = k * v[0];
        double den = (double) k * k;
        double sumMultiples = k;
        double maxRounding = r[0];
        double s = v[0] / k;
        for (int i = 1; i < n; i++) {
            double m = Math.rint(v[i] / s);
            if (m < 1.0D) {
                return false;
            }
            // Least-squares error bound so far: |sum(m e)| / sum(m^2) with |e| <= the largest rounding.
            double error = maxRounding * sumMultiples / den;
            if (Math.abs(v[i] - m * s) > r[i] + m * error) {
                return false;
            }
            num += m * v[i];
            den += m * m;
            sumMultiples += m;
            maxRounding = Math.max(maxRounding, r[i]);
            s = num / den;
        }
        return s >= MIN_STEP && s <= MAX_STEP;
    }

    private double[] smallest(int n, double[] out) {
        for (int j = 0; j < n; j++) {
            out[j] = Double.NaN;
        }
        for (int i = 0; i < count; i++) {
            double v = samples[i];
            for (int j = 0; j < n; j++) {
                if (Double.isNaN(out[j]) || v < out[j]) {
                    System.arraycopy(out, j, out, j + 1, n - j - 1);
                    out[j] = v;
                    break;
                }
                if (v == out[j]) {
                    break;
                }
            }
        }
        return out;
    }
}
