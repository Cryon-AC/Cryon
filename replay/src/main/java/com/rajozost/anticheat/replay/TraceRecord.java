package com.rajozost.anticheat.replay;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/** Writes one record at a time: {@link #start}, its fields in order (big-endian), {@link #end}. Reused, not allocated. */
class TraceRecord {

    /**
     * What to do with the first write failure on this record's stream. {@code true} contains it (the record goes quiet
     * and writes no more); {@code false} rethrows it as an {@link UncheckedIOException}, the default for a writer that
     * has no failure handler.
     */
    interface Fault {
        boolean writeFailed(IOException e);
    }

    private static final Fault RETHROW = e -> false;

    private final DataOutputStream out;
    private final Fault fault;
    /** Set once a write has failed: every further write on this record is a no-op so the broken stream is touched no more. */
    private boolean broken;

    TraceRecord(DataOutputStream out) {
        this(out, RETHROW);
    }

    TraceRecord(DataOutputStream out, Fault fault) {
        this.out = out;
        this.fault = fault;
    }

    TraceRecord start(byte type, long nanos) {
        return i8(type).i64(nanos);
    }

    /** The record is complete. */
    void end() {
    }

    private TraceRecord failed(IOException e) {
        broken = true;
        if (!fault.writeFailed(e)) {
            throw new UncheckedIOException(e);
        }
        return this;
    }

    TraceRecord i8(int value) {
        if (broken) {
            return this;
        }
        try {
            out.writeByte(value);
            return this;
        } catch (IOException e) {
            return failed(e);
        }
    }

    TraceRecord i16(int value) {
        if (broken) {
            return this;
        }
        try {
            out.writeShort(value);
            return this;
        } catch (IOException e) {
            return failed(e);
        }
    }

    TraceRecord i32(int value) {
        if (broken) {
            return this;
        }
        try {
            out.writeInt(value);
            return this;
        } catch (IOException e) {
            return failed(e);
        }
    }

    TraceRecord i64(long value) {
        if (broken) {
            return this;
        }
        try {
            out.writeLong(value);
            return this;
        } catch (IOException e) {
            return failed(e);
        }
    }

    TraceRecord f32(float value) {
        if (broken) {
            return this;
        }
        try {
            out.writeFloat(value);
            return this;
        } catch (IOException e) {
            return failed(e);
        }
    }

    TraceRecord f64(double value) {
        if (broken) {
            return this;
        }
        try {
            out.writeDouble(value);
            return this;
        } catch (IOException e) {
            return failed(e);
        }
    }

    TraceRecord boxes(double[] boxes) {
        i8(boxes.length / 6);
        for (double edge : boxes) {
            f64(edge);
        }
        return this;
    }

    TraceRecord bool(boolean value) {
        if (broken) {
            return this;
        }
        try {
            out.writeBoolean(value);
            return this;
        } catch (IOException e) {
            return failed(e);
        }
    }

    TraceRecord utf(String value) {
        if (broken) {
            return this;
        }
        try {
            out.writeUTF(value);
            return this;
        } catch (IOException e) {
            return failed(e);
        }
    }
}
