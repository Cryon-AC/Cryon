package com.rajozost.anticheat.core.punish;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BanWaveTest {

    private static final long MIN = TimeUnit.MINUTES.toMillis(1);
    private static final long T0 = 1_800_000_000_000L;

    private static BanWave.Entry entry(UUID id, String name, long at) {
        return new BanWave.Entry(id, name, "ReachA", 20, "ReachA 20 VL", "ray 3.41 > 3.0", "ReachA: ray, ping 80ms",
                0, at, "AntiCheat", "ReachA");
    }

    @Test
    void waveRunsAtIntervalPlusJitterAndOnlyRipeBans() {
        BanWave w = new BanWave();
        w.configure(60, 30, 10, T0, 0.5D);
        assertEquals(T0 + 75 * MIN, w.nextWave());
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        w.add(entry(a, "A", T0));
        w.add(entry(b, "B", T0 + 70 * MIN)); // 5 min before the wave: waits for the next one
        assertNull(w.poll(T0 + 74 * MIN, 0.0D));
        List<BanWave.Entry> due = w.poll(T0 + 75 * MIN, 0.0D);
        assertNotNull(due);
        assertEquals(1, due.size());
        assertEquals("A", due.get(0).name);
        assertEquals(T0 + 135 * MIN, w.nextWave());
        assertEquals(1, w.size());
        assertEquals("B", w.poll(T0 + 135 * MIN, 0.0D).get(0).name);
    }

    @Test
    void secondVerdictKeepsQueueTimeAndUpdatesReason() {
        BanWave w = new BanWave();
        UUID a = UUID.randomUUID();
        w.add(entry(a, "A", T0));
        w.add(new BanWave.Entry(a, "A", "AimP", 104, "score 104", "d", "l", 1, T0 + 50 * MIN, "AntiCheat", "ReachA"));
        assertEquals(1, w.size());
        BanWave.Entry e = w.entries().get(0);
        assertEquals(T0, e.queuedAt);
        assertEquals("score 104", e.summary);
        assertEquals(1, e.priorBans);
    }

    @Test
    void encodeDecodeKeepsQueueAndSchedule() {
        BanWave w = new BanWave();
        w.configure(60, 0, 10, T0, 0.0D);
        UUID a = UUID.randomUUID();
        w.add(new BanWave.Entry(a, "A", "ReachA", 20, "tab\there", "line\nbreak", "last", 2, T0, "the owner", "ReachA"));
        BanWave r = new BanWave();
        assertEquals(1, r.decode(w.encode()));
        assertEquals(w.nextWave(), r.nextWave());
        BanWave.Entry e = r.entries().get(0);
        assertEquals(a, e.player);
        assertEquals("tab here", e.summary);
        assertEquals("line break", e.detail);
        assertEquals(2, e.priorBans);
        assertEquals("the owner", e.by);
        assertEquals("ReachA", e.rule);
        String line = w.encode().trim();
        BanWave old = new BanWave();
        assertEquals(1, old.decode(line.substring(0, line.lastIndexOf('\t'))), "queued before entries named a rule");
        assertEquals("", old.entries().get(0).rule);
        assertEquals(0, new BanWave().decode("garbage"));
    }

    @Test
    void removeByNameAndRunNow() {
        BanWave w = new BanWave();
        w.add(entry(UUID.randomUUID(), "Alice", T0));
        w.add(entry(UUID.randomUUID(), "Bob", T0));
        assertNotNull(w.remove("alice"));
        assertNull(w.remove("alice"));
        assertEquals(1, w.runNow().size());
        assertEquals(0, w.size());
    }

    @Test
    void shorterIntervalPullsAFarWaveIn() {
        BanWave w = new BanWave();
        w.configure(600, 0, 0, T0, 0.0D);
        w.configure(60, 0, 0, T0, 0.0D);
        assertTrue(w.nextWave() <= T0 + 60 * MIN);
        assertEquals("1 h 5 min", BanWave.duration(65 * MIN));
        assertEquals("now", BanWave.duration(-5));
    }
}
