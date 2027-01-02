package com.rajozost.anticheat.core.profile;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** CombatProfile counting and ProfileStore persistence and ranking. */
class ProfileStoreTest {

    private static AttackResult hit(double ray) {
        AttackResult a = new AttackResult();
        a.status = AttackResult.Status.OK;
        a.minRayDistance = ray;
        a.reachLimit = AttackResult.SURVIVAL_REACH;
        return a;
    }

    @Test
    void bucketsSplitAtTheEdges() {
        assertEquals(0, CombatProfile.bucket(1.2));
        assertEquals(1, CombatProfile.bucket(2.0));
        assertEquals(3, CombatProfile.bucket(2.85));
        assertEquals(CombatProfile.EDGE_BUCKET, CombatProfile.bucket(2.95));
        assertEquals(CombatProfile.BUCKETS - 1, CombatProfile.bucket(3.2));
    }

    @Test
    void profileCountsHitsAndCombatClicks() {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        CombatProfile p = new CombatProfile();
        p.onAttack(ctx, hit(2.95));
        p.onAttack(ctx, hit(2.2));
        p.onAttack(ctx, hit(Double.POSITIVE_INFINITY));
        AttackResult creative = hit(4.0);
        creative.reachLimit = AttackResult.CREATIVE_REACH;
        p.onAttack(ctx, creative);
        ProfileTotals t = p.snapshot();
        assertEquals(2, t.hits);
        assertEquals(1, t.reach[CombatProfile.EDGE_BUCKET]);
        assertEquals(0.5, t.edgeShare(), 1e-9);
        assertEquals(1, t.sessions);
    }

    private static ProfileTotals session(long hits, long edge, long clicks, long attacks) {
        ProfileTotals t = new ProfileTotals();
        t.sessions = 1;
        t.hits = hits;
        t.reach[CombatProfile.EDGE_BUCKET] = edge;
        t.reach[2] = hits - edge;
        t.combatClicks = clicks;
        t.combatAttacks = attacks;
        return t;
    }

    @Test
    void storeSumsSavesLoadsAndRanks(@TempDir File dir) throws Exception {
        File f = new File(dir, "profiles.dat");
        ProfileStore store = new ProfileStore(f);
        UUID closet = UUID.randomUUID();
        for (int i = 0; i < 20; i++) {
            store.add(UUID.randomUUID(), "p" + i, 1000L, session(400, 4 + i, 1000, 500 + i));
        }
        store.add(closet, "Closet", 2000L, session(200, 100, 300, 300));
        store.add(closet, "Closet", 3000L, session(200, 100, 300, 300));
        store.save();

        ProfileStore again = new ProfileStore(f);
        assertEquals(21, again.load());
        ProfileTotals t = again.find("closet");
        assertNotNull(t);
        assertEquals(2, t.sessions);
        assertEquals(400, t.hits);
        assertEquals(0.5, t.edgeShare(), 1e-9);
        assertEquals(1.0, t.accuracy(), 1e-9);
        assertEquals(3000L, t.lastMillis);
        ProfileStore.Rank edge = again.rankFarShare(closet, t.farShare());
        assertEquals(20, edge.players);
        assertEquals(100, edge.percentile());
        assertEquals(100, again.rankAccuracy(closet, t.accuracy()).percentile());
        assertEquals(0, again.rankFarShare(closet, 0.0).percentile());

        assertEquals(20, again.purge(1500L));
        assertNull(again.find("p3"));
        assertEquals(-1, again.rankFarShare(closet, 0.5).percentile());
    }

    @Test
    void dropsTheLongestUnseenPastTheCap(@TempDir File dir) throws Exception {
        File f = new File(dir, "profiles.dat");
        ProfileStore store = new ProfileStore(f);
        ProfileTotals s = session(300, 3, 300, 300);
        // The longest-unseen profile, added first; every later one is seen more recently.
        store.add(new UUID(0L, 1L), "oldest", 1_000L, s);
        for (int i = 0; i < ProfileStore.MAX_RECORDS; i++) {
            store.add(new UUID(1L, i), "p" + i, 2_000L + i, s);
        }
        store.save();
        ProfileStore again = new ProfileStore(f);
        assertEquals(ProfileStore.MAX_RECORDS, again.load(), "the store never grows past the cap");
        assertNull(again.find("oldest"), "the longest-unseen profile was dropped to stay within the cap");
        assertNotNull(again.find("p" + (ProfileStore.MAX_RECORDS - 1)), "the most recent profiles are kept");
    }

    @Test
    void trimsAnOversizedFileOnLoadAndShrinksIt(@TempDir File dir) throws Exception {
        File f = new File(dir, "profiles.dat");
        // A file left by an older build with no cap: more records than the cap allows. Written straight into the
        // store's maps so add()'s cap does not get in the way, then saved through the real writer.
        ProfileStore writer = new ProfileStore(f);
        @SuppressWarnings("unchecked")
        Map<UUID, ProfileTotals> players = (Map<UUID, ProfileTotals>) fieldValue(writer, "players");
        @SuppressWarnings("unchecked")
        Map<String, UUID> byName = (Map<String, UUID>) fieldValue(writer, "byName");
        int over = ProfileStore.MAX_RECORDS + 3;
        for (int i = 0; i < over; i++) {
            ProfileTotals t = new ProfileTotals();
            t.name = "p" + i;
            t.lastMillis = 1_000L + i; // p0 is the longest-unseen, p(over-1) the most recent
            players.put(new UUID(7L, i), t);
            byName.put(t.name.toLowerCase(), new UUID(7L, i));
        }
        setField(writer, "dirty", true);
        writer.save();

        ProfileStore again = new ProfileStore(f);
        assertEquals(ProfileStore.MAX_RECORDS, again.load(), "an oversized file is trimmed to the cap on load");
        assertNull(again.find("p0"), "the longest-unseen profiles are dropped");
        assertNull(again.find("p2"), "the excess beyond the cap is dropped, not just one record");
        assertNotNull(again.find("p" + (over - 1)), "the most recent profiles are kept");

        // The trim marked the store dirty, so saving again shrinks the file on disk.
        again.save();
        ProfileStore reloaded = new ProfileStore(f);
        assertEquals(ProfileStore.MAX_RECORDS, reloaded.load(), "the shrunk store is persisted to disk");
    }

    @Test
    void addTerminatesWhenEveryRecordSharesTheMaxTimestamp(@TempDir File dir) throws Exception {
        // A corrupt or crafted file at the cap whose records all carry lastMillis = Long.MAX_VALUE. Eviction must still
        // drop one, so a new profile does not spin the insert loop forever.
        ProfileStore store = new ProfileStore(new File(dir, "profiles.dat"));
        @SuppressWarnings("unchecked")
        Map<UUID, ProfileTotals> players = (Map<UUID, ProfileTotals>) fieldValue(store, "players");
        @SuppressWarnings("unchecked")
        Map<String, UUID> byName = (Map<String, UUID>) fieldValue(store, "byName");
        for (int i = 0; i < ProfileStore.MAX_RECORDS; i++) {
            ProfileTotals t = new ProfileTotals();
            t.name = "p" + i;
            t.lastMillis = Long.MAX_VALUE;
            players.put(new UUID(9L, i), t);
            byName.put(t.name.toLowerCase(), new UUID(9L, i));
        }
        assertTimeoutPreemptively(Duration.ofSeconds(10), () ->
                store.add(new UUID(3L, 1L), "fresh", 5_000L, session(100, 1, 100, 100)));
        assertEquals(ProfileStore.MAX_RECORDS, players.size(), "the store stays within the cap");
        assertNotNull(store.find("fresh"), "the new profile was added");
    }

    private static Object fieldValue(Object target, String name) throws Exception {
        java.lang.reflect.Field field = ProfileStore.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = ProfileStore.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test
    void aimBucketsSplitAtTheEdges() {
        assertEquals(0, CombatProfile.aimBucket(0.4));
        assertEquals(1, CombatProfile.aimBucket(1.0));
        assertEquals(2, CombatProfile.aimBucket(9.9));
        assertEquals(CombatProfile.AIM_BUCKETS - 1, CombatProfile.aimBucket(45.0));
    }

    @Test
    void versionTwoKeepsAimClicksAndKnockback(@TempDir File dir) throws Exception {
        File f = new File(dir, "profiles.dat");
        ProfileStore store = new ProfileStore(f);
        UUID id = UUID.randomUUID();
        ProfileTotals s = session(400, 4, 1000, 500);
        s.combatTicks = 2000;
        s.aim[0] = 30;
        s.aim[3] = 70;
        s.knockbacks = 60;
        s.knockbackTaken = 39.0;
        store.add(id, "Kb", 1000L, s);
        for (int i = 0; i < 12; i++) {
            ProfileTotals o = session(400, 4, 1000, 500);
            o.knockbacks = 100;
            o.knockbackTaken = 70.0 + i;
            o.combatTicks = 2000;
            store.add(UUID.randomUUID(), "o" + i, 1000L, o);
        }
        store.save();
        ProfileStore again = new ProfileStore(f);
        again.load();
        ProfileTotals t = again.find("kb");
        assertEquals(0.3, t.centreShare(), 1e-9);
        assertEquals(10.0, t.combatCps(), 1e-9);
        assertEquals(0.65, t.knockbackShare(), 1e-9);
        ProfileStore.Rank r = again.rankKnockback(id, t.knockbackShare());
        assertEquals(12, r.players);
        assertEquals(0, r.below);
    }

    @Test
    void versionThreeKeepsTheNormalPing(@TempDir File dir) throws Exception {
        File f = new File(dir, "profiles.dat");
        ProfileStore store = new ProfileStore(f);
        UUID id = UUID.randomUUID();
        ProfileTotals a = session(0, 0, 0, 0);
        a.pingSessions = 1;
        a.pingMillisSum = 40;
        store.add(id, "Ping", 1000L, a);
        ProfileTotals b = session(0, 0, 0, 0);
        b.pingSessions = 1;
        b.pingMillisSum = 61;
        store.add(id, "Ping", 2000L, b);
        store.save();
        ProfileStore again = new ProfileStore(f);
        again.load();
        assertEquals(51, again.find("ping").normalPingMillis());
        assertEquals(-1, new ProfileTotals().normalPingMillis());
    }

    @Test
    void versionFourKeepsClickWindows(@TempDir File dir) throws Exception {
        File f = new File(dir, "profiles.dat");
        ProfileStore store = new ProfileStore(f);
        UUID id = UUID.randomUUID();
        ProfileTotals a = session(0, 0, 0, 0);
        a.fastClickWindows = 300;
        a.nearTightClickWindows = 30;
        store.add(id, "Clicks", 1000L, a);
        ProfileTotals b = session(0, 0, 0, 0);
        b.fastClickWindows = 100;
        b.nearTightClickWindows = 50;
        store.add(id, "Clicks", 2000L, b);
        store.save();
        ProfileStore again = new ProfileStore(f);
        again.load();
        ProfileTotals t = again.find("clicks");
        assertEquals(400, t.fastClickWindows);
        assertEquals(80, t.nearTightClickWindows);
    }

    @Test
    void versionSevenKeepsAndRanksTheReflexes(@TempDir File dir) throws Exception {
        File f = new File(dir, "profiles.dat");
        ProfileStore store = new ProfileStore(f);
        UUID assisted = UUID.randomUUID();
        store.add(assisted, "Aim", 1000L, reflexes(30, 12.0D));
        store.add(assisted, "Aim", 2000L, reflexes(30, 18.0D));
        for (int i = 0; i < 12; i++) {
            store.add(UUID.randomUUID(), "h" + i, 1000L, reflexes(60, -30.0D + i));
        }
        store.add(UUID.randomUUID(), "New", 1000L, reflexes(ProfileStore.MIN_REFLEX_WINDOWS - 1, 90.0D));
        store.save();
        ProfileStore again = new ProfileStore(f);
        again.load();
        ProfileTotals t = again.find("aim");
        assertEquals(0.5D, t.reflexMean(), 1e-9);
        ProfileStore.Rank r = again.rankReflexes(assisted, t.reflexMean());
        assertEquals(12, r.players);
        assertEquals(12, r.below);
    }

    private static ProfileTotals reflexes(long windows, double scores) {
        ProfileTotals t = session(0, 0, 0, 0);
        t.reflexWindows = windows;
        t.reflexScores = scores;
        return t;
    }

    @Test
    void versionEightKeepsWhatTheFightsShowed(@TempDir File dir) throws Exception {
        File file = new File(dir, "profiles.dat");
        ProfileStore store = new ProfileStore(file);
        UUID suspect = UUID.randomUUID();
        UUID honest = UUID.randomUUID();
        store.add(honest, "Honest", 1L, session(1, 0, 1, 1));
        ProfileTotals first = session(1, 0, 1, 1);
        first.fights = new Suspicion.Session(4.0D, false, 0L, 3_600_000L);
        store.add(suspect, "Suspect", 1L, first);
        ProfileTotals second = session(1, 0, 1, 1);
        second.fights = new Suspicion.Session(1.5D, false, 86_400_000L, 90_000_000L);
        store.add(suspect, "Suspect", 2L, second);
        store.save();

        ProfileStore loaded = new ProfileStore(file);
        assertEquals(2, loaded.load());
        assertNull(loaded.find("Honest").suspicion);
        Suspicion kept = loaded.find("Suspect").suspicion;
        assertEquals(store.find("Suspect").suspicion.earlier, kept.earlier);
        assertEquals(3.3D, kept.earlier, 0.1D);
        assertEquals(1.5D, kept.last);
        assertEquals(90_000_000L, kept.millis);
    }

    @Test
    void readsVersionOneFiles(@TempDir File dir) throws Exception {
        File f = new File(dir, "profiles.dat");
        UUID id = UUID.randomUUID();
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream(f))) {
            out.writeInt(ProfileStore.MAGIC);
            out.writeByte(1);
            out.writeInt(1);
            out.writeLong(id.getMostSignificantBits());
            out.writeLong(id.getLeastSignificantBits());
            out.writeUTF("Old");
            out.writeLong(5L);
            out.writeLong(2L);
            out.writeLong(10L);
            out.writeByte(CombatProfile.BUCKETS);
            for (int b = 0; b < CombatProfile.BUCKETS; b++) {
                out.writeLong(b == 0 ? 10L : 0L);
            }
            out.writeLong(40L);
            out.writeLong(20L);
        }
        ProfileStore store = new ProfileStore(f);
        assertEquals(1, store.load());
        ProfileTotals t = store.find("old");
        assertEquals(10, t.hits);
        assertEquals(20, t.combatAttacks);
        assertEquals(0, t.knockbacks);
        assertEquals(Double.NaN, t.knockbackShare());
    }

    private static ProfileTotals outcome(String name, long ping, long farHits, long fastHits) {
        ProfileTotals t = new ProfileTotals();
        t.name = name;
        t.sessions = 1;
        t.pingSessions = 1;
        t.pingMillisSum = ping;
        t.distanceClicks[0] = 400;
        t.distanceHits[0] = 200;
        t.distanceClicks[2] = 400;
        t.distanceHits[2] = farHits;
        t.speedClicks[0] = 400;
        t.speedHits[0] = 200;
        t.speedClicks[1] = 400;
        t.speedHits[1] = fastHits;
        t.angleClicks[0] = 400;
        t.angleHits[0] = 200;
        t.angleClicks[1] = 400;
        t.angleHits[1] = 40;
        return t;
    }

    @Test
    void outcomeSurvivesSaveAndLoadAndRanksAgainstTheSamePing(@TempDir File dir) throws Exception {
        File f = new File(dir, "profiles.dat");
        ProfileStore store = new ProfileStore(f);
        for (int i = 0; i < 12; i++) {
            store.add(UUID.randomUUID(), "legit" + i, 1L, outcome("legit" + i, 40, 60 + i, 100 + i));
        }
        // Other ping band: never compared with a 40 ms player.
        for (int i = 0; i < 12; i++) {
            store.add(UUID.randomUUID(), "far" + i, 1L, outcome("far" + i, 200, 300, 300));
        }
        UUID aura = UUID.randomUUID();
        ProfileTotals cheat = outcome("aura", 40, 190, 195);
        cheat.angleHits[1] = 150;
        store.add(aura, "aura", 1L, cheat);
        store.save();
        ProfileStore loaded = new ProfileStore(f);
        assertEquals(25, loaded.load());
        ProfileTotals t = loaded.find("aura");
        assertEquals(190, t.distanceHits[2]);
        assertEquals(150, t.angleHits[1]);
        assertEquals(0.95D, t.farRatio(), 1e-9);
        OutcomeScore o = loaded.outcome(aura, t);
        assertEquals(0, o.band);
        assertEquals(100, o.percentile[0]);
        assertEquals(100, o.percentile[1]);
        assertEquals(12, o.compared[0]);
        assertEquals(100, o.score);
    }
}
