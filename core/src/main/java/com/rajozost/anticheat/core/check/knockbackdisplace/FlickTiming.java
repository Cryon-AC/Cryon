package com.rajozost.anticheat.core.check.knockbackdisplace;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.Evidence;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * KnockbackDisplaceE: looks turned away and back for a hit, in step with the client's ticks, flick after flick. A hand's
 * turn begins anywhere between two ticks, so the moment it has come a fifth of the way is spread over the tick. A module
 * that plans its turns tick by tick passes it at the same moment again and again. {@link Evidence} adds up how much
 * better the player's last flicks foretell the next one than a hand's do. Measured in
 * {@code docs/checks/knockback-displace.md}.
 *
 * <p>A turn is read from the looks of its ticks, never from when they arrive. One made mostly in one tick shows no moment
 * and says nothing against a hand here; {@link FlickShape} weighs those. O(1) per tick, some hundred steps per flick, no
 * allocation until it fails.
 */
final class FlickTiming {

    /** Smallest turn in degrees, whatever {@code margin} says. */
    private static final double LEAST = 15.0D;
    /** The look was furthest away at most so many ticks before the hit, and the turn there began at most so many before. */
    private static final int LONGEST = 9;
    private static final int OLDEST = 15;
    /** From before the flick to the hit, as a share of the turn: more, and the look did not come back. */
    private static final double RETURN_SHARE = 0.5D;
    /**
     * The share of the last flicks that must have hit. A hand that often clicks before the crosshair is back hits only at
     * some moments of the tick, and would seem to keep step with it.
     */
    private static final double HITS = 0.6D;
    private static final double RECENT = 0.1D;
    /** ... of which a click is part once the look has come back to this share of the turn. */
    private static final double CLICK_SHARE = 0.7D;
    /**
     * This share of a turn in one tick, and it has no moment of its own. A hand that makes most of its turn in one go and
     * then corrects it ends many ticks at the same share, whenever it began.
     */
    private static final double ONE_TICK = 0.55D;

    /** The moment the turn has come this share of its way, the mean from so much less to so much more. */
    private static final double EARLY = 0.2D;
    private static final double AROUND = 0.1D;
    /** A module's top speed passes the same number of degrees at the same moment, whatever the angle: of the usual turn. */
    private static final double LEAST_EARLY = 0.1D;
    private static final double MOST_EARLY = 0.4D;
    private static final double LEARNS = 0.2D;

    /** Turns that foretell the next one. */
    private static final int KEPT = 16;
    /** Moments this close are the same one, in ticks: surely, and with the camera's own turning in between. */
    private static final double CLOSE = 0.02D;
    private static final double NEAR = 0.1D;
    /**
     * How much oftener than evenly spread a hand's next moment may come where its last ones foretell it: a turn in two
     * goes, looks seen every 50 ms and hits that only land at some moments of the tick all crowd the moments. Measured
     * on simulated hands, with room; not proven for every hand there is.
     */
    private static final double HAND = 3.0D;
    /** Of a report; two confirm. */
    private static final double WEIGHT = 2.0D;

    /** The ways to measure a moment: by the turn's share, and by the degrees of the usual turn. */
    private static final int KINDS = 2;

    private final SubCheck check;
    private final Evidence evidence = new Evidence(KINDS);
    private final Stroke away = new Stroke();
    private final Stroke back = new Stroke();
    /** The last {@link #KEPT} moments of each kind, from 0 to 1 within the tick, or NaN for a turn in one tick. */
    private final double[][] awayAt = new double[KINDS][KEPT];
    private final double[][] backAt = new double[KINDS][KEPT];
    private int flicks;
    /** Degrees the turns away, and back, usually take. */
    private double usualAway;
    private double usualBack;
    /** Ticks since the look was furthest away in the last flick, and since its hit: the next one begins after them. */
    private int sinceLast = OLDEST;
    private int sinceHit = OLDEST;
    /** The same of a flick whose clicks have all missed yet, or -1. */
    private int sinceMissed = -1;
    private double hits = 1.0D;

    FlickTiming(SubCheck check) {
        this.check = check;
    }

    /**
     * {@code hit}: the newest tick had a hit that meets its target along the look the tick ended with; {@code clicked}: it
     * had a click.
     */
    void onTick(PlayerContext player, LookTrail trail, boolean hit, boolean clicked) {
        sinceLast = Math.min(OLDEST, sinceLast + 1);
        sinceHit = Math.min(OLDEST, sinceHit + 1);
        if (sinceMissed >= 0 && ++sinceMissed > OLDEST) {
            missed();
        }
        CheckSettings s = check.settings();
        if (!hit && !clicked || !s.enabled || trail.slowFrames()) {
            return;
        }
        int far = furthest(trail);
        double off = far == 0 ? 0.0D : Stroke.off(trail, far);
        double least = Math.max(LEAST, s.margin);
        // A look that is no number fails these.
        if (Math.abs(off) >= least && measure(trail, far, off, hit ? sinceLast : sinceHit)
                && away.turned() >= least && back.turned() > 0.0D
                && Math.abs(Stroke.off(trail, away.from())) <= (hit ? RETURN_SHARE : CLICK_SHARE) * away.turned()) {
            if (sinceMissed >= away.from()) {
                missed();
            }
            sinceMissed = hit ? -1 : far;
            if (hit) {
                sinceLast = far;
                sinceHit = 0;
                hits += RECENT * (1.0D - hits);
                if (hits >= HITS) {
                    judge(player);
                }
            }
        }
    }

    /** No click of the flick before hit. */
    private void missed() {
        sinceMissed = -1;
        hits -= RECENT * hits;
    }

    /** Ticks ago, at most {@link #LONGEST}: the look that is furthest from the newest. */
    private static int furthest(LookTrail trail) {
        int far = 0;
        double most = 0.0D;
        for (int j = 1; j <= LONGEST && trail.own(j); j++) {
            double off = Math.abs(Stroke.off(trail, j));
            if (off > most) {
                most = off;
                far = j;
            }
        }
        return far;
    }

    /**
     * The turn to the look {@code far} ticks ago and the one back; false if they are not known, or the first began more
     * than {@code since} ticks ago.
     */
    private boolean measure(LookTrail trail, int far, double off, int since) {
        double side = Math.signum(off);
        double half = Math.abs(off) / 2.0D;
        int out = far;
        while (out + 1 < OLDEST && trail.own(out + 1) && Stroke.off(trail, out + 1) * side >= half) {
            out++;
        }
        int in = 0;
        while (in + 1 < far && Stroke.off(trail, in + 1) * side < half) {
            in++;
        }
        if (!away.measure(trail, out, side, 2.0D * half, far) || away.from() > since) {
            return false;
        }
        for (int j = 0; j < away.from(); j++) {
            if (!trail.own(j) || trail.span(j) > 1) {
                return false;
            }
        }
        return trail.own(away.from()) && back.measure(trail, in, -side, 2.0D * half, 0);
    }

    private void judge(PlayerContext player) {
        check.judged++;
        weigh(0, away.turned(), back.turned());
        weigh(1, usualAway, usualBack);
        flicks++;
        usualAway = usual(usualAway, away);
        usualBack = usual(usualBack, back);
        int says = evidence.settle();
        if (says < 0) {
            check.pass();
        } else if (says > 0) {
            report(player, evidence.strongest());
        }
    }

    private static double usual(double before, Stroke turn) {
        return before == 0.0D ? turn.turned() : before + LEARNS * (turn.turned() - before);
    }

    /**
     * When within a tick, 0 to 1, {@code turn} had come {@link #EARLY} of {@code angle} degrees (its own if 0, not known);
     * NaN for a turn made in one tick.
     */
    private static double moment(Stroke turn, double angle) {
        if (turn.biggest() >= ONE_TICK) {
            return Double.NaN;
        }
        double early = EARLY * (angle == 0.0D ? turn.turned() : angle);
        double asked = Math.max(LEAST_EARLY * turn.turned(), Math.min(MOST_EARLY * turn.turned(), early));
        double at = turn.crossed(asked, AROUND * turn.turned());
        return at - Math.floor(at);
    }

    /**
     * The turn back speaks against a player no louder than the one away: a hand that swings straight back is furthest away
     * between two ticks, and its turn back seems to begin with the first of them.
     */
    private void weigh(int kind, double awayDegrees, double backDegrees) {
        double there = ratio(awayAt[kind], moment(away, awayDegrees));
        double again = ratio(backAt[kind], moment(back, backDegrees));
        evidence.add(kind, there + Math.min(again, Math.max(0.0D, there)));
    }

    /**
     * The logarithm of how much likelier {@code moment} is for one who goes on as in the last flicks than for a hand, and
     * keeps it. What the last flicks foretell sums to 1 over all moments and the turns in one tick.
     */
    private double ratio(double[] kept, double moment) {
        int n = Math.min(KEPT, flicks);
        boolean oneTick = moment != moment;
        // Before anything is known: half a turn, as likely in one tick as at any moment.
        double foretold = 0.5D;
        for (int i = 0; i < n; i++) {
            if (oneTick) {
                foretold += kept[i] != kept[i] ? 1.0D : 0.0D;
            } else if (kept[i] == kept[i]) {
                foretold += density(Math.abs(moment - kept[i]));
            }
        }
        foretold /= n + 1.0D;
        kept[flicks & KEPT - 1] = moment;
        return Math.log(oneTick ? foretold : foretold / HAND);
    }

    /** Half of a turn's weight is spread over the moments {@link #CLOSE} to it, half over those {@link #NEAR} it. */
    private static double density(double apart) {
        double d = Math.min(apart, 1.0D - apart);
        return (d <= CLOSE ? 0.25D / CLOSE : 0.0D) + (d <= NEAR ? 0.25D / NEAR : 0.0D);
    }

    private void report(PlayerContext player, int kind) {
        int newest = flicks - 1 & KEPT - 1;
        int n = Math.min(KEPT, flicks);
        int same = 0;
        for (int i = 0; i < n; i++) {
            same += same(awayAt[kind][i], awayAt[kind][newest]) && same(backAt[kind][i], backAt[kind][newest]) ? 1 : 0;
        }
        check.failWeighted(player, WEIGHT, away.turned(), String.format("turned %.0f deg away and back for a hit; %d"
                + " of its last %d flicks were in step with the ticks alike: away %s, back %s", away.turned(), same, n,
                at(awayAt[kind][newest]), at(backAt[kind][newest])));
    }

    private static boolean same(double one, double other) {
        return one != one ? other != other : density(Math.abs(one - other)) > 0.0D;
    }

    private static String at(double moment) {
        return moment != moment ? "in one tick" : String.format("at %.2f of a tick", moment);
    }

    /** What the flicks say against a hand, in the units of {@link Evidence}. */
    double evidence() {
        return evidence.value();
    }
}
