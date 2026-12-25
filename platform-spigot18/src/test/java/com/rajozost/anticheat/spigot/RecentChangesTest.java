package com.rajozost.anticheat.spigot;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The blocks the server has changed and not sent yet, for one tick's drains. */
class RecentChangesTest {

    @Test
    void anUnsentBlockIsThatBlockAlone() {
        RecentChanges r = new RecentChanges();
        r.block(-5, 64, 300);
        assertTrue(r.unsent(-5, 64, 300));
        assertFalse(r.unsent(-5, 65, 300));
        assertFalse(r.unsent(-4, 64, 300));
        assertFalse(r.unsent(5, 64, 300));
        r.clearUnsent();
        assertFalse(r.unsent(-5, 64, 300));
    }

    @Test
    void anUnsentBlockCountsForTheClicksOfTheNextTickToo() {
        RecentChanges r = new RecentChanges();
        r.block(3, 64, 5);
        r.sections(4, 4, 1);
        assertTrue(r.unsentLately(3, 64, 5));
        r.clearUnsent();
        assertTrue(r.unsentLately(3, 64, 5));
        assertTrue(r.unsentLately(64, 0, 64));
        assertFalse(r.unsentLately(3, 65, 5));
        r.clearUnsent();
        assertFalse(r.unsentLately(3, 64, 5));
        assertFalse(r.unsentLately(64, 0, 64));
    }

    @Test
    void aWholeSectionIsEveryBlockInIt() {
        RecentChanges r = new RecentChanges();
        r.sections(-1, 2, 1 << 4);
        r.sections(-1, 2, 1 << 15);
        assertTrue(r.unsent(-16, 64, 32));
        assertTrue(r.unsent(-1, 79, 47));
        assertTrue(r.unsent(-1, 255, 47));
        assertFalse(r.unsent(-1, 80, 47));
        assertFalse(r.unsent(-1, 63, 47));
        assertFalse(r.unsent(0, 64, 32));
        assertFalse(r.unsent(-1, 256, 47));
        assertFalse(r.unsent(-1, -1, 47));
        r.clearUnsent();
        assertFalse(r.unsent(-1, 64, 47));
    }
}
