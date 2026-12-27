package com.rajozost.anticheat.core.history;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The bounded cache: eviction writes before it forgets, failed writes are retried, idle players leave memory. */
class HistoryStoreCacheTest {

    @TempDir
    File dir;

    private static UUID id(int i) {
        return new UUID(0x1234L, i);
    }

    private static Violation flag(int i, int count) {
        return new Violation(CheckType.TIMER_A, id(i), "P" + i, count, false, 1.0, 0.1, "d" + count, 50_000_000L);
    }

    private int files() {
        File[] f = dir.listFiles((d, n) -> n.endsWith(HistoryStore.SUFFIX));
        return f == null ? 0 : f.length;
    }

    @Test
    void moreDirtyPlayersThanTheCacheHoldsAreWrittenNotLost() throws IOException {
        int players = HistoryStore.CACHE_MAX + 44;
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        for (int i = 0; i < players; i++) {
            store.record(flag(i, 1), 1000L + i);
        }
        assertEquals(44, files(), "the evicted dirty players were written on eviction");
        // A second flag for an evicted player reads it back, not a fresh history.
        store.record(flag(0, 2), 5000L);
        assertTrue(store.flush(6000L, Long.MAX_VALUE).isEmpty());
        assertEquals(players, files());

        HistoryStore restarted = new HistoryStore(dir);
        assertEquals(players, restarted.load(new ArrayList<>()));
        PlayerHistory first = restarted.find(id(0));
        assertNotNull(first);
        assertEquals(2, first.failed(), "both flags of the evicted player survived");
        assertEquals(1, restarted.find("p" + (players - 1)).failed());
    }

    @Test
    void failedWriteIsKeptAndRetried() throws IOException {
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        store.record(flag(1, 1), 1000L);
        // A directory where the temporary file goes makes the write fail.
        File blocker = new File(dir, id(1) + HistoryStore.SUFFIX + ".tmp");
        assertTrue(blocker.mkdir());
        List<String> problems = store.flush(2000L, 0L);
        assertEquals(1, problems.size());
        assertEquals(0, files());
        assertEquals(1, store.find(id(1)).failed(), "still in memory");

        assertTrue(blocker.delete());
        assertTrue(store.flush(3000L, 0L).isEmpty(), "retried");
        assertEquals(1, files());
        HistoryStore restarted = new HistoryStore(dir);
        assertEquals(1, restarted.load(new ArrayList<>()));
        assertEquals(1, restarted.find(id(1)).failed());
    }

    @Test
    void aNewPlayerIsKeptWhileNothingInTheFullCacheCanBeWritten() throws IOException {
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        List<File> blockers = new ArrayList<>();
        for (int i = 0; i <= HistoryStore.CACHE_MAX; i++) {
            File blocker = new File(dir, id(i) + HistoryStore.SUFFIX + ".tmp");
            assertTrue(blocker.mkdir());
            blockers.add(blocker);
            store.record(flag(i, 1), 1000L + i);
        }
        assertEquals(HistoryStore.CACHE_MAX + 1, store.flush(5000L, 0L).size());
        for (File blocker : blockers) {
            assertTrue(blocker.delete());
        }
        assertTrue(store.flush(6000L, 0L).isEmpty(), "retried");
        assertEquals(1, store.find(id(HistoryStore.CACHE_MAX)).failed());
        assertEquals(HistoryStore.CACHE_MAX + 1, files());
    }

    @Test
    void idlePlayersLeaveTheCacheAndAreReadBack() throws IOException {
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        store.record(flag(1, 1), 1000L);
        store.record(flag(2, 1), 9000L);
        assertTrue(store.flush(10_000L, 5000L).isEmpty());
        // Player 1 (idle 9 s) left memory; a flag for it reads the file back and adds to it.
        store.record(flag(1, 2), 11_000L);
        assertTrue(store.flush(12_000L, 5000L).isEmpty());
        HistoryStore restarted = new HistoryStore(dir);
        restarted.load(new ArrayList<>());
        assertEquals(2, restarted.find(id(1)).failed());
    }

    @Test
    void lookupsOfUnknownPlayers() throws IOException {
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        assertNull(store.find(UUID.randomUUID()));
        assertNull(store.find("not-a-uuid-or-name"));
        assertNull(store.find(id(5).toString()));
        store.record(flag(5, 1), 1000L);
        assertNotNull(store.find(id(5).toString()), "by UUID string");
    }

    @Test
    void namesRespectTheirLimit() {
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        for (int i = 0; i < 10; i++) {
            store.record(flag(i, 1), 1000L + i);
        }
        assertEquals(4, store.names("p", 4).size());
        assertTrue(store.names("x", 10).isEmpty());
        assertEquals(1, store.names("P7", 10).size());
    }

    @Test
    void unusableFolderIsReported() throws IOException {
        File file = new File(dir, "plain-file");
        assertTrue(file.createNewFile());
        List<String> problems = new ArrayList<>();
        assertEquals(-1, new HistoryStore(new File(file, "history")).load(problems));
        assertEquals(1, problems.size());
        assertFalse(problems.get(0).isEmpty());
    }
}
