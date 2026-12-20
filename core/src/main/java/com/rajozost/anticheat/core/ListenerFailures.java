package com.rajozost.anticheat.core;

/**
 * Where a check's listener that threw is reported, so the other listeners of the same packet still run and the
 * connection's pipeline goes on. Without a handler (tests, replays) the failure is thrown on as before. Any thread;
 * costs nothing unless a listener throws.
 */
public final class ListenerFailures {

    /** Gets the listener that threw and what it threw. Must not throw or block. */
    public interface Handler {
        void failed(Object listener, Throwable failure);
    }

    private static volatile Handler handler;

    private ListenerFailures() {
    }

    /** The platform's handler (null: thrown on). */
    public static void install(Handler h) {
        handler = h;
    }

    public static void failed(Object listener, Throwable failure) {
        Handler h = handler;
        if (h == null) {
            if (failure instanceof RuntimeException) {
                throw (RuntimeException) failure;
            }
            if (failure instanceof Error) {
                throw (Error) failure;
            }
            throw new IllegalStateException(failure);
        }
        h.failed(listener, failure);
    }
}
