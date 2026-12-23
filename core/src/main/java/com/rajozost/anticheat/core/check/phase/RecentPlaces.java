package com.rajozost.anticheat.core.check.phase;

/** The last places of a player, compared exactly (main thread). No memory until the first one. */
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

    boolean contains(double x, double y, double z) {
        for (int i = 3 * count - 3; i >= 0; i -= 3) {
            if (places[i] == x && places[i + 1] == y && places[i + 2] == z) {
                return true;
            }
        }
        return false;
    }
}
