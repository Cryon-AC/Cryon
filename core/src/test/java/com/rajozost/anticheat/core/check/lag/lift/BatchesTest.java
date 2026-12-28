package com.rajozost.anticheat.core.check.lag.lift;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Ticks several at a time: from frames of 66 ms, or from a client that lets go of all it held. */
class BatchesTest {

    private static final long MS = 1_000_000L;

    private static boolean together(long answerAfterTickMs, int answers) {
        Batches batches = new Batches();
        for (int i = 0; i < answers; i++) {
            long at = i * 264L * MS;
            for (int frame = 0; frame < 4; frame++) {
                batches.onTick(at + frame * 66 * MS);
                if (frame == 1) {
                    batches.onAnswer(at + (66 + answerAfterTickMs) * MS);
                }
            }
        }
        return batches.together();
    }

    @Test
    void aBatchBringsTheKeepAlivesToo() {
        assertEquals(true, together(0, 30));
        assertEquals(true, together(64, 30), "just before the next tick");
    }

    @Test
    void framesDoNot() {
        assertEquals(false, together(30, 30));
    }

    @Test
    void aFewAnswersSayNothing() {
        assertEquals(false, together(0, 10));
    }
}
