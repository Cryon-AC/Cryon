package com.rajozost.anticheat.core.latency;

/**
 * The connection's usual round trip, its jitter and its lag spikes, from the own transactions: how good the line is, for
 * the cheat rating and staff, never a verdict. RFC 6298-style smoothing. O(1) per answer, no allocation.
 */
public final class SmoothedRtt {

    /** A round trip this far above the smoothed one (at least) is a lag spike: a stall, a retransmit or a burst. */
    static final long SPIKE_MIN_NANOS = 75_000_000L;
    /** Answers within this of the previous spike belong to the same spike (a stall answers many at once). */
    static final long SPIKE_EPISODE_NANOS = 1_000_000_000L;
    /** {@link #recentSpikes} halves every minute. */
    static final double SPIKE_HALF_LIFE_NANOS = 60e9;

    private long smoothed = -1;
    private long jitter;
    private double spikeScore;
    private long spikeScoreNanos;
    private long lastSpikeNanos;
    private boolean spiked;

    void onAnswer(long rtt, long nanos) {
        if (smoothed < 0) {
            smoothed = rtt;
            jitter = rtt / 2;
            return;
        }
        long spike = Math.max(SPIKE_MIN_NANOS, smoothed / 2);
        long above = rtt - smoothed;
        if (above > spike) {
            if (!spikedWithin(nanos, SPIKE_EPISODE_NANOS)) {
                spikeScore = recentSpikes(nanos) + 1.0D;
                spikeScoreNanos = nanos;
            }
            spiked = true;
            lastSpikeNanos = nanos;
            // A spike does not move the baseline much: the next calm answers show the real connection again.
            above = spike;
        }
        jitter += (Math.abs(above) - jitter) / 4;
        smoothed += above / 8;
    }

    /** The smoothed round trip (spikes clipped), or -1 without samples. */
    public long nanos() {
        return smoothed;
    }

    /** Mean deviation of the round trip, 0 without samples. */
    public long jitterNanos() {
        return jitter;
    }

    /** Lag spike episodes, halved every minute: about the spikes of the last one to two minutes. */
    public double recentSpikes(long now) {
        if (!spiked || spikeScore == 0.0D) {
            return 0.0D;
        }
        long dt = Math.max(0L, now - spikeScoreNanos);
        return spikeScore * Math.pow(0.5D, dt / SPIKE_HALF_LIFE_NANOS);
    }

    /** True if the last lag spike ended within {@code windowNanos}. */
    public boolean spikedWithin(long now, long windowNanos) {
        return spiked && now - lastSpikeNanos <= windowNanos;
    }

    /** An answer that has not come after this long is clearly later than usual. */
    long overdueNanos() {
        long usual = Math.max(0L, smoothed);
        return usual + Math.max(SPIKE_MIN_NANOS * 2, usual / 2);
    }
}
