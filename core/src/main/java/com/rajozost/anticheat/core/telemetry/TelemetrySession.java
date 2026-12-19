package com.rajozost.anticheat.core.telemetry;

/**
 * One player session's part of the telemetry: which checks it failed or was flagged by, and its highest failure
 * magnitude per check. Nothing is allocated until the first failure (most sessions never fail anything). Failures may
 * come from several threads (network, main), so the methods are synchronized; they run per failure, never per packet.
 */
public final class TelemetrySession {

    private final int checks;
    /** Wall-clock millis the session's minutes are counted from (moved at each day boundary). */
    private long countedFrom;
    private long[] failed;
    private long[] flagged;
    private double[] maxMagnitude;

    /** {@code checks}: the number of check types (ordinals below it). */
    public TelemetrySession(int checks, long startMillis) {
        this.checks = checks;
        this.countedFrom = startMillis;
    }

    public synchronized void failure(int check, boolean confirmed, double magnitude) {
        if (check < 0 || check >= checks) {
            return;
        }
        if (failed == null) {
            int words = (checks + 63) >>> 6;
            failed = new long[words];
            flagged = new long[words];
            maxMagnitude = new double[checks];
            java.util.Arrays.fill(maxMagnitude, Double.NaN);
        }
        failed[check >>> 6] |= 1L << check;
        if (confirmed) {
            flagged[check >>> 6] |= 1L << check;
        }
        if (!Double.isNaN(magnitude) && !Double.isInfinite(magnitude)
                && (Double.isNaN(maxMagnitude[check]) || magnitude > maxMagnitude[check])) {
            maxMagnitude[check] = magnitude;
        }
    }

    /** Minutes since the last call (or the start), counted up to {@code nowMillis}; the next call starts there. */
    public synchronized double takeMinutes(long nowMillis) {
        double m = Math.max(0L, nowMillis - countedFrom) / 60000.0D;
        countedFrom = Math.max(countedFrom, nowMillis);
        return m;
    }

    /**
     * The session ended: adds it to {@code day} (one session, its failed/flagged checks, the magnitudes of the checks
     * that failed without a flag). {@code ids[i]} names check ordinal {@code i}.
     */
    public synchronized void endInto(TelemetryDay day, String[] ids) {
        day.sessions++;
        if (failed == null) {
            return;
        }
        for (int w = 0; w < failed.length; w++) {
            long bits = failed[w];
            while (bits != 0L) {
                int i = (w << 6) + Long.numberOfTrailingZeros(bits);
                bits &= bits - 1L;
                TelemetryDay.CheckStats c = day.check(ids[i]);
                c.failedSessions++;
                if ((flagged[w] & (1L << i)) != 0L) {
                    c.flaggedSessions++;
                } else if (!Double.isNaN(maxMagnitude[i])) {
                    c.unflagged.offer(maxMagnitude[i]);
                }
            }
        }
    }
}
