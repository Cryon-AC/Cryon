package com.rajozost.anticheat.replay;

import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.UUID;

/**
 * Records a connection's events into the {@link TraceFormat}. Not thread-safe; call it from the connection thread
 * (typically chained in front of the player's context) and let the stream do buffering.
 */
public final class TraceWriter extends TraceRecords implements Closeable {

    private final DataOutputStream out;
    private final TraceRecord record;
    /** Words replaced by {@link #SCRUBBED} in flag details (see {@link #scrub}); empty by default. */
    private String[] scrub = new String[0];

    public TraceWriter(OutputStream stream, String playerName, UUID uuid, String comment) throws IOException {
        this.out = new DataOutputStream(stream);
        this.record = new TraceRecord(out);
        writeHeader(out, playerName, uuid, comment);
    }

    private TraceWriter(OutputStream stream) {
        this.out = new DataOutputStream(stream);
        this.record = new TraceRecord(out);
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

    public void flush() throws IOException {
        out.flush();
    }

    @Override
    public void close() throws IOException {
        out.writeByte(TraceFormat.TYPE_END);
        out.close();
    }
}
