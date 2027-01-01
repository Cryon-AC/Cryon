package com.rajozost.anticheat.replay;

import java.util.concurrent.TimeUnit;

/** Where a recorder's traces go. Called on the network thread; must not block. */
public interface Traces {

    /** Without room for a trace, a recorder asks again after this. */
    long RETRY_NANOS = TimeUnit.SECONDS.toNanos(10L);

    /** A new trace, or null when there is no room for one now. */
    Trace open();

    /** One trace being written. */
    interface Trace {
        /** An empty chunk to fill, or null when there is no room. */
        byte[] chunk();

        /** The next {@code length} bytes; {@code chunk} belongs to the receiver from here on. */
        void write(byte[] chunk, int length);

        /** Nothing more comes. */
        void end();
    }
}
