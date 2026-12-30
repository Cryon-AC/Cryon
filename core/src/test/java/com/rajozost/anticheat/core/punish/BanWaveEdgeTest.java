package com.rajozost.anticheat.core.punish;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Full queue, hostile text in the persisted file and the first poll after a start. */
class BanWaveEdgeTest {

    private static BanWave.Entry entry(UUID id, String name, long at) {
        return new BanWave.Entry(id, name, "ReachA", 20, "score 104", "ray 3.4", "ReachA: ray 3.4", 0, at, "AntiCheat", "ReachA");
    }

    @Test
    void fullQueueRefusesNewPlayersButStillUpdatesQueuedOnes() {
        BanWave wave = new BanWave();
        UUID first = new UUID(1, 0);
        for (int i = 0; i < BanWave.MAX_ENTRIES; i++) {
            assertTrue(wave.add(entry(new UUID(1, i), "p" + i, 100L)));
        }
        assertFalse(wave.add(entry(new UUID(2, 0), "late", 200L)), "the caller bans at once");
        assertTrue(wave.add(entry(first, "p0", 300L)), "a queued player is updated even when full");
        assertEquals(BanWave.MAX_ENTRIES, wave.size());
        assertEquals(100L, wave.entries().get(0).queuedAt);
    }

    @Test
    void tabsAndLineBreaksCannotForgeEntries() {
        BanWave wave = new BanWave();
        UUID id = new UUID(3, 3);
        // A name/detail with the file's separators: one entry after the round trip, not two.
        wave.add(new BanWave.Entry(id, "evil\tname", "ReachA", 1, "s\nban\t" + new UUID(9, 9) + "\tx", "d\r\n", null,
                -4, 10L, null, null));
        BanWave restored = new BanWave();
        assertEquals(1, restored.decode(wave.encode()));
        BanWave.Entry e = restored.entries().get(0);
        assertEquals(id, e.player);
        assertEquals("evil name", e.name);
        assertEquals("", e.last, "null becomes empty");
        assertEquals("", e.by);
        assertEquals(0, e.priorBans, "never negative");
    }

    @Test
    void decodeSkipsGarbageAndKeepsTheRest() {
        UUID ok = new UUID(4, 4);
        String text = "actbanwave 1\r\n"
                + "next\t12345\r\n"
                + "ban\tnot-a-uuid\ta\tReachA\t1\t0\t1\tby\ts\td\tl\n"
                + "ban\t" + ok + "\tok\tReachA\tx\t0\t1\tby\ts\td\tl\n"
                + "ban\t" + ok + "\tok\tReachA\t5\t1\t77\tby\ts\td\tl\n"
                + "ban\ttoo\tfew\n"
                + "unknown line\n"
                + "next\tsoon\n";
        BanWave wave = new BanWave();
        assertEquals(1, wave.decode(text));
        assertEquals(12345L, wave.nextWave());
        assertEquals(77L, wave.entries().get(0).queuedAt);
        assertEquals(5, wave.entries().get(0).vl);
    }

    @Test
    void decodeOfAnotherFileEmptiesTheQueue() {
        BanWave wave = new BanWave();
        wave.add(entry(new UUID(5, 5), "a", 1L));
        assertEquals(0, wave.decode("something else\nban\t...\n"));
        assertEquals(0, wave.size());
        assertEquals(0, wave.decode(null));
        assertEquals(0, wave.decode(""));
    }

    @Test
    void firstPollOnlySchedules() {
        BanWave wave = new BanWave();
        wave.add(entry(new UUID(6, 6), "a", 0L));
        assertNull(wave.poll(1_000L, 0.0D), "no schedule yet: schedule, run nothing");
        assertEquals(1_000L + 60 * 60_000L, wave.nextWave());
        List<BanWave.Entry> due = wave.poll(wave.nextWave(), 0.5D);
        assertEquals(1, due.size());
    }

    @Test
    void randomOutsideZeroToOneIsClamped() {
        BanWave wave = new BanWave();
        wave.configure(10, 5, 0, 0L, 0.0D);
        assertEquals(10 * 60_000L, wave.schedule(0L, -3.0D));
        assertEquals(15 * 60_000L, wave.schedule(0L, 7.0D));
        assertEquals(10 * 60_000L, wave.schedule(0L, Double.NaN), "NaN counts as no jitter");
    }

    @Test
    void removeIsCaseInsensitiveAndByUuid() {
        BanWave wave = new BanWave();
        UUID id = new UUID(7, 7);
        wave.add(entry(id, "Steve", 1L));
        assertNull(wave.remove("alex"));
        assertEquals(id, wave.remove(id.toString().toUpperCase(java.util.Locale.ROOT)).player);
        assertFalse(wave.contains(id));
    }

    @Test
    void durationText() {
        assertEquals("now", BanWave.duration(0L));
        assertEquals("now", BanWave.duration(-5L));
        assertEquals("1 min", BanWave.duration(1L));
        assertEquals("59 min", BanWave.duration(59 * 60_000L));
        assertEquals("1 h", BanWave.duration(60 * 60_000L));
        assertEquals("1 h 1 min", BanWave.duration(60 * 60_000L + 1L));
        assertEquals("25 h 30 min", BanWave.duration(25 * 3_600_000L + 30 * 60_000L));
    }
}
