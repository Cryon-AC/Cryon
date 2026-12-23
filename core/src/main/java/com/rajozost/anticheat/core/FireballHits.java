package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.PlayerEvents.TickListener;
import com.rajozost.anticheat.core.tracking.Fireballs;

/** This tick's hits on fireballs, as {@link AttackQueue} judged them (AntiFireball). */
public final class FireballHits {

    /** AntiFireball: this tick's judged hits on large fireballs and the worst of them (AttackQueue.judgeFireball). */
    private int fireballHitsThisTick;
    private double fireballReachExpansion;
    private double fireballRayDistance;
    private double fireballReachLimit;
    /** AntiFireball: the type of a fireball the mouse-over cannot pick that was hit this tick, or -1. */
    private int unpickableHitThisTick = -1;

    /**
     * A hit on a fireball resolved this tick: {@code type} is its {@code S0E} type; for a large one the box growth
     * every look and branch needs to be hit within {@code reachLimit} (0: some could) and the nearest ray entry
     * ({@link com.rajozost.anticheat.geometry.Intersections#MISS} if no look meets it); NaN for one that cannot be
     * picked.
     */
    void fireballHit(int type, double reachExpansion, double rayDistance, double reachLimit) {
        if (type != Fireballs.LARGE) {
            unpickableHitThisTick = type;
            return;
        }
        if (fireballHitsThisTick == 0 || reachExpansion > fireballReachExpansion) {
            fireballReachExpansion = reachExpansion;
            fireballRayDistance = rayDistance;
            fireballReachLimit = reachLimit;
        }
        fireballHitsThisTick++;
    }

    /** After the tick listeners. */
    void nextTick() {
        fireballHitsThisTick = 0;
        unpickableHitThisTick = -1;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: hits on large fireballs judged this tick
     * (AntiFireballA).
     */
    public int fireballHitsThisTick() {
        return fireballHitsThisTick;
    }

    /** The worst of this tick's judged fireball hits: how much its box must grow to be hit within reach. */
    public double fireballReachExpansion() {
        return fireballReachExpansion;
    }

    /** The worst hit's nearest ray entry, {@code Intersections.MISS} when no look meets the box. */
    public double fireballRayDistance() {
        return fireballRayDistance;
    }

    public double fireballReachLimit() {
        return fireballReachLimit;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: the type of an unpickable fireball hit this tick, or
     * -1.
     */
    public int unpickableHitThisTick() {
        return unpickableHitThisTick;
    }
}
