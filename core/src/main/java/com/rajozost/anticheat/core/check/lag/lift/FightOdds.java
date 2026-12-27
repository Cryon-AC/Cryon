package com.rajozost.anticheat.core.check.lag.lift;

/**
 * Each fight by itself, for a hold that is on in some of them only: how many times as likely they are with it as without.
 * A mean over all of them shows nothing then. A hold makes the fastest packets later as well as the middle ones, bursts
 * and lost packets only the middle ones, and so few honest fights have both that some that do say a lot. How few, the
 * calm play shows ({@link Moods#moved}): on most lines none in a thousand.
 *
 * <p>A fight that is as late as a level is {@code 1 - q + q * SEEN / usual} times as likely if a share {@code q} of the
 * fights are held, one that is not {@code 1 - q + q * (1 - SEEN) / (1 - usual)} times. Their logarithms are summed up,
 * and never go below 0, so honest fights before the first held one are no credit. O(1) per fight, no allocation.
 */
final class FightOdds {

    /** Reported at one in ten million, for each of the levels and shares that are looked at. */
    private static final double MIN_LOG10 = 7.0D;
    /** The shares of the fights a hold may be on in. */
    private static final double[] SHARES = {1.0D, 0.5D, 0.25D};
    /** This many of the held fights are as late as the level. */
    private static final double SEEN = 0.9D;
    /** No fight says more, however quiet the line was so far (log10). */
    private static final double MOST = 1.5D;
    private static final int LEVELS = Moods.SLOWER.length - 1;

    private final Moods moods;
    private final Row[] rows = new Row[LEVELS * SHARES.length];
    /** The same fights, for the player's other sessions. */
    final SessionOdds session = new SessionOdds(rows.length);

    FightOdds(Moods moods) {
        this.moods = moods;
        for (int i = 0; i < rows.length; i++) {
            rows[i] = new Row();
        }
    }

    /**
     * Adds a fight.
     *
     * @param later what both the fast and the middle keep-alives were later by at least (ms)
     * @param own   what the player's own ticks were later by, beyond what its frames kept the answers waiting; NaN if not
     *              known
     */
    void add(double later, double own) {
        for (int level = 0; level < LEVELS; level++) {
            // The first level is as near to what an honest player may have as the fights are known.
            boolean late = later >= Moods.SLOWER[level + 1];
            double usual = moods.moved(level + 1);
            double usualOverSessions = moods.movedOverSessions(level + 1);
            for (int share = 0; share < SHARES.length; share++) {
                int row = level * SHARES.length + share;
                rows[row].add(log10(late, usual, SHARES[share]), late, later, own);
                session.add(row, log10(late, usualOverSessions, SHARES[share]), late, later, own);
            }
        }
    }

    /** How many times as likely the fight is if a share {@code held} of them are held (log10). */
    private static double log10(boolean late, double usual, double held) {
        double odds = late ? SEEN / usual : (1.0D - SEEN) / (1.0D - usual);
        return Math.min(MOST, Math.log10(1.0D - held + held * odds));
    }

    /** The fights that say enough together, or null. */
    Row enough() {
        Row most = rows[0];
        for (Row row : rows) {
            most = row.log10 > most.log10 ? row : most;
        }
        return most.log10 >= MIN_LOG10 + Math.log10(rows.length) ? most : null;
    }

    void clear() {
        for (Row row : rows) {
            row.clear();
        }
        session.clear();
    }

    /** The fights since the odds were last even, for one level and share. */
    static class Row {
        double log10;
        int fights;
        int late;
        private double lateMs;
        private double ownMs;
        /** Of {@link #lateMs}, what is of the fights whose own ticks are known. */
        private double ownOfMs;

        void add(double log10, boolean isLate, double ms, double own) {
            this.log10 += log10;
            if (this.log10 <= 0.0D) {
                clear();
                return;
            }
            count(isLate, ms, own);
        }

        final void count(boolean isLate, double ms, double own) {
            fights++;
            if (isLate) {
                late++;
                lateMs += ms;
                if (!Double.isNaN(own)) {
                    ownMs += own;
                    ownOfMs += ms;
                }
            }
        }

        void clear() {
            log10 = 0.0D;
            fights = 0;
            late = 0;
            lateMs = 0.0D;
            ownMs = 0.0D;
            ownOfMs = 0.0D;
        }

        /** What the late ones were later by. */
        double ms() {
            return late == 0 ? 0.0D : lateMs / late;
        }

        /** The share of it by which the player's own ticks were later too, in the same fights; NaN if none is known. */
        double ownShare() {
            return ownMs / ownOfMs;
        }
    }
}
