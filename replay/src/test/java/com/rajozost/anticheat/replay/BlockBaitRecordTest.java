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

/** AutoMineA's baits survive the trace, so a replay judges them as the plugin did. */
class BlockBaitRecordTest {

    @Test
    void theBaitIsReadBackAsWritten() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "Player1", new UUID(1L, 2L), "")) {
            writer.serverBlockBait(1_000L, ConnectionEvents.BAIT_SHOWN, -120_000, 255, 7, 4095 << 4 | 15);
            writer.serverBlockBait(2_000L, ConnectionEvents.BAIT_GONE, -120_000, 255, 7, 0);
        }
        List<String> read = new ArrayList<>();
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void serverBlockBait(long nanos, int action, int x, int y, int z, int state) {
                read.add(action + " " + x + " " + y + " " + z + " " + state);
            }
        });
        assertEquals(Arrays.asList("0 -120000 255 7 65535", "2 -120000 255 7 0"), read);
    }
}
