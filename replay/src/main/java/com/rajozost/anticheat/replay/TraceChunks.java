package com.rajozost.anticheat.replay;

import java.io.OutputStream;

/**
 * Fills the chunks of one {@link ContinuousRecorder.Trace} after another; swallows the bytes when there is none or no
 * room for more. Network thread.
 */
final class TraceChunks extends OutputStream {

    /** The trace being written, or null: between traces, or when there was no room. */
    private ContinuousRecorder.Trace trace;
    private byte[] chunk;
    private int used;
    private boolean lost;

    /** False if {@code next} is null: no room for a trace now. */
    boolean start(ContinuousRecorder.Trace next) {
        trace = next;
        return next != null;
    }

    boolean open() {
        return trace != null;
    }

    /** The room ran out inside the trace: what came since is not in it. */
    boolean lost() {
        return lost;
    }

    void end() {
        if (chunk != null) {
            trace.write(chunk, used);
        }
        trace.end();
        trace = null;
        chunk = null;
        used = 0;
        lost = false;
    }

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
