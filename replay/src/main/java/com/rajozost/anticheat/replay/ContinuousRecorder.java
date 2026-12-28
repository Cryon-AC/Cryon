package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Records one connection all the time, as complete traces of {@code traceNanos} each that are handed out in chunks while
 * they are written: no more than one chunk per connection is held here. Every trace starts with a keyframe, so it replays
 * on its own. The header carries the name and UUID given (a pseudonym), and flag texts are left out, since a check could
 * name another player there. Not thread-safe: every call on the connection's network thread, in front of the player's
 * context.
 *
 * <p>When the {@link Traces} have no room, the trace ends where it is (a reader stops at its last complete record) and a
 * new one is tried every {@link #RETRY_NANOS}.
 */
public final class ContinuousRecorder extends KeyframeRecords {

    static final long RETRY_NANOS = TimeUnit.SECONDS.toNanos(10L);

    /** Where the traces go. Called on the network thread; must not block. */
    public interface Traces {
        /** A new trace, or null when there is no room for one now. */
        Trace open();
    }

    /** One trace being written. */
    public interface Trace {
        /** An empty chunk to fill, or null when there is no room. */
        byte[] chunk();

        /** The next {@code length} bytes; {@code chunk} belongs to the receiver from here on. */
        void write(byte[] chunk, int length);

        /** Nothing more comes. */
        void end();
    }

    private final Traces traces;
    private final String name;
    private final UUID uuid;
    private final long traceNanos;
    private final DataOutputStream out = new DataOutputStream(new Chunks());
    private final TraceWriter keyframeWriter = TraceWriter.body(out);
    private final TraceRecord record = new TraceRecord(out);
    /** The trace being written, or null: between traces, or when there was no room. */
    private Trace trace;
    private byte[] chunk;
    private int used;
    private boolean lost;
    private long startNanos;
    private boolean waiting;
    private long retryNanos;
    private boolean closed;

    public ContinuousRecorder(PlayerContext context, Traces traces, String name, UUID uuid, long traceNanos) {
        super(context);
        this.traces = traces;
        this.name = name;
        this.uuid = uuid;
        this.traceNanos = traceNanos;
    }

    /** Ends the trace; what comes later is not recorded. */
    public void close() {
        if (!closed) {
            closed = true;
            endTrace();
        }
    }

    @Override
    TraceRecord record(byte type, long nanos) {
        if (lost) {
            endTrace();
            waiting = true;
            retryNanos = nanos + RETRY_NANOS;
        } else if (trace != null && nanos - startNanos >= traceNanos) {
            endTrace();
        }
        if (trace == null && !closed && !(waiting && nanos - retryNanos < 0)) {
            startTrace(nanos);
        }
        return record.start(type, nanos);
    }

    @Override
    String flagDetail(String detail) {
        return "";
    }

    private void startTrace(long nanos) {
        trace = traces.open();
        waiting = trace == null;
        if (waiting) {
            retryNanos = nanos + RETRY_NANOS;
            return;
        }
        startNanos = nanos;
        try {
            TraceWriter.writeHeader(out, name, uuid, "recording");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        keyframe.write(keyframeWriter, nanos);
    }

    private void endTrace() {
        if (trace == null) {
            return;
        }
        if (!lost) {
            record.i8(TraceFormat.TYPE_END);
        }
        if (chunk != null) {
            trace.write(chunk, used);
        }
        trace.end();
        trace = null;
        chunk = null;
        used = 0;
        lost = false;
    }

    /** Fills the trace's chunks; swallows the bytes when there is no trace or no room. */
    private final class Chunks extends OutputStream {

        @Override
        public void write(int b) {
            if (room()) {
                chunk[used++] = (byte) b;
            }
        }

        @Override
        public void write(byte[] b, int off, int len) {
            while (len > 0 && room()) {
                int n = Math.min(len, chunk.length - used);
                System.arraycopy(b, off, chunk, used, n);
                used += n;
                off += n;
                len -= n;
            }
        }

        private boolean room() {
            if (trace == null || lost) {
                return false;
            }
            if (chunk != null && used == chunk.length) {
                trace.write(chunk, used);
                chunk = null;
            }
            if (chunk == null) {
                chunk = trace.chunk();
                used = 0;
                lost = chunk == null;
            }
            return !lost;
        }
    }
}
