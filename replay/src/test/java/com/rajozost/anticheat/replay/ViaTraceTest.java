package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockHitChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;
import com.rajozost.anticheat.core.version.SwordBlocking;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reach/Hitbox for clients joining through ViaVersion, as the plugin attaches them for non-1.8 clients: every attack
 * judged, the entity model taking the ticks the client may have left out. The Foxtrotplayer trace (1.9+ client, real
 * reach; recorded before traces carried the version, replayed as 1.21.9) is confirmed, and on the legit corpus traces
 * the skipped-tick model only adds positions: every attack is judged, and none is further from the target than the
 * same release judges it when every tick ends with a flying packet (1.21 against 1.21.2+ with ViaVersion's tick end:
 * the same geometry, so only the model differs). Not compared right after a teleport answer: it may hide a tick of a
 * 1.21.2+ client ({@code PlayerContext.answersHideTicks}), where the 1.8.9 client of these traces has a flying packet.
 */
class ViaTraceTest {

    /**
     * The version the via trace is replayed as. It has no version record, but the client's motion names it: every
     * knockback it took is rounded as only 1.21.9+ clients get it (0.385 as 0.38497, {@code LowPrecisionVelocity}).
     */
    private static final int VIA_TRACE_PROTOCOL = Protocols.V1_21_9;
    private static final String[] LEGIT = {"legit-pvp-a-01.actrace", "legit-pvp-b-01.actrace",
            "legit-player-02.actrace", "legit-player-lag150-330ms.actrace", "legit-highping-200ms-25min.actrace"};

    @Test
    void viaReachTraceIsFlagged() throws IOException {
        long[] r = replay("/via/reach-via-foxtrotplayer.actrace", VIA_TRACE_PROTOCOL, false, new Geometry());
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
            int compared = 0;
            for (int i = 0; i < exact.size; i++) {
                if (exact.answered[i]) {
                    continue;
                }
                compared++;
                String at = trace + " attack " + i;
                assertTrue(skipping.point[i] <= exact.point[i] + MERGED, at + " nearest point");
                assertTrue(skipping.expansion[i] <= exact.expansion[i] + MERGED, at + " expansion");
                assertTrue(skipping.ray[i] <= exact.ray[i] + MERGED, at + " ray");
            }
            assertTrue(compared > exact.size * 9 / 10, trace + ": only " + compared + " of " + exact.size);
        }
    }

    /**
     * Timer and Velocity judge 1.9+ clients as version branches (CheckService.attach): the real 1.9+ trace (a reach
     * cheat that skips idle ticks; no timer, no anti-knockback) fails neither family. KeepSprint judges it by the attack
     * charge (AttackCharge) and confirms it: the client never slows after a charged sprint hit.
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
            // the plugin names it at login.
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
            KeepSprintChecks keepSprint = new KeepSprintChecks(CheckConfig::defaults,
                    v -> failed.merge(v.check, 1, Integer::sum));
            ctx.addTickListener(keepSprint);
            ctx.addAttackListener(keepSprint);
            ctx.addMotionListener(keepSprint);
            ctx.addFlagListener(keepSprint);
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
                keepSprint.drain(view);
            });
            reader.replay(new ConnectionEventsTee(ctx, new NoOpConnectionEvents() {
                @Override
                public void traceBlock(long nanos, int x, int y, int z, int state) {
                    blocks.block(x, y, z, state);
                }
            }));
            velocity.drain(view);
            keepSprint.drain(view);
            System.out.printf("via reach-via-foxtrotplayer (%s, %d ticks, skips %d): Timer/Velocity/KeepSprint failures"
                    + " %s, knockbacks judged %d, sprint hits %d, KeepSprint judged %d%n", Protocols.name(info[1]),
                    info[0], info[2], failed, velocity.judged(), keepSprint.sprintHits(), keepSprint.judged());
        }
        assertTrue(Protocols.newerThan18(info[1]), "a 1.9+ trace");
        for (CheckType t : CheckType.values()) {
            if (t.family().equals("Timer") || t.family().equals("Velocity")) {
                assertEquals(0, failed.getOrDefault(t, 0).intValue(), t.id() + " on the 1.9+ trace");
            }
        }
        // The reach client kept x1.00 of its motion on every sprint hit judged (charged by the speed-4 rule: no
        // ViaVersion speed in this old trace); a 1.21.9 client slows on each (docs/checks/keepsprint.md).
        assertEquals(0, failed.getOrDefault(CheckType.KEEPSPRINT_B, 0).intValue(), "KeepSprintB on the 1.9+ trace");
        assertTrue(failed.getOrDefault(CheckType.KEEPSPRINT_A, 0) >= 5, "KeepSprintA should confirm the reach client");
    }

    /**
     * KillAura and AutoClicker judge 1.9+ clients as version branches (CheckService.attach): the real 1.9+ trace (a
     * reach cheat that swings after each attack as every 1.9+ client does) sends every swing directly after its attack.
     */
    @Test
    void viaTraceSwingsAfterEveryAttack() throws IOException {
        Map<CheckType, Integer> failed = new EnumMap<>(CheckType.class);
        long[] info = new long[6];
        InputStream raw = ViaTraceTest.class.getResourceAsStream("/via/reach-via-foxtrotplayer.actrace");
        assertNotNull(raw);
        try (InputStream in = new BufferedInputStream(raw)) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.clientVersion(0L, VIA_TRACE_PROTOCOL);
            KillAuraChecks aura = new KillAuraChecks(CheckConfig::defaults,
                    v -> failed.merge(v.check, 1, Integer::sum));
            AutoClickerChecks clicker = new AutoClickerChecks(CheckConfig::defaults,
                    v -> failed.merge(v.check, 1, Integer::sum));
            AutoBlockChecks block = new AutoBlockChecks(CheckConfig::defaults,
                    v -> failed.merge(v.check, 1, Integer::sum),
                    SwordBlocking.SHIELD_PATCH | SwordBlocking.SWORD_ITEM);
            ctx.addListeners(aura);
            ctx.addListeners(clicker);
            ctx.addListeners(block);
            ctx.addTickListener((p, nanos) -> {
                info[0]++;
                if (p.skippedBeforeTick() == 0) {
                    info[1]++;
                }
                if (p.attacksThisTick() > 0) {
                    info[2]++;
                    if (p.skippedBeforeTick() == 0) {
                        info[3]++;
                    }
                }
                info[4] += p.attacksThisTick();
                info[5] += p.clicksThisTick();
            });
            reader.replay(ctx);
            System.out.printf("via reach-via-foxtrotplayer: %d ticks, %d one-tick spans; %d attack ticks, %d one-tick;"
                    + " %d attacks, %d clicks, %d without swing; click intervals of unknown length %d; AutoBlock"
                    + " judged %d clicks, %d release ticks; KillAuraE %d attacks, KillAuraJ %d right clicks;"
                    + " failures %s%n",
                    info[0], info[1], info[2], info[3], info[4], info[5], ctx.attacksWithoutSwing(),
                    clicker.unknownIntervals(), block.judgedClicks(), block.judgedTicks(),
                    aura.judged(CheckType.KILLAURA_E), aura.judged(CheckType.KILLAURA_J), failed);
            assertEquals(0L, ctx.attacksWithoutSwing(), "every attack swung");
            for (CheckType type : new CheckType[] {CheckType.KILLAURA_A, CheckType.KILLAURA_E, CheckType.KILLAURA_J}) {
                assertEquals(0, failed.getOrDefault(type, 0).intValue(), type.id());
            }
            assertEquals(0, failed.getOrDefault(CheckType.AUTOBLOCK_A, 0).intValue(), "AutoBlockA");
            assertEquals(0, failed.getOrDefault(CheckType.AUTOBLOCK_B, 0).intValue(), "AutoBlockB");
        }
    }

    /**
     * WTapA, B, D, E, HitSelectA, B and BlockHitA judge 1.9+ clients as version branches: none fails on the
     * real 1.9+ trace, nor on the hands of the legit traces replayed as clients that skip idle ticks and that do not.
     */
    @Test
    void sprintResetsHitSelectionAndBlocksPass() throws IOException {
        handsPass("/via/reach-via-foxtrotplayer.actrace", VIA_TRACE_PROTOCOL, false);
        for (String trace : LEGIT) {
            handsPass("/corpus/" + trace, Protocols.V1_21, false);
            handsPass("/corpus/" + trace, Protocols.V1_21_2, true);
        }
    }

    private static void handsPass(String resource, int protocol, boolean tickEnd) throws IOException {
        List<String> failed = new ArrayList<>();
        InputStream raw = ViaTraceTest.class.getResourceAsStream(resource);
        assertNotNull(raw);
        try (InputStream in = new BufferedInputStream(raw)) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.clientVersion(0L, protocol);
            if (tickEnd) {
                ctx.clientTickEnd(0L);
            }
            ctx.serverViaAttackSpeed(0L, 20.0F);
            WTapChecks wtap = new WTapChecks(CheckConfig::defaults, v -> failed.add(v.check.id() + " " + v.detail));
            HitSelectChecks select = new HitSelectChecks(CheckConfig::defaults,
                    v -> failed.add(v.check.id() + " " + v.detail));
            BlockHitChecks block = new BlockHitChecks(CheckConfig::defaults,
                    v -> failed.add(v.check.id() + " " + v.detail));
            ctx.addListeners(wtap);
            ctx.addListeners(select);
            ctx.addListeners(block);
            reader.replay(ctx);
            System.out.printf("via hands %s as %s%s: WTapA %d resets (%d to skipped ticks), WTapD/E %d (best %d, run %d);"
                            + " HitSelectA %d samples (%d left out, best %d), B %d; failures %s%n", resource,
                    Protocols.name(protocol), tickEnd ? " tick end" : "", wtap.judged(), wtap.gapExcused(),
                    wtap.lockJudged(), wtap.bestLocked(), wtap.bestDelayRun(), select.samples(),
                    select.inexactSamples(), select.bestOnTime(), select.engagements(), failed);
        }
        assertTrue(failed.isEmpty(), resource + " as " + Protocols.name(protocol) + " " + failed);
    }

    /**
     * PredictionA judges 1.9+ clients by their release's movement code (CheckService.attach): the real
     * 1.21.9+ trace's ticks are predicted and judged. It is no
     * zero-failure proof for PredictionA: recorded without its blocks (its 5 failures touch walls that are missing; the
     * floor is inferred, as for the 1.8 traces whose failures PredictionTraceTest does not count) and from a cheat
     * that sends its own sprint packets around its hits; the legit proof is ModernMovementTest.
     */
    @Test
    void viaTraceMovesAsItsRelease() throws IOException {
        List<String> details = new ArrayList<>();
        Map<CheckType, Integer> failed = new EnumMap<>(CheckType.class);
        PredictionChecks prediction = new PredictionChecks(CheckConfig::defaults, v -> {
            failed.merge(v.check, 1, Integer::sum);
            if (details.size() < 12 || v.check == CheckType.CRITICALS_E) {
                details.add(v.check.id() + " " + v.detail);
            }
        });
        TraceWorld world = new TraceWorld();
        InputStream raw = ViaTraceTest.class.getResourceAsStream("/via/reach-via-foxtrotplayer.actrace");
        assertNotNull(raw);
        try (InputStream in = new BufferedInputStream(raw)) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.clientVersion(0L, VIA_TRACE_PROTOCOL);
            ctx.addTickListener((p, nanos) -> {
                if (p.self().hasPosition() && p.self().positionExact()) {
                    world.position(p.self().x(), p.self().y(), p.self().z(), p.self().onGround());
                }
            });
            ctx.addTickListener(prediction);
            ctx.addMotionListener(prediction);
            ctx.addItemUseListener(prediction);
            ctx.addAttackListener(prediction);
            ctx.addFlagListener(prediction);
            ctx.addHealthListener(prediction);
            ctx.addTickListener((p, nanos) -> prediction.drain(world));
            reader.replay(new ConnectionEventsTee(ctx, new NoOpConnectionEvents() {
                @Override
                public void traceBlock(long nanos, int x, int y, int z, int state) {
                    world.block(x, y, z, state);
                }

                @Override
                public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
                    world.chunk(kind, chunkX, chunkZ, ctx.latency().sentSequence());
                }
            }));
        }
        System.out.printf("via reach-via-foxtrotplayer (1.21.9) %s: PredictionA judged %d strict %d failed %d,"
                        + " max-pass %.2e; idle runs %d; failures %s%n",
                world.recorded() ? "blocks" : "infer", prediction.judged(), prediction.strict(),
                prediction.failures(), prediction.maxPassed(),
                prediction.ghostTicks(), failed);
        for (String d : details) {
            System.out.println("  " + d);
        }
        assertTrue(prediction.judged() > 300, "1.9+ ticks are judged");
        assertTrue(prediction.strict() > 150, "1.9+ ticks are judged strictly");
        long stops = prediction.broken(InputRule.STOP);
        assertTrue(prediction.failures() - stops <= 5, "PredictionA failures " + prediction.failures() + ", stops " + stops);
        assertTrue(stops >= 6, "PredictionA on the cheat's own sprint stops");
        for (InputRule rule : InputRule.values()) {
            assertTrue(rule == InputRule.STOP || prediction.broken(rule) == 0, rule + " on the 1.9+ trace");
        }
        for (CheckType t : CheckType.values()) {
            // The stops (12): the client stops its sprint a tick after a start of its own around its hits, with the forward key
            // down. 6 of them come 9+ ticks after the last packet that could have turned the server's flag off; the
            // others an echo might explain, which this trace, older than echo reports, cannot tell.
            if (PredictionChecks.judges(t) && t != CheckType.PREDICTION_A) {
                // The other checks of PredictionChecks that judge 1.9+ (GroundSpoof, ...).
                assertEquals(0, failed.getOrDefault(t, 0).intValue(), t.id() + " on the 1.9+ trace");
            }
        }
    }

    /**
     * The aim checks of KillAuraChecks judge 1.9+ clients as version branches: on the real 1.9+ trace (1.21.9+, idle
     * ticks skipped) no aim check fails more often than with the trace replayed as a 1.8.9 client. KillAura
     * A, B and I have their own 1.9+ rules (above), E and J are not judged for 1.9+.
     */
    @Test
    void viaTraceFailsTheAimChecksNoMoreThanAsOneEight() throws IOException {
        Map<CheckType, Integer> modern = aimFailures(VIA_TRACE_PROTOCOL);
        Map<CheckType, Integer> legacy = aimFailures(Protocols.V1_8);
        System.out.printf("via reach-via-foxtrotplayer aim failures: as 1.21.9 %s, as 1.8.9 %s%n", modern, legacy);
        for (Map.Entry<CheckType, Integer> e : modern.entrySet()) {
            assertTrue(e.getValue() <= legacy.getOrDefault(e.getKey(), 0), e.getKey().id() + " " + modern + " vs "
                    + legacy);
        }
    }

    private static Map<CheckType, Integer> aimFailures(int protocol) throws IOException {
        Map<CheckType, Integer> failed = new EnumMap<>(CheckType.class);
        InputStream raw = ViaTraceTest.class.getResourceAsStream("/via/reach-via-foxtrotplayer.actrace");
        assertNotNull(raw);
        try (InputStream in = new BufferedInputStream(raw)) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            if (protocol != Protocols.V1_8) {
                ctx.clientVersion(0L, protocol);
            }
            ctx.addListeners(new KillAuraChecks(CheckConfig::defaults, v -> {
                if (v.check.family().equals("Aim") || v.check == CheckType.KILLAURA_D || v.check == CheckType.KILLAURA_F
                        || v.check == CheckType.KILLAURA_G || v.check == CheckType.KILLAURA_M
                        || v.check == CheckType.KILLAURA_N) {
                    failed.merge(v.check, 1, Integer::sum);
                }
            }));
            reader.replay(ctx);
        }
        return failed;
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
            CombatChecks checks = new CombatChecks(CheckConfig::defaults, v -> { });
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

    /**
     * How much further from the target the skipped-tick model may be than the exact one: positions this close share a
     * ball, which also holds points neither client is at, and the exact model merges others than the one with more
     * positions does (measured: one attack of 1,773, by 5E-6 blocks; none with merging off).
     */
    private static final double MERGED = TrackedPlayer.MERGE_DISTANCE;
    /** A tick more or less has worn off then: every update leaves two thirds of what it changed. */
    private static final int ANSWER_TICKS = 40;

    /** Each judged attack's ray distance (infinite on a miss), nearest point distance and required expansion. */
    private static final class Geometry implements AttackListener {
        double[] ray = new double[1024];
        double[] point = new double[1024];
        double[] expansion = new double[1024];
        /** Up to {@link #ANSWER_TICKS} after a teleport answer. */
        boolean[] answered = new boolean[1024];
        private long answers;
        private long answersUntil = Long.MIN_VALUE;
        final AttackResult copy = new AttackResult();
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
                answered = Arrays.copyOf(answered, size * 2);
            }
            long tick = player.self().tick();
            if (player.teleportAnswers() != answers) {
                answers = player.teleportAnswers();
                answersUntil = tick + ANSWER_TICKS;
            }
            answered[size] = tick <= answersUntil;
            // The swimming eye is only asked for when the others do not explain the hit, so without it.
            copy.copyFrom(attack);
            copy.standUp(SwimPose.OWN);
            ray[size] = copy.minRayDistance;
            point[size] = copy.minPointDistance;
            expansion[size] = copy.requiredExpansion;
            size++;
        }
    }
}
