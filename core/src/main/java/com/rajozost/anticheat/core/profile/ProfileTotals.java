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
    /** Settled horizontal knockbacks and the summed share of each the client moved (VelocityChecks). */
    public long knockbacks;
    public double knockbackTaken;
    /** Sessions with a measured ping and the sum of their median transaction round trips in ms (LagChecks' alerts). */
    public long pingSessions;
    public long pingMillisSum;
    /** AutoClickerF: windows of 100 click intervals at 12.5+ clicks/s, and those with at most 2 outlier gaps. */
    public long fastClickWindows;
    public long nearTightClickWindows;
    /** AutoPotC: heals timed to a health drop, and those within 2 ticks of it. */
    public long heals;
    public long reflexHeals;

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
    }

    /** Share of fast click windows that were near-tight, 0-1 (NaN without any); AutoClickerF judges it. */
    public double nearTightShare() {
        return fastClickWindows == 0 ? Double.NaN : (double) nearTightClickWindows / fastClickWindows;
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
