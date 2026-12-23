package com.rajozost.anticheat.core.movement;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientSpeedTest {

    private static final long[] NONE = new long[0];

    /** An {@code S20} without modifiers (the server's player walks), tied to transaction {@code seq}. */
    private static void walkSnapshot(ClientSpeed s, long seq) {
        s.attributes(seq, ClientSpeed.DEFAULT_BASE, NONE, NONE, new double[0], new int[0]);
    }

    @Test
    void ownStopFollowsTheFlag() {
        ClientSpeed s = new ClientSpeed();
        s.tick(0, false);
        s.tick(0, true);
        assertFalse(s.sprintEither(true));
        s.tick(1, false, false);
        assertFalse(s.sprintEither(false), "setSprinting(false) removed the modifier");
    }

    @Test
    void echoStopKeepsTheSprintModifierUntilTheNextStart() {
        ClientSpeed s = new ClientSpeed();
        s.tick(0, false);
        s.tick(0, true);
        // The S1C echo cleared the flag without setSprinting: the modifier stays.
        s.tick(1, false, true);
        assertTrue(s.sprintEither(false));
        s.tick(2, false);
        assertTrue(s.sprintEither(false), "kept until setSprinting or an S20");
        s.tick(3, true);
        assertFalse(s.sprintEither(true), "the START put the client's own modifier back");
    }

    @Test
    void echoStopAfterASnapshotOfTheStartTickKeepsTheModifier() {
        ClientSpeed s = new ClientSpeed();
        s.tick(0, false);
        s.tick(0, true);
        s.tick(1, false);
        // The server's walk S20 (after transaction 5) may be processed before the START of the tick that answered 5;
        // the next tick promotes it, and its echo stop leaves the START's modifier.
        walkSnapshot(s, 5);
        s.tick(5, true);
        s.tick(6, false, true);
        assertTrue(s.sprintEither(false));
    }

    @Test
    void snapshotAfterTheEchoEndsTheKeptModifier() {
        ClientSpeed s = new ClientSpeed();
        s.tick(0, false);
        s.tick(0, true);
        s.tick(1, false, true);
        walkSnapshot(s, 2);
        s.tick(2, false);
        assertTrue(s.sprintEither(false), "the S20 may not be processed yet");
        s.tick(3, false);
        assertFalse(s.sprintEither(false), "the S20 removed every modifier");
    }

    /** A client in powder snow lowers its own speed in every tick: not judged from the first snapshot that may say so. */
    @Test
    void frozenFromTheSnapshotOnThatMaySaySo() {
        ClientSpeed s = new ClientSpeed();
        s.tick(0, false);
        s.attributes(5, ClientSpeed.DEFAULT_BASE, new long[] {MoveSpeed.FROST.getMostSignificantBits()},
                new long[] {MoveSpeed.FROST.getLeastSignificantBits()}, new double[] {-0.03D}, new int[] {0});
        s.tick(4, false);
        assertFalse(s.frozen());
        s.tick(5, false);
        assertTrue(s.frozen());
        s.tick(6, false);
        assertTrue(s.frozen());
        walkSnapshot(s, 8);
        s.tick(8, false);
        assertTrue(s.frozen());
        s.tick(9, false);
        assertFalse(s.frozen());
    }

    @Test
    void stopWithoutAPossibleEchoAfterASnapshotWalks() {
        ClientSpeed s = new ClientSpeed();
        s.tick(0, false);
        s.tick(0, true);
        s.tick(1, false);
        walkSnapshot(s, 5);
        s.tick(5, true);
        s.tick(6, false, false);
        assertFalse(s.sprintEither(false));
    }
}
