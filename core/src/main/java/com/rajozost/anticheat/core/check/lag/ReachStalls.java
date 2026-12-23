package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;

/**
 * FakeLagD, second sign: how often the player's target came into reach during one of the player's stalls, against how
 * often it does in as many ticks of the fight at any other time.
 *
 * <p>LagRange holds its own packets, or puts the whole client to sleep, while a target walks up, and lets go when the
 * target is in reach: stall after stall holds that very moment. Loss, Wi-Fi and frame hitches come at any moment of the
 * fight. So the null hypothesis needs no model of the connection or of clicking, only the fight itself: a stall whose
 * burst brought {@code N} ticks holds the moment with the chance {@code q(N)}, the share of the fight's ticks after which
 * the target, out of reach, came into it within {@code N} more. Each stall adds whether it did and its {@code q(N)} to
 * the last {@value #WINDOW}.
 *
 * <p>The target is the player attacked last, followed for {@value #FIGHT_TICKS} ticks after an attack while it is within
 * {@value #NEAR} blocks. It is in reach at {@value #REACH} blocks from the eye to the nearest point of its box, as the
 * client shows it: looked at in the middle, its box begins a little farther away than that. {@code q(N)} follows the
 * fight (counts halved every {@value #HALVE_AT_TICKS} ticks) from a prior, and is raised by a quarter for what the
 * average hides (a fight with more running in and out just while the line is bad). O(1) per tick, O(20) when a target
 * comes into reach, O(64) per stall that held it, no allocation.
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

    private final boolean[] reached = new boolean[WINDOW];
    private final double[] chance = new double[WINDOW];
    private int next;
    private int count;
    private int hits;
    private double expected;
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
        reached[next] = hit;
        chance[next] = Math.min(1.0D, ALLOWANCE * (coming[n] + PRIOR_TICKS * Math.min(1.0D, PRIOR_PER_TICK * n))
                / (ticks + PRIOR_TICKS));
        next = (next + 1) % WINDOW;
        count = Math.min(WINDOW, count + 1);
        if (!hit) {
            return 0.0D;
        }
        hits = 0;
        expected = 0.0D;
        for (int i = 0; i < count; i++) {
            hits += reached[i] ? 1 : 0;
            expected += chance[i];
        }
        return VelocityHitChecks.log10Tail(count, hits, expected / count);
    }

    /** The stalls so far have failed: the next failure needs new ones. */
    void forget() {
        next = 0;
        count = 0;
    }

    /** Stalls in the window, those that brought the target into reach, and how many chance would have (last hit). */
    int stalls() {
        return count;
    }

    int hits() {
        return hits;
    }

    double expected() {
        return expected;
    }

    long judged() {
        return judged;
    }
}
