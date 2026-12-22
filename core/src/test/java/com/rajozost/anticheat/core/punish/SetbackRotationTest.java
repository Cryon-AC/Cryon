package com.rajozost.anticheat.core.punish;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SetbackRotationTest {

    @Test
    void nothingExpectedTakesNothing() {
        assertFalse(new SetbackRotation().take(1.5, 64.0, 1.5));
    }

    /** Only the S08 to the exact target, and only once: a later teleport to the same place keeps its rotation. */
    @Test
    void theSetbackIsTakenOnceByItsExactTarget() {
        SetbackRotation r = new SetbackRotation();
        r.expect(10.5, 64.0, -3.25);
        assertFalse(r.take(10.5, 64.0, -3.2500001), "another teleport");
        assertFalse(r.take(0.5, 70.0, 0.5), "a plugin's teleport before it");
        assertTrue(r.take(10.5, 64.0, -3.25));
        assertFalse(r.take(10.5, 64.0, -3.25), "the server's own teleport to the same place afterwards");
    }

    /** A cancelled setback leaves nothing to match; a newer setback replaces an older one never written. */
    @Test
    void clearedAndReplacedTargetsAreNotTaken() {
        SetbackRotation r = new SetbackRotation();
        r.expect(1.0, 2.0, 3.0);
        r.clear();
        assertFalse(r.take(1.0, 2.0, 3.0));
        r.expect(1.0, 2.0, 3.0);
        r.expect(4.0, 5.0, 6.0);
        assertFalse(r.take(1.0, 2.0, 3.0));
        assertTrue(r.take(4.0, 5.0, 6.0));
    }
}
