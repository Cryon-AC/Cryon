package com.rajozost.anticheat.core.sim;

/** {@code Minecraft.Timer.updateTimer} up to 1.12.1: the time a frame gets, with the clock sync a long frame upsets. */
public final class VanillaTimer {

    private double sinceSync;
    private double measured;
    private double adjustment = 1.0D;

    /** Game time (ms) of a frame {@code elapsedMs} after the previous one. */
    public double frame(double elapsedMs) {
        measured += elapsedMs;
        if (elapsedMs > 1000.0D) {
            return 0.0D;
        }
        sinceSync += elapsedMs;
        if (sinceSync > 1000.0D) {
            adjustment += (sinceSync / measured - adjustment) * 0.2D;
            sinceSync = 0.0D;
            measured = 0.0D;
        }
        return elapsedMs * adjustment;
    }

    /** {@code timeSyncAdjustment}: 1.0 is real time. */
    public double adjustment() {
        return adjustment;
    }
}
