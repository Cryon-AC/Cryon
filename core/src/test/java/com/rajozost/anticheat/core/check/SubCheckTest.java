package com.rajozost.anticheat.core.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SubCheckTest {

    private static final CheckSettings S = new CheckSettings(true, true, 2.5D, 0.5D, 0.0D);

    @Test
    void weightCapAndConfirmation() {
        List<Violation> seen = new ArrayList<>();
        SubCheck c = new SubCheck(CheckType.REACH_A);
        UUID id = UUID.randomUUID();
        c.fail(id, "p", 0L, S, seen::add, 0.125D, "half weight");
        assertEquals(1.5D, c.buffer());
        assertFalse(seen.get(0).confirmed);
        c.failWeighted(id, "p", 0L, S, seen::add, 2.0D, 1.0D, "full");
        assertEquals(3.5D, c.buffer());
        assertTrue(seen.get(1).confirmed);
        for (int i = 0; i < 5; i++) {
            c.failWeighted(id, "p", 0L, S, seen::add, 2.0D, 1.0D, "full");
        }
        assertEquals(5.0D, c.buffer(), "capped at 2 * threshold");
        assertEquals(7L, c.failures());
        assertEquals(6, c.violations());
        assertEquals(7, seen.get(6).count);
        for (int i = 0; i < 20; i++) {
            c.pass(S);
        }
        assertEquals(0.0D, c.buffer());
    }
}
