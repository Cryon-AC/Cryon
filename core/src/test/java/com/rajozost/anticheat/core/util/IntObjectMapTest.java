package com.rajozost.anticheat.core.util;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class IntObjectMapTest {

    @Test
    void matchesHashMapUnderRandomPutsAndRemoves() {
        for (long seed = 1; seed <= 20; seed++) {
            Random r = new Random(seed);
            IntObjectMap<Integer> map = new IntObjectMap<>(1);
            Map<Integer, Integer> ref = new HashMap<>();
            // A small key space forces long probe clusters and removals inside them.
            int keys = 8 + r.nextInt(120);
            for (int op = 0; op < 5_000; op++) {
                int key = r.nextBoolean() ? r.nextInt(keys) : r.nextInt(keys) - keys / 2;
                if (r.nextInt(3) == 0) {
                    assertEquals(ref.remove(key), map.remove(key), "remove " + key + " seed " + seed);
                } else {
                    map.put(key, op);
                    ref.put(key, op);
                }
                assertEquals(ref.size(), map.size(), "size seed " + seed);
            }
            for (int k = -keys; k <= keys; k++) {
                assertEquals(ref.get(k), map.get(k), "get " + k + " seed " + seed);
            }
            int seen = 0;
            int next = map.next(0);
            for (int slot = 0; slot < map.capacity(); slot++) {
                Integer v = map.valueAt(slot);
                if (v != null) {
                    assertEquals(ref.get(map.keyAt(slot)), v);
                    assertEquals(slot, next, "next() finds the same slots in the same order, seed " + seed);
                    next = map.next(slot + 1);
                    seen++;
                }
            }
            assertEquals(ref.size(), seen, "iteration sees every entry once");
            assertEquals(-1, next, "and none after them");
            map.clear();
            assertEquals(-1, map.next(0), "empty after clear");
        }
    }

    @Test
    void nextPassesEmptySlots() {
        IntObjectMap<String> map = new IntObjectMap<>(200);
        assertEquals(-1, map.next(0));
        map.put(12345, "only");
        int slot = map.next(0);
        assertEquals("only", map.valueAt(slot));
        for (int from = 0; from <= map.capacity(); from++) {
            assertEquals(from <= slot ? slot : -1, map.next(from), "from " + from);
        }
        map.remove(12345);
        assertEquals(-1, map.next(0));
    }

    @Test
    void extremeKeys() {
        IntObjectMap<String> map = new IntObjectMap<>(2);
        map.put(Integer.MIN_VALUE, "min");
        map.put(Integer.MAX_VALUE, "max");
        map.put(0, "zero");
        map.put(-1, "minus one");
        assertEquals("min", map.get(Integer.MIN_VALUE));
        assertEquals("max", map.get(Integer.MAX_VALUE));
        assertEquals("zero", map.get(0));
        assertEquals("minus one", map.remove(-1));
        assertNull(map.get(-1));
        assertEquals(3, map.size());
    }

    @Test
    void clearEmptiesAndStaysUsable() {
        IntObjectMap<String> map = new IntObjectMap<>(4);
        for (int i = 0; i < 100; i++) {
            map.put(i, "v" + i);
        }
        map.clear();
        assertEquals(0, map.size());
        assertNull(map.get(5));
        map.put(5, "again");
        assertEquals("again", map.get(5));
        assertNull(map.remove(6));
    }

    @Test
    void refusesNullValues() {
        IntObjectMap<String> map = new IntObjectMap<>(4);
        assertThrows(IllegalArgumentException.class, () -> map.put(1, null));
        assertEquals(0, map.size());
    }
}
