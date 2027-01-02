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

/** XRayA's places survive the trace, so a replay judges them as the plugin did. */
class OreBaitRecordTest {

    @Test
    void thePlacesAreReadBackAsWritten() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "Player1", new UUID(1L, 2L), "")) {
            writer.serverOreBait(1_000L, ConnectionEvents.ORE_PLACE, 19, -29_999_000, -58, 7);
            writer.serverOreBait(1_000L, ConnectionEvents.ORE_DRAWN, 19, -29_999_000, -58, 7);
        }
        List<String> read = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void serverOreBait(long nanos, int action, int place, int x, int y, int z) {
                read.add(action + " " + place + " " + x + " " + y + " " + z);
            }
        });
        assertEquals(Arrays.asList("0 19 -29999000 -58 7", "1 19 -29999000 -58 7"), read);
    }
}
