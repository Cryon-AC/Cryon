package com.rajozost.anticheat.core.profile;

import java.util.Map;
import java.util.UUID;

/**
 * Outcome score (F7): how much the player's fights give it compared with the server's players at a similar ping,
 * whatever the method. Staff information for {@code /ac profile}, never a check or a ban reason on its own. See
 * {@code docs/checks/profile.md}.
 *
 * <p>Three numbers, each normalised by the player's own close, slow or narrow hit rate (its level) and ranked
 * against the population:
 * <ul>
 *   <li>far ratio: hit rate at 3.2+ blocks over its own at under 2.5 (a hand loses accuracy with distance);</li>
 *   <li>fast ratio: hit rate on a fast opponent over its own on a slow one;</li>
 *   <li>wide ratio: hit rate 10+ degrees off the crosshair over its own within 10.</li>
 * </ul>
 * All three are hit rates per click on the player the click was aimed at, so they mean the same in a duel and in a
 * crowded FFA (no "who hit first" or combo numbers: in FFA knockback does not say who dealt it).
 * Each is ranked against the other stored players in the same ping band (under 60, 60-120, 120+ ms; all players
 * when the band has fewer than {@value #MIN_PLAYERS}); the score is the mean percentile of the ranked numbers, shown
 * when at least {@value #MIN_METRICS} are ranked. A strong legit player is high in one, a cheat that wins by its
 * method (reach, aura) in all of them at once.
 */
public final class OutcomeScore {

    /** Clicks a bucket needs before its hit rate counts. */
    public static final long MIN_CLICKS = 200L;
    static final int MIN_PLAYERS = 10;
    static final int MIN_METRICS = 2;
    static final long[] PING_BANDS = {60L, 120L};
    public static final String[] NAMES = {"far hits", "fast targets", "wide angle"};
    public static final int METRICS = NAMES.length;

    /** The player's value of each metric (NaN if not enough data). */
    public final double[] value = new double[METRICS];
    /** Percentile 0-100 of each metric among compared players, -1 if not ranked. */
    public final int[] percentile = new int[METRICS];
    /** Players each metric was compared with. */
    public final int[] compared = new int[METRICS];
    /** Ping band compared within (-1: all players). */
    public int band = -1;
    /** Mean percentile of the ranked metrics, or -1 with fewer than {@value #MIN_METRICS}. */
    public int score = -1;

    static double metric(ProfileTotals t, int m) {
        switch (m) {
            case 0:
                return t.farRatio();
            case 1:
                return t.fastRatio();
            default:
                return t.wideRatio();
        }
    }

    static int band(long pingMillis) {
        if (pingMillis < 0) {
            return -1;
        }
        int b = 0;
        while (b < PING_BANDS.length && pingMillis >= PING_BANDS[b]) {
            b++;
        }
        return b;
    }

    static OutcomeScore of(UUID self, ProfileTotals player, Map<UUID, ProfileTotals> all) {
        OutcomeScore o = new OutcomeScore();
        int band = band(player.normalPingMillis());
        if (band >= 0) {
            int inBand = 0;
            for (Map.Entry<UUID, ProfileTotals> e : all.entrySet()) {
                if (!e.getKey().equals(self) && band(e.getValue().normalPingMillis()) == band) {
                    inBand++;
                }
            }
            o.band = inBand >= MIN_PLAYERS ? band : -1;
        }
        int ranked = 0;
        int sum = 0;
        for (int m = 0; m < METRICS; m++) {
            double v = metric(player, m);
            o.value[m] = v;
            o.percentile[m] = -1;
            if (v != v) {
                continue;
            }
            int players = 0;
            int below = 0;
            for (Map.Entry<UUID, ProfileTotals> e : all.entrySet()) {
                ProfileTotals t = e.getValue();
                if (e.getKey().equals(self) || (o.band >= 0 && band(t.normalPingMillis()) != o.band)) {
                    continue;
                }
                double other = metric(t, m);
                if (other != other) {
                    continue;
                }
                players++;
                below += other < v ? 1 : 0;
            }
            o.compared[m] = players;
            if (players >= MIN_PLAYERS) {
                o.percentile[m] = (int) Math.round(100.0D * below / players);
                sum += o.percentile[m];
                ranked++;
            }
        }
        o.score = ranked >= MIN_METRICS ? Math.round((float) sum / ranked) : -1;
        return o;
    }
}
