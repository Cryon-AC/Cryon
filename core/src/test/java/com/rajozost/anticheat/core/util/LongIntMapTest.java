package com.rajozost.anticheat.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class LongIntMapTest {

    @Test
    void behavesLikeABoxedMap() {
        Random rnd = new Random(7);
        LongIntMap map = new LongIntMap();
        Map<Long, Integer> ref = new HashMap<>();
        for (int i = 0; i < 400_000; i++) {
            long key = rnd.nextInt(4) == 0 ? rnd.nextInt(64) - 32 : rnd.nextLong() >> rnd.nextInt(64);
            if (rnd.nextInt(50_000) == 0) {
                map.clear();
                ref.clear();
            }
            if (rnd.nextBoolean()) {
                int v = rnd.nextInt(1 << 16);
                Integer old = ref.put(key, v);
                assertEquals(old == null ? -1 : old, map.put(key, v, -1), "put " + key);
            } else {
                Integer old = ref.get(key);
                assertEquals(old == null ? -1 : old, map.get(key, -1), "get " + key);
            }
            assertEquals(ref.size(), map.size());
        }
    }
}
