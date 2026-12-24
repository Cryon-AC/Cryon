package com.rajozost.anticheat.core.check.lag;

/**
 * FakeLagD, second sign: how often the player's target came into reach around one of the player's stalls, against how
 * often it does in as many ticks of the fight at any other time.
 *
 * <p>LagRange holds its own packets while a target walks up, and lets go when the target is in reach; TickBase skips
 * ticks once it is, and runs them at once: stall after stall holds that very moment. Loss, Wi-Fi and frame hitches come
 * at any moment of the fight. So the null hypothesis needs no model of the line or of clicking: a stall whose burst
 * brought {@code N} ticks holds the moment with the chance {@code q(N)}, the share of the fight's ticks with an approach
 * among it, the {@code BEFORE - 1} ticks before and the {@code N} after. Stalls whose windows overlap would count one
 * approach twice, so the later one is not judged. The long stalls are also counted alone: on a line full of short ones
 * a cheat's long holds would be lost among them.
 *
 * <p>The target is the player attacked last, for {@value #FIGHT_TICKS} ticks after an attack while it is within
 * {@value #NEAR} blocks, in reach at {@value #REACH} blocks from the eye to the nearest point of its box as the client
 * shows it. O(1) per tick, O({@value #MAX_TICKS}) when it comes into reach, O({@value #WINDOW}) per stall that held it.
 */
final class ReachStalls {

    static final double REACH = 2.9D;
    static final double NEAR = 8.0D;
    static final int FIGHT_TICKS = 100;
    /** Ticks before the stall in which the approach still belongs to it. */
    static final int BEFORE = 5;
    static final int MAX_TICKS = 20;
    static final int WINDOW = 64;
    static final double PRIOR_TICKS = 200.0D;
    static final double PRIOR_PER_TICK = 0.05D;
    static final double HALVE_AT_TICKS = 3_000.0D;
    /** For what the average hides: a fight with more running in and out just while the line is bad. */
    static final double ALLOWANCE = 1.25D;

    /** After the last tick: the target is followed, and out of reach. */
    private boolean followed;
    private boolean apart;
    /** Ticks since it last came into reach; {@value #BEFORE} more than those followed, if it has not. */
    private int sinceApproach;
    private long clock;
    /** Ticks followed, and per N those with an approach in the window of a stall of N that begins after them. */
    private double ticks;
    private final double[] coming = new double[MAX_TICKS + 1];

    // The stall being read: when it began, whether the target was followed, and whether it came into reach in its window.
    private long stallAt;
    private boolean stallFollowed;
    private boolean stallReached;
    /** The approach may have caused the stall. */
    private boolean stallOwed;

    /** Stalls whose windows do not overlap. */
    private static final class Ring {
        final StallOdds odds = new StallOdds(WINDOW);
        /** When the burst of the last one ended. */
        long end = -BEFORE;
    }

    private final Ring all = new Ring();
    private final Ring longOnes = new Ring();
    /** The stalls that gave the last chance returned. */
    StallOdds odds = all.odds;
    private long judged;

    /** Another target: its approach starts anew. */
    void retarget() {
        followed = false;
        apart = false;
    }

    /**
     * The next tick comes after a stall. The first hits follow an approach, and their particles and sounds can make the
     * client hitch: a stall after one is not judged, unless the client's frames kept running in it ({@code framesRan}),
     * or the approach was in the very last tick and that one had no own attack ({@code attacked}).
     */
    void stallBegins(boolean framesRan, boolean attacked) {
        stallAt = clock;
        stallFollowed = followed;
        stallReached = sinceApproach < BEFORE;
        stallOwed = stallReached && !framesRan && (sinceApproach > 0 || attacked);
    }

    /** A client tick after which the client shows the target {@code distance} away; NaN: unknown, or no fight. */
    void tick(double distance) {
        clock++;
        boolean before = followed;
        followed = distance <= NEAR;
        if (!followed) {
            apart = false;
            return;
        }
        sinceApproach = before ? sinceApproach + 1 : BEFORE;
        ticks++;
        if (distance > REACH) {
            apart = true;
        } else if (apart) {
            for (int n = 1; n <= MAX_TICKS; n++) {
                coming[n] += Math.min(n + BEFORE, sinceApproach);
            }
            apart = false;
            sinceApproach = 0;
            stallReached = true;
        }
        if (ticks > HALVE_AT_TICKS) {
            ticks *= 0.5D;
            for (int n = 1; n <= MAX_TICKS; n++) {
                coming[n] *= 0.5D;
            }
        }
    }

    /**
     * The stall ended with {@code n} ticks at once. Returns the chance (log10) that so many of the last stalls held an
     * approach, or 0 if this one did not or is not judged.
     */
    double stallEnded(int n, boolean isLong) {
        if (!stallFollowed || stallOwed || n > MAX_TICKS) {
            return 0.0D;
        }
        double log = judge(all, n);
        odds = all.odds;
        double alone = isLong ? judge(longOnes, n) : 0.0D;
        if (alone < log) {
            odds = longOnes.odds;
            return alone;
        }
        return log;
    }

    private double judge(Ring ring, int n) {
        if (stallAt - ring.end < BEFORE) {
            return 0.0D;
        }
        ring.end = clock;
        judged += ring == all ? 1 : 0;
        ring.odds.add(stallReached, Math.min(1.0D, ALLOWANCE
                * (coming[n] + PRIOR_TICKS * Math.min(1.0D, PRIOR_PER_TICK * (n + BEFORE))) / (ticks + PRIOR_TICKS)));
        return stallReached ? ring.odds.log10(ring.odds.size()) : 0.0D;
    }

    /** A failure: the next one needs new stalls. */
    void clear() {
        all.odds.clear();
        longOnes.odds.clear();
    }

    long judged() {
        return judged;
    }
}
