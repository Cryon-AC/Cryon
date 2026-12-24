package com.rajozost.anticheat.core.check.lag;

/**
 * FakeLagD, first sign: the stalls whose burst has its only attack in its last tick, against how often the player's own
 * clicking gives that: {@code q(N)}, the share of fighting ticks with an attack and none in the {@code N - 1} ticks
 * before, for a burst of {@code N}. O(1) per tick, O({@value #MAX_TICKS}) per attack, no allocation.
 */
final class AttackStalls {

    static final int MIN_TICKS = 3;
    /** Longest pattern counted (ticks); longer bursts use it. */
    static final int MAX_TICKS = 20;
    static final int WINDOW = 32;
    static final int MIN_HITS = 4;
    /** Prior weight (fighting ticks) at the bound {@code 1 / N}: a new player's clicking is not known yet. */
    static final double PRIOR_TICKS = 200.0D;
    /** The counts are halved when the fighting ticks pass this (~20 minutes of fighting), so they follow the player. */
    static final double HALVE_AT_TICKS = 24_000.0D;

    /** Fighting ticks, and per N those with an attack and none in the N - 1 ticks before. */
    private double ticks;
    private final double[] alone = new double[MAX_TICKS + 1];
    final StallOdds odds = new StallOdds(WINDOW);

    /** A fighting tick, in a stall or not: under the null hypothesis a stall changes nothing. */
    void tick() {
        ticks++;
    }

    /** An attack came {@code interval} ticks after the last one. */
    void attack(long interval) {
        for (int n = (int) Math.min(MAX_TICKS, interval); n >= 1; n--) {
            alone[n]++;
        }
    }

    void halve() {
        if (ticks > HALVE_AT_TICKS) {
            ticks *= 0.5D;
            for (int n = 1; n <= MAX_TICKS; n++) {
                alone[n] *= 0.5D;
            }
        }
    }

    void stallEnded(int burst, boolean hit) {
        int n = Math.min(MAX_TICKS, burst);
        double bound = 1.0D / n;
        odds.add(hit, Math.min(bound, (alone[n] + PRIOR_TICKS * bound) / (ticks + PRIOR_TICKS)));
    }

    /**
     * How many of the last {@value #WINDOW} stalls, or of half of them (a cheat turned on just now), had that attack, if
     * those are at least {@code minHits} and chance gives so many at most 10^{@code -log} of the time; otherwise 0.
     */
    int beyondChance(long minHits, double log) {
        int half = Math.min(odds.size(), WINDOW / 2);
        if (odds.log10(half) <= -log && odds.hits >= minHits) {
            return half;
        }
        return odds.size() > half && odds.log10(odds.size()) <= -log && odds.hits >= minHits ? odds.size() : 0;
    }
}
