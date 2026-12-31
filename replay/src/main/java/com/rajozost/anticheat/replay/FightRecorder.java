package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Records one connection's fights: a complete trace from some time before the first hit until nobody has hit for
 * {@link Limits#quietNanos}. Between fights the events only go round in memory, in two segments of
 * {@link Limits#leadNanos} that each start with a keyframe, so a trace begins one to two of them before its first hit
 * (the lag checks compare a fight with the calm before it). Nothing reaches the disk without a fight. Not thread-safe:
 * every call on the connection's network thread, in front of the player's context.
 */
public final class FightRecorder extends KeyframeRecords {

    /** How much is recorded. */
    public static final class Limits {
        final long leadNanos;
        final long quietNanos;
        /** A longer fight goes on in the next trace. */
        final long traceNanos;
        /** Of each segment in memory: one that grows past it makes the time before the fight shorter instead. */
        final int leadBytes;

        public Limits(long leadSeconds, long quietSeconds, long traceSeconds, int leadBytes) {
            this.leadNanos = TimeUnit.SECONDS.toNanos(leadSeconds);
            this.quietNanos = TimeUnit.SECONDS.toNanos(quietSeconds);
            this.traceNanos = TimeUnit.SECONDS.toNanos(traceSeconds);
            this.leadBytes = leadBytes;
        }
    }

    private static final class Segment {
        final ChunkBytes bytes;
        int keyframeEnd;
        long startNanos;

        Segment(ArrayDeque<byte[]> pool) {
            bytes = new ChunkBytes(pool);
        }
    }

    private final ContinuousRecorder.Traces traces;
    private final String name;
    private final UUID uuid;
    private final Supplier<String> comment;
    private final Limits limits;
    private final TraceChunks chunks = new TraceChunks();
    /** Where the records go: the trace's chunks in a fight, else the newer segment. */
    private OutputStream target;
    private final DataOutputStream out = new DataOutputStream(new Routed());
    private final TraceWriter keyframeWriter = TraceWriter.body(out);
    private final TraceRecord record = new TraceRecord(out);
    private Segment older;
    private Segment newer;
    private long startNanos;
    private long hitNanos;
    private boolean waiting;
    private long retryNanos;
    private boolean closed;

    /** {@code comment}: the header's, asked for at the start of each trace. */
    public FightRecorder(PlayerContext context, ContinuousRecorder.Traces traces, String name, UUID uuid,
                         Supplier<String> comment, Limits limits) {
        super(context);
        this.traces = traces;
        this.name = name;
        this.uuid = uuid;
        this.comment = comment;
        this.limits = limits;
        ArrayDeque<byte[]> pool = new ArrayDeque<>();
        older = new Segment(pool);
        newer = new Segment(pool);
        target = newer.bytes;
    }

    /** The player hit another or was hit, told before the event itself: starts a trace or keeps the running one open. */
    public void hit(long nanos) {
        hitNanos = nanos;
        if (closed || chunks.open() || waiting && nanos - retryNanos < 0 || !start(nanos)) {
            return;
        }
        try {
            boolean both = older.bytes.size() > 0;
            if (both) {
                older.bytes.copyTo(0, chunks);
            }
            newer.bytes.copyTo(both ? newer.keyframeEnd : 0, chunks);
            if (newer.bytes.size() == 0) {
                keyframe.write(keyframeWriter, nanos);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        older.bytes.reset();
        newer.bytes.reset();
    }

    /** A trace is being written. */
    public boolean recording() {
        return chunks.open();
    }

    /** Ends the trace; what comes later is not recorded. */
    public void close() {
        if (!closed) {
            end();
            closed = true;
            older.bytes.reset();
            newer.bytes.reset();
        }
    }

    @Override
    TraceRecord record(byte type, long nanos) {
        if (chunks.open()) {
            if (chunks.lost()) {
                waiting = true;
                retryNanos = nanos + ContinuousRecorder.RETRY_NANOS;
                end();
            } else if (nanos - hitNanos >= limits.quietNanos) {
                end();
            } else if (nanos - startNanos >= limits.traceNanos) {
                end();
                if (start(nanos)) {
                    keyframe.write(keyframeWriter, nanos);
                }
            }
        }
        if (!chunks.open() && !closed && (newer.bytes.size() == 0 || nanos - newer.startNanos >= limits.leadNanos
                || newer.bytes.size() > limits.leadBytes)) {
            rotate(nanos);
        }
        return record.start(type, nanos);
    }

    @Override
    String flagDetail(String detail) {
        return "";
    }

    private void rotate(long nanos) {
        Segment next = older;
        if (newer.bytes.size() > 0) {
            older = newer;
            newer = next;
        }
        newer.bytes.reset();
        newer.startNanos = nanos;
        target = newer.bytes;
        keyframe.write(keyframeWriter, nanos);
        newer.keyframeEnd = newer.bytes.size();
    }

    private boolean start(long nanos) {
        waiting = !chunks.start(traces.open());
        if (waiting) {
            retryNanos = nanos + ContinuousRecorder.RETRY_NANOS;
            return false;
        }
        startNanos = nanos;
        target = chunks;
        try {
            TraceWriter.writeHeader(out, name, uuid, comment.get());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return true;
    }

    private void end() {
        if (chunks.open()) {
            record.i8(TraceFormat.TYPE_END);
            chunks.end();
            target = newer.bytes;
        }
    }

    /** To {@link #target}; nowhere once closed. */
    private final class Routed extends OutputStream {

        @Override
        public void write(int b) throws IOException {
            if (!closed) {
                target.write(b);
            }
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (!closed) {
                target.write(b, off, len);
            }
        }
    }
}
