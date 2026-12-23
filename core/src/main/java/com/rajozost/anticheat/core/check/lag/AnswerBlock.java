package com.rajozost.anticheat.core.check.lag;

import java.util.Arrays;

/** Equally many answers, calm or fighting, for {@link BacktrackStepChecks}. */
final class AnswerBlock {

    static final int ANSWERS = 24;
    private static final int LOW = 3;
    private static final int HIGH = 5;
    private static final int UNSTALLED = 16;

    private final float[] ms = new float[ANSWERS];
    private int size;
    /** Of the last full block: its fast answers, and the variance of its answers. */
    float level;
    float spread;

    void clear() {
        size = 0;
    }

    /** True when this answer fills the block: its level and how far its answers spread are read. */
    boolean add(float answerMs) {
        ms[size++] = answerMs;
        if (size < ANSWERS) {
            return false;
        }
        size = 0;
        Arrays.sort(ms);
        level = (ms[LOW - 1] + ms[HIGH - 1]) / 2;
        // The variance without the slowest third, which stalls delay. Evenly spread over F ms it is F²/12.
        float width = ms[UNSTALLED - 1] - ms[LOW - 1];
        float share = (UNSTALLED - LOW) / (float) ANSWERS;
        spread = width * width / (12 * share * share);
        return true;
    }
}
