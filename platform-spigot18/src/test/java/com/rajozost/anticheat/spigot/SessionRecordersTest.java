package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.rajozost.anticheat.core.PlayerContext;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SessionRecordersTest {

    @Test
    void aTraceWriteFailureDetachesTheSinkAndReportsOnce() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        SessionRecorders recorders = new SessionRecorders(null, ctx);
        AtomicInteger reported = new AtomicInteger();
        recorders.onTraceFailure(cause -> reported.incrementAndGet());
        recorders.setTraceSink(ctx); // a stand-in trace sink (PlayerContext is itself a ConnectionEvents)
        assertNotSame(ctx, recorders.sink(), "the trace sits in front of the context");

        recorders.traceWriteFailed(new UncheckedIOException(new IOException("No space left on device")));
        assertEquals(1, reported.get(), "the handler ran");
        assertSame(ctx, recorders.sink(), "the trace sink was dropped");

        recorders.traceWriteFailed(new UncheckedIOException(new IOException("No space left on device")));
        assertEquals(1, reported.get(), "a second failure does nothing: the trace is already gone");
    }

    @Test
    void aFailureWithoutATraceDoesNothing() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        SessionRecorders recorders = new SessionRecorders(null, ctx);
        AtomicInteger reported = new AtomicInteger();
        recorders.onTraceFailure(cause -> reported.incrementAndGet());
        recorders.traceWriteFailed(new UncheckedIOException(new IOException("x")));
        assertEquals(0, reported.get());
        assertSame(ctx, recorders.sink());
    }
}
