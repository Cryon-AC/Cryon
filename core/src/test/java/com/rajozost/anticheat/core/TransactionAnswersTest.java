package com.rajozost.anticheat.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The canary and rejected-click bookkeeping: bounded, pruned by the acknowledged sequence, matched once. */
class TransactionAnswersTest {

    private final TransactionAnswers answers = new TransactionAnswers();

    @Test
    void canaryIsMatchedOnce() {
        answers.canarySent((short) -5, 10);
        assertTrue(answers.takeCanary((short) -5, 0));
        assertFalse(answers.takeCanary((short) -5, 0), "a second answer is not a canary answer");
        assertEquals(1, answers.canariesSent());
    }

    @Test
    void canaryTheClientReadPastIsForgotten() {
        answers.canarySent((short) -5, 10);
        answers.canarySent((short) -9, 20);
        // Transaction 15 acknowledged: the first canary (after 10) can no longer be answered by a vanilla reader.
        assertFalse(answers.takeCanary((short) -1, 15));
        assertFalse(answers.takeCanary((short) -5, 15));
        assertTrue(answers.takeCanary((short) -9, 15), "the later canary is still pending");
    }

    @Test
    void canaryRingDropsTheOldestBeyondCapacity() {
        for (int i = 0; i < 9; i++) {
            answers.canarySent((short) -(100 + i), 100 + i);
        }
        assertEquals(9, answers.canariesSent());
        assertFalse(answers.takeCanary((short) -100, 0), "the ninth canary pushed the first out");
        for (int i = 1; i < 9; i++) {
            assertTrue(answers.takeCanary((short) -(100 + i), 0), "canary " + i);
        }
    }

    @Test
    void canaryIdsWrapAroundAtShortMinimum() {
        answers.canarySent(Short.MIN_VALUE, 1);
        answers.canarySent((short) -1, 2);
        assertTrue(answers.takeCanary(Short.MIN_VALUE, 0));
        assertTrue(answers.takeCanary((short) -1, 0));
    }

    @Test
    void askedMatchesWindowAndId() {
        answers.askedSent(3, (short) 7, 10, 0);
        assertFalse(answers.takeAsked(4, (short) 7, 0), "other window");
        assertFalse(answers.takeAsked(3, (short) 8, 0), "other id");
        assertTrue(answers.takeAsked(3, (short) 7, 0));
        assertFalse(answers.takeAsked(3, (short) 7, 0), "answered once");
    }

    @Test
    void askedTheClientReadPastIsDropped() {
        answers.askedSent(3, (short) 7, 10, 0);
        answers.askedSent(3, (short) 8, 30, 0);
        assertFalse(answers.takeAsked(9, (short) 0, 20));
        assertFalse(answers.takeAsked(3, (short) 7, 20), "dropped after the client acknowledged past it");
        assertTrue(answers.takeAsked(3, (short) 8, 20));
    }

    @Test
    void fullAskedListMakesRoomFromAcknowledged() {
        for (int i = 0; i < 16; i++) {
            answers.askedSent(1, (short) i, i, 0);
        }
        // The client acknowledged past the first eight: room again, no overflow.
        answers.askedSent(1, (short) 16, 16, 8);
        assertFalse(answers.askedOverflowed());
        assertFalse(answers.takeAsked(1, (short) 0, 0));
        assertTrue(answers.takeAsked(1, (short) 16, 0));
    }

    @Test
    void fullAskedListWithNothingAcknowledgedOverflows() {
        for (int i = 0; i < 16; i++) {
            answers.askedSent(1, (short) i, 100 + i, 0);
        }
        answers.askedSent(1, (short) 16, 116, 0);
        assertTrue(answers.askedOverflowed());
        assertFalse(answers.takeAsked(1, (short) 16, 0), "the seventeenth was not kept");
        assertTrue(answers.takeAsked(1, (short) 0, 0), "the first sixteen are");
    }

    @Test
    void foreignAnswersAreCounted() {
        answers.foreignAnswer();
        answers.foreignAnswer();
        assertEquals(2, answers.foreignAnswers());
    }
}
