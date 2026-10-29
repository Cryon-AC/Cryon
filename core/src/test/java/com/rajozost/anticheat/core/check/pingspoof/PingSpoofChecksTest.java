package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PingSpoofChecksTest {

    private static final long MS = 1_000_000L;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final PingSpoofChecks checks = new PingSpoofChecks(CheckConfig::defaults, violations::add);
    private short nextTx = -1;
    private short nextAck = -1;

    PingSpoofChecksTest() {
        player.addKeepAliveListener(checks);
    }

    private void transaction(long nanos) {
        player.serverTransaction(nanos, 0, nextTx--, false);
    }

    private void answerTransaction(long nanos) {
        player.clientTransaction(nanos, 0, nextAck--, true);
    }

    @Test
    void keepAliveAnsweredBeforeLaterTransactionsPasses() {
        long t = 0;
        for (int i = 0; i < 100; i++) {
            transaction(t);
            player.serverKeepAlive(t + MS, i);
            transaction(t + 50 * MS);
            // 1.8.9: the keep-alive is answered on the network thread, the transactions in the next game frames.
            answerTransaction(t + 30 * MS);
            player.clientKeepAlive(t + 31 * MS, i);
            answerTransaction(t + 80 * MS);
            t += 100 * MS;
        }
        assertEquals(100, checks.judged());
        assertTrue(violations.isEmpty(), violations.toString());
    }

    @Test
    void heldKeepAliveFails() {
        long t = 0;
        for (int i = 0; i < 10; i++) {
            transaction(t);
            player.serverKeepAlive(t + MS, i);
            transaction(t + 50 * MS);
            transaction(t + 100 * MS);
            answerTransaction(t + 30 * MS);
            answerTransaction(t + 80 * MS);
            answerTransaction(t + 130 * MS);
            // Ping spoof: the keep-alive answer is held 200 ms; two later transactions were answered first.
            player.clientKeepAlive(t + 201 * MS, i);
            t += 300 * MS;
        }
        assertEquals(10, checks.failures(CheckType.PINGSPOOF_A));
        assertTrue(checks.violations(CheckType.PINGSPOOF_A) >= 8);
        assertEquals(2.0D, violations.get(0).magnitude, 0.0D);
    }

    @Test
    void madeUpKeepAliveFailsOnlyOnceIdsAreKnown() {
        // Before any keep-alive matched, an unknown answer may predate tracking (trace started mid-session).
        player.clientKeepAlive(0, 999);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_B));
        player.serverKeepAlive(MS, 1);
        player.clientKeepAlive(20 * MS, 1);
        player.clientKeepAlive(40 * MS, 1); // answered twice
        player.clientKeepAlive(60 * MS, 12345); // never sent
        assertEquals(2, checks.failures(CheckType.PINGSPOOF_B));
        assertEquals(1, checks.violations(CheckType.PINGSPOOF_B));
    }
}
