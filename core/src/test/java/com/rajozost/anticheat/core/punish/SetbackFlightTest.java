package com.rajozost.anticheat.core.punish;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SetbackFlightTest {

    @Test
    void nothingSentIsNotInFlight() {
        assertFalse(new SetbackFlight().inFlight());
    }

    /** In flight from the teleport, through the write, until the client processed that very S08. */
    @Test
    void inFlightUntilItsOwnTeleportIsProcessed() {
        SetbackFlight f = new SetbackFlight();
        long s = f.sent();
        assertTrue(f.inFlight(), "sent, not written yet");
        // Two server teleports were still pending before it: it is the 5th S08, 2 processed so far.
        f.written(s, 5, 2);
        assertTrue(f.inFlight());
        f.processed(3);
        f.processed(4);
        assertTrue(f.inFlight(), "the teleports before it are not it");
        f.processed(5);
        assertFalse(f.inFlight());
    }

    /** A newer setback keeps it in flight even when the older one's processing comes between its send and its write. */
    @Test
    void theNewestSetbackDecides() {
        SetbackFlight f = new SetbackFlight();
        long a = f.sent();
        f.written(a, 1, 0);
        long b = f.sent();
        f.processed(1);
        assertTrue(f.inFlight(), "b is sent but not written: the processed one was a");
        f.written(b, 2, 1);
        assertTrue(f.inFlight());
        f.processed(2);
        assertFalse(f.inFlight());
    }

    /** Processed past its index before the network thread learned of it (counted as written late): done at once. */
    @Test
    void writtenAfterItWasAlreadyProcessed() {
        SetbackFlight f = new SetbackFlight();
        long s = f.sent();
        f.written(s, 3, 3);
        assertFalse(f.inFlight());
    }
}
