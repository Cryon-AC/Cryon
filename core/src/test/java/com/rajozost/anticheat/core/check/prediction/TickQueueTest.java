package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;

class TickQueueTest {

    /** The flags of a tick share one int: two with the same bit would each be read as the other. */
    @Test
    void everyFlagHasItsOwnBit() throws IllegalAccessException {
        int used = 0;
        int flags = 0;
        for (Field f : TickQueue.class.getDeclaredFields()) {
            if (f.getType() != int.class || !Modifier.isStatic(f.getModifiers())
                    || f.getName().startsWith("GHOST") || f.getName().startsWith("DRAWN")
                    || f.getName().startsWith("MAX")
                    || f.getName().equals("LOOKAHEAD")) {
                continue;
            }
            f.setAccessible(true);
            // Two bits from there on hold a number.
            int bit = f.getName().equals("RESET_DOUBT") ? 3 << TickQueue.RESET_DOUBT : f.getInt(null);
            assertEquals(f.getName().equals("RESET_DOUBT") ? 2 : 1, Integer.bitCount(bit), f.getName());
            assertEquals(0, used & bit, f.getName() + " shares its bit");
            used |= bit;
            flags++;
        }
        assertTrue(flags > 20, "flags found: " + flags);
    }
}
