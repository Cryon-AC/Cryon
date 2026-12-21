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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.LongConsumer;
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
    static final long SPRINT_MOST = VanillaPlayer.SPRINT_ID.getMostSignificantBits();
    static final long SPRINT_LEAST = VanillaPlayer.SPRINT_ID.getLeastSignificantBits();
    static final int ABILITY_FLYING = 2;
    static final int ABILITY_ALLOW = 4;

    private static final List<Result> RESULTS = Collections.synchronizedList(new ArrayList<>());
    private static final List<Result> BOOSTED = Collections.synchronizedList(new ArrayList<>());
    private static final List<Result> ECHOES = Collections.synchronizedList(new ArrayList<>());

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
        /** Ticks the client moved with the sprint modifier and its sprint flag off (a server echo cleared it). */
        long kept;
        double maxOffset;
        final Map<CheckType, Integer> flags = new EnumMap<>(CheckType.class);
        final List<String> details = new ArrayList<>();

        Result(String name) {
            this.name = name;
        }
    }

    /**
     * PredictionA (and its relatives) and the Timer checks on one connection, joined as the server joins a player: the
     * join's packets, attributes and teleport, one transaction, answered with the teleport's C06 half a tick later.
     */
    static final class Judge {
        final int[] tick = new int[1];
        final StringBuilder recent = new StringBuilder();
        final PredictionChecks prediction;
        final PlayerContext ctx;

        Judge(Scenario s, int seed, Result result, VanillaPlayer v, World world, long nanos) {
            CheckConfig cfg = CheckConfig.defaults();
            ViolationSink sink = viol -> {
                result.flags.merge(viol.check, 1, Integer::sum);
                if (result.details.size() < 6) {
                    result.details.add("seed " + seed + " tick " + tick[0] + " " + viol.check + " " + viol.detail
                            + (DEBUG ? "\n" + recent : ""));
                }
            };
            prediction = new PredictionChecks(() -> cfg, sink);
            ctx = new PlayerContext(new UUID(1L, seed), "oracle");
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
            // The join's teleport, answered at once (NetHandlerPlayClient.handlePlayerPosLook: C06, on-ground false).
            ctx.serverPlayerPosLook(nanos, v.locX, v.locY, v.locZ, 0.0F, 0.0F, 0);
            ctx.serverTransaction(nanos, 0, (short) -1, false);
            nanos += TICK / 2;
            ctx.clientTransaction(nanos, 0, (short) -1, true);
            ctx.clientFlying(nanos, true, v.locX, v.locY, v.locZ, true, 0.0F, 0.0F, false);
        }

        void count(Result result) {
            result.judged += prediction.judged();
            result.strict += prediction.strict();
            result.failures += prediction.failures();
            result.maxOffset = Math.max(result.maxOffset, prediction.maxPassed());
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

    /**
     * The client behind a server that answers as 1.8.8 does, 1-2 ticks away each way: a transaction every tick (the
     * anti-cheat's), the own flag byte ({@code S1C}) whenever it changed and the movement speed ({@code S20}) whenever
     * the server's sprint changed ({@code EntityTrackerEntry}: metadata, then attributes), each processed by the client
     * before its next tick. The client taps a bow (C08, C07 on release) and holds the sprint key, back 0-2 ticks after a
     * release: a release echoed after the client's new START (sprint bit off, no S20 since the server's sprint did not
     * change) clears the client's sprint flag without setSprinting, so it keeps the sprint modifier, and a tap in that
     * tick sends a stop and moves at sprint speed. Nothing may flag, and the client must have moved that way.
     */
    @TestFactory
    Stream<DynamicTest> serverEchoesFlagNothing() {
        return Stream.of("stone", "ice", "terrain")
                .filter(n -> ONLY.isEmpty() || n.equals(ONLY))
                .map(n -> DynamicTest.dynamicTest(n, () -> {
                    Result r = new Result(n + " (server echoes, bow taps)");
                    for (int seed = 0; seed < SEEDS; seed++) {
                        runWithServer(scenario(n), seed, r);
                    }
                    ECHOES.add(r);
                    if (!r.flags.isEmpty() || r.failures > 0) {
                        fail(n + " flagged " + r.flags + " (PredictionA failures " + r.failures + " of "
                                + r.judged + " judged): " + r.details);
                    }
                    if (r.kept == 0) {
                        fail(n + ": no echo left the client the sprint modifier with its sprint flag off");
                    }
                    if (r.judged * 2 < r.ticks) {
                        fail(n + ": only " + r.judged + " of " + r.ticks + " ticks judged");
                    }
                }));
    }

    static Scenario scenario(String name) {
        return Scenario.all().stream().filter(x -> x.name.equals(name)).findFirst()
                .orElseThrow(IllegalStateException::new);
    }

    /** Client-bound packets of {@link #runWithServer}: {@code {kind, value}}. */
    private static final int S32 = 0;
    private static final int S1C = 1;
    private static final int S20 = 2;
    private static final int BOW = 261;

    /** The server's player in {@link #runWithServer}: its flags and what it last sent. */
    static final class Server {
        boolean sprint;
        boolean sneak;
        boolean using;
        int echoed;
        boolean speedSprint;
        short nextId = -2;

        int flags() {
            return (sneak ? 2 : 0) | (sprint ? 8 : 0) | (using ? 16 : 0);
        }
    }

    static void runWithServer(Scenario s, int seed, Result result) {
        Random r = new Random(s.name.hashCode() * 31L + seed + 7919L);
        VanillaWorld vw = new VanillaWorld();
        PhysicsOracleTest.States states = new PhysicsOracleTest.States();
        VanillaPlayer v = PhysicsOracleTest.setUp(s, r, vw, states);
        Scenario.Keys keys = s.new Keys(r);
        World world = new World(states, s.depthStrider);
        int up = 1 + r.nextInt(2);
        int down = 1 + r.nextInt(2);

        long start = 1_000_000_000L;
        Judge judge = new Judge(s, seed, result, v, world, start);
        PlayerContext ctx = judge.ctx;
        start += TICK / 2;
        Server srv = new Server();
        Map<Integer, List<int[]>> toClient = new HashMap<>();
        Map<Integer, List<LongConsumer>> toServer = new HashMap<>();

        double lastX = 0.0D;
        double lastY = 0.0D;
        double lastZ = 0.0D;
        float lastYaw = 0.0F;
        float lastPitch = 0.0F;
        int positionTicks = 0;
        boolean sentSprint = false;
        boolean sentSneak = false;
        boolean drawing = false;
        int bowLeft = 1 + r.nextInt(6);
        int sprintUp = 0;
        int clientTicks = TICKS + FLUSH;
        for (int i = 0; i < clientTicks + up; i++) {
            if (i < clientTicks) {
                final int t = i;
                List<LongConsumer> out = new ArrayList<>();
                // Minecraft.runGameLoop: the packets that came, before the tick.
                StringBuilder got = new StringBuilder();
                for (int[] p : toClient.getOrDefault(t, Collections.emptyList())) {
                    if (p[0] == S32) {
                        short id = (short) p[1];
                        out.add(n -> ctx.clientTransaction(n, 0, id, true));
                    } else if (p[0] == S1C) {
                        v.serverFlags(p[1]);
                        got.append(" S1C ").append(p[1]);
                    } else {
                        v.serverMovementSpeed(p[1] != 0);
                        got.append(" S20 ").append(p[1] != 0 ? "sprint" : "walk");
                    }
                }
                Scenario.Input in = keys.next(v.locX, v.locZ);
                // Minecraft.runTick: the use key before the player's tick (rightClickMouse, onStoppedUsingItem).
                if (--bowLeft <= 0) {
                    drawing = !drawing;
                    bowLeft = drawing ? 1 + r.nextInt(5) : 1 + r.nextInt(6);
                    if (drawing) {
                        out.add(n -> {
                            ctx.traceUsedItem(n, BOW, 0);
                            ctx.traceItemUse(n, ConnectionEvents.USE_BOW);
                            ctx.clientBlockPlace(n, ConnectionEvents.PLACE_FACE_USE_ITEM);
                            srv.using = true;
                        });
                    } else {
                        out.add(n -> {
                            ctx.clientDigging(n, ConnectionEvents.DIG_RELEASE_USE_ITEM);
                            srv.using = false;
                        });
                        sprintUp = r.nextInt(3);
                    }
                }
                v.yaw = in.yaw;
                v.forwardKey = in.forward;
                v.strafeKey = in.strafe;
                v.jumpKey = in.jump;
                v.sneakKey = in.sneak;
                v.usingItem = drawing;
                v.sprintKey = sprintUp == 0;
                if (sprintUp > 0) {
                    sprintUp--;
                }
                v.tick();
                boolean sprint = v.isSprinting();
                if (sprint != sentSprint) {
                    int action = sprint ? ConnectionEvents.ACTION_START_SPRINTING
                            : ConnectionEvents.ACTION_STOP_SPRINTING;
                    out.add(n -> {
                        ctx.clientEntityAction(n, action);
                        srv.sprint = sprint;
                    });
                    sentSprint = sprint;
                }
                boolean sneak = v.isSneaking();
                if (sneak != sentSneak) {
                    int action = sneak ? ConnectionEvents.ACTION_START_SNEAKING
                            : ConnectionEvents.ACTION_STOP_SNEAKING;
                    out.add(n -> {
                        ctx.clientEntityAction(n, action);
                        srv.sneak = sneak;
                    });
                    sentSneak = sneak;
                }
                boolean kept = !sprint && v.sprintModifier();
                if (kept && t < TICKS) {
                    result.kept++;
                }
                double x = v.locX;
                double y = v.getBoundingBox().b;
                double z = v.locZ;
                float yaw = v.yaw;
                float pitch = v.pitch;
                boolean ground = v.onGround;
                double dx = x - lastX;
                double dy = y - lastY;
                double dz = z - lastZ;
                boolean moved = dx * dx + dy * dy + dz * dz > 9.0E-4D || positionTicks >= 20;
                boolean rotated = yaw != lastYaw || pitch != lastPitch;
                if (DEBUG) {
                    StringBuilder recent = judge.recent;
                    if (recent.length() > 4000) {
                        recent.delete(0, recent.indexOf("\n", 2000) + 1);
                    }
                    recent.append(String.format(Locale.ROOT, "  t%d%s | %s%s | sprint %b modifier %b | %s%s%n", t,
                            got, in, drawing ? " bow" : "", sprint, v.sprintModifier(), PhysicsOracleTest.state(v),
                            moved ? " SENT" : ""));
                }
                out.add(n -> {
                    judge.tick[0] = t;
                    ctx.clientFlying(n, moved, x, y, z, rotated, yaw, pitch, ground);
                });
                positionTicks++;
                if (moved) {
                    lastX = x;
                    lastY = y;
                    lastZ = z;
                    positionTicks = 0;
                }
                if (rotated) {
                    lastYaw = yaw;
                    lastPitch = pitch;
                }
                toServer.put(t + up, out);
                if (t < TICKS) {
                    result.ticks++;
                }
            }
            // The server's tick: what came (netty), its transaction, then the tracker's echo and attributes.
            long n = start + (i + 1) * TICK;
            for (LongConsumer c : toServer.getOrDefault(i, Collections.emptyList())) {
                c.accept(n);
                n += 1_000L;
            }
            toServer.remove(i);
            n = start + (i + 1) * TICK + TICK / 2;
            List<int[]> back = toClient.computeIfAbsent(i + down, k -> new ArrayList<>());
            short id = srv.nextId--;
            ctx.serverTransaction(n, 0, id, false);
            back.add(new int[] {S32, id});
            int flags = srv.flags();
            if (flags != srv.echoed) {
                srv.echoed = flags;
                ctx.serverSelfFlags(n, flags);
                back.add(new int[] {S1C, flags});
            }
            if (srv.sprint != srv.speedSprint) {
                srv.speedSprint = srv.sprint;
                ctx.serverMovementSpeed(n, 0.10000000149011612D, srv.sprint ? new long[] {SPRINT_MOST} : new long[0],
                        srv.sprint ? new long[] {SPRINT_LEAST} : new long[0],
                        srv.sprint ? new double[] {0.30000001192092896D} : new double[0],
                        srv.sprint ? new int[] {2} : new int[0]);
                back.add(new int[] {S20, srv.sprint ? 1 : 0});
            }
        }
        judge.count(result);
    }

    static void run(Scenario s, int seed, Result result, double boost) {
        Random r = new Random(s.name.hashCode() * 31L + seed);
        VanillaWorld vw = new VanillaWorld();
        PhysicsOracleTest.States states = new PhysicsOracleTest.States();
        VanillaPlayer v = PhysicsOracleTest.setUp(s, r, vw, states);
        v.clientFlight = true;
        Scenario.Keys keys = s.new Keys(r);
        World world = new World(states, s.depthStrider);

        long nanos = 1_000_000_000L;
        Judge judge = new Judge(s, seed, result, v, world, nanos);
        PlayerContext ctx = judge.ctx;
        int[] tick = judge.tick;
        StringBuilder recent = judge.recent;
        nanos += TICK / 2;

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
        judge.count(result);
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
        if (!ECHOES.isEmpty()) {
            md.append(String.format(Locale.ROOT, "%nBehind a server with 1-2 ticks each way, its transactions, flag "
                    + "echoes and attributes; bow taps (%d seeds):%n%n", SEEDS))
                    .append("| Scenario | Ticks | Judged | Strict | Moved with the sprint modifier, flag off "
                            + "| PredictionA failures | Flags |\n|---|---:|---:|---:|---:|---:|---|\n");
            for (Result r : ECHOES) {
                md.append(String.format(Locale.ROOT, "| %s | %d | %d | %d | %d | %d | %s |%n", r.name, r.ticks,
                        r.judged, r.strict, r.kept, r.failures, r.flags.isEmpty() ? "none" : r.flags));
            }
        }
        List<Result> detailed = new ArrayList<>(byName.values());
        detailed.addAll(ECHOES);
        for (Result r : detailed) {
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
