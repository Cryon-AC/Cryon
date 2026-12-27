package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What the last-hit trap (KillAuraL) shows a client survives the trace, so a replay places the same copy. */
class DecoyRecordTest {

    @Test
    void theCopyIsReadBackAsWritten() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "Player1", new UUID(1L, 2L), "")) {
            writer.serverDecoy(1_000L, ConnectionEvents.DECOY_WAITS, 70_000, 12, 0);
            writer.serverDecoy(2_000L, ConnectionEvents.DECOY_BEHIND, 70_000, 12, 16);
            writer.serverDecoy(3_000L, ConnectionEvents.DECOY_GONE, 70_000, 12, 0);
        }
        List<String> read = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void serverDecoy(long nanos, int action, int decoyId, int realId, int value) {
                read.add(action + " " + decoyId + " " + realId + " " + value);
            }
        });
        assertEquals(Arrays.asList("0 70000 12 0", "2 70000 12 16", "4 70000 12 0"), read);
    }
}
