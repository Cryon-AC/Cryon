package com.rajozost.anticheat.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class LongObjectMapTest {

    @Test
    void matchesHashMapUnderRandomPutsAndRemoves() {
        Random r = new Random(7);
        LongObjectMap<Long> map = new LongObjectMap<>();
        Map<Long, Long> ref = new HashMap<>();
        for (int step = 0; step < 200_000; step++) {
            // Few distinct keys (and 0) so that removals hit chains of collisions.
            long key = r.nextInt(600) - 300L;
            if (r.nextInt(3) == 0) {
                assertEquals(ref.remove(key), map.remove(key));
            } else {
                long v = r.nextLong();
                assertEquals(ref.put(key, v), map.put(key, v));
            }
            assertEquals(ref.size(), map.size());
            if (step % 1000 == 0) {
                for (Map.Entry<Long, Long> e : ref.entrySet()) {
                    assertEquals(e.getValue(), map.get(e.getKey()));
                }
                int n = map.zeroValue() != null ? 1 : 0;
                for (int i = 0; i < map.capacity(); i++) {
                    if (map.valueAt(i) != null) {
                        assertEquals(ref.get(map.keyAt(i)), map.valueAt(i));
                        n++;
                    }
                }
                assertEquals(ref.size(), n);
            }
        }
        map.clear();
        assertEquals(0, map.size());
        assertNull(map.get(0L));
        assertNull(map.get(5L));
    }
}
