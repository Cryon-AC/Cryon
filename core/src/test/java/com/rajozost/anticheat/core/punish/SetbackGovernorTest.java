package com.rajozost.anticheat.core.punish;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.punish.SetbackGovernor.Decision;

import org.junit.jupiter.api.Test;

class SetbackGovernorTest {

    private static final long MS = 1_000_000L;
    private static final long WINDOW = 5_000 * MS;

    private final SetbackGovernor g = new SetbackGovernor();

    private void send(long now) {
        assertEquals(Decision.SEND, g.decide(now, 3, WINDOW));
        g.sent(now);
    }

    @Test
    void answeredSetbacksAreNeverHeldBack() {
        // A cheat that answers every setback at once: each one goes out, however many.
        for (int i = 0; i < 200; i++) {
            send(i * 50 * MS);
            g.processed();
        }
        assertEquals(0, g.stalls());
        assertEquals(0, g.held());
    }

    @Test
    void lagStormStopsAtTheLimitUntilTheAnswer() {
        send(0);
        send(50 * MS);
        send(100 * MS);
        assertEquals(Decision.STALL, g.decide(150 * MS, 3, WINDOW));
        // Held back on every later request, also after the window: no answer came.
        assertEquals(Decision.STALLED, g.decide(200 * MS, 3, WINDOW));
        assertEquals(Decision.STALLED, g.decide(20_000 * MS, 3, WINDOW));
        assertTrue(g.stalled());
        assertEquals(1, g.stalls());
        assertEquals(3, g.held());
        // The client answers (the first setback, late): it is processing teleports again.
        g.processed();
        send(20_050 * MS);
        assertFalse(g.stalled());
        assertEquals(1, g.unanswered());
    }

    @Test
    void anAnswerToAServerTeleportAlsoCounts() {
        send(0);
        send(50 * MS);
        g.processed(); // the answer to a /tp or respawn written before the setbacks: the client is alive
        send(100 * MS);
        send(150 * MS);
        send(200 * MS);
        assertEquals(Decision.STALL, g.decide(250 * MS, 3, WINDOW));
    }

    @Test
    void setbacksOlderThanTheWindowNoLongerCount() {
        send(0);
        send(1_000 * MS);
        send(2_000 * MS);
        // The first left the window: two in it, one more may go out.
        send(5_001 * MS);
        assertEquals(Decision.STALL, g.decide(5_002 * MS, 3, WINDOW));
    }

    @Test
    void windowOffCountsEverySetbackSinceTheAnswer() {
        g.decide(0, 2, 0);
        g.sent(0);
        g.decide(60_000 * MS, 2, 0);
        g.sent(60_000 * MS);
        assertEquals(Decision.STALL, g.decide(600_000 * MS, 2, 0));
    }

    @Test
    void limitIsClamped() {
        assertEquals(Decision.SEND, g.decide(0, 0, WINDOW));
        g.sent(0);
        assertEquals(Decision.STALL, g.decide(1, 0, WINDOW));
        g.processed();
        for (int i = 0; i < SetbackGovernor.MAX_LIMIT; i++) {
            assertEquals(Decision.SEND, g.decide(10 + i, 1_000, WINDOW), "setback " + i);
            g.sent(10 + i);
        }
        assertEquals(Decision.STALL, g.decide(100, 1_000, WINDOW));
    }
}
