package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import net.minecraft.server.DispenserRegistry;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * A legit client end to end: vanilla 1.8.8's movement ({@link VanillaPlayer}) plays every oracle scenario and sends
 * what the 1.8.9 client sends ({@code EntityPlayerSP.onUpdateWalkingPlayer}: sprint and sneak actions, then the
 * flying packet, the position only after a move over 0.03 or every 20 ticks), into a {@link PlayerContext} with
 * PredictionA (and its relatives) and the Timer checks, which judge against the same blocks. Nothing may flag. Where
 * {@link PhysicsOracleTest} proves the physics, this proves what the predictor adds around it (keys, sprint, the
 * omitted positions, effects) on every surface, with a client that is not the model.
 *
 * <p>No latency: the server's join, attributes and one transaction are answered before the first tick. Items are never
 * used (the server would have to know the held item).
 */
class VanillaClientTest {

    static final int SEEDS = Integer.getInteger("oracle.seeds", 12);
    static final int TICKS = Integer.getInteger("oracle.ticks", 600);
    static final String ONLY = System.getProperty("oracle.only", "");
    /** {@code PredictionChecks.LOOKAHEAD}: ticks sent after the scenario's so that its last ones are judged too. */
    static final int FLUSH = 3;
    /** With {@code -Doracle.debug=true} a flag lists the last ticks: keys, vanilla's state, what was sent. */
    static final boolean DEBUG = Boolean.getBoolean("oracle.debug");
    static final long TICK = 50_000_000L;
    static final int SELF = 1;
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
        DispenserRegistry.c();
    }

    /** The predictor's view of the scenario's blocks: all known, no entities. */
    static final class World implements PredictionWorld {
        final PhysicsOracleTest.States states;
        final int depthStrider;

        World(PhysicsOracleTest.States states, int depthStrider) {
            this.states = states;
            this.depthStrider = depthStrider;
        }

        @Override
        public int state(int x, int y, int z) {
            return states.state(x, y, z);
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

        @Override
        public int depthStrider() {
            return depthStrider;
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
        return Scenario.all().stream()
                .filter(s -> ONLY.isEmpty() || s.name.equals(ONLY))
                .map(s -> DynamicTest.dynamicTest(s.name, () -> {
                    Result r = new Result(s.name);
                    for (int seed = 0; seed < SEEDS; seed++) {
                        run(s, seed, r, 1.0D);
                    }
                    RESULTS.add(r);
                    if (!r.flags.isEmpty() || r.failures > 0) {
                        fail(s.name + " flagged " + r.flags + " (PredictionA failures " + r.failures + " of "
                                + r.judged + " judged): " + r.details);
                    }
                    if (s.flying && (r.toggles == 0 || r.landings == 0)) {
                        fail(s.name + ": the client never changed its flight itself (" + r.toggles + " double taps, "
                                + r.landings + " landings)");
                    }
                    // Nothing judged would pass the above too: the least judged scenario (cobwebs) judges 58 %.
                    if (r.judged * 2 < r.ticks) {
                        fail(s.name + ": only " + r.judged + " of " + r.ticks + " ticks judged");
                    }
                }));
    }

    /**
     * The harness can fail: the same client 3% faster (its horizontal motion x 1.03 before each tick, a small Speed)
     * is flagged by PredictionA on the ground, on ice, in water and on a ladder.
     */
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
                        fail(n + ": a 3% faster client was not flagged (" + r.failures + " failures of " + r.judged
                                + " judged, flags " + r.flags + ")");
                    }
                }));
    }

    static void run(Scenario s, int seed, Result result, double boost) {
        Random r = new Random(s.name.hashCode() * 31L + seed);
        VanillaWorld vw = new VanillaWorld();
        PhysicsOracleTest.States states = new PhysicsOracleTest.States();
        VanillaPlayer v = PhysicsOracleTest.setUp(s, r, vw, states);
        v.clientFlight = true;
        Scenario.Keys keys = s.new Keys(r);
        World world = new World(states, s.depthStrider);

        CheckConfig cfg = CheckConfig.defaults();
        int[] tick = new int[1];
        StringBuilder recent = new StringBuilder();
        ViolationSink sink = viol -> {
            result.flags.merge(viol.check, 1, Integer::sum);
            if (result.details.size() < 6) {
                result.details.add("seed " + seed + " tick " + tick[0] + " " + viol.check + " " + viol.detail
                        + (DEBUG ? "\n" + recent : ""));
            }
        };
        PredictionChecks prediction = new PredictionChecks(() -> cfg, sink);
        PlayerContext ctx = new PlayerContext(new UUID(1L, seed), "oracle");
        ctx.addTickListener(new TimerChecks(() -> cfg, sink));
        ctx.addTickListener(prediction);
        ctx.addMotionListener(prediction);
        ctx.addItemUseListener(prediction);
        ctx.addFlagListener(prediction);
        ctx.addHealthListener(prediction);
        ctx.addTickListener((p, nanos) -> prediction.drain(world));

        long nanos = 1_000_000_000L;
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
        // The join's teleport, answered at once (NetHandlerPlayClient.handlePlayerPosLook: C06, on-ground false).
        ctx.serverPlayerPosLook(nanos, v.locX, v.locY, v.locZ, 0.0F, 0.0F, 0);
        ctx.serverTransaction(nanos, 0, (short) -1, false);
        nanos += TICK / 2;
        ctx.clientTransaction(nanos, 0, (short) -1, true);
        ctx.clientFlying(nanos, true, v.locX, v.locY, v.locZ, true, 0.0F, 0.0F, false);

        // EntityPlayerSP's last reported state (fields default to 0).
        double lastX = 0.0D;
        double lastY = 0.0D;
        double lastZ = 0.0D;
        float lastYaw = 0.0F;
        float lastPitch = 0.0F;
        int positionTicks = 0;
        boolean sentSprint = false;
        boolean sentSneak = false;
        int grounded = 0;
        // FLUSH more ticks after the scenario's: PredictionA judges a tick once LOOKAHEAD (3) later ones are queued.
        for (int t = 0; t < TICKS + FLUSH; t++) {
            Scenario.Input in = keys.next(v.locX, v.locZ);
            boolean jump = in.jump;
            grounded = s.flying && !v.abilities.isFlying ? grounded + 1 : 0;
            if (grounded >= 5 && grounded <= 8) {
                // Landed, a flying player takes off again: a double tap of the jump key (release, press, release,
                // press within EntityPlayerSP's 7 ticks).
                jump = grounded == 6 || grounded == 8;
            }
            v.yaw = in.yaw;
            v.forwardKey = in.forward;
            v.strafeKey = in.strafe;
            v.jumpKey = jump;
            v.sneakKey = in.sneak;
            v.usingItem = false;
            v.sprintKey = in.sprint;
            v.motX *= boost;
            v.motZ *= boost;
            v.tick();
            nanos += TICK;
            // EntityPlayerSP.sendPlayerAbilities, from onLivingUpdate: before onUpdateWalkingPlayer's packets.
            if (v.toggled) {
                ctx.clientAbilities(nanos, ABILITY_ALLOW | (v.toggledTo ? ABILITY_FLYING : 0));
                result.toggles++;
            }
            if (v.landedFlying) {
                ctx.clientAbilities(nanos, ABILITY_ALLOW);
                result.landings++;
            }
            // EntityPlayerSP.onUpdateWalkingPlayer.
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
            double y = v.getBoundingBox().b;
            double dx = v.locX - lastX;
            double dy = y - lastY;
            double dz = v.locZ - lastZ;
            double dYaw = (double) (v.yaw - lastYaw);
            double dPitch = (double) (v.pitch - lastPitch);
            boolean moved = dx * dx + dy * dy + dz * dz > 9.0E-4D || positionTicks >= 20;
            boolean rotated = dYaw != 0.0D || dPitch != 0.0D;
            tick[0] = t;
            if (DEBUG) {
                if (recent.length() > 4000) {
                    recent.delete(0, recent.indexOf("\n", 2000) + 1);
                }
                recent.append(String.format(Locale.ROOT, "  t%d %s | sprint %b sneak %b ladder %b | %s%s%n", t, in,
                        sprint, sneak, v.k_(), PhysicsOracleTest.state(v), moved ? " SENT" : ""));
            }
            ctx.clientFlying(nanos, moved, v.locX, y, v.locZ, rotated, v.yaw, v.pitch, v.onGround);
            positionTicks++;
            if (moved) {
                lastX = v.locX;
                lastY = y;
                lastZ = v.locZ;
                positionTicks = 0;
            }
            if (rotated) {
                lastYaw = v.yaw;
                lastPitch = v.pitch;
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
        Map<String, Result> byName = new LinkedHashMap<>();
        for (Scenario s : Scenario.all()) {
            for (Result r : RESULTS) {
                if (r.name.equals(s.name)) {
                    byName.put(s.name, r);
                }
            }
        }
        StringBuilder md = new StringBuilder();
        md.append("\n# Vanilla client through PredictionA\n\n")
                .append(String.format(Locale.ROOT, "Vanilla 1.8.8 movement sent as a 1.8.9 client, %d seeds x %d "
                        + "ticks per scenario, default config.%n%n", SEEDS, TICKS))
                .append("| Scenario | Ticks | Judged | Strict | PredictionA failures | Largest passed offset | Flags |\n")
                .append("|---|---:|---:|---:|---:|---:|---|\n");
        for (Result r : byName.values()) {
            md.append(String.format(Locale.ROOT, "| %s | %d | %d | %d | %d | %.3g | %s |%n", r.name, r.ticks,
                    r.judged, r.strict, r.failures, r.maxOffset, r.flags.isEmpty() ? "none" : r.flags));
        }
        for (Result r : byName.values()) {
            if (r.toggles + r.landings > 0) {
                md.append(String.format(Locale.ROOT, "%n%s: the client's own C13, %d double taps and %d landings.%n",
                        r.name, r.toggles, r.landings));
            }
        }
        if (!BOOSTED.isEmpty()) {
            md.append("\nThe same client 3% faster (2 seeds):\n\n")
                    .append("| Scenario | Judged | PredictionA failures | Flags |\n|---|---:|---:|---|\n");
            for (Result r : BOOSTED) {
                md.append(String.format(Locale.ROOT, "| %s | %d | %d | %s |%n", r.name, r.judged, r.failures,
                        r.flags));
            }
        }
        for (Result r : byName.values()) {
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
            Path f = Paths.get(out).resolveSibling("vanilla-client-report.md");
            Files.createDirectories(f.getParent());
            Files.write(f, md.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
}
