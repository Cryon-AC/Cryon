package com.rajozost.anticheat.core.check.knockbackdisplace;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.Angles;

/**
 * KnockbackDisplaceD: looks turned away and back for a hit, weighed as a module's against a hand's. A module turns the
 * whole angle in one tick each way, mostly to the side alone, and hits in the tick it is back. A hand that flicks speeds
 * up and slows down, rises or falls a little, and hits a tick late now and then. One flick proves nothing: {@link
 * Evidence} adds them up. The shares are measured in {@code docs/checks/knockback-displace.md}; those of a hand are the
 * most any hand can reach, not what most do.
 *
 * <p>O(1) per tick but for turns of {@value #OWN_TURN}+ degrees, no allocation until it fails.
 */
final class FlickShape {

    /** The human shares are not known for smaller flicks, whatever {@code margin} says. */
    private static final double LEAST = 30.0D;
    /** Turns from here on (degrees in one tick) show how level the player's own mouse runs. */
    private static final double OWN_TURN = 20.0D;
    /** The turned look is held for at most so many ticks. */
    private static final int LONGEST = 6;
    /** Ticks after the turn back in which a hit was still meant for it. */
    private static final int LATE = 2;
    /** The turn from before the flick to after it, as a share of the smaller jump: more, and it did not come back. */
    private static final double RETURN_SHARE = 0.5D;
    /** One jump: the ticks beside it carry on at most this share of it in the same direction. */
    private static final double CARRIED = 0.2D;

    /** Share of the flicks with one jump each way. */
    private static final double JUMP_MODULE = 0.93D;
    private static final double JUMP_HAND = 0.6D;
    /** Share of the hits in the tick of the turn back. */
    private static final double LANDS_MODULE = 0.98D;
    private static final double LANDS_HAND = 0.9D;
    /** Rise or fall of the turn back, as a share of it: none to speak of, and a hand's usual one. */
    private static final double LEVEL = 0.005D;
    private static final double SLOPED = 0.06D;
    private static final double LEVEL_MODULE = 0.75D;
    private static final double SLOPED_MODULE = 0.2D;
    /** Of a hand's turns that are not level, the share that is no steeper than {@link #SLOPED}. */
    private static final double SLOPED_HAND = 0.65D;
    /** Of a hand's turns, those that are level: at least so many are assumed, and at most {@link #LEVEL_MODULE}. */
    private static final double LEVEL_HAND = 0.2D;
    /** The own turns count from a half. */
    private static final double PRIOR = 6.0D;
    private static final int OWN_KEPT = 400;
    /** Pitch this close to straight up or down cannot rise or fall. */
    private static final double STEEP = 89.0D;

    /** Of a report; two confirm. */
    private static final double WEIGHT = 2.0D;

    private static final int SHAPE = 0;
    private static final int SHAPE_AND_LEVEL = 1;

    private final SubCheck check;
    private final Evidence evidence = new Evidence(2);
    /** Bit n: a hit on a player n ticks ago. */
    private long hits;
    /** Ticks since the last flick's turn back: the turn away of the next one comes after it. */
    private int sinceBack = LONGEST;
    /** Turns of the player that were no flick for a hit, and how many of them were level. */
    private int own;
    private int ownLevel;
    /** The flicks since the evidence began, those of one jump each way, and the level ones. */
    private int flicks;
    private int jumps;
    private int level;

    FlickShape(SubCheck check) {
        this.check = check;
    }

    /** {@code hit}: the newest tick had a hit that meets its target along the look the tick ended with. */
    void onTick(PlayerContext player, LookTrail trail, boolean hit) {
        hits = hits << 1 | (hit ? 1L : 0L);
        sinceBack = Math.min(LONGEST, sinceBack + 1);
        if (!trail.own(LATE) || !trail.own(LATE + 1)) {
            return;
        }
        double back = trail.turn(LATE);
        if (Math.abs(back) < OWN_TURN || Math.abs(trail.pitch(LATE)) >= STEEP
                || Math.abs(trail.pitch(LATE + 1)) >= STEEP) {
            return;
        }
        double rise = Math.abs((double) trail.pitch(LATE) - (double) trail.pitch(LATE + 1)) / Math.abs(back);
        CheckSettings s = check.settings();
        int away = away(trail, back, Math.max(LEAST, s.margin));
        if (away == 0) {
            ownTurn(rise <= LEVEL);
        } else if (s.enabled && (hits & (1L << LATE + 1) - 1L) != 0L && clear(trail, away)) {
            sinceBack = -1;
            judge(player, trail, away, rise);
        }
    }

    /** How many ticks ago the look jumped away that jumped {@code back} {@link #LATE} ticks ago; 0 if it did not. */
    private int away(LookTrail trail, double back, double least) {
        if (Math.abs(back) < least) {
            return 0;
        }
        for (int j = LATE + 1; j <= LATE + sinceBack && trail.own(j + 1); j++) {
            double out = trail.turn(j);
            if (Math.abs(out) >= least) {
                double net = Math.abs(Angles.wrap((double) trail.yaw(LATE) - (double) trail.yaw(j + 1)));
                return net <= RETURN_SHARE * Math.min(Math.abs(out), Math.abs(back)) ? j : 0;
            }
        }
        return 0;
    }

    /** True if every tick from the one before the flick to the one after it is known, and shows a frame of its own. */
    private static boolean clear(LookTrail trail, int away) {
        for (int j = away - 1; j >= LATE - 1; j--) {
            if (!trail.own(j) || trail.span(j) > 1) {
                return false;
            }
        }
        return trail.own(away + 2) && !trail.slowFrames();
    }

    /** The turns away of the flicks are among them: a straightening mouse may make no other. */
    private void ownTurn(boolean isLevel) {
        if (own == OWN_KEPT) {
            own /= 2;
            ownLevel /= 2;
        }
        own++;
        ownLevel += isLevel ? 1 : 0;
    }

    private void judge(PlayerContext player, LookTrail trail, int away, double rise) {
        check.judged++;
        boolean landed = (hits & 1L << LATE) != 0L;
        boolean atOnce = away == LATE + 1;
        boolean jump = one(trail, away, 1, atOnce ? 0 : -1) && one(trail, LATE, atOnce ? 0 : 1, -1);
        double shape = Math.log(jump ? JUMP_MODULE / JUMP_HAND : (1.0D - JUMP_MODULE) / (1.0D - JUMP_HAND))
                + Math.log(landed ? LANDS_MODULE / LANDS_HAND : (1.0D - LANDS_MODULE) / (1.0D - LANDS_HAND));
        flicks++;
        jumps += jump ? 1 : 0;
        level += rise <= LEVEL ? 1 : 0;
        if (!(evidence.add(SHAPE, shape) | evidence.add(SHAPE_AND_LEVEL, shape + levelSays(rise)))) {
            flicks = 0;
            jumps = 0;
            level = 0;
        }
        settle(player, trail, away);
    }

    /** True if the ticks beside tick {@code at} ({@code before} and {@code after}: 1, -1 or 0 for none) do not carry its turn on. */
    private static boolean one(LookTrail trail, int at, int before, int after) {
        double turn = trail.turn(at);
        return (before == 0 || trail.turn(at + before) / turn <= CARRIED)
                && (after == 0 || trail.turn(at + after) / turn <= CARRIED);
    }

    /** A mouse that straightens its lines makes many level turns, in a flick or not. */
    private double levelSays(double rise) {
        double hand = Math.min(LEVEL_MODULE, Math.max(LEVEL_HAND, (ownLevel + 0.5D * PRIOR) / (own + PRIOR)));
        if (rise <= LEVEL) {
            return Math.log(LEVEL_MODULE / hand);
        }
        return rise <= SLOPED ? Math.log(SLOPED_MODULE / ((1.0D - hand) * SLOPED_HAND))
                : Math.log((1.0D - LEVEL_MODULE - SLOPED_MODULE) / ((1.0D - hand) * (1.0D - SLOPED_HAND)));
    }

    private void settle(PlayerContext player, LookTrail trail, int away) {
        int says = evidence.settle();
        if (says < 0) {
            check.pass();
        } else if (says > 0) {
            double back = Math.abs(trail.turn(LATE));
            check.failWeighted(player, WEIGHT, back, String.format("turned %.0f deg away for %d tick(s) and"
                    + " back for a hit; of %d such flicks %d were one jump each way and %d level", back, away - LATE,
                    flicks, jumps, level));
        }
    }

    /** What the flicks say against a hand, in the units of {@link Evidence}. */
    double evidence() {
        return evidence.value();
    }
}
