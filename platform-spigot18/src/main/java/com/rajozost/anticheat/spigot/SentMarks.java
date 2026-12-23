package com.rajozost.anticheat.spigot;

import java.util.Arrays;
import java.util.concurrent.Executor;

/**
 * Tells whether a connection's network thread has written everything the server's last tick handed to it. The worlds
 * write their block changes at the end of a tick, and the network thread records them in {@code BlockSync} when it
 * writes them: until then a drain sees the new block in the world and nothing that says the client does not have it. That
 * is over long before the next tick, unless the tick comes a few ms later (PaperSpigot 1.8.8 runs its ticks in pairs with
 * a double pause between them, and catches up after a stall) or the change was large (an arena reset sends whole
 * sections).
 *
 * <p>One mark per network thread and tick, queued behind the tick's packets ({@link #tickEnd}, main thread).
 */
final class SentMarks {

    /** One network thread's marks: how many were queued (main thread) and how many it has run. */
    static final class Marks implements Runnable {
        private final Executor loop;
        private long queued;
        private volatile long done;

        Marks(Executor loop) {
            this.loop = loop;
        }

        @Override
        public void run() {
            // Only its own network thread writes it.
            done = done + 1L;
        }
    }

    private Marks[] marks = new Marks[8];
    private int count;

    /** Main thread, once per connection: the marks of its network thread, or null if that is not known. */
    Marks of(Executor loop) {
        if (loop == null) {
            return null;
        }
        for (int i = 0; i < count; i++) {
            if (marks[i].loop == loop) {
                return marks[i];
            }
        }
        if (count == marks.length) {
            marks = Arrays.copyOf(marks, count * 2);
        }
        return marks[count++] = new Marks(loop);
    }

    /** Main thread, after the worlds' tick. */
    void tickEnd() {
        for (int i = 0; i < count; i++) {
            Marks m = marks[i];
            m.queued++;
            try {
                m.loop.execute(m);
            } catch (RuntimeException closed) {
                // A network thread that is shut down has no connection left.
                m.queued--;
            }
        }
    }

    /** While the main thread is in a drain: packets of an earlier tick are not written yet on this connection. */
    static boolean behind(Marks marks) {
        return marks != null && marks.done != marks.queued;
    }
}
