package com.rajozost.anticheat.core.util;

/** Counts of block cells, for bounding loops over them. */
public final class Cells {

    private Cells() {
    }

    /**
     * True if the block box {@code [a0, a1] x [b0, b1] x [c0, c1]} has more than {@code max} cells. Each side is
     * compared first: two saturated sides (coordinates beyond the int range) have 2^64 cells, which is 0 in a long.
     */
    public static boolean more(int a0, int a1, int b0, int b1, int c0, int c1, int max) {
        long a = (long) a1 - a0 + 1L;
        long b = (long) b1 - b0 + 1L;
        long c = (long) c1 - c0 + 1L;
        return a > max || b > max || c > max || a * b * c > max;
    }
}
