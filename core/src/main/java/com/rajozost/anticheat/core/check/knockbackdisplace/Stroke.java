package com.rajozost.anticheat.core.check.knockbackdisplace;

import com.rajozost.anticheat.core.util.Angles;

/**
 * One turn to the side, as the ticks show it: from the look it began at to the one it ended at, and when between two
 * ticks it had come how far. Reused for every turn. Not thread-safe; no allocation.
 */
final class Stroke {

    /** The turn goes on for at most so many ticks before, and after, the one that passes its half. */
    static final int BESIDE = 3;
    /**
     * A tick beside it belongs to the turn from this share of the turn on, and wholly from the second one: with one limit
     * a hand's turns would come out in two lengths. Less is the camera following its target.
     */
    private static final double PART = 0.04D;
    private static final double WHOLE = 0.12D;
    /** {@link #crossed} is the mean over so many angles around the one asked for. */
    private static final int ANGLES = 5;

    /** What each tick of the turn turned, the oldest first. */
    private final double[] parts = new double[2 * BESIDE + 1];
    private int count;
    /** Ticks ago: the turn's first tick. */
    private int first;
    private double turned;
    private double biggest;

    /**
     * Measures the turn to {@code side} (1 or -1) whose half tick {@code half} passed, {@code away} degrees in all or
     * nearly; it is over at tick {@code newest}. False if a look it needs is not known.
     */
    boolean measure(LookTrail trail, int half, double side, double away, int newest) {
        double least = PART * away;
        first = half;
        while (first < half + BESIDE && trail.own(first + 2) && trail.turn(first + 1) * side > least) {
            first++;
        }
        int last = half;
        while (last > Math.max(newest, half - BESIDE) && trail.turn(last - 1) * side > least) {
            last--;
        }
        if (!trail.own(first + 2)) {
            return false;
        }
        // The camera followed its target before the turn, and after it.
        double before = camera(trail.turn(first + 1) * side, least);
        double after = last > newest ? camera(trail.turn(last - 1) * side, least) : before;
        count = first - last + 1;
        turned = 0.0D;
        biggest = 0.0D;
        for (int i = 0; i < count; i++) {
            double part = trail.turn(first - i) * side;
            if (first - i != half) {
                part *= Math.min(1.0D, (part - least) / ((WHOLE - PART) * away));
            }
            part -= before + (after - before) * (i + 1) / (count + 1);
            parts[i] = part;
            turned += part;
            biggest = Math.max(biggest, part);
        }
        return true;
    }

    private static double camera(double turn, double most) {
        return Math.max(-most, Math.min(most, turn));
    }

    /** Ticks ago: the look the turn began at. */
    int from() {
        return first + 1;
    }

    /** Degrees, all ticks together. */
    double turned() {
        return turned;
    }

    /** The share its biggest tick has. */
    double biggest() {
        return biggest / turned;
    }

    /**
     * When the turn had come {@code angle} degrees, in ticks since it began: the look taken to turn evenly within a tick,
     * the mean for the angles up to {@code around} degrees from it.
     */
    double crossed(double angle, double around) {
        double sum = 0.0D;
        for (int i = 0; i < ANGLES; i++) {
            sum += crossed(angle + around * (2.0D * i / (ANGLES - 1) - 1.0D));
        }
        return sum / ANGLES;
    }

    private double crossed(double angle) {
        double come = 0.0D;
        int i = 0;
        while (i < count - 1 && come + parts[i] < angle) {
            come += parts[i++];
        }
        return parts[i] <= 0.0D ? i + 0.5D : i + Math.max(0.0D, Math.min(1.0D, (angle - come) / parts[i]));
    }

    /** How far the look was from that of the newest tick {@code back} ticks ago, to the side it was turned. */
    static double off(LookTrail trail, int back) {
        return Angles.wrap((double) trail.yaw(back) - (double) trail.yaw(0));
    }
}
