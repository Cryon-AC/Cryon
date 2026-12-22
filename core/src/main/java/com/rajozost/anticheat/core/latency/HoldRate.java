package com.rajozost.anticheat.core.latency;

/**
 * Whether a client begins to hold its answers beyond its window more often in fights than its line does. A lost segment
 * or a Wi-Fi pause holds the answers as a Backtrack does; what differs is when: a line's pauses come at the same rate
 * while the player walks around ({@code docs/checks/backtrack-fakelag.md}).
 *
 * <p>Calm time ({@link CalmJitter#calm}) gives the line's rate, estimated high: {@value #PRIOR_HOLDS} holds in
 * {@value #PRIOR_SECONDS} s on top of what was seen, at least {@value #MIN_RATE} a second. Each hold in a fight adds
 * {@code -ln p - }{@value #DRIFT}, {@code p} being the chance that a line of that rate begins one within the fighting
 * time since the one before. For the line itself {@code -ln p} is 1 on average, so its sum stays at 0; it is
 * {@link #oftenerThanLine()} from {@value #LIMIT}.
 *
 * <p>The last {@value #BEFORE_FIGHT_MS} ms before a fight are neither: a cheat that holds as soon as an opponent is near
 * (LagRange) does so before the first hit too.
 *
 * <p>A flapping line begins several within one pause: only the first in {@value #SAME_PAUSE_MS} ms counts. O(1) per
 * tick, a logarithm per hold, no allocation. One per connection, network thread.
 */
public final class HoldRate {

    static final double PRIOR_HOLDS = 2.0D;
    static final double PRIOR_SECONDS = 20.0D;
    static final double MIN_RATE = 0.02D;
    static final double DRIFT = 2.0D;
    static final double LIMIT = 10.0D;
    static final long SAME_PAUSE_MS = 400L;
    static final long BEFORE_FIGHT_MS = 5_000L;
    /** Calm time after which both sums are halved: the line of ten minutes ago counts half. */
    static final double CALM_HALVED_AT = 600.0D;
    private static final long SAME_PAUSE_NANOS = SAME_PAUSE_MS * 1_000_000L;
    private static final long BEFORE_FIGHT_NANOS = BEFORE_FIGHT_MS * 1_000_000L;
    private static final double TICK_SECONDS = 0.05D;
    /** Longest stretch without a tick that counts as time: a frozen client holds nothing back. */
    private static final double MAX_GAP_SECONDS = 1.0D;
    private static final long NONE = Long.MIN_VALUE;

    private long lastTick = NONE;
    private long lastHold = NONE;
    /** Start of the calm the last tick was in, {@link #NONE} in a fight. */
    private long calmSince = NONE;
    private double calmSeconds;
    private double calmHolds;
    /** Holds of the last {@link #BEFORE_FIGHT_MS} of calm: they count once those have passed without a fight. */
    private final long[] recent = new long[(int) (BEFORE_FIGHT_MS / SAME_PAUSE_MS) + 1];
    private int recentFirst;
    private int recentCount;
    /** Fighting time since the last hold that began in a fight. */
    private double fightSeconds;
    private double evidence;

    /** A client tick; {@code began}: an answer is held beyond the window since this tick. */
    public void onTick(long nanos, boolean calm, boolean began) {
        double seconds = lastTick == NONE ? 0.0D : Math.min(MAX_GAP_SECONDS, (nanos - lastTick) / 1e9);
        lastTick = nanos;
        if (!calm) {
            calmSince = NONE;
            recentCount = 0;
            fightSeconds += seconds;
        } else if (calmSince == NONE) {
            calmSince = nanos;
        } else if (nanos - calmSince > BEFORE_FIGHT_NANOS) {
            calmSeconds += seconds;
            while (recentCount > 0 && nanos - recent[recentFirst] > BEFORE_FIGHT_NANOS) {
                recentFirst = (recentFirst + 1) % recent.length;
                recentCount--;
                calmHolds++;
            }
        }
        if (!began || lastHold != NONE && nanos - lastHold < SAME_PAUSE_NANOS) {
            return;
        }
        lastHold = nanos;
        if (calm) {
            // Never full: they are SAME_PAUSE_MS apart and leave after BEFORE_FIGHT_MS.
            if (recentCount < recent.length) {
                recent[(recentFirst + recentCount++) % recent.length] = nanos;
            }
            return;
        }
        if (calmSeconds > CALM_HALVED_AT) {
            calmSeconds *= 0.5D;
            calmHolds *= 0.5D;
        }
        double rate = Math.max(MIN_RATE, (calmHolds + PRIOR_HOLDS) / (calmSeconds + PRIOR_SECONDS));
        double p = -Math.expm1(-rate * Math.max(TICK_SECONDS, fightSeconds));
        evidence = Math.max(0.0D, Math.min(2.0D * LIMIT, evidence - DRIFT - Math.log(p)));
        fightSeconds = 0.0D;
    }

    /** The holds in fights come more often than the line's. */
    public boolean oftenerThanLine() {
        return evidence >= LIMIT;
    }
}
