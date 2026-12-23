package com.rajozost.anticheat.spigot;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A drain waits until the connection's network thread has run the mark behind the last tick's packets. */
class SentMarksTest {

    @Test
    void behindUntilTheLastTicksMarkHasRun() {
        SentMarks marks = new SentMarks();
        Queue<Runnable> loop = new ArrayDeque<>();
        SentMarks.Marks m = marks.of(loop::add);
        assertFalse(SentMarks.behind(m), "no tick has ended yet");
        marks.tickEnd();
        marks.tickEnd();
        assertTrue(SentMarks.behind(m));
        loop.remove().run();
        assertTrue(SentMarks.behind(m), "the first tick's mark says nothing about the second tick's packets");
        loop.remove().run();
        assertFalse(SentMarks.behind(m));
    }

    @Test
    void eachNetworkThreadHasItsOwn() {
        SentMarks marks = new SentMarks();
        SentMarks.Marks[] all = new SentMarks.Marks[20];
        Executor[] loops = new Executor[all.length];
        for (int i = 0; i < all.length; i++) {
            int n = i;
            loops[i] = n % 2 == 0 ? Runnable::run : task -> assertTrue(n % 2 == 1);
            all[i] = marks.of(loops[i]);
        }
        assertSame(all[3], marks.of(loops[3]));
        assertNotSame(all[3], all[5]);
        marks.tickEnd();
        assertFalse(SentMarks.behind(all[4]));
        assertTrue(SentMarks.behind(all[5]));
    }

    @Test
    void neverWaitsWhereNothingTells() {
        SentMarks marks = new SentMarks();
        assertNull(marks.of(null));
        assertFalse(SentMarks.behind(null));
        SentMarks.Marks closed = marks.of(task -> {
            throw new RejectedExecutionException();
        });
        marks.tickEnd();
        assertFalse(SentMarks.behind(closed));
    }
}
