package com.rajozost.anticheat.core.movement;

/** A reusable list of axis-aligned boxes (six doubles each: minX, minY, minZ, maxX, maxY, maxZ). No per-box objects. */
public final class BoxList {

    private double[] v = new double[6 * 32];
    private int size;
    /** True for the first box of a shape ({@link #nextShape}). */
    private boolean[] first = new boolean[32];
    private boolean fresh = true;
    /** Set when a box in the query could not be modelled exactly (an unknown block or shape). */
    private boolean uncertain;

    public void clear() {
        size = 0;
        fresh = true;
        uncertain = false;
    }

    /** The next box is another block's: from 1.14 the boxes of one block are one shape. */
    void nextShape() {
        fresh = true;
    }

    /** True if box {@code i} is the first of its shape. */
    boolean startsShape(int i) {
        return first[i];
    }

    /** The end (exclusive) of the shape that starts at box {@code i}. */
    int shapeEnd(int i) {
        int end = i + 1;
        while (end < size && !first[end]) {
            end++;
        }
        return end;
    }

    public int size() {
        return size;
    }

    public boolean uncertain() {
        return uncertain;
    }

    void markUncertain() {
        uncertain = true;
    }

    public void add(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if ((size + 1) * 6 > v.length) {
            double[] bigger = new double[v.length * 2];
            System.arraycopy(v, 0, bigger, 0, size * 6);
            v = bigger;
            first = java.util.Arrays.copyOf(first, first.length * 2);
        }
        first[size] = fresh;
        fresh = false;
        int i = size * 6;
        v[i] = minX;
        v[i + 1] = minY;
        v[i + 2] = minZ;
        v[i + 3] = maxX;
        v[i + 4] = maxY;
        v[i + 5] = maxZ;
        size++;
    }

    /** Moves the boxes from {@code from} to {@code to} (exclusive) down to {@code at}. Answers the end of them. */
    int keep(int from, int to, int at) {
        if (from != at) {
            System.arraycopy(v, from * 6, v, at * 6, (to - from) * 6);
            System.arraycopy(first, from, first, at, to - from);
        }
        return at + to - from;
    }

    /** Keeps the first {@code n} boxes. */
    void truncate(int n) {
        size = n;
    }

    /** True if box {@code i} is a whole block. */
    boolean cube(int i) {
        int k = i * 6;
        return v[k + 3] - v[k] == 1.0D && v[k + 4] - v[k + 1] == 1.0D && v[k + 5] - v[k + 2] == 1.0D;
    }

    /**
     * True if the boxes cover the side {@code d} (0 north, 1 east, 2 south, 3 west) of the block at {@code x, y, z}
     * together. Each quarter by one box: no block's side is split finer.
     */
    boolean coversSide(double x, double y, double z, int d) {
        boolean north = d == 0 || d == 2;
        for (int q = 0; q < 4; q++) {
            double u = (north ? x : z) + ((q & 1) == 0 ? 0.0D : 0.5D);
            double h = y + ((q & 2) == 0 ? 0.0D : 0.5D);
            boolean covered = false;
            for (int i = 0; i < size && !covered; i++) {
                int k = i * 6;
                boolean there = d == 0 ? v[k + 2] <= z : d == 1 ? v[k + 3] >= x + 1.0D
                        : d == 2 ? v[k + 5] >= z + 1.0D : v[k] <= x;
                covered = there && v[k + 1] <= h && v[k + 4] >= h + 0.5D && v[north ? k : k + 2] <= u
                        && v[north ? k + 3 : k + 5] >= u + 0.5D;
            }
            if (!covered) {
                return false;
            }
        }
        return true;
    }

    public double minX(int i) {
        return v[i * 6];
    }

    public double minY(int i) {
        return v[i * 6 + 1];
    }

    public double minZ(int i) {
        return v[i * 6 + 2];
    }

    public double maxX(int i) {
        return v[i * 6 + 3];
    }

    public double maxY(int i) {
        return v[i * 6 + 4];
    }

    public double maxZ(int i) {
        return v[i * 6 + 5];
    }
}
