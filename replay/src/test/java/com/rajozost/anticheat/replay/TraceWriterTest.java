package com.rajozost.anticheat.replay;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class TraceWriterTest {

    /** Counts closes and fails every write, standing in for a full or broken disk. */
    private static final class BrokenStream extends OutputStream {
        final AtomicInteger closes = new AtomicInteger();

        @Override
        public void write(int b) throws IOException {
            throw new IOException("No space left on device");
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            throw new IOException("No space left on device");
        }

        @Override
        public void close() {
            closes.incrementAndGet();
        }
    }

    @Test
    void closeReleasesTheStreamEvenWhenTheEndMarkerCannotBeWritten() {
        BrokenStream stream = new BrokenStream();
        TraceWriter writer = TraceWriter.body(stream);
        assertThrows(IOException.class, writer::close, "the write failure is surfaced");
        assertEquals(1, stream.closes.get(), "the stream is closed exactly once despite the failed end marker");
    }

    @Test
    void closeReleasesABufferedStreamEvenWhenTheFinalFlushFails() {
        BrokenStream stream = new BrokenStream();
        TraceWriter writer = TraceWriter.body(new BufferedOutputStream(stream, 1 << 16));
        // The end marker only fails when the buffer is flushed on close; the underlying stream must still be closed.
        assertThrows(IOException.class, writer::close);
        assertEquals(1, stream.closes.get(), "the underlying stream is closed exactly once");
    }
}
