package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.replay.TraceWriter;
import java.io.IOException;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class SessionRecordersTest {

    /** An output stream whose every write fails, standing in for a full or broken disk. */
    private static OutputStream broken() {
        return new OutputStream() {
            @Override
            public void write(int b) throws IOException {
                throw new IOException("No space left on device");
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                throw new IOException("No space left on device");
            }
        };
    }

    @Test
    void aFailingTraceIsContainedAndTheContextStillGetsEveryEvent() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        SessionRecorders recorders = new SessionRecorders(null, ctx);
        AtomicInteger reported = new AtomicInteger();
        recorders.onTraceFailure(cause -> reported.incrementAndGet());
        recorders.setTraceSink(TraceWriter.body(broken()));

        // Three ordinary events through the live sink. The trace's first write throws, but it is contained: no
        // exception reaches the caller and the context behind the trace still processes each event.
        recorders.sink().clientFlying(1L, true, 100.0, 64.0, 200.0, false, 0f, 0f, true);
        assertEquals(100.0, ctx.self().x(), 1.0e-9, "the first event reached the context despite the trace failing");
        assertEquals(1, reported.get(), "the trace failure was reported exactly once");
        assertSame(ctx, recorders.sink(), "the broken trace was detached, leaving only the context");

        recorders.sink().clientFlying(2L, true, 300.0, 64.0, 400.0, false, 0f, 0f, true);
        recorders.sink().clientFlying(3L, true, 500.0, 64.0, 600.0, false, 0f, 0f, true);
        assertEquals(500.0, ctx.self().x(), 1.0e-9, "delivery to the context continues after the failure");
        assertEquals(1, reported.get(), "still only the one report: the trace is gone, not failing again per event");
    }

    @Test
    void aFailureWithoutATraceDoesNothing() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        SessionRecorders recorders = new SessionRecorders(null, ctx);
        AtomicInteger reported = new AtomicInteger();
        recorders.onTraceFailure(cause -> reported.incrementAndGet());
        recorders.traceWriteFailed(new java.io.UncheckedIOException(new IOException("x")));
        assertEquals(0, reported.get());
        assertSame(ctx, recorders.sink());
    }
}
