package com.rajozost.anticheat.replay;

import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Records a connection's events into the {@link TraceFormat}. Not thread-safe; call it from the connection thread
 * (typically chained in front of the player's context) and let the stream do buffering.
 */
public final class TraceWriter extends TraceRecords implements Closeable {

    private final DataOutputStream out;
    private final TraceRecord record;
    /** Words replaced by {@link #SCRUBBED} in flag details (see {@link #scrub}); empty by default. */
    private String[] scrub = new String[0];
    /**
     * Handed the first write failure when set, so a live recording can close itself instead of throwing on every
     * packet; null (the default) means an I/O failure is rethrown as an {@link java.io.UncheckedIOException}, which
     * is what an offline writer wants (the tool writing the file aborts). Set on the recording thread before writes.
     */
    private volatile Consumer<? super IOException> writeFailure;

    public TraceWriter(OutputStream stream, String playerName, UUID uuid, String comment) throws IOException {
        this.out = new DataOutputStream(stream);
        this.record = new TraceRecord(out, this::onWriteError);
        writeHeader(out, playerName, uuid, comment);
    }

    private TraceWriter(OutputStream stream) {
        this.out = new DataOutputStream(stream);
        this.record = new TraceRecord(out, this::onWriteError);
    }

    /**
     * Contains write failures from now on: the first one is handed to {@code handler} and the recording goes quiet
     * (no more writes, no exception into the packet pipeline), so the live player context still receives the event
     * that could not be traced. Without a handler a failure is rethrown. Returns this writer.
     */
    public TraceWriter onWriteFailure(Consumer<? super IOException> handler) {
        this.writeFailure = handler;
        return this;
    }

    private boolean onWriteError(IOException e) {
        Consumer<? super IOException> handler = writeFailure;
        if (handler == null) {
            return false;
        }
        handler.accept(e);
        return true;
    }

    /** Records only, no header and no end marker on {@link #close()}: a piece of a trace ({@link ReplayRecorder}). */
    public static TraceWriter body(OutputStream stream) {
        return new TraceWriter(stream);
    }

    /** Replacement for scrubbed words. */
    public static final String SCRUBBED = "player";

    /**
     * Flag details written from now on have every case-insensitive occurrence of these words (names, at least
     * 3 characters) replaced by {@link #SCRUBBED}: a pseudonymized copy carries no real name.
     */
    public TraceWriter scrub(String... words) {
        java.util.List<String> keep = new java.util.ArrayList<>();
        for (String w : words) {
            if (w != null && w.length() >= 3) {
                keep.add(w);
            }
        }
        this.scrub = keep.toArray(new String[0]);
        return this;
    }

    static String scrub(String text, String[] words) {
        String out = text;
        for (String w : words) {
            out = out.replaceAll("(?i)" + java.util.regex.Pattern.quote(w), SCRUBBED);
        }
        return out;
    }

    /** The {@link TraceFormat} header. */
    public static void writeHeader(DataOutputStream out, String playerName, UUID uuid, String comment)
            throws IOException {
        out.writeInt(TraceFormat.MAGIC);
        out.writeShort(TraceFormat.VERSION);
        out.writeUTF(playerName);
        out.writeLong(uuid.getMostSignificantBits());
        out.writeLong(uuid.getLeastSignificantBits());
        out.writeUTF(comment == null ? "" : comment);
    }

    @Override
    TraceRecord record(byte type, long nanos) {
        return record.start(type, nanos);
    }

    @Override
    String flagDetail(String detail) {
        return scrub.length == 0 ? detail : scrub(detail, scrub);
    }

    @Override
    public void close() throws IOException {
        // Close the stream even when the end marker cannot be written (a full disk): a failed write must not leak the
        // file handle. The write failure is kept; a failure from the close itself is suppressed.
        try (DataOutputStream ending = out) {
            ending.writeByte(TraceFormat.TYPE_END);
        }
    }
}
