package com.rajozost.anticheat.core.check.lag.lift;

/**
 * What the player's line does by itself for as long as a fight takes, seen in the calm play only. A stream or an upload
 * that comes and goes makes it slower for some seconds, and the fights that falls on look like held ones. Seen twice:
 * stretches of 5 s against the calm play they are of, from the first minute on; and each calm play against the ones before
 * and after it, as a fight is held against the calm play around it. O(1) per value, a sort per stretch, no allocation.
 */
final class Moods {

    /** Keep-alives (four a second). */
    private static final int STRETCH = 20;
    /** The last minute of a calm play. */
    private static final int STRETCHES = 12;
    /** By at least so much (ms). */
    static final double[] SLOWER = {4.0D, 8.0D, 16.0D, 32.0D};
    /** How often a line is slower by itself before anything is known, and what that weighs: as in one of five. */
    static final double USUAL = 0.2D;
    private static final double KNOWN = 5.0D;
    /** Few lines move as a whole: one of ten times before anything is known. */
    private static final double MOVED_BEFORE = 0.1D * KNOWN;
    /** Fewer keep-alives may be of a fight without a hit for a while, and held. */
    private static final int LONG = 30;
    /** So many stretches (a minute) show how often a line moves. */
    private static final double SHOWN = 12.0D;
    /** One not known yet may have a download, which moves it for a good part of the time. */
    private static final double NOT_SHOWN = 0.3D;
    /** The last hundred or so count. */
    private static final double MEMORY = 0.99D;
    /** A line that moves by so much (ms) between calm plays does it in fights too: one that moves less is just noisy. */
    static final double SWING = 32.0D;
    /** Calm plays without a swing that are taken as seen. */
    private static final double SEEN = 4.0D;

    private final Samples stretch;
    private final Samples.Level level = new Samples.Level();
    private final double[][] stretches = new double[STRETCHES][Samples.BANDS];
    private int count;
    private final Share slowStretches = new Share();
    private final Share movedStretches = new Share();

    /** Where the last two calm plays stood, the older one first. */
    private final double[][] calms = new double[2][Samples.BANDS];
    private final double[] calmErrorSq = new double[2];
    private int calmsSeen;
    private final Share slowCalms = new Share();
    private final Share movedCalms = new Share();
    private double swungSq;

    /** {@code scratch}: as in {@link Samples}. */
    Moods(float[] scratch) {
        stretch = new Samples(STRETCH, scratch);
    }

    void addCalm(float ms) {
        stretch.add(ms);
        if (stretch.size() == STRETCH) {
            stretch.measure(level);
            System.arraycopy(level.ms, 0, stretches[count++ % STRETCHES], 0, Samples.BANDS);
            stretch.clear();
        }
    }

    /** The calm play is over. {@code calm}: where all of it stood. */
    void end(Samples.Level calm) {
        int n = Math.min(count, STRETCHES);
        // One alone is all of it.
        for (int i = 0; i < n && n > 1; i++) {
            double fast = stretches[i][Samples.FAST] - calm.ms[Samples.FAST];
            double middle = stretches[i][Samples.MIDDLE] - calm.ms[Samples.MIDDLE];
            slowStretches.add(Math.max(fast, middle), 1.0D);
            movedStretches.add(Math.min(fast, middle), 1.0D);
        }
        count = 0;
        stretch.clear();
        if (calm.count < LONG) {
            return;
        }
        if (++calmsSeen > 2) {
            compare(calm);
        }
        System.arraycopy(calms[1], 0, calms[0], 0, Samples.BANDS);
        System.arraycopy(calm.ms, 0, calms[1], 0, Samples.BANDS);
        calmErrorSq[0] = calmErrorSq[1];
        calmErrorSq[1] = calm.errorSq[Samples.MIDDLE];
    }

    /** The calm play before {@code calm} against its two neighbours. */
    private void compare(Samples.Level calm) {
        double fast = calms[1][Samples.FAST] - (calms[0][Samples.FAST] + calm.ms[Samples.FAST]) / 2.0D;
        double middle = calms[1][Samples.MIDDLE] - (calms[0][Samples.MIDDLE] + calm.ms[Samples.MIDDLE]) / 2.0D;
        double weight = LiftEvidence.weight(calmErrorSq[1]
                + (calmErrorSq[0] + calm.errorSq[Samples.MIDDLE]) / 4.0D);
        slowCalms.add(Math.max(fast, middle), weight);
        movedCalms.add(Math.min(fast, middle), 1.0D);
        double swing = LiftEvidence.capped(middle);
        swungSq = swungSq * MEMORY + (Math.abs(swing) >= SWING ? weight * swing * swing : 0.0D);
    }

    /** How far the line swings between calm plays, squared: what it does to a fight by itself. */
    double swingSq() {
        return swungSq / (slowCalms.weights + SEEN);
    }

    /** The highest of {@link #SLOWER} up to {@code ms}, or the first. */
    static int level(double ms) {
        int level = 0;
        while (level + 1 < SLOWER.length && SLOWER[level + 1] <= ms) {
            level++;
        }
        return level;
    }

    /** How often the line was slower by that much. At the first level a few values stray as far by themselves as well. */
    double share(int level) {
        return level == 0 ? Math.max(USUAL, share(1)) : Math.max(slowStretches.of(level), slowCalms.of(level));
    }

    /**
     * How often the whole line was slower by that much, its fastest packets too: at most half of the time. One that is slow
     * for longer than a calm play shows it only from one to the next, and those are few, so they count alone as well.
     *
     * <p>The calm play shows about half of what the line does to a fight: a stretch is part of what it is held against, and
     * a fight is shorter than the calm play around it. So the level below counts.
     */
    double moved(int above) {
        int level = above - 1;
        double both = (movedStretches.slower[level] + movedCalms.slower[level] + MOVED_BEFORE)
                / (movedStretches.weights + movedCalms.weights + KNOWN);
        return Math.min(0.5D, Math.max(both, movedCalms.slower[level] / (movedCalms.weights + 1.0D)));
    }

    /**
     * {@link #moved} for the player's sessions together: whoever comes back again and again is on a line not known yet each
     * time, and the first fights of all those sessions add up.
     */
    double movedOverSessions(int above) {
        double moved = moved(above);
        return movedStretches.weights < SHOWN ? Math.max(NOT_SHOWN, moved) : moved;
    }

    /** How many of the values were at least {@link #SLOWER}. */
    private static final class Share {
        double weights;
        private final double[] slower = new double[SLOWER.length];

        void add(double ms, double weight) {
            weights = weights * MEMORY + weight;
            for (int i = 0; i < slower.length; i++) {
                slower[i] = slower[i] * MEMORY + (ms >= SLOWER[i] ? weight : 0.0D);
            }
        }

        double of(int level) {
            return (slower[level] + USUAL * KNOWN) / (weights + KNOWN);
        }
    }
}
