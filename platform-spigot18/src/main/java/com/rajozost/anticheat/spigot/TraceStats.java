package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.replay.NoOpConnectionEvents;

/**
 * What a running trace has recorded so far, shown when it stops so an empty recording (wrong player, stopped too early)
 * is noticed at once. Written on the connection's network thread, read on the main thread.
 */
final class TraceStats extends NoOpConnectionEvents {

    private final long startNanos = System.nanoTime();
    private volatile long ticks;
    private volatile long swings;
    private volatile long attacks;
    private volatile long digs;
    private volatile long places;

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw,
                             float pitch, boolean onGround) {
        ticks++;
    }

    @Override
    public void clientSwing(long nanos) {
        swings++;
    }

    @Override
    public void clientAttack(long nanos, int entityId) {
        attacks++;
    }

    @Override
    public void clientDigging(long nanos, int action) {
        digs++;
    }

    @Override
    public void clientBlockPlace(long nanos, int face) {
        places++;
    }

    String summary() {
        return String.format(java.util.Locale.ROOT, "%.0f s, %d ticks, %d swings, %d attacks, %d digging, %d block places",
                (System.nanoTime() - startNanos) / 1e9, ticks, swings, attacks, digs, places);
    }
}
