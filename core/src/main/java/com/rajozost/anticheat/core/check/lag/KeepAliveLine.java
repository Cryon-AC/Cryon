package com.rajozost.anticheat.core.check.lag;

import java.util.Arrays;

/**
 * How much later the keep-alives come back in a fight than in the calm play before it, for {@link StepFights}. The client
 * answers them on its network thread the moment it reads them, transactions only at the start of a frame: what lifts both
 * is the line or a client that holds what it is sent, what lifts the transactions alone may be the client's own frames.
 *
 * <p>O({@value #CALM} log {@value #CALM}) per fight, no allocation. Not thread safe: only the connection's network thread.
 */
final class KeepAliveLine {

    /** At four a second the last 16 s of calm play, and of the fight. */
    private static final int CALM = 64;
    private static final int FIGHT = 64;
    static final int MIN_CALM = 12;
    static final int MIN_FIGHT = 6;
    private static final int ERRORS = 1;

    private final float[] calm = new float[CALM];
    private int calmCount;
    private final float[] fight = new float[FIGHT];
    private int fightCount;
    private float sigma;
    private final float[] scratch = new float[CALM];

    void addCalm(float ms) {
        calm[calmCount++ % CALM] = ms;
    }

    void addFight(float ms) {
        fight[fightCount++ % FIGHT] = ms;
    }

    /** Reads how far the calm keep-alives stray. */
    void startFight() {
        fightCount = 0;
        sigma = 0F;
        if (calmCount >= MIN_CALM) {
            int n = Math.min(calmCount, CALM);
            middle(calm, n);
            sigma = (scratch[3 * n / 4] - scratch[n / 4]) / 1.35F;
        }
    }

    /** One standard deviation of a round trip in the calm play before the fight (ms), 0 while unknown. */
    float sigma() {
        return sigma;
    }

    /**
     * The middle keep-alive of the fight above that of the calm play (ms), less {@value #ERRORS} standard error;
     * {@code NaN} when there were too few.
     */
    float lift() {
        if (calmCount < MIN_CALM || fightCount < MIN_FIGHT) {
            return Float.NaN;
        }
        int calmSize = Math.min(calmCount, CALM);
        int fightSize = Math.min(fightCount, FIGHT);
        float middle = middle(fight, fightSize);
        float calmMiddle = middle(calm, calmSize);
        double error = sigma * Math.sqrt(Math.PI / 2 * (1D / fightSize + 1D / calmSize));
        return middle - calmMiddle - (float) (ERRORS * error);
    }

    private float middle(float[] values, int n) {
        System.arraycopy(values, 0, scratch, 0, n);
        Arrays.sort(scratch, 0, n);
        return scratch[n / 2];
    }
}
