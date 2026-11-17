package com.rajozost.anticheat.core.movement;

/** A reusable list of axis-aligned boxes (six doubles each: minX, minY, minZ, maxX, maxY, maxZ). No per-box objects. */
public final class BoxList {

    private double[] v = new double[6 * 32];
    private int size;
    /** Set when a box in the query could not be modelled exactly (an unknown block or shape). */
    private boolean uncertain;

    public void clear() {
        size = 0;
        uncertain = false;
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
        }
        int i = size * 6;
        v[i] = minX;
        v[i + 1] = minY;
        v[i + 2] = minZ;
        v[i + 3] = maxX;
        v[i + 4] = maxY;
        v[i + 5] = maxZ;
        size++;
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
