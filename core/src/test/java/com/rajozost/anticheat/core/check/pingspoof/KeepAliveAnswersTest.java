package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PingSpoofA and B on keep-alives that are answered late, or after a newer one. */
class KeepAliveAnswersTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext player = new PlayerContext(new UUID(1, 2), "alfa");
    private final PingSpoofChecks checks = new PingSpoofChecks(CheckConfig::defaults, v -> { });

    KeepAliveAnswersTest() {
        player.addListeners(checks);
    }

    /** Twelve seconds with a keep-alive every so often, all answered at once but the one written at 5 s. */
    private void playWithOneAnswerAt(long lateMs, int everyMs) {
        short sent = -1;
        short answered = -1;
        for (long t = 0; t < 12_000; t += 50) {
            player.serverTransaction(t * MS, 0, sent--, false);
            if (t % everyMs == 0) {
                player.serverKeepAlive(t * MS + 1, t);
                if (t != 5_000) {
                    player.clientKeepAlive((t + 20) * MS, t);
                }
            }
            if (t == lateMs) {
                player.clientKeepAlive((t + 25) * MS, 5_000);
            }
            player.clientTransaction((t + 30) * MS, 0, answered--, true);
            player.clientFlying((t + 31) * MS, true, 0.0D, 64.0D, 0.0D, false, 0.0F, 0.0F, true);
        }
    }

    @Test
    void oneKeepAliveCountsOnceHoweverLateItComes() {
        playWithOneAnswerAt(8_000, 5_000);
        assertEquals(1, checks.failures(CheckType.PINGSPOOF_A), "overdue after 2 s, answered after 3");
        assertEquals(0, checks.violations(CheckType.PINGSPOOF_A));
    }

    @Test
    void norDoesOneThatNewerOnesPassed() {
        playWithOneAnswerAt(8_000, 1_000);
        assertEquals(1, checks.failures(CheckType.PINGSPOOF_A));
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_B), "the server did send it");
    }

    @Test
    void aKeepAliveAnsweredAfterANewerOneFailsA() {
        playWithOneAnswerAt(6_050, 1_000);
        assertEquals(1, checks.failures(CheckType.PINGSPOOF_A));
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_B));
    }

    @Test
    void answeredTwiceIsStillMadeUp() {
        playWithOneAnswerAt(6_050, 1_000);
        player.clientKeepAlive(12_000 * MS, 5_000);
        player.clientKeepAlive(12_001 * MS, 6_000);
        assertEquals(2, checks.failures(CheckType.PINGSPOOF_B));
    }

    /**
     * 1.19.4+ keeps the keep-alives of a frozen window for the first tick after it. One that comes between the end of the
     * freeze and that tick is answered at once, before them.
     */
    @Test
    void aFrozenWindowMayAnswerANewerOneFirst() {
        for (int seed = 1; seed <= 6; seed++) {
            NetworkSimulation.Config c = frozen(seed);
            PingSpoofChecks run = run(c);
            assertEquals(0, run.failures(CheckType.PINGSPOOF_A), "A, seed " + seed);
            assertEquals(0, run.failures(CheckType.PINGSPOOF_B), "B, seed " + seed);
        }
    }

    @Test
    void aFrozenWindowHidesNoHeldKeepAlives() {
        for (int seed = 1; seed <= 6; seed++) {
            NetworkSimulation.Config c = frozen(seed);
            c.cheat = Cheat.PINGSPOOF_KEEPALIVE;
            c.cheatMs = 150;
            assertTrue(run(c).violations(CheckType.PINGSPOOF_A) > 0, "seed " + seed);
        }
    }

    private static NetworkSimulation.Config frozen(int seed) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = seed;
        c.protocol = 765;
        c.durationMs = 180_000;
        c.fights = new long[][]{{0, 180_000}};
        c.tickCostMs = 25;
        c.freezes = new long[40][];
        for (int i = 0; i < c.freezes.length; i++) {
            c.freezes[i] = new long[]{5_000 + i * 4_321L, 6_500 + i * 4_321L};
        }
        return c;
    }

    private static PingSpoofChecks run(NetworkSimulation.Config c) {
        PlayerContext client = new PlayerContext(new UUID(3, 4), "alfa");
        PingSpoofChecks run = new PingSpoofChecks(CheckConfig::defaults, v -> { });
        client.addListeners(run);
        new NetworkSimulation(c, client).run();
        return run;
    }
}
