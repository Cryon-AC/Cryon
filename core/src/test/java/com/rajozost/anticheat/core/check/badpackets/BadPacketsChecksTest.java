package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BadPacketsChecksTest {

    private static final long MS = 1_000_000L;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final BadPacketsChecks checks = new BadPacketsChecks(CheckConfig::defaults, violations::add);

    BadPacketsChecksTest() {
        player.addTransactionListener(checks);
    }

    private void send(int from, int to) {
        for (int id = from; id >= to; id--) {
            player.serverTransaction(-id * 50 * MS, 0, (short) id, false);
        }
    }

    private void answer(int id) {
        player.clientTransaction(-id * 50 * MS + 30 * MS, 0, (short) id, true);
    }

    @Test
    void answersInOrderPass() {
        send(-1, -500);
        for (int id = -1; id >= -500; id--) {
            answer(id);
        }
        assertEquals(500, checks.judged());
        assertTrue(violations.isEmpty());
    }

    @Test
    void skippedAnswersFail() {
        send(-1, -20);
        answer(-1);
        answer(-4); // -2 and -3 dropped
        assertEquals(1, checks.failures());
        assertFalse(violations.get(0).confirmed);
        assertEquals(2.0D, violations.get(0).magnitude, 0.0D);
        answer(-5);
        answer(-9); // -6 to -8 dropped
        assertEquals(2, checks.failures());
        assertTrue(violations.get(1).confirmed);
    }

    @Test
    void repeatedOrMadeUpAnswersFail() {
        send(-1, -5);
        answer(-1);
        answer(-1); // twice
        answer(-30000); // never sent
        assertEquals(2, checks.failures());
        assertEquals(1, checks.violations());
    }
}
