package com.rajozost.anticheat.core.check.lag;

/**
 * How often a player holds packets while fighting against how often out of combat: what BacktrackA and FakeLagA fail on
 * ({@link LagChecks} has the model). One per rule. O(capacity), no allocation.
 */
final class HoldRate {

    static final int EPISODE_WINDOW_SECONDS = 20;
    static final int EPISODES_TO_FAIL = 3;
    /** Out-of-combat time (decayed) needed before the baseline can be trusted. */
    static final int MIN_CALM_SECONDS = 10;
    /**
     * Prior added to the out-of-combat rate: as if the player had held this many times in {@link #CALM_PRIOR_SECONDS}
     * s. Keeps a few lucky calm seconds without holds from making every combat hold look suspicious, so the baseline
     * can be used after a short calm.
     */
    static final double CALM_PRIOR_HOLDS = 1.0D;
    static final double CALM_PRIOR_SECONDS = 5.0D;
    /** The most likely a connection may be to hold this often in combat by chance (see tooOften). */
    static final double CHANCE = 0.005D;
    private static final double FULL_WEIGHT_AT_MS = 200.0D;
    private static final long EPISODE_WINDOW_NANOS = EPISODE_WINDOW_SECONDS * 1_000_000_000L;
    private static final int EPISODE_CAPACITY = 64;

    private final LagLine line;
    private final FightTime time;
    /** How many times more often than out of combat a player must hold packets while fighting. */
    private final double ratio;
    // Holds, decayed with the time they are divided by.
    private double combatHolds;
    private double calmHolds;
    private final long[] episodes = new long[EPISODE_CAPACITY];
    private int episodeCount;
    private int episodeNext;

    HoldRate(LagLine line, FightTime time, double ratio) {
        this.line = line;
        this.time = time;
        this.ratio = ratio;
    }

    void decay(double keep) {
        combatHolds *= keep;
        calmHolds *= keep;
    }

    /**
     * Combat or calm by the state at the start of the hold, exactly as the time is counted: a hold that begins in calm
     * time and catches the first attack of a fight would otherwise count as a combat hold against calm time (a 15 FPS
     * client, whose answers wait up to a frame, failed BacktrackA at every fight).
     */
    boolean inCombat(long start) {
        long attackBefore = line.attackAtOrBefore(start);
        return attackBefore != Long.MIN_VALUE && attackBefore >= start - FightTime.COMBAT_LEAD_NANOS;
    }

    void addCalm() {
        calmHolds++;
    }

    /** Adds a combat hold that ended at {@code nanos}; returns how many the last seconds had. */
    int addCombat(long nanos) {
        combatHolds++;
        episodes[episodeNext] = nanos;
        episodeNext = (episodeNext + 1) % EPISODE_CAPACITY;
        episodeCount = Math.min(EPISODE_CAPACITY, episodeCount + 1);
        int recent = 0;
        for (int k = 0; k < episodeCount; k++) {
            if (nanos - episodes[k] <= EPISODE_WINDOW_NANOS) {
                recent++;
            }
        }
        return recent;
    }

    static double weight(long excess) {
        return 1.0D + Math.min(1.0D, excess / 1e6 / FULL_WEIGHT_AT_MS);
    }

    /**
     * True after {@code recent} combat holds if this player holds packets clearly more often while fighting than out of
     * combat. A bad connection holds them all the time; a cheat holds them when it helps. Needs some time out of combat
     * to know the connection.
     */
    boolean tooOften(int recent, boolean steady) {
        if (recent < EPISODES_TO_FAIL) {
            return false;
        }
        // Steady holds need no calm time of their own: a bad connection never holds 6 times in a row for the same
        // length (but for what InboundHolds excuses), and the prior alone stands in for the calm rate (a
        // player who fights from the first second).
        if (!steady && time.calmSeconds < MIN_CALM_SECONDS || time.combatSeconds <= 0.0D) {
            return false;
        }
        // Both rates are estimates from a few holds: a line that loses packets stalls two or three times in the first
        // seconds of a fight now and then. So even a connection that held ratio times as often as in calm play would
        // hardly ever hold this many times in the same time by chance (Poisson).
        double calmRate = (calmHolds + CALM_PRIOR_HOLDS)
                / (time.calmSeconds + (steady ? InboundHolds.STEADY_PRIOR_SECONDS : CALM_PRIOR_SECONDS));
        double usual = calmRate * time.combatSeconds;
        return steady ? combatHolds >= InboundHolds.STEADY_RATIO * usual
                : chanceOf(Math.round(combatHolds), ratio * usual) < CHANCE;
    }

    /** The chance of {@code holds} or more where {@code expected} are usual (Poisson). */
    static double chanceOf(long holds, double expected) {
        double term = Math.exp(-expected);
        double fewer = 0.0D;
        for (int n = 0; n < holds; n++) {
            fewer += term;
            term *= expected / (n + 1);
        }
        return 1.0D - fewer;
    }
}
