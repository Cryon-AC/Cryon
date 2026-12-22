package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.version.Protocols;
import net.minecraft.init.Bootstrap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * A legit 1.7.10 client end to end: vanilla 1.7.10's movement ({@link VanillaPlayer17}) plays every 1.7 oracle
 * scenario and sends what {@code EntityClientPlayerMP.sendMotionUpdates} sends (sprint and sneak actions, then the
 * flying packet with the feet, the position only after a move over 0.03 or every 20 ticks), as ViaRewind passes it
 * on, into a {@link PlayerContext} of protocol 5 with PredictionA (and its relatives) and the Timer checks, which
 * judge against the server's 1.8 blocks (mapped by {@code LegacyBlocks}). Nothing may flag, and at least half the
 * ticks must be judged. The same client 3% faster must be flagged.
 *
 * <p>No latency: the server's join, attributes and one transaction are answered before the first tick. Items are never
 * used. The join's teleport is the eye ViaRewind sends ({@code y + 1.62F}); the client's feet are where 1.7.10 puts
 * them from it.
 */
class VanillaClient17Test {

    static final int SEEDS = Integer.getInteger("oracle.seeds", 12);
    /** {@code -Doracle.seed=n}: the first seed. */
    static final int FIRST = Integer.getInteger("oracle.seed", 0);
    static final int TICKS = Integer.getInteger("oracle.ticks", 600);
    static final String ONLY = System.getProperty("oracle.only", "");
    /** {@code PredictionChecks.LOOKAHEAD}: ticks sent after the scenario's so that its last ones are judged too. */
    static final int FLUSH = 3;
    static final boolean DEBUG = Boolean.getBoolean("oracle.debug");
    static final long TICK = 50_000_000L;
    static final int SELF = 1;
    /** The Speed and Slowness attribute modifiers' UUIDs ({@code Potion}). */
    static final long SPEED_MOST = 0x91AEAA56376B4498L;
    static final long SPEED_LEAST = 0x935B2F7F68070635L;
    static final long SLOW_MOST = 0x7107DE5E7CE84030L;
    static final long SLOW_LEAST = 0x940E514C1F160890L;
    static final int ABILITY_FLYING = 2;
    static final int ABILITY_ALLOW = 4;

    private static final List<Result> RESULTS = Collections.synchronizedList(new ArrayList<>());
    private static final List<Result> BOOSTED = Collections.synchronizedList(new ArrayList<>());

    @BeforeAll
    static void bootstrap() {
        Bootstrap.func_151354_b();
    }

    /** The predictor's view: the server's 1.8 blocks, all known, no entities. */
    static final class World implements PredictionWorld {
        final PhysicsOracle17Test.States states;

        World(PhysicsOracle17Test.States states) {
            this.states = states;
        }

        @Override
        public int state(int x, int y, int z) {
            Integer s = states.server.get(PhysicsOracle17Test.States.key(x, y, z));
            return s == null ? 0 : s;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public boolean knockbackItem() {
            return false;
        }
    }

    static final class Result {
        final String name;
        long ticks;
        long judged;
        long strict;
        long failures;
        long toggles;
        long landings;
        double maxOffset;
        final Map<CheckType, Integer> flags = new EnumMap<>(CheckType.class);
        final List<String> details = new ArrayList<>();

        Result(String name) {
            this.name = name;
        }
    }

    @TestFactory
    Stream<DynamicTest> legitVanillaClientFlagsNothing() {
        return PhysicsOracle17Test.scenarios17().map(s -> DynamicTest.dynamicTest(s.name, () -> {
            Result r = new Result(s.name);
            for (int seed = FIRST; seed < SEEDS; seed++) {
                run(s, seed, r, 1.0D);
            }
            RESULTS.add(r);
            if (!r.flags.isEmpty() || r.failures > 0) {
                fail(s.name + " flagged " + r.flags + " (PredictionA failures " + r.failures + " of " + r.judged
                        + " judged): " + r.details);
            }
            if (s.flying && (r.toggles == 0 || r.landings == 0)) {
                fail(s.name + ": the client never changed its flight itself (" + r.toggles + " double taps, "
                        + r.landings + " landings)");
            }
            if (r.judged * 2 < r.ticks) {
                fail(s.name + ": only " + r.judged + " of " + r.ticks + " ticks judged");
            }
        }));
    }

    @TestFactory
    Stream<DynamicTest> boostedClientIsFlagged() {
        return Stream.of("stone", "ice", "water", "ladder-shaft")
                .filter(n -> ONLY.isEmpty() || n.equals(ONLY))
                .map(n -> DynamicTest.dynamicTest(n, () -> {
                    Scenario s = Scenario.all().stream().filter(x -> x.name.equals(n)).findFirst()
                            .orElseThrow(IllegalStateException::new);
                    Result r = new Result(n + " (boosted)");
                    for (int seed = 0; seed < 2; seed++) {
                        run(s, seed, r, 1.03D);
                    }
                    BOOSTED.add(r);
                    if (r.flags.getOrDefault(CheckType.PREDICTION_A, 0) == 0) {
                        fail(n + ": a 3% faster 1.7 client was not flagged (" + r.failures + " failures of "
                                + r.judged + " judged, flags " + r.flags + ")");
                    }
                }));
    }

    static void run(Scenario s, int seed, Result result, double boost) {
        Random r = new Random(s.name.hashCode() * 31L + seed);
        VanillaWorld17 vw = new VanillaWorld17();
        PhysicsOracle17Test.States states = new PhysicsOracle17Test.States();
        VanillaPlayer17 v = PhysicsOracle17Test.setUp(s, r, vw, states);
        v.clientFlight = true;
        Scenario.Keys keys = s.new Keys(r);
        World world = new World(states);
        int[] tick = new int[1];
        StringBuilder recent = new StringBuilder();

        long nanos = 1_000_000_000L;
        CheckConfig cfg = CheckConfig.defaults();
        ViolationSink sink = viol -> {
            result.flags.merge(viol.check, 1, Integer::sum);
            if (result.details.size() < 6) {
                result.details.add("seed " + seed + " tick " + tick[0] + " " + viol.check + " " + viol.detail
                        + (DEBUG ? "\n" + recent : ""));
            }
        };
        PredictionChecks prediction = new PredictionChecks(() -> cfg, sink);
        PlayerContext ctx = new PlayerContext(new UUID(1L, seed), "oracle");
        ctx.clientVersion(nanos, Protocols.V1_7_6);
        ctx.addTickListener(new TimerChecks(() -> cfg, sink));
        ctx.addTickListener(prediction);
        ctx.addMotionListener(prediction);
        ctx.addItemUseListener(prediction);
        ctx.addFlagListener(prediction);
        ctx.addHealthListener(prediction);
        ctx.addTickListener((p, n) -> prediction.drain(world));

        ctx.serverJoinGame(nanos, SELF);
        ctx.serverGameMode(nanos, ConnectionEvents.GAME_MODE_SURVIVAL);
        ctx.serverHealth(nanos, 20.0F, 20);
        ctx.serverAbilities(nanos, s.flying ? ABILITY_ALLOW | ABILITY_FLYING : 0, 0.05F, 0.1F);
        int n = (s.speed >= 0 ? 1 : 0) + (s.slowness >= 0 ? 1 : 0);
        long[] most = new long[n];
        long[] least = new long[n];
        double[] amounts = new double[n];
        int[] ops = new int[n];
        int k = 0;
        if (s.speed >= 0) {
            most[k] = SPEED_MOST;
            least[k] = SPEED_LEAST;
            amounts[k] = 0.20000000298023224D * (s.speed + 1);
            ops[k++] = 2;
        }
        if (s.slowness >= 0) {
            most[k] = SLOW_MOST;
            least[k] = SLOW_LEAST;
            amounts[k] = -0.15000000596046448D * (s.slowness + 1);
            ops[k] = 2;
        }
        ctx.serverMovementSpeed(nanos, 0.10000000149011612D, most, least, amounts, ops);
        if (s.jumpBoost >= 0) {
            ctx.serverEntityEffect(nanos, SELF, 8, s.jumpBoost);
        }
        // The join's teleport: ViaRewind sends the eye (y + 1.62F), the client answers with its C06 (feet = minY).
        ctx.serverPlayerPosLook(nanos, s.startX, s.startY, s.startZ, 0.0F, 0.0F, 0);
        v.teleport(s.startX, s.startY + (double) 1.62F, s.startZ);
        ctx.serverTransaction(nanos, 0, (short) -1, false);
        nanos += TICK / 2;
        ctx.clientTransaction(nanos, 0, (short) -1, true);
        ctx.clientFlying(nanos, true, v.posX, v.feet(), v.posZ, true, 0.0F, 0.0F, false);
        nanos += TICK / 2;

        // EntityClientPlayerMP's last reported state (the teleport's answer does not set it).
        double lastX = 0.0D;
        double lastY = 0.0D;
        double lastZ = 0.0D;
        float lastYaw = 0.0F;
        float lastPitch = 0.0F;
        int positionTicks = 0;
        boolean sentSprint = false;
        boolean sentSneak = false;
        int grounded = 0;
        for (int t = 0; t < TICKS + FLUSH; t++) {
            Scenario.Input in = keys.next(v.posX, v.posZ);
            boolean jump = in.jump;
            grounded = s.flying && !v.capabilities.isFlying ? grounded + 1 : 0;
            if (grounded >= 5 && grounded <= 8) {
                jump = grounded == 6 || grounded == 8;
            }
            v.rotationYaw = in.yaw;
            v.forwardKey = in.forward;
            v.strafeKey = in.strafe;
            v.jumpKey = jump;
            v.sneakKey = in.sneak;
            v.usingItem = false;
            v.sprintKey = in.sprint;
            v.motionX *= boost;
            v.motionZ *= boost;
            v.tick();
            nanos += TICK;
            if (v.toggled) {
                ctx.clientAbilities(nanos, ABILITY_ALLOW | (v.toggledTo ? ABILITY_FLYING : 0));
                result.toggles++;
            }
            if (v.landedFlying) {
                ctx.clientAbilities(nanos, ABILITY_ALLOW);
                result.landings++;
            }
            boolean sprint = v.isSprinting();
            if (sprint != sentSprint) {
                ctx.clientEntityAction(nanos, sprint ? ConnectionEvents.ACTION_START_SPRINTING
                        : ConnectionEvents.ACTION_STOP_SPRINTING);
                sentSprint = sprint;
            }
            boolean sneak = v.isSneaking();
            if (sneak != sentSneak) {
                ctx.clientEntityAction(nanos, sneak ? ConnectionEvents.ACTION_START_SNEAKING
                        : ConnectionEvents.ACTION_STOP_SNEAKING);
                sentSneak = sneak;
            }
            double y = v.feet();
            double dx = v.posX - lastX;
            double dy = y - lastY;
            double dz = v.posZ - lastZ;
            double dYaw = (double) (v.rotationYaw - lastYaw);
            double dPitch = (double) (v.rotationPitch - lastPitch);
            boolean moved = dx * dx + dy * dy + dz * dz > 9.0E-4D || positionTicks >= 20;
            boolean rotated = dYaw != 0.0D || dPitch != 0.0D;
            tick[0] = t;
            if (DEBUG) {
                if (recent.length() > 4000) {
                    recent.delete(0, recent.indexOf("\n", 2000) + 1);
                }
                recent.append(String.format(Locale.ROOT, "  t%d %s | sprint %b sneak %b | %s%s%n", t, in, sprint,
                        sneak, PhysicsOracle17Test.state(v), moved ? " SENT" : ""));
            }
            ctx.clientFlying(nanos, moved, v.posX, y, v.posZ, rotated, v.rotationYaw, v.rotationPitch, v.onGround);
            positionTicks++;
            if (moved) {
                lastX = v.posX;
                lastY = y;
                lastZ = v.posZ;
                positionTicks = 0;
            }
            if (rotated) {
                lastYaw = v.rotationYaw;
                lastPitch = v.rotationPitch;
            }
            if (t < TICKS) {
                result.ticks++;
            }
        }
        result.judged += prediction.judged();
        result.strict += prediction.strict();
        result.failures += prediction.failures();
        result.maxOffset = Math.max(result.maxOffset, prediction.maxPassed());
    }

    @AfterAll
    static void report() throws IOException {
        StringBuilder md = new StringBuilder();
        md.append("\n# Vanilla 1.7.10 client through PredictionA\n\n")
                .append(String.format(Locale.ROOT, "Vanilla 1.7.10 movement sent as a 1.7.10 client through "
                        + "ViaRewind, %d seeds x %d ticks per scenario, default config.%n%n", SEEDS, TICKS))
                .append("| Scenario | Ticks | Judged | Strict | PredictionA failures | Largest passed offset | Flags |\n")
                .append("|---|---:|---:|---:|---:|---:|---|\n");
        List<Result> sorted = new ArrayList<>();
        for (Scenario s : Scenario.all()) {
            for (Result r : RESULTS) {
                if (r.name.equals(s.name)) {
                    sorted.add(r);
                }
            }
        }
        for (Result r : sorted) {
            md.append(String.format(Locale.ROOT, "| %s | %d | %d | %d | %d | %.3g | %s |%n", r.name, r.ticks,
                    r.judged, r.strict, r.failures, r.maxOffset, r.flags.isEmpty() ? "none" : r.flags));
        }
        if (!BOOSTED.isEmpty()) {
            md.append("\nThe same client 3% faster (2 seeds):\n\n")
                    .append("| Scenario | Judged | PredictionA failures | Flags |\n|---|---:|---:|---|\n");
            for (Result r : BOOSTED) {
                md.append(String.format(Locale.ROOT, "| %s | %d | %d | %s |%n", r.name, r.judged, r.failures,
                        r.flags));
            }
        }
        for (Result r : sorted) {
            if (!r.details.isEmpty()) {
                md.append("\n## ").append(r.name).append("\n\n");
                for (String d : r.details) {
                    md.append("- ").append(d).append('\n');
                }
            }
        }
        System.out.println(md);
        String out = System.getProperty("oracle.report");
        if (out != null) {
            Path f = Paths.get(out).resolveSibling("vanilla-client-1.7-report.md");
            Files.createDirectories(f.getParent());
            Files.write(f, md.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
}
