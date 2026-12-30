package com.rajozost.anticheat.replay;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/** Writes one record at a time: {@link #start}, its fields in order (big-endian), {@link #end}. Reused, not allocated. */
class TraceRecord {

    private final DataOutputStream out;

    TraceRecord(DataOutputStream out) {
        this.out = out;
    }

    TraceRecord start(byte type, long nanos) {
        return i8(type).i64(nanos);
    }

    /** The record is complete. */
    void end() {
    }

    TraceRecord i8(int value) {
        try {
            out.writeByte(value);
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    TraceRecord i16(int value) {
        try {
            out.writeShort(value);
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    TraceRecord i32(int value) {
        try {
            out.writeInt(value);
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    TraceRecord i64(long value) {
        try {
            out.writeLong(value);
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    TraceRecord f32(float value) {
        try {
            out.writeFloat(value);
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    TraceRecord f64(double value) {
        try {
            out.writeDouble(value);
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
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
        try {
            out.writeBoolean(value);
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    TraceRecord utf(String value) {
        try {
            out.writeUTF(value);
            return this;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
