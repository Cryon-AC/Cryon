package com.rajozost.anticheat.core.history;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HistoryStoreTest {

    @TempDir
    File dir;

    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-00000000a11c");

    private static Violation reach(int count, boolean confirmed, double magnitude) {
        return new Violation(CheckType.REACH_A, ALICE, "Alice", count, confirmed, 2.0, magnitude,
                String.format("ray %.3f > 3.0", 3.0 + magnitude), 80_000_000L);
    }

    @Test
    void recreatesTheFolderIfItDisappearsWhileRunning() throws IOException {
        HistoryStore store = new HistoryStore(dir);
        store.record(reach(1, true, 0.5), 1000L);
        assertTrue(store.flush(1000L, 0L).isEmpty());
        // The owner cleans up, or a mount drops, while the server runs.
        for (File f : dir.listFiles()) {
            assertTrue(f.delete());
        }
        assertTrue(dir.delete());
        assertFalse(dir.exists());

        store.record(reach(2, true, 0.6), 2000L);
        List<String> problems = store.flush(2000L, 0L);
        assertTrue(problems.isEmpty(), "writing recreated the folder: " + problems);
        assertTrue(dir.isDirectory(), "the folder is back");
        assertTrue(new File(dir, ALICE + ".achist").exists(), "the player's file was written");
    }

    @Test
    void survivesRestartAndFindsOfflinePlayerByName() throws IOException {
        HistoryStore store = new HistoryStore(dir);
        assertEquals(0, store.load(new ArrayList<>()));
        store.record(reach(1, false, 0.21), 1000L);
        store.record(reach(2, true, 0.47), 2000L);
        store.recordBan(ALICE, "Alice", "ReachA", 3000L);
        assertTrue(store.flush(3000L, 0L).isEmpty());

        HistoryStore restarted = new HistoryStore(dir);
        assertEquals(1, restarted.load(new ArrayList<>()));
        PlayerHistory h = restarted.find("aLiCe");
        assertNotNull(h);
        assertEquals("Alice", h.name());
        assertEquals(2, h.failed());
        assertEquals(1, h.confirmed());
        assertEquals(1, h.bans());
        assertEquals(1000L, h.firstMillis());
        assertEquals(3000L, h.lastMillis());
        Map.Entry<String, PlayerHistory.CheckStat> stat = h.checks().get(0);
        assertEquals("ReachA", stat.getKey());
        assertEquals(2, stat.getValue().failed);
        assertEquals(2, stat.getValue().maxCount);
        assertEquals(0.47, stat.getValue().maxMagnitude, 1e-12);
        List<PlayerHistory.Entry> recent = h.recent();
        assertEquals(3, recent.size());
        assertTrue(recent.get(0).ban(), "newest first");
        assertEquals("ray 3.470 > 3.0", recent.get(1).detail);
        assertEquals(0.47, recent.get(1).magnitude, 1e-6);
        assertEquals(80, recent.get(1).pingMs);
        assertEquals(h.name(), restarted.find(ALICE).name());
        assertNull(restarted.find("Bob"));
    }

    @Test
    void keepsPeakRatingAndNoteWithoutOldChances() throws IOException {
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        store.record(reach(1, false, 0.21), 1000L, "high, stable, 40%", 40, null);
        store.record(reach(2, true, 0.47), 2000L, "high, stable, 91%", 91, null);
        store.record(reach(3, false, 0.01), 3000L, "border, net lagging now, flag 12% certain (test check), player 88%", 88, null);
        store.flush(3000L, 0L);
        HistoryStore restarted = new HistoryStore(dir);
        restarted.load(new ArrayList<>());
        PlayerHistory h = restarted.find(ALICE);
        assertEquals(91, h.peakRating());
        assertEquals(2000L, h.peakRatingMillis());
        assertEquals("[border, net lagging now (test check)] ray 3.010 > 3.0", h.recent().get(0).detail);
    }

    @Test
    void readsVersionOneFiles() throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        out.writeInt(PlayerHistory.MAGIC);
        out.writeByte(1);
        out.writeLong(ALICE.getMostSignificantBits());
        out.writeLong(ALICE.getLeastSignificantBits());
        out.writeUTF("Alice");
        out.writeLong(1000L);
        out.writeLong(1000L);
        out.writeLong(1L);
        out.writeLong(0L);
        out.writeInt(0);
        out.writeShort(0);
        out.writeShort(1);
        out.writeLong(1000L);
        out.writeUTF("ReachA");
        out.writeInt(1);
        out.writeBoolean(false);
        out.writeFloat(0.2f);
        out.writeInt(50);
        out.writeUTF("old");
        out.flush();
        PlayerHistory h = PlayerHistory.read(new java.io.DataInputStream(
                new java.io.ByteArrayInputStream(bytes.toByteArray())));
        assertEquals("Alice", h.name());
        assertEquals(1, h.recent().size());
        assertEquals(0, h.peakRating());
    }

    @Test
    void keepsOnlyTheNewestEntries() throws IOException {
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        int n = PlayerHistory.RECENT + 7;
        for (int i = 1; i <= n; i++) {
            store.record(reach(i, false, 0.1), i);
        }
        store.flush(n, 0L);
        HistoryStore restarted = new HistoryStore(dir);
        restarted.load(new ArrayList<>());
        PlayerHistory h = restarted.find(ALICE);
        assertEquals(n, h.failed(), "totals count everything");
        assertEquals(PlayerHistory.RECENT, h.recent().size());
        assertEquals(n, h.recent().get(0).count);
        assertEquals(n - PlayerHistory.RECENT + 1, h.recent().get(PlayerHistory.RECENT - 1).count);
    }

    /** A folder in the file's place cannot be read, as a locked file or one too many open: nothing of it is lost. */
    @Test
    void whatCouldNotBeReadIsKeptAndPutBeforeTheNew() throws IOException {
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        store.record(reach(3, true, 0.4), 1000L);
        store.recordBan(ALICE, "Alice", "first", 2000L);
        store.flush(2000L, 0L);
        java.nio.file.Path file = dir.toPath().resolve(ALICE + HistoryStore.SUFFIX);
        java.nio.file.Path away = dir.toPath().resolve("away");
        java.nio.file.Files.move(file, away);
        java.nio.file.Files.createDirectories(file.resolve("x"));

        HistoryStore restarted = new HistoryStore(dir);
        restarted.load(new ArrayList<>());
        restarted.record(reach(1, false, 0.1), 3000L);
        assertEquals(2, restarted.flush(3000L, 0L).size(), "not read, not written");
        java.nio.file.Files.delete(file.resolve("x"));
        java.nio.file.Files.delete(file);
        java.nio.file.Files.move(away, file);
        restarted.recordBan(ALICE, "Alice", "second", 4000L);
        assertTrue(restarted.flush(4000L, 0L).isEmpty());

        HistoryStore again = new HistoryStore(dir);
        again.load(new ArrayList<>());
        PlayerHistory h = again.find(ALICE);
        assertEquals(2, h.bans());
        assertEquals(2, h.failed());
        assertEquals(1, h.confirmed());
        assertEquals(1000L, h.firstMillis());
        assertEquals(4000L, h.lastMillis());
        assertEquals(3, h.checks().get(0).getValue().maxCount);
        assertEquals(4, h.recent().size());
        assertEquals("second", h.recent().get(0).detail);
        assertEquals("first", h.recent().get(2).detail);
    }

    @Test
    void aDamagedFileIsSetAside() throws IOException {
        java.nio.file.Path file = dir.toPath().resolve(ALICE + HistoryStore.SUFFIX);
        java.nio.file.Files.write(file, new byte[]{1, 2, 3, 4, 5});
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        store.record(reach(1, false, 0.1), 1000L);
        assertEquals(1, store.flush(1000L, 0L).size());
        assertEquals(5, java.nio.file.Files.size(dir.toPath().resolve(ALICE + HistoryStore.SUFFIX + ".broken")));
        assertEquals(1, store.find(ALICE).failed());
    }

    @Test
    void aPardonStartsTheBansAgainAndKeepsTheirEntries() throws IOException {
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        store.recordBan(ALICE, "Alice", "first", 1000L);
        assertTrue(store.forgiveBans("alice", 2000L));
        assertEquals(0, store.find(ALICE).bans());
        assertEquals(1, store.find(ALICE).recent().size());
        org.junit.jupiter.api.Assertions.assertFalse(store.forgiveBans("alice", 3000L), "none left");
        org.junit.jupiter.api.Assertions.assertFalse(store.forgiveBans("Bob", 3000L));
    }

    @Test
    void purgeDeletesOldPlayers() throws IOException {
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        store.record(reach(1, false, 0.1), 1000L);
        store.flush(1000L, 0L);
        assertEquals(1, store.purge(5000L));
        assertNull(store.find("Alice"));
        assertEquals(0, store.size());
        assertFalse(new File(dir, ALICE + HistoryStore.SUFFIX).exists());
    }

    @Test
    void renameMovesTheIndex() throws IOException {
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        store.record(reach(1, false, 0.1), 1000L);
        store.record(new Violation(CheckType.TIMER_A, ALICE, "Alicia", 1, false, 1, 0.02, "fast", -1), 2000L);
        assertNull(store.find("Alice"));
        assertEquals("Alicia", store.find("alicia").name());
        assertEquals(-1, store.find("alicia").recent().get(0).pingMs);
    }

    @Test
    void ignoresBrokenFiles() throws IOException {
        java.nio.file.Files.write(new File(dir, "junk" + HistoryStore.SUFFIX).toPath(), new byte[]{1, 2, 3});
        List<String> problems = new ArrayList<>();
        HistoryStore store = new HistoryStore(dir);
        assertEquals(0, store.load(problems));
        assertEquals(1, problems.size());
    }

    @Test
    void flagsOfOneKindInAFightShareAnEntry() throws IOException {
        HistoryStore store = new HistoryStore(dir);
        store.load(new ArrayList<>());
        long gap = PlayerHistory.SAME_FIGHT_MILLIS;
        store.record(reach(1, false, 0.1), 1000L, null, 5, "Reach");
        store.record(reach(2, false, 0.1), 2000L, null, 5, "Fly");
        for (int i = 0; i < 3 * PlayerHistory.RECENT; i++) {
            store.record(reach(3 + i, i == 0, 0.1), 3000L + i, null, 5, "Reach");
        }
        long last = 3000L + 3 * PlayerHistory.RECENT - 1;
        store.record(reach(900, false, 0.1), last + gap + 1, null, 5, "Reach");
        store.recordBan(ALICE, "Alice", "x", last + gap + 2);
        store.record(reach(901, false, 0.1), last + gap + 3, null, 5, "Reach");
        store.flush(last, 0L);

        HistoryStore restarted = new HistoryStore(dir);
        restarted.load(new ArrayList<>());
        List<PlayerHistory.Entry> recent = restarted.find("Alice").recent();
        assertEquals(5, recent.size());
        assertEquals(901, recent.get(0).count);
        assertTrue(recent.get(1).ban());
        assertEquals(1, recent.get(2).times);
        PlayerHistory.Entry fight = recent.get(3);
        assertEquals(3 * PlayerHistory.RECENT + 1, fight.times);
        assertEquals(1000L, fight.firstMillis);
        assertEquals(last, fight.millis);
        assertTrue(fight.confirmed, "one of them was");
        assertEquals(2, recent.get(4).count);
    }
}
