package com.rajozost.anticheat.core.check.killaura;

import java.math.BigDecimal;
import java.util.Arrays;

/**
 * The player's exact mouse arithmetic. Every frame the 1.8.9 client ({@code EntityRenderer.updateCameraAndRender},
 * {@code Entity.setAngles}) turns the float yaw to {@code (float) ((double) yaw + (double) ((float) counts * f1) * 0.15D)}
 * and the pitch to the same with minus, where {@code f1 = f * f * f * 8.0F} and {@code f = sensitivity * 0.6F + 0.2F},
 * all in float. One tick's change is the sum of its frames, each rounded to float, so it lands within a few ulps of
 * one frame of whole counts ({@link #yawFrame}, {@link #pitchFrame}); the corpus stays within 14.
 *
 * <p>The sensitivity is one float. The options slider (150 pixels, 142 positions) sets {@code (float) k / 142.0F}; an
 * options.txt edited by hand mostly holds two decimals. Calm pitch changes ({@link #calmPitch}) rule out every
 * candidate whose single frame of whole counts misses the change by more than {@value #FIT_ULPS} ulps; the one left
 * after {@value #LOCK_SAMPLES} changes is the player's ({@link #candidate()}). A wrong neighbour misses by about a
 * hundredth of a step, thousands of ulps, so a few changes settle it. A candidate that misses
 * {@value #UNLOCK_MISSES} of the last 8 changes (a sensitivity change, a zoom, a smoothed camera) starts the search
 * over; while nothing is found, {@link #candidate()} is -1 and {@link #lastFound()} keeps the one found before.
 *
 * <p>A change no candidate makes at all (no whole count of any sensitivity) is skipped: it neither misses nor rules
 * anything out. Otherwise a cheat could keep the sensitivity unknown with tiny pitch nudges between whole-count turns.
 */
final class MouseFloat {

    /** Positions of the vanilla sensitivity slider ({@code GuiOptionSlider}: width 150 minus 8). */
    static final int SLIDER_POSITIONS = 142;
    /** Largest distance in ulps (of the larger angle) from one frame of whole counts that still fits. */
    static final int FIT_ULPS = 40;
    static final int LOCK_SAMPLES = 8;
    static final int UNLOCK_MISSES = 3;
    /** Pitch changes smaller than half the smallest step (sensitivity 0) are no whole count of any candidate. */
    static final double MIN_SAMPLE = 0.0048D;
    /** Counts beyond this (a 90 degree turn at sensitivity 0 is 9,375) are not a turn. */
    static final int MAX_COUNTS = 20_000;

    /** Turns a GCD fix applies once per tick instead of frame by frame ({@link #formula}). */
    static final int FLOAT_MUL = 0;
    static final int FLOAT_POW = 1;
    static final int STEP_FLOAT = 2;
    static final int STEP_DOUBLE = 3;
    static final int PURE_FLOAT = 4;
    static final int PURE_DOUBLE = 5;
    static final int FORMULAS = 6;
    static final String[] FORMULA_NAMES = {"f^3*1.2F (float)", "pow(f,3)*1.2F (float)", "f1*0.15D, float add",
            "f1*0.15D (double)", "double f^3*1.2, float add", "double f^3*1.2 (double)"};

    // Candidates by ascending f1, one per distinct f1 (a slider value wins over a decimal with the same f1).
    private static final int COUNT;
    private static final float[] SENSITIVITY;
    private static final int[] SLIDER;
    private static final float[] F1;
    private static final double[] STEP;
    private static final float[] GCD_MUL;
    private static final float[] GCD_POW;
    private static final double[] GCD_PURE;
    /** Bit per formula that turns differently from every formula before it for this candidate. */
    private static final int[] DISTINCT;

    static {
        int max = SLIDER_POSITIONS + 1 + 101;
        float[] sens = new float[max];
        int[] slider = new int[max];
        int n = 0;
        for (int k = 0; k <= SLIDER_POSITIONS; k++) {
            sens[n] = (float) k / (float) SLIDER_POSITIONS;
            slider[n++] = k;
        }
        for (int i = 0; i <= 100; i++) {
            sens[n] = new BigDecimal(i).movePointLeft(2).floatValue();
            slider[n++] = -1;
        }
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> {
            int c = Float.compare(f1(sens[a]), f1(sens[b]));
            return c != 0 ? c : Boolean.compare(slider[a] < 0, slider[b] < 0);
        });
        float[] s = new float[n];
        int[] sl = new int[n];
        int m = 0;
        for (int i = 0; i < n; i++) {
            int j = order[i];
            if (m > 0 && f1(s[m - 1]) == f1(sens[j])) {
                continue;
            }
            s[m] = sens[j];
            sl[m++] = slider[j];
        }
        COUNT = m;
        SENSITIVITY = Arrays.copyOf(s, m);
        SLIDER = Arrays.copyOf(sl, m);
        F1 = new float[m];
        STEP = new double[m];
        GCD_MUL = new float[m];
        GCD_POW = new float[m];
        GCD_PURE = new double[m];
        DISTINCT = new int[m];
        for (int i = 0; i < m; i++) {
            float sensitivity = SENSITIVITY[i];
            float f = sensitivity * 0.6F + 0.2F;
            F1[i] = f * f * f * 8.0F;
            STEP[i] = (double) F1[i] * 0.15D;
            GCD_MUL[i] = f * f * f * 1.2F;
            GCD_POW[i] = (float) Math.pow(f, 3.0D) * 1.2F;
            double fd = sensitivity * 0.6D + 0.2D;
            GCD_PURE[i] = fd * fd * fd * 1.2D;
            int distinct = (1 << FLOAT_MUL) | (1 << STEP_FLOAT) | (1 << STEP_DOUBLE);
            if (GCD_POW[i] != GCD_MUL[i]) {
                distinct |= 1 << FLOAT_POW;
            }
            if (GCD_PURE[i] != STEP[i]) {
                distinct |= (1 << PURE_FLOAT) | (1 << PURE_DOUBLE);
            }
            DISTINCT[i] = distinct;
        }
    }

    private static final int WORDS = (COUNT + 63) >>> 6;

    private final long[] alive = new long[WORDS];
    /** {@link #alive} before the current change, to undo a change no candidate makes. */
    private final long[] before = new long[WORDS];
    private int aliveCount;
    private int samples;
    private int locked = -1;
    private int lastFound = -1;
    /** The last 8 calm changes against the locked candidate, bit set = missed. */
    private int history;
    private int locks;
    private int restarts;

    MouseFloat() {
        reset();
    }

    static float f1(float sensitivity) {
        float f = sensitivity * 0.6F + 0.2F;
        return f * f * f * 8.0F;
    }

    /** One frame of {@code counts} horizontal mouse counts. */
    static float yawFrame(float yaw, int counts, float f1) {
        float turn = (float) counts * f1;
        return (float) ((double) yaw + (double) turn * 0.15D);
    }

    /** One frame of {@code counts} vertical mouse counts (positive turns up), clamped as the client does. */
    static float pitchFrame(float pitch, int counts, float f1) {
        float turn = (float) counts * f1;
        float p = (float) ((double) pitch - (double) turn * 0.15D);
        return p < -90.0F ? -90.0F : (p > 90.0F ? 90.0F : p);
    }

    /** Ulp of the larger of two angles: the rounding of one frame between them. */
    static double ulp(float a, float b) {
        return Math.ulp(Math.max(Math.abs(a), Math.abs(b)));
    }

    /** Whole counts of {@code candidate} nearest to the change, or 0 if none or too many. */
    static int counts(int candidate, float from, float to, boolean pitch) {
        double d = (double) to - (double) from;
        double k = Math.rint((pitch ? -d : d) / STEP[candidate]);
        return Math.abs(k) > MAX_COUNTS ? 0 : (int) k;
    }

    /** One frame of {@code counts} of {@code candidate}'s sensitivity. */
    static float frame(int candidate, float from, int counts, boolean pitch) {
        return pitch ? pitchFrame(from, counts, F1[candidate]) : yawFrame(from, counts, F1[candidate]);
    }

    /**
     * The turn of {@code counts} mouse steps applied once, as a GCD fix computes it from the last sent angle: the step
     * as LiquidBounce and most clients write it ({@code f * f * f * 1.2F} or {@code pow(f, 3) * 1.2F}, float, added in
     * float), the client's own factor {@code f1 * 0.15D} cast to float and added in float, or added in double, or the
     * sensitivity in double ({@code (s * 0.6 + 0.2)^3 * 1.2}) added either way. Pitch is not clamped (not judged near
     * the clamp).
     */
    static float formula(int candidate, int formula, float from, int counts, boolean pitch) {
        float delta;
        switch (formula) {
            case FLOAT_MUL:
                delta = (float) counts * GCD_MUL[candidate];
                break;
            case FLOAT_POW:
                delta = (float) counts * GCD_POW[candidate];
                break;
            case STEP_FLOAT:
                delta = (float) (counts * STEP[candidate]);
                break;
            case STEP_DOUBLE:
                return (float) (pitch ? from - counts * STEP[candidate] : from + counts * STEP[candidate]);
            case PURE_FLOAT:
                delta = (float) (counts * GCD_PURE[candidate]);
                break;
            default:
                return (float) (pitch ? from - counts * GCD_PURE[candidate] : from + counts * GCD_PURE[candidate]);
        }
        return pitch ? from - delta : from + delta;
    }

    /** True if {@code formula} turns differently from the formulas before it for {@code candidate}. */
    static boolean distinct(int candidate, int formula) {
        return (DISTINCT[candidate] & (1 << formula)) != 0;
    }

    static int candidates() {
        return COUNT;
    }

    /** The candidate with this sensitivity's f1, or -1. */
    static int candidateOf(float sensitivity) {
        float f1 = f1(sensitivity);
        for (int c = 0; c < COUNT; c++) {
            if (F1[c] == f1) {
                return c;
            }
        }
        return -1;
    }

    static float sensitivity(int candidate) {
        return SENSITIVITY[candidate];
    }

    /** Slider position (0-142) of the candidate, or -1 for a value only options.txt can hold. */
    static int slider(int candidate) {
        return SLIDER[candidate];
    }

    static double step(int candidate) {
        return STEP[candidate];
    }

    /** The player's sensitivity candidate, or -1 while unknown. */
    int candidate() {
        return locked;
    }

    /**
     * The candidate found last, kept while a new search runs, or -1 if none was ever found. A wrong one is safe to
     * judge by: turns of another sensitivity are no whole counts of it.
     */
    int lastFound() {
        return lastFound;
    }

    /** Times a sensitivity was found (a new one after a change counts again). */
    int locks() {
        return locks;
    }

    /** Candidates still possible while searching (0 when found). */
    int remaining() {
        return locked >= 0 ? 0 : aliveCount;
    }

    int restarts() {
        return restarts;
    }

    /**
     * A calm pitch change (no attack near it, both angles away from the clamp, larger than {@link #MIN_SAMPLE}).
     * Returns true if the sensitivity was found or lost by it.
     */
    boolean calmPitch(float from, float to) {
        if (locked >= 0) {
            boolean miss = !fits(locked, from, to);
            if (miss && !fitsAny(from, to)) {
                return false;
            }
            history = ((history << 1) | (miss ? 1 : 0)) & 0xFF;
            if (Integer.bitCount(history) >= UNLOCK_MISSES) {
                reset();
                return true;
            }
            return false;
        }
        System.arraycopy(alive, 0, before, 0, WORDS);
        int aliveBefore = aliveCount;
        for (int w = 0; w < WORDS; w++) {
            long bits = alive[w];
            while (bits != 0L) {
                long low = bits & -bits;
                bits ^= low;
                int c = (w << 6) + Long.numberOfTrailingZeros(low);
                if (!fits(c, from, to)) {
                    alive[w] &= ~low;
                    aliveCount--;
                }
            }
        }
        if (aliveCount == 0 && !fitsAny(from, to)) {
            // No sensitivity makes this change: not a mouse turn, it tells nothing.
            System.arraycopy(before, 0, alive, 0, WORDS);
            aliveCount = aliveBefore;
            return false;
        }
        samples++;
        if (aliveCount == 0) {
            // Another sensitivity makes this change (a zoom, a smoothed camera, a new sensitivity): start over.
            restarts++;
            reset();
            return false;
        }
        if (samples >= LOCK_SAMPLES) {
            int found = largestIfScaled();
            if (found >= 0) {
                locked = found;
                lastFound = found;
                history = 0;
                locks++;
                return true;
            }
        }
        return false;
    }

    /**
     * The candidate left, or the largest of those left if each of the others has its f1 divided by a power of two
     * (sensitivity 0 and 200 %: f is 0.2F and 0.8F, so f1 differs by exactly 64). Every count of the larger is a whole
     * number of counts of the smaller with the same float, so the smaller can never be ruled out; one count of the
     * smaller would rule out the larger. -1 if other candidates are left.
     */
    private int largestIfScaled() {
        int largest = -1;
        for (int w = WORDS - 1; w >= 0 && largest < 0; w--) {
            if (alive[w] != 0L) {
                largest = (w << 6) + 63 - Long.numberOfLeadingZeros(alive[w]);
            }
        }
        for (int w = 0; w < WORDS; w++) {
            long bits = alive[w];
            while (bits != 0L) {
                long low = bits & -bits;
                bits ^= low;
                int c = (w << 6) + Long.numberOfTrailingZeros(low);
                if (c == largest) {
                    continue;
                }
                float scaled = F1[c];
                while (scaled < F1[largest]) {
                    scaled *= 2.0F;
                }
                if (scaled != F1[largest]) {
                    return -1;
                }
            }
        }
        return largest;
    }

    private void reset() {
        locked = -1;
        samples = 0;
        Arrays.fill(alive, 0L);
        for (int c = 0; c < COUNT; c++) {
            alive[c >>> 6] |= 1L << c;
        }
        aliveCount = COUNT;
    }

    /** True if one frame of whole counts of any candidate makes the change. */
    private static boolean fitsAny(float from, float to) {
        for (int c = 0; c < COUNT; c++) {
            if (fits(c, from, to)) {
                return true;
            }
        }
        return false;
    }

    private static boolean fits(int candidate, float from, float to) {
        int k = counts(candidate, from, to, true);
        if (k == 0) {
            return false;
        }
        float v = pitchFrame(from, k, F1[candidate]);
        return Math.abs((double) to - (double) v) <= FIT_ULPS * ulp(from, to);
    }

    /** "slider 30/142 (42 %)" or "0.37 in options.txt (74 %)". */
    static String describe(int candidate) {
        int percent = Math.round(SENSITIVITY[candidate] * 200.0F);
        return SLIDER[candidate] >= 0
                ? String.format("slider %d/%d (%d %%)", SLIDER[candidate], SLIDER_POSITIONS, percent)
                : String.format("%s in options.txt (%d %%)", Float.toString(SENSITIVITY[candidate]), percent);
    }
}
