package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.SteadyTickGate;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reach/Hitbox for clients joining through ViaVersion: {@link CombatChecks} behind a {@link SteadyTickGate}, as the
 * plugin attaches them for non-1.8 clients. The live server then judges the Foxtrotplayer trace (1.9+ client, real
 * reach) and the legit corpus traces still fail nothing.
 */
class ViaTraceTest {

    private static final String[] LEGIT = {"legit-pvp-a-01.actrace", "legit-pvp-b-01.actrace",
            "legit-player-02.actrace", "legit-player-lag150-330ms.actrace", "legit-highping-200ms-25min.actrace"};

    @Test
    void viaReachTraceIsFlagged() throws IOException {
        long[] r = replay("/via/reach-via-foxtrotplayer.actrace");
        System.out.printf("via reach-via-foxtrotplayer: gate passed %d, dropped %d; ReachA %d/%d, ReachB %d/%d%n",
                r[0], r[1], r[2], r[3], r[4], r[5]);
        assertTrue(r[3] >= 50, "ReachA should confirm the via reach trace");
        assertTrue(r[5] >= 50, "ReachB should confirm the via reach trace");
    }

    @Test
    void legitCorpusThroughGateFailsNothing() throws IOException {
        for (String trace : LEGIT) {
            long[] r = replay("/corpus/" + trace);
            System.out.printf("via %s: gate passed %d, dropped %d%n", trace, r[0], r[1]);
            assertEquals(0, r[2], trace + " ReachA");
            assertEquals(0, r[4], trace + " ReachB");
            assertEquals(0, r[6], trace + " HitboxA");
            assertTrue(r[0] > r[1], trace + ": a native client sends every tick, the gate should pass most attacks");
        }
    }

    /** {passed, dropped, ReachA failed, ReachA violations, ReachB failed, ReachB violations, HitboxA failed}. */
    private static long[] replay(String resource) throws IOException {
        InputStream raw = ViaTraceTest.class.getResourceAsStream(resource);
        assertNotNull(raw, resource);
        try (InputStream in = new BufferedInputStream(raw)) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            CombatChecks checks = new CombatChecks(CheckConfig::defaults, v -> { }, false);
            SteadyTickGate gate = new SteadyTickGate(checks);
            ctx.addAttackListener(gate);
            ctx.addTickListener(gate);
            reader.replay(ctx);
            return new long[]{gate.passedAttacks(), gate.droppedAttacks(),
                    checks.failedAttacks(CheckType.REACH_A), checks.violations(CheckType.REACH_A),
                    checks.failedAttacks(CheckType.REACH_B), checks.violations(CheckType.REACH_B),
                    checks.failedAttacks(CheckType.HITBOX_A)};
        }
    }
}
