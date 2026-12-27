package com.rajozost.anticheat.core.check.phase;

/** The last places of a player (main thread). No memory until the first one. */
final class RecentPlaces {
    private final int capacity;
    private double[] places;
    private int next;
    private int count;

    RecentPlaces(int capacity) {
        this.capacity = capacity;
    }

    void add(double x, double y, double z) {
        if (places == null) {
            places = new double[3 * capacity];
        }
        places[3 * next] = x;
        places[3 * next + 1] = y;
        places[3 * next + 2] = z;
        next = (next + 1) % capacity;
        count = Math.min(capacity, count + 1);
    }

    void clear() {
        next = 0;
        count = 0;
    }

    /** Forgets what came after the last time at {@code x, y, z}; everything if it is not among them. */
    void backTo(double x, double y, double z) {
        while (count > 0 && !(back(0, 0) == x && back(0, 1) == y && back(0, 2) == z)) {
            next = (next + capacity - 1) % capacity;
            count--;
        }
    }

    int size() {
        return count;
    }

    /** Coordinate {@code axis} of the place {@code ago} before the newest. */
    double back(int ago, int axis) {
        return places[3 * ((next + 2 * capacity - 1 - ago) % capacity) + axis];
    }

    /** Whether it was exactly there. */
    boolean contains(double x, double y, double z) {
        for (int i = 3 * count - 3; i >= 0; i -= 3) {
            if (places[i] == x && places[i + 1] == y && places[i + 2] == z) {
                return true;
            }
        }
        return false;
    }
}
