package com.rajozost.anticheat.core.profile;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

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
}
