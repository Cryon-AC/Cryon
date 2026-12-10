package com.rajozost.anticheat.core.self;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameModeTrackerTest {

    @Test
    void changeIsPossibleUntilCertainlyApplied() {
        GameModeTracker t = new GameModeTracker();
        assertFalse(t.possibly(GameModeTracker.CREATIVE));

        t.onServerGameMode(GameModeTracker.CREATIVE, 5); // written after transaction 5
        assertTrue(t.possibly(GameModeTracker.CREATIVE));
        assertTrue(t.possibly(GameModeTracker.SURVIVAL), "the client may not have processed it yet");

        t.onAcked(5); // transaction 5 acknowledged: the change may or may not be processed
        assertTrue(t.possibly(GameModeTracker.SURVIVAL));

        t.onAcked(6); // a later transaction acknowledged: certainly processed
        assertEquals(GameModeTracker.CREATIVE, t.applied());
        assertFalse(t.possibly(GameModeTracker.SURVIVAL));
    }

    @Test
    void creativeStaysPossibleWhileLeavingIt() {
        GameModeTracker t = new GameModeTracker();
        t.onServerGameMode(GameModeTracker.CREATIVE, 0);
        t.onAcked(1);
        t.onServerGameMode(GameModeTracker.SURVIVAL, 3);
        assertTrue(t.possibly(GameModeTracker.CREATIVE));
        assertEquals(GameModeTracker.SURVIVAL, t.latest());
        t.onAcked(4);
        assertFalse(t.possibly(GameModeTracker.CREATIVE));
    }

    @Test
    void unknownUntilFirstGameMode() {
        GameModeTracker t = new GameModeTracker();
        assertFalse(t.known());
        t.onServerGameMode(GameModeTracker.CREATIVE, 0);
        assertTrue(t.known());
    }
}
