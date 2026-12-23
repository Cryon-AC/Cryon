package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.ConnectionEvents;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModernSelfTest {

    private final ModernSelf self = new ModernSelf();

    private void acked(long seq) {
        self.onAcked(seq);
        self.endTick(seq);
    }

    /** The levels its water efficiency may be of, one bit each: what a boot's level adds is a float of the server's. */
    @Test
    void striders() {
        assertEquals(1, self.striders());
        self.onAttribute(ConnectionEvents.ATTRIBUTE_WATER_EFFICIENCY, (double) (2 * 0.33333334F), 5L);
        assertEquals(1 | 1 << 2, self.striders());
        acked(5L);
        assertEquals(1 | 1 << 2, self.striders());
        acked(6L);
        assertEquals(1 << 2, self.striders());
        self.onAttribute(ConnectionEvents.ATTRIBUTE_WATER_EFFICIENCY, 1.0D, 7L);
        acked(8L);
        assertEquals(1 << 3, self.striders());
        self.onAttribute(ConnectionEvents.ATTRIBUTE_WATER_EFFICIENCY, 0.5D, 9L);
        acked(9L);
        assertEquals(0, self.striders());
    }

    @Test
    void movesPlainlyOnlyWhenNoOtherValueMayBeThere() {
        assertTrue(self.movesPlainly());
        self.onAttribute(ConnectionEvents.ATTRIBUTE_SNEAKING_SPEED, 0.45D, 3L);
        acked(3L);
        assertFalse(self.movesPlainly());
        acked(4L);
        assertTrue(self.movesPlainly());
        assertEquals(0.45F, self.sneakingSpeed());
        for (int attribute : new int[] {ConnectionEvents.ATTRIBUTE_SCALE, ConnectionEvents.ATTRIBUTE_STEP_HEIGHT,
            ConnectionEvents.ATTRIBUTE_GRAVITY, ConnectionEvents.ATTRIBUTE_JUMP_STRENGTH}) {
            self.onAttribute(attribute, ModernSelf.plain(attribute) * 1.5D, 10L);
            acked(10L);
            assertFalse(self.movesPlainly());
            acked(11L);
            assertFalse(self.movesPlainly());
            self.onAttribute(attribute, ModernSelf.plain(attribute), 12L);
            acked(12L);
            assertFalse(self.movesPlainly());
            acked(13L);
            assertTrue(self.movesPlainly());
        }
    }

    @Test
    void aSleeperPassesUntilTheClientReadThatItStands() {
        self.onPose(ConnectionEvents.POSE_SLEEPING, 5L);
        assertTrue(self.tinyPossible());
        acked(20L);
        self.onPose(ConnectionEvents.POSE_STANDING, 21L);
        acked(21L);
        assertTrue(self.tinyPossible());
        acked(22L);
        assertFalse(self.tinyPossible());
    }
}
