package com.rajozost.anticheat.core.util;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class CellsTest {

    @Test
    void countsUpToTheLimit() {
        assertFalse(Cells.more(0, 3, -4, 3, 7, 8, 64));
        assertTrue(Cells.more(0, 3, -4, 3, 7, 8, 63));
        assertFalse(Cells.more(5, 4, 0, 0, 0, 0, 64));
    }

    @Test
    void saturatedSidesAreMoreThanAnyLimit() {
        int min = Integer.MIN_VALUE;
        int max = Integer.MAX_VALUE;
        // 2^32 x 2^32 cells: 0 in a long.
        assertTrue(Cells.more(min, max, min, max, 0, 0, 64));
        assertTrue(Cells.more(min, max, min, max, min, max, 4096));
        assertTrue(Cells.more(0, 0, 0, 0, min, max, 4096));
    }
}
