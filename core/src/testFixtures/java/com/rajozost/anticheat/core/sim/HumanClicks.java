package com.rajozost.anticheat.core.sim;

import java.util.Random;

/**
 * A human clicking by hand in a fight, fitted to the hand-click traces of the legit corpus
 * ({@code docs/HUMAN-MODEL.md}): press times in ms, which the client turns into clicks at its next tick.
 * <ul>
 *   <li>Interval: log-normal with mean {@link Skill#meanMs} and coefficient of variation {@link Skill#cv}.</li>
 *   <li>Hesitation: {@link Skill#hesitationShare} of the intervals get an extra exponential pause (mean
 *       {@link Skill#hesitationMs}): a look, a re-grip.</li>
 *   <li>Bounce: {@link Skill#doubleShare} of the intervals are a second press 15-40 ms after the first (a double
 *       click, two presses in one tick).</li>
 *   <li>Fatigue: the mean grows by {@link Skill#fatiguePer10s} per 10 s of clicking and recovers with an 8 s time
 *       constant while the player does not click (the corpus hands slow from 12 to 9 CPS within a 20 s series). It
 *       stops at {@link Skill#fatigueMax}, the slowest the player clicked in the trace: longer sessions are not
 *       extrapolated.</li>
 * </ul>
 * Not thread-safe.
 */
public final class HumanClicks {

    /** One player's clicking. */
    public static final class Skill {
        public final String trace;
        public final double meanMs;
        public final double cv;
        public final double doubleShare;
        public final double hesitationShare;
        public final double hesitationMs;
        public final double fatiguePer10s;
        /**
         * Most the mean grows by fatigue: the most it grew while the fitted model clicked through the trace's own
         * series (20 seeds), so a longer session stays as slow as the player was seen to get.
         */
        public final double fatigueMax;

        public Skill(String trace, double meanMs, double cv, double doubleShare, double hesitationShare,
                     double hesitationMs, double fatiguePer10s, double fatigueMax) {
            this.trace = trace;
            this.meanMs = meanMs;
            this.cv = cv;
            this.doubleShare = doubleShare;
            this.hesitationShare = hesitationShare;
            this.hesitationMs = hesitationMs;
            this.fatiguePer10s = fatiguePer10s;
            this.fatigueMax = fatigueMax;
        }

        @Override
        public String toString() {
            return trace;
        }
    }

    /**
     * The hand clickers of the legit corpus (traces recorded without an autoclicker, but see {@link #UNKNOWN}; fitted
     * 2026-12-22 to the tick intervals within click series and the rate over each third of the trace). Not here:
     * legit-drop4-alfa, whose slow clicks come in fast pairs (a third of its intervals 0-2 ticks, the rest 3-10); one
     * log-normal does not reproduce it (total variation 0.30).
     */
    public static final Skill[] CORPUS = {
            new Skill("velocity-LEGITCPS029", 68, 0.08, 0.02, 0.02, 200, 0.40, 0.70),
            new Skill("velocity-LEGITCPS034", 150, 0.12, 0.0, 0.04, 200, 0.10, 0.35),
            new Skill("keepsprint-slinky-trace6", 65, 0.16, 0.02, 0.04, 200, 0.35, 0.85),
            new Skill("legit-drop4-delta002", 100, 0.12, 0.0, 0.15, 200, 0.0, 0.0),
            new Skill("legit-highping-200ms-25min", 55, 0.25, 0.0, 0.04, 200, 0.20, 0.50),
            new Skill("legit-lag75-alfa-02", 80, 0.40, 0.04, 0.15, 200, 0.0, 0.0),
            new Skill("legit-lag75-delta002-02", 105, 0.12, 0.0, 0.15, 200, 0.0, 0.0),
    };

    /**
     * The one of whose trace nobody knows whether an autoclicker was on ({@code ?AutoClicker} in {@code corpus.tsv}): no
     * evidence for or against an AutoClicker check.
     */
    public static final Skill UNKNOWN = CORPUS[2];

    private static final double RECOVERY_MS = 8000.0D;

    private final Skill s;
    private final Random rnd;
    private final double sigma;
    /** Clicking time that has not recovered yet, ms. */
    private double fatigue;
    private double stoppedAt = Double.NaN;

    public HumanClicks(Skill skill, Random rnd) {
        this.s = skill;
        this.rnd = rnd;
        this.sigma = Math.sqrt(Math.log(1.0D + skill.cv * skill.cv));
    }

    /** The player starts clicking at {@code t} ms: fatigue recovered since the last {@link #stop}. */
    public void start(double t) {
        if (stoppedAt == stoppedAt) {
            fatigue *= Math.exp(-Math.max(0.0D, t - stoppedAt) / RECOVERY_MS);
            stoppedAt = Double.NaN;
        }
    }

    /** The player stops clicking at {@code t} ms (the fight ended). */
    public void stop(double t) {
        stoppedAt = t;
    }

    /** How much longer the mean interval is now than rested (fatigue, at most {@link Skill#fatigueMax}). */
    public double slowdown() {
        return Math.min(s.fatigueMax, s.fatiguePer10s * fatigue / 10_000.0D);
    }

    /** Time from one press to the next, ms. */
    public double interval() {
        double u = rnd.nextDouble();
        double d;
        if (u < s.doubleShare) {
            d = 15.0D + rnd.nextDouble() * 25.0D;
        } else {
            double mean = s.meanMs * (1.0D + slowdown());
            double mu = Math.log(mean) - sigma * sigma / 2.0D;
            d = Math.exp(mu + sigma * rnd.nextGaussian());
            if (u < s.doubleShare + s.hesitationShare) {
                d += -Math.log(1.0D - rnd.nextDouble()) * s.hesitationMs;
            }
        }
        fatigue += d;
        return d;
    }
}
