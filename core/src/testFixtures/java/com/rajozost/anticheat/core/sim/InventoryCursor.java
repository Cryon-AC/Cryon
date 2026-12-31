package com.rajozost.anticheat.core.sim;

import java.util.Random;

/**
 * The mouse of a quick player over the own inventory, in pixels of the interface (176 by 166). {@code setScreen} puts the
 * cursor in the middle of the window whenever a screen opens; the hand is still in motion from the fight, or on its way to a
 * slot it knows.
 */
final class InventoryCursor {

    static final int NOTHING = -999;
    private static final int COLUMNS = 9;
    private static final int FIRST_MAIN = 9;
    private static final int LAST_HOTBAR = 44;
    private static final double MIDDLE_X = 88D;
    private static final double MIDDLE_Y = 83D;
    private static final double SLOT = 18D;
    /** A hand that turned the camera comes to rest within so many ms (time constant). */
    private static final double REST = 60D;

    private double opened;
    private double x;
    private double y;
    /** To {@link #x}, {@link #y} in so many ms, or 0: it comes to rest there by itself. */
    private double way;

    /** The screen is there, and the hand moves at up to {@code fastest} pixels a ms, mostly sideways. */
    void drifts(double now, double fastest, Random r) {
        double speed = fastest * r.nextDouble();
        double angle = 0.4D * r.nextGaussian() + (r.nextBoolean() ? Math.PI : 0D);
        opened = now;
        way = 0D;
        x = MIDDLE_X + speed * REST * Math.cos(angle);
        y = MIDDLE_Y + speed * REST * Math.sin(angle);
    }

    /** The screen is there, and the hand moves to this slot; how many ms that takes at {@code perBit} (Fitts). */
    double flicks(double now, int slot, double perBit, Random r) {
        opened = now;
        x = middleX(slot) + 3D * r.nextGaussian();
        y = middleY(slot) + 3D * r.nextGaussian();
        way = time(Math.hypot(x - MIDDLE_X, y - MIDDLE_Y), perBit);
        return way;
    }

    /** How many ms the hand takes from one slot to another. */
    static double between(int from, int to, double perBit) {
        return time(Math.hypot(middleX(from) - middleX(to), middleY(from) - middleY(to)), perBit);
    }

    private static double time(double pixels, double perBit) {
        return 40D + perBit * Math.log(pixels / SLOT + 1D) / Math.log(2D);
    }

    /** The slot under it, or {@link #NOTHING}. */
    int slot(double now) {
        double t = way == 0D ? 1D : Math.min(1D, (now - opened) / way);
        double part = way == 0D ? 1D - Math.exp(-(now - opened) / REST) : t * t * t * (10D - 15D * t + 6D * t * t);
        double atX = MIDDLE_X + (x - MIDDLE_X) * part;
        double atY = MIDDLE_Y + (y - MIDDLE_Y) * part;
        for (int slot = FIRST_MAIN; slot <= LAST_HOTBAR; slot++) {
            if (Math.abs(atX - middleX(slot)) <= SLOT / 2D && Math.abs(atY - middleY(slot)) <= SLOT / 2D) {
                return slot;
            }
        }
        return NOTHING;
    }

    private static double middleX(int slot) {
        return slot > LAST_HOTBAR ? 85D : 16D + SLOT * (slot % COLUMNS);
    }

    private static double middleY(int slot) {
        return slot > LAST_HOTBAR ? 70D : slot >= LAST_HOTBAR - COLUMNS + 1 ? 150D : 74D + SLOT * (slot / COLUMNS);
    }
}
