package com.rajozost.anticheat.core.perf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;

import org.junit.jupiter.api.Test;

/** /ac perf: section totals over the window, and the per-listener breakdown only while it runs. */
class PerfTest {

    @Test
    void sectionsCountOverTheWindow() {
        Perf.reset();
        Perf.record(Perf.Section.INBOUND, 2_000L);
        Perf.record(Perf.Section.INBOUND, 4_000L);
        Perf.recordMain(Perf.Part.DRAINS, 1_000_000L);
        List<Perf.Line> lines = Perf.snapshot();
        Perf.Line in = lines.get(Perf.Section.INBOUND.ordinal());
        assertEquals(2, in.count);
        assertEquals(3.0D, in.averageMicros(), 1.0E-9);
        assertEquals(4_000L, in.maxNanos);
        Perf.endMainTick();
        assertEquals(1, Perf.snapshot().get(Perf.Section.MAIN.ordinal()).count);
        Perf.reset();
        assertEquals(0, Perf.snapshot().get(Perf.Section.INBOUND.ordinal()).count);
        assertEquals(0L, Perf.snapshot().get(Perf.Section.INBOUND.ordinal()).maxNanos);
    }

    @Test
    void mainThreadCountsEveryPartPerServerTick() {
        Perf.reset();
        // Tick 1: drains, replay blocks and two hits; tick 2: drains only. Hits are no ticks of their own.
        Perf.recordMain(Perf.Part.DRAINS, 3_000_000L);
        Perf.recordMain(Perf.Part.REPLAY, 1_000_000L);
        Perf.recordMain(Perf.Part.HITS, 200_000L);
        Perf.recordMain(Perf.Part.HITS, 300_000L);
        Perf.endMainTick();
        Perf.recordMain(Perf.Part.DRAINS, 1_000_000L);
        Perf.endMainTick();
        Perf.Line main = Perf.snapshot().get(Perf.Section.MAIN.ordinal());
        assertEquals(2, main.count);
        assertEquals(2_750.0D, main.averageMicros(), 1.0E-9);
        assertEquals(4_500_000L, main.maxNanos);
        long[] parts = Perf.partsSinceReset();
        assertEquals(4_000_000L, parts[Perf.Part.DRAINS.ordinal()]);
        assertEquals(1_000_000L, parts[Perf.Part.REPLAY.ordinal()]);
        assertEquals(500_000L, parts[Perf.Part.HITS.ordinal()]);
        assertEquals(0L, parts[Perf.Part.PINGS.ordinal()]);
        Perf.reset();
        assertEquals(0L, Perf.partsSinceReset()[Perf.Part.DRAINS.ordinal()]);
        assertEquals(0L, Perf.snapshot().get(Perf.Section.MAIN.ordinal()).maxNanos);
    }

    private static final class Probe implements PlayerContext.TickListener {
        int ticks;

        @Override
        public void onClientTick(PlayerContext player, long nanos) {
            ticks++;
        }
    }

    @Test
    void breakdownTimesListenersOnlyWhileRunning() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        Probe probe = new Probe();
        ctx.addTickListener(probe);
        ctx.clientFlying(1L, true, 0.5, 64.0, 0.5, true, 0.0F, 0.0F, true);
        assertFalse(Perf.detailRunning());
        Perf.startDetail(60);
        assertTrue(Perf.detailRunning());
        for (int i = 0; i < 5; i++) {
            ctx.clientFlying(2L + i, true, 0.5, 64.0, 0.5, true, 0.0F, 0.0F, true);
        }
        List<Perf.Entry> result = Perf.detailResult();
        Perf.Entry entry = null;
        for (Perf.Entry e : result) {
            if (e.name.equals("PerfTest")) {
                entry = e;
            }
        }
        assertEquals(5, entry.calls, result.toString());
        assertEquals(6, probe.ticks);
    }

    @Test
    void namesDropPackageAndInnerClass() {
        assertEquals("PerfTest", Perf.name(Probe.class));
        assertEquals("Perf", Perf.name(Perf.class));
    }
}
