package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reach/Hitbox for clients joining through ViaVersion, as the plugin attaches them for non-1.8 clients: every attack
 * judged, the entity model taking the ticks the client may have left out. The Foxtrotplayer trace (1.9+ client, real
 * reach; recorded before traces carried the version, replayed as 1.9) is confirmed, and on the legit corpus traces
 * the skipped-tick model only adds positions: every attack is judged, and none is further from the target than the
 * same release judges it when every tick ends with a flying packet (1.21 against 1.21.2+ with ViaVersion's tick end:
 * the same geometry, so only the model differs).
 */
class ViaTraceTest {

    private static final String[] LEGIT = {"legit-pvp-a-01.actrace", "legit-pvp-b-01.actrace",
            "legit-player-02.actrace", "legit-player-lag150-330ms.actrace", "legit-highping-200ms-25min.actrace"};

    @Test
    void viaReachTraceIsFlagged() throws IOException {
        long[] r = replay("/via/reach-via-foxtrotplayer.actrace", Protocols.V1_9, false, new Geometry());
        System.out.printf("via reach-via-foxtrotplayer: judged %d; ReachA %d/%d, ReachB %d/%d%n",
                r[0], r[1], r[2], r[3], r[4]);
        assertTrue(r[2] >= 50, "ReachA should confirm the via reach trace");
        assertTrue(r[4] >= 50, "ReachB should confirm the via reach trace");
    }

    @Test
    void skippedTicksOnlyAddPositions() throws IOException {
        for (String trace : LEGIT) {
            Geometry skipping = new Geometry();
            Geometry exact = new Geometry();
            long[] s = replay("/corpus/" + trace, Protocols.V1_21, false, skipping);
            long[] e = replay("/corpus/" + trace, Protocols.V1_21_2, true, exact);
            System.out.printf("via %s: judged %d/%d; ReachA %d/%d, ReachB %d/%d, HitboxA %d/%d (skipping/exact)%n",
                    trace, s[0], e[0], s[1], e[1], s[3], e[3], s[5], e[5]);
            assertEquals(exact.size, skipping.size, trace + ": every attack is judged");
            for (int i = 0; i < exact.size; i++) {
                String at = trace + " attack " + i;
                assertTrue(skipping.point[i] <= exact.point[i] + EPSILON, at + " nearest point");
                assertTrue(skipping.expansion[i] <= exact.expansion[i] + EPSILON, at + " expansion");
                assertTrue(skipping.ray[i] <= exact.ray[i] + EPSILON, at + " ray");
            }
        }
    }

    /**
     * {judged, ReachA failed, ReachA violations, ReachB failed, ReachB violations, HitboxA failed} with the trace
     * replayed as a {@code protocol} client, whose ticks end with a flying packet if {@code tickEnd}; {@code geometry}
     * records every judged attack.
     */
    private static long[] replay(String resource, int protocol, boolean tickEnd, Geometry geometry)
            throws IOException {
        InputStream raw = ViaTraceTest.class.getResourceAsStream(resource);
        assertNotNull(raw, resource);
        try (InputStream in = new BufferedInputStream(raw)) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.clientVersion(0L, protocol);
            if (tickEnd) {
                ctx.clientTickEnd(0L);
            }
            CombatChecks checks = new CombatChecks(CheckConfig::defaults, v -> { }, false);
            ctx.addAttackListener(checks);
            ctx.addAttackListener(geometry);
            reader.replay(ctx);
            assertEquals(protocol, ctx.protocol(), resource + " carries its own client version");
            assertEquals(!tickEnd, ctx.skipsTicks(), resource);
            return new long[]{checks.evaluatedAttacks(),
                    checks.failedAttacks(CheckType.REACH_A), checks.violations(CheckType.REACH_A),
                    checks.failedAttacks(CheckType.REACH_B), checks.violations(CheckType.REACH_B),
                    checks.failedAttacks(CheckType.HITBOX_A)};
        }
    }

    private static final double EPSILON = 1.0E-9D;

    /** Each judged attack's ray distance (infinite on a miss), nearest point distance and required expansion. */
    private static final class Geometry implements AttackListener {
        double[] ray = new double[1024];
        double[] point = new double[1024];
        double[] expansion = new double[1024];
        int size;

        @Override
        public void onAttack(PlayerContext player, AttackResult attack) {
            if (attack.status != AttackResult.Status.OK) {
                return;
            }
            if (size == ray.length) {
                ray = Arrays.copyOf(ray, size * 2);
                point = Arrays.copyOf(point, size * 2);
                expansion = Arrays.copyOf(expansion, size * 2);
            }
            ray[size] = attack.minRayDistance;
            point[size] = attack.minPointDistance;
            expansion[size] = attack.requiredExpansion;
            size++;
        }
    }
}
