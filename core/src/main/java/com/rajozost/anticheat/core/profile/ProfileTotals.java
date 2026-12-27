package com.rajozost.anticheat.core.profile;

/** Summed {@link CombatProfile} counters of one player over sessions. Plain data; not thread-safe. */
public final class ProfileTotals {

    public String name = "";
    public long lastMillis;
    public long sessions;
    public long hits;
    public final long[] reach = new long[CombatProfile.BUCKETS];
    public long combatClicks;
    public long combatAttacks;
    /** Ticks counted as fighting (up to 40 after an attack). */
    public long combatTicks;
    public final long[] aim = new long[CombatProfile.AIM_BUCKETS];
    /** Settled horizontal knockbacks and the summed share of each the client moved (JumpResetChecks). */
    public long knockbacks;
    public double knockbackTaken;
    /** Sessions with a measured ping and the sum of their median transaction round trips in ms (LagChecks' alerts). */
    public long pingSessions;
    public long pingMillisSum;
    /** No longer counted (AutoClickerF was removed 2026-12-22); read and written so earlier sessions stay readable. */
    public long fastClickWindows;
    public long nearTightClickWindows;
    /** AutoPotC: heals timed to a health drop, and those within 2 ticks of it. */
    public long heals;
    public long reflexHeals;
    /** AimP: windows of 400 fight ticks whose reflexes were judged, and the sum of their scores. */
    public long reflexWindows;
    public double reflexScores;
    /**
     * Outcome (F7, version 6): fight clicks on a player and the attacks among them, by the opponent's distance
     * ({@link CombatProfile#OUT_DISTANCE}), speed (slow, fast) and the angle off the crosshair (narrow, wide).
     */
    public final long[] distanceClicks = new long[CombatProfile.DISTANCES];
    public final long[] distanceHits = new long[CombatProfile.DISTANCES];
    public final long[] speedClicks = new long[2];
    public final long[] speedHits = new long[2];
    public final long[] angleClicks = new long[2];
    public final long[] angleHits = new long[2];
    /** BacktrackJ (version 8): what the player's fights showed over its sessions, and in the one to add; null without. */
    public Suspicion suspicion;
    public Suspicion.Session fights;

    public void add(ProfileTotals o) {
        sessions += o.sessions;
        hits += o.hits;
        for (int i = 0; i < CombatProfile.BUCKETS; i++) {
            reach[i] += o.reach[i];
        }
        combatClicks += o.combatClicks;
        combatAttacks += o.combatAttacks;
        combatTicks += o.combatTicks;
        for (int i = 0; i < CombatProfile.AIM_BUCKETS; i++) {
            aim[i] += o.aim[i];
        }
        knockbacks += o.knockbacks;
        knockbackTaken += o.knockbackTaken;
        pingSessions += o.pingSessions;
        pingMillisSum += o.pingMillisSum;
        fastClickWindows += o.fastClickWindows;
        nearTightClickWindows += o.nearTightClickWindows;
        heals += o.heals;
        reflexHeals += o.reflexHeals;
        reflexWindows += o.reflexWindows;
        reflexScores += o.reflexScores;
        for (int i = 0; i < CombatProfile.DISTANCES; i++) {
            distanceClicks[i] += o.distanceClicks[i];
            distanceHits[i] += o.distanceHits[i];
        }
        for (int i = 0; i < 2; i++) {
            speedClicks[i] += o.speedClicks[i];
            speedHits[i] += o.speedHits[i];
            angleClicks[i] += o.angleClicks[i];
            angleHits[i] += o.angleHits[i];
        }
        if (o.suspicion != null) {
            suspicion = o.suspicion;
        }
        if (o.fights != null) {
            suspicion = (suspicion == null ? Suspicion.NONE : suspicion).with(o.fights);
        }
    }

    private static double rate(long hits, long clicks) {
        return clicks == 0 ? Double.NaN : Math.min(1.0D, (double) hits / clicks);
    }

    /** Attacks per fight click with the opponent in a distance bucket (0 close, 1 middle, 2 far); NaN without. */
    public double distanceRate(int bucket) {
        return rate(distanceHits[bucket], distanceClicks[bucket]);
    }

    /** Attacks per fight click on a slow (0) or fast (1) opponent; NaN without. */
    public double speedRate(int bucket) {
        return rate(speedHits[bucket], speedClicks[bucket]);
    }

    /** Attacks per fight click within (0) or beyond (1) 10 degrees of the opponent's centre; NaN without. */
    public double angleRate(int bucket) {
        return rate(angleHits[bucket], angleClicks[bucket]);
    }

    /**
     * Far hit rate against the player's own close-range one (its level): a hand loses accuracy with distance, a reach
     * cheat or aura does not. NaN without {@link OutcomeScore#MIN_CLICKS} clicks in both.
     */
    public double farRatio() {
        return ratio(distanceHits[2], distanceClicks[2], distanceHits[0], distanceClicks[0]);
    }

    /** Hit rate on fast opponents against the player's own on slow ones. */
    public double fastRatio() {
        return ratio(speedHits[1], speedClicks[1], speedHits[0], speedClicks[0]);
    }

    /** Hit rate at wide angles against the player's own at narrow ones. */
    public double wideRatio() {
        return ratio(angleHits[1], angleClicks[1], angleHits[0], angleClicks[0]);
    }

    private static double ratio(long hits, long clicks, long baseHits, long baseClicks) {
        if (clicks < OutcomeScore.MIN_CLICKS || baseClicks < OutcomeScore.MIN_CLICKS || baseHits == 0) {
            return Double.NaN;
        }
        return ((double) hits / clicks) / ((double) baseHits / baseClicks);
    }


    /** The player's usual ping: the mean of its sessions' median round trips in ms, or -1 without any. */
    public long normalPingMillis() {
        return pingSessions == 0 ? -1L : Math.round((double) pingMillisSum / pingSessions);
    }

    /** Hits whose aim was measured. */
    public long aimed() {
        long n = 0;
        for (long v : aim) {
            n += v;
        }
        return n;
    }

    /** Share of measured hits aimed within 1 degree of the target's centre, 0-1 (NaN without any). */
    public double centreShare() {
        long n = aimed();
        return n == 0 ? Double.NaN : (double) aim[0] / n;
    }

    /** Left clicks per second while fighting (NaN without combat ticks). */
    public double combatCps() {
        return combatTicks == 0 ? Double.NaN : 20.0D * combatClicks / combatTicks;
    }

    /** Average share of the horizontal knockback taken, about 1 for vanilla (NaN without knockbacks). */
    public double knockbackShare() {
        return knockbacks == 0 ? Double.NaN : knockbackTaken / knockbacks;
    }

    /**
     * AimP's mean score: how surely the aim answered the opponent's moves faster than they can be seen (NaN without
     * windows). It depends on the hand and its opponents (fitted hands -1.1 to 0.6), so only a comparison tells.
     */
    public double reflexMean() {
        return reflexWindows == 0 ? Double.NaN : reflexScores / reflexWindows;
    }

    /** Share of hits whose shortest legitimate ray was 2.9-3.0 blocks, 0-1 (NaN without hits). */
    public double edgeShare() {
        return hits == 0 ? Double.NaN : (double) reach[CombatProfile.EDGE_BUCKET] / hits;
    }

    /**
     * Share of hits at 2.8 blocks or more (the shortest legitimate ray, beyond 3.0 included), 0-1 (NaN without hits).
     * The profile's main number: corpus legit players 0.06-0.25 (0.25 at 200 ms ping), blatant reach/aura 0.4-0.7.
     */
    public double farShare() {
        return hits == 0 ? Double.NaN
                : (double) (reach[CombatProfile.EDGE_BUCKET - 1] + reach[CombatProfile.EDGE_BUCKET]
                + reach[CombatProfile.BUCKETS - 1]) / hits;
    }

    /** Attack packets per left click while fighting, 0-1 (NaN without clicks). */
    public double accuracy() {
        return combatClicks == 0 ? Double.NaN : Math.min(1.0D, (double) combatAttacks / combatClicks);
    }

    public ProfileTotals copy() {
        ProfileTotals c = new ProfileTotals();
        c.name = name;
        c.lastMillis = lastMillis;
        c.add(this);
        return c;
    }
}
