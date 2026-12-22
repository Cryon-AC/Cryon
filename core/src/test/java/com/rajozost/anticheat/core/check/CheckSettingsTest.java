package com.rajozost.anticheat.core.check;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Settings that would silently switch a check off are refused (the platform then keeps the default and warns): a NaN
 * decay makes the buffer NaN at the first pass, and a NaN buffer never reaches the threshold again.
 */
class CheckSettingsTest {

    @Test
    void refusesNotANumber() {
        assertThrows(IllegalArgumentException.class, () -> new CheckSettings(true, true, Double.NaN, 0.1, 0.0));
        assertThrows(IllegalArgumentException.class, () -> new CheckSettings(true, true, 3.0, Double.NaN, 0.0));
        assertThrows(IllegalArgumentException.class, () -> new CheckSettings(true, true, 3.0, 0.1, Double.NaN));
    }

    @Test
    void refusesOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> new CheckSettings(true, true, 2.0, 0.1, 0.0));
        assertThrows(IllegalArgumentException.class, () -> new CheckSettings(true, true, 3.0, -0.1, 0.0));
        assertThrows(IllegalArgumentException.class, () -> new CheckSettings(true, true, 3.0, 0.1, -1.0));
        assertDoesNotThrow(() -> new CheckSettings(true, true, 2.0000001, 0.0, 0.0));
    }

    @Test
    void withersKeepTheRest() {
        CheckSettings s = new CheckSettings(true, true, 3.0, 0.2, 0.5);
        CheckSettings off = s.withEnabled(false).withAlerts(false);
        assertEquals(false, off.enabled);
        assertEquals(false, off.alerts);
        assertEquals(3.0, off.threshold);
        assertEquals(0.2, off.decay);
        assertEquals(0.5, off.margin);
        assertTrue(off.toString().contains("threshold=3.0"));
    }

    @Test
    void aFailureNeverLowersTheBuffer() {
        CheckSettings s = new CheckSettings(true, true, 3.0, 0.1, 0.0);
        SubCheck c = new SubCheck(CheckType.TIMER_A);
        UUID id = UUID.randomUUID();
        c.failWeighted(id, "p", 0L, s, v -> { }, 2.0, 0.0, "one");
        // A check's own weight computed to a negative number (or -infinity) must not undo earlier failures.
        c.failWeighted(id, "p", 0L, s, v -> { }, -5.0, 0.0, "negative");
        assertEquals(2.0, c.buffer());
        c.failWeighted(id, "p", 0L, s, v -> { }, Double.NEGATIVE_INFINITY, 0.0, "minus infinity");
        assertEquals(2.0, c.buffer());
        assertTrue(c.failQuietly(s, 1.0), "still confirms on the next real failure");
        // +infinity is capped, never sticks.
        c.failWeighted(id, "p", 0L, s, v -> { }, Double.POSITIVE_INFINITY, 0.0, "plus infinity");
        assertEquals(6.0, c.buffer());
        c.pass(s, 10);
        assertEquals(5.0, c.buffer(), 1e-12);
    }
}
