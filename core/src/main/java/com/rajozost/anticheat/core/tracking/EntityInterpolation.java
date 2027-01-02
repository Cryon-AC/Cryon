package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;

import static com.rajozost.anticheat.core.tracking.Generation.INC_BITS;

/** One client tick of a tracked entity that interpolates towards one target ({@link QueueRows}: 26.3+ viewers). */
final class EntityInterpolation {

    /** The radius factor of a step a third of the way. */
    private static final double KEEP_3 = 1.0D - 1.0D / 3.0D;
    /** The ball around a teleport with every position the client's near rule keeps: 1/32, 1/64 and 1/32 off it. */
    static final double NEAR_RADIUS = 3.0D / 64.0D;
    /** {@code 1.0 / 3}: the first step of a release that interpolates by fraction ({@link UpdateRules#lerpsByFraction}). */
    private static final double THIRD = 1.0D / 3.0D;
    // 26.4+ SteppedInterpolationHandler under ViaVersion (one step of weight 3 per move, startImmediately; 3 ticks):
    // per tick advanceByWeight = totalWeight / remainingTicks, the position moves by advanceByWeight / weight of the way
    // left, or lands on the target when that is no less than the step's weight. A rotation-only packet adds a step of
    // the type's update interval (players 2, mobs 3) at the target and sets 3 ticks again. Phases with a step left:
    // 3, 2, 1 as before (1F / 3F, a half, then exactly on the target), and after a rotation-only packet:
    /** Weights (3, 2 + 0, 3): from 3 steps left; players {@code (5F / 3F) / 3F}, mobs (3, 3, 3) {@code 2F / 3F}. */
    private static final int STEPPED_B = 4;
    /** Players only, (3, 4, 3) after two: {@code (7F / 3F) / 3F}. Mobs land on the target ((3, 6, 3)). */
    private static final int STEPPED_C = 5;
    /** From 2 steps left: players (2, 2, 3) {@code (4F / 3F) / 2F}, mobs (2, 3, 3) {@code (5F / 3F) / 2F}. */
    private static final int STEPPED_D = 6;
    /** {@code 1F / 3F}: the first step of a 26.4+ move. */
    private static final double STEPPED_THIRD = (double) (1.0F / 3.0F);
    private static final double PLAYER_B = (double) ((1.0F * 5.0F / 3.0F) / 3.0F);
    private static final double PLAYER_C = (double) ((1.0F * 7.0F / 3.0F) / 3.0F);
    private static final double PLAYER_D = (double) ((1.0F * 4.0F / 3.0F) / 2.0F);
    private static final double MOB_B = (double) ((1.0F * 6.0F / 3.0F) / 3.0F);
    private static final double MOB_D = (double) ((1.0F * 5.0F / 3.0F) / 2.0F);

    private EntityInterpolation() {
    }

    /**
     * One tick of the possibility of {@link UpdateWalk} at {@code o} in {@code s}, {@code inc} steps left, into {@code
     * next}. 26.4+ steps by float fractions and lands exactly on the target ({@link #steppedFraction}).
     */
    static void step(TrackedPlayer p, Generation next, boolean coarse, double[] s, int o, int inc, double clock,
                     long applied) {
        UpdateRules rules = p.queue.rules;
        double px = s[o];
        double py = s[o + 1];
        double pz = s[o + 2];
        double tx = s[o + 3];
        double ty = s[o + 4];
        double tz = s[o + 5];
        double r = s[o + 6];
        // p + (t - p) / inc, from 1.20.2 p + (1 / inc) * (t - p), and r * (1 - 1 / inc): only a third rounds differently.
        if (inc == 3 && !rules.stepped && !rules.lerpsByFraction) {
            px = px + (tx - px) / 3.0D;
            py = py + (ty - py) / 3.0D;
            pz = pz + (tz - pz) / 3.0D;
            r = r * KEEP_3;
            inc = 2;
        } else if (inc != 0) {
            double a = rules.stepped ? steppedFraction(inc, p.mobType()) : inc == 3 ? THIRD : inc == 2 ? 0.5D : 1.0D;
            if (rules.stepped && a >= 1.0D) {
                // The step's whole weight: exactly on the target.
                px = tx;
                py = ty;
                pz = tz;
            } else {
                px = px + a * (tx - px);
                py = py + a * (ty - py);
                pz = pz + a * (tz - pz);
            }
            r = a >= 1.0D ? 0.0D : r * (1.0D - a);
            inc = a >= 1.0D ? 0 : inc == 3 ? 2 : 1;
        }
        if (!next.insert(coarse, px, py, pz, tx, ty, tz, r, clock, applied << INC_BITS | inc)) {
            p.lose();
        }
    }

    /** 26.4+: the share of the way left a branch with {@code inc} steps left moves in its next tick (1: all of it). */
    private static double steppedFraction(int inc, int mobType) {
        switch (inc) {
            case 3:
                return STEPPED_THIRD;
            case 2:
                return 0.5D;
            case STEPPED_B:
                return mobType < 0 ? PLAYER_B : MOB_B;
            case STEPPED_C:
                return PLAYER_C;
            case STEPPED_D:
                return mobType < 0 ? PLAYER_D : MOB_D;
            default:
                return 1.0D;
        }
    }

    /**
     * 26.4+: the steps left after a rotation-only packet. One that already lands on the target next tick, or at rest,
     * stays so; the others get there sooner.
     */
    static int steppedRotation(int inc, int mobType) {
        switch (inc) {
            case 3:
                return STEPPED_B;
            case STEPPED_B:
                return mobType < 0 ? STEPPED_C : 1;
            case 2:
                return STEPPED_D;
            case 0:
                return 0;
            default:
                return 1;
        }
    }
}
