package com.rajozost.anticheat.core.util;

import java.util.Arrays;

/**
 * Axis-aligned boxes for overlap queries. The first {@link #EXACT} boxes are kept exactly; any beyond that are merged
 * into one union box, so a query that overlaps an added box always overlaps the set (never a missed box, at worst a
 * coarser answer once more than {@link #EXACT} were added). Storage doubles from 16 boxes when needed and is kept
 * across {@link #clear()}, so an owner allocates only while its set grows. Single-threaded.
 */
public final class BoxSet {

    /** Boxes kept exactly before the rest are merged. */
    public static final int EXACT = 1024;
    private static final int INITIAL = 16;

    // min x/y/z, max x/y/z per box.
    private double[] boxes = new double[INITIAL * 6];
    private int count;
    private boolean merged;
    private double uMinX;
    private double uMinY;
    private double uMinZ;
    private double uMaxX;
    private double uMaxY;
    private double uMaxZ;

    public void clear() {
        count = 0;
        merged = false;
    }

    public int size() {
        return count;
    }

    public boolean merged() {
        return merged;
    }

    public void add(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (count == EXACT) {
            if (merged) {
                uMinX = Math.min(uMinX, minX);
                uMinY = Math.min(uMinY, minY);
                uMinZ = Math.min(uMinZ, minZ);
                uMaxX = Math.max(uMaxX, maxX);
                uMaxY = Math.max(uMaxY, maxY);
                uMaxZ = Math.max(uMaxZ, maxZ);
            } else {
                merged = true;
                uMinX = minX;
                uMinY = minY;
                uMinZ = minZ;
                uMaxX = maxX;
                uMaxY = maxY;
                uMaxZ = maxZ;
            }
            return;
        }
        int i = count * 6;
        if (i == boxes.length) {
            boxes = Arrays.copyOf(boxes, boxes.length * 2);
        }
        boxes[i] = minX;
        boxes[i + 1] = minY;
        boxes[i + 2] = minZ;
        boxes[i + 3] = maxX;
        boxes[i + 4] = maxY;
        boxes[i + 5] = maxZ;
        count++;
    }

    /** {@link #overlaps} of the box added as number {@code box}, one kept exactly. */
    public boolean overlaps(int box, double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        int i = box * 6;
        double[] b = boxes;
        return maxX > b[i] && minX < b[i + 3] && maxY > b[i + 1] && minY < b[i + 4] && maxZ > b[i + 2]
                && minZ < b[i + 5];
    }

    /** True if the open box overlaps any box added since the last {@link #clear()} (touching faces do not). */
    public boolean overlaps(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (merged && maxX > uMinX && minX < uMaxX && maxY > uMinY && minY < uMaxY && maxZ > uMinZ && minZ < uMaxZ) {
            return true;
        }
        double[] b = boxes;
        for (int i = 0, end = count * 6; i < end; i += 6) {
            if (maxX > b[i] && minX < b[i + 3] && maxY > b[i + 1] && minY < b[i + 4]
                    && maxZ > b[i + 2] && minZ < b[i + 5]) {
                return true;
            }
        }
        return false;
    }
}
