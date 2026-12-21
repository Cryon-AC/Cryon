package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.SteadyTickGate;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reach/Hitbox for clients joining through ViaVersion: {@link CombatChecks} behind a {@link SteadyTickGate}, as the
 * plugin attaches them for non-1.8 clients. The live server then judges the Foxtrotplayer trace (1.9+ client, real
 * reach) and the legit corpus traces still fail nothing.
 */
class ViaTraceTest {

    /** The version the via trace is replayed as (it has no version record): 1.12.2. */
    private static final int VIA_TRACE_PROTOCOL = 340;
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

    /**
     * Timer and Velocity judge 1.9+ clients as version branches (CheckService.attach): the real 1.9+ trace (a reach
     * cheat that skips idle ticks; no timer, no anti-knockback) fails neither family.
     */
    @Test
    void viaTraceFailsNoTimerOrVelocity() throws IOException {
        Map<CheckType, Integer> failed = new EnumMap<>(CheckType.class);
        int[] info = new int[3];
        InputStream raw = ViaTraceTest.class.getResourceAsStream("/via/reach-via-foxtrotplayer.actrace");
        assertNotNull(raw);
        try (InputStream in = new BufferedInputStream(raw)) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            // Recorded before traces carried the version (record 66): a 1.9+ client that skips idle ticks, named as
            // the plugin names it at login. 1.12.2 has the larger move threshold (0.03) of 1.9-1.18.1.
            ctx.clientVersion(0L, VIA_TRACE_PROTOCOL);
            TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> failed.merge(v.check, 1, Integer::sum));
            VelocityChecks velocity = new VelocityChecks(CheckConfig::defaults,
                    v -> failed.merge(v.check, 1, Integer::sum));
            VelocityHitChecks hits = new VelocityHitChecks(CheckConfig::defaults,
                    v -> failed.merge(v.check, 1, Integer::sum));
            ctx.addTickListener(timer);
            ctx.addTeleportAnswerListener(timer);
            ctx.addTickListener(velocity);
            ctx.addAttackListener(velocity);
            ctx.addMotionListener(velocity);
            ctx.addItemUseListener(velocity);
            ctx.addTickListener(hits);
            ctx.addAttackListener(hits);
            ctx.addMotionListener(hits);
            TraceWorld blocks = new TraceWorld();
            TraceHints hints = new TraceHints();
            MotionView plain = new MotionView() {
                @Override
                public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
                    return true;
                }

                @Override
                public boolean plainFloor(double x, double y, double z, long acked) {
                    return true;
                }
            };
            MotionView view = hints.view(CorpusTest.recorded(plain, blocks), ctx, true);
            ctx.addTickListener((p, nanos) -> {
                if (!blocks.recorded() && p.self().hasPosition() && p.self().positionExact()) {
                    hints.position(p.self().x(), p.self().y(), p.self().z());
                }
                info[0]++;
                info[1] = p.protocol();
                if (p.skipsTicks()) {
                    info[2]++;
                }
                velocity.drain(view);
            });
            reader.replay(new ConnectionEventsTee(ctx, new NoOpConnectionEvents() {
                @Override
                public void traceBlock(long nanos, int x, int y, int z, int state) {
                    blocks.block(x, y, z, state);
                }
            }));
            velocity.drain(view);
            System.out.printf("via reach-via-foxtrotplayer (%s, %d ticks, skips %d): Timer/Velocity failures %s,"
                    + " knockbacks judged %d%n", Protocols.name(info[1]), info[0], info[2], failed,
                    velocity.judged());
        }
        assertTrue(Protocols.newerThan18(info[1]), "a 1.9+ trace");
        for (CheckType t : CheckType.values()) {
            if (t.family().equals("Timer") || t.family().equals("Velocity")) {
                assertEquals(0, failed.getOrDefault(t, 0).intValue(), t.id() + " on the 1.9+ trace");
            }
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
