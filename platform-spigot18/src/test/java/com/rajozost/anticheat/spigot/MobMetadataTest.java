package com.rajozost.anticheat.spigot;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Which bytes at index 12 say baby, as {@code EntityAgeable.isChild} and {@code EntityZombie.isChild} read them. */
class MobMetadataTest {

    @Test
    void animalsAreBabiesBelowZeroAndZombiesAboveIt() {
        for (int type : new int[]{90, 91, 92, 93, 95, 96, 98, 101, 120}) {
            baby(type, 0xFF, true);
            baby(type, 1, false); // grown, and has bred
            baby(type, 0, false);
        }
        for (int type : new int[]{54, 57}) {
            baby(type, 1, true);
            baby(type, 0, false);
        }
        baby(92, -1, false); // not in the packet
        baby(54, -1, false);
    }

    private static void baby(int type, int value, boolean expected) {
        assertEquals(expected, MobMetadata.baby(type, value), type + ": " + value);
    }
}
