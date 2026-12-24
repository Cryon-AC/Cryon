package com.rajozost.anticheat.core.check.lag;

/**
 * FakeLagD, second sign: how often the player's target came into reach during one of the player's stalls, against how
 * often it does in as many ticks of the fight at any other time.
 *
 * <p>LagRange holds its own packets while a target walks up, and lets go when the target is in reach: stall after stall
 * holds that very moment. Loss, Wi-Fi and frame hitches come at any moment of the fight. So the null hypothesis needs no
 * model of the line or of clicking: a stall whose burst brought {@code N} ticks holds the moment with the chance
 * {@code q(N)}, the share of the fight's ticks after which the target, out of reach, came into it within {@code N} more.
 *
 * <p>The target is the player attacked last, for {@value #FIGHT_TICKS} ticks after an attack while it is within
 * {@value #NEAR} blocks, in reach at {@value #REACH} blocks from the eye to the nearest point of its box as the client
 * shows it. O(1) per tick, O({@value #MAX_TICKS}) when it comes into reach, O({@value #WINDOW}) per stall that held it.
 */
final class ReachStalls {

    static final double REACH = 2.9D;
    static final double NEAR = 8.0D;
    static final int FIGHT_TICKS = 100;
    static final int MIN_TICKS = 2;
    static final int MAX_TICKS = 20;
    static final int WINDOW = 64;
    static final double PRIOR_TICKS = 200.0D;
    static final double PRIOR_PER_TICK = 0.05D;
    static final double HALVE_AT_TICKS = 3_000.0D;
    /** For what the average hides: a fight with more running in and out just while the line is bad. */
    static final double ALLOWANCE = 1.25D;

    /** After the last tick: the target is followed, and for how many ticks in a row it has been out of reach. */
    private boolean followed;
    private int apart;
    /** Ticks followed, and per N those with the target out of reach that it came into within N more. */
    private double ticks;
    private final double[] coming = new double[MAX_TICKS + 1];

    // The stall being read: the last tick before it, and whether the target came into reach in its burst.
    private boolean stallFollowed;
    private boolean stallApart;
    private boolean stallReached;

    final StallOdds odds = new StallOdds(WINDOW);
    private long judged;

    /** Another target: its approach starts anew. */
    void retarget() {
        followed = false;
        apart = 0;
    }

    /** The next tick comes after a stall. */
    void stallBegins() {
        stallFollowed = followed;
        stallApart = apart > 0;
        stallReached = false;
    }

    /** A client tick after which the client shows the target {@code distance} away; NaN: unknown, or no fight. */
    void tick(double distance) {
        followed = distance <= NEAR;
        if (!followed) {
            apart = 0;
            return;
        }
        ticks++;
        if (distance > REACH) {
            apart++;
        } else if (apart > 0) {
            for (int n = 1; n <= MAX_TICKS; n++) {
                coming[n] += Math.min(n, apart);
            }
            apart = 0;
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
     * The stall ended with {@code n} ticks at once. Returns the chance (log10) that so many of the last stalls brought
     * the target into reach, or 0 if this one did not or is not judged.
     */
    double stallEnded(int n) {
        if (!stallFollowed || n < MIN_TICKS || n > MAX_TICKS) {
            return 0.0D;
        }
        judged++;
        boolean hit = stallApart && stallReached;
        odds.add(hit, Math.min(1.0D, ALLOWANCE * (coming[n] + PRIOR_TICKS * Math.min(1.0D, PRIOR_PER_TICK * n))
                / (ticks + PRIOR_TICKS)));
        return hit ? odds.log10(odds.size()) : 0.0D;
    }

    long judged() {
        return judged;
    }
}
