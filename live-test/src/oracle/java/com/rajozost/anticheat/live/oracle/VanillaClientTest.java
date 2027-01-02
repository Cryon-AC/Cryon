package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.ClientBorder;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import net.minecraft.server.AttributeModifier;
import net.minecraft.server.AxisAlignedBB;
import net.minecraft.server.Block;
import net.minecraft.server.BlockPosition;
import net.minecraft.server.DispenserRegistry;
import net.minecraft.server.MobEffect;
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
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;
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
    /** {@code -Doracle.seed=n}: the first seed (to look at one, or to look on where another run stopped). */
    static final int FIRST = Integer.getInteger("oracle.seed", 0);
    static final int TICKS = Integer.getInteger("oracle.ticks", 600);
    static final String ONLY = System.getProperty("oracle.only", "");
    /** {@code TickQueue.LOOKAHEAD}: ticks sent after the scenario's so that its last ones are judged too. */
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
    private static final List<Result> SETBACKS = Collections.synchronizedList(new ArrayList<>());

    @BeforeAll
    static void bootstrap() {
        DispenserRegistry.c();
    }

    /**
     * The predictor's view of the scenario's blocks: all known, no entities; the world border as the connection's
     * {@link ClientBorder} has it at the tick (as {@code BukkitPredictionWorld}).
     */
    static class World implements PredictionWorld {
        final PhysicsOracleTest.States states;
        final int depthStrider;
        boolean knockbackItem;
        final boolean hasBorder;
        ClientBorder border;
        int inside = ClientBorder.NOT_KNOWN;
        /** No block is known ({@link #BLIND}). */
        boolean blind;
        final double[] bounds = new double[8];

        World(PhysicsOracleTest.States states, int depthStrider, boolean hasBorder) {
            this.states = states;
            this.depthStrider = depthStrider;
            this.hasBorder = hasBorder;
        }

        @Override
        public int state(int x, int y, int z) {
            return blind ? UNKNOWN : states.state(x, y, z);
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public void at(long ackedSequence, long tickNanos) {
            inside = border == null ? ClientBorder.NOT_KNOWN : border.at(tickNanos, bounds);
        }

        @Override
        public int borderWall(int x, int z) {
            if (inside == ClientBorder.NOT_KNOWN) {
                return hasBorder ? -1 : 0;
            }
            return ClientBorder.wall(inside, bounds, x, z);
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public boolean knockbackItem() {
            return knockbackItem;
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
        /** Server setbacks ({@code S08}) the client answered. */
        long setbacks;
        /** Setbacks after which the client's next move ended inside a block (its box an ulp inside a wall). */
        long intoWall;
        double maxOffset;
        /** Hits with a Knockback item by a client that did not sprint. */
        long walkingHits;
        /** {@link ClientItems#shots} and {@link ClientItems#redraws}. */
        long shots;
        long redraws;
        /** Places of boats compared, those known exactly, and the furthest one was from the client's. */
        long boats;
        long exactBoats;
        double boatOff;
        final Map<CheckType, Integer> flags = new EnumMap<>(CheckType.class);
        final List<String> details = new ArrayList<>();

        /** Setbacks answered and ignored, by how far away the client went on (0.1 blocks each), and those failed at once. */
        final int[] ignored = new int[20];
        final int[] caught = new int[20];
        private int ignoredTick = -1;
        private int ignoredAt;

        Result(String name) {
            this.name = name;
        }

        void ignored(int tick, double away) {
            ignoredTick = tick;
            ignoredAt = Math.min(ignored.length - 1, (int) (away * 10.0D));
            ignored[ignoredAt]++;
        }

        void failed(int tick) {
            if (ignoredTick >= 0 && tick >= ignoredTick && tick <= ignoredTick + 8) {
                caught[ignoredAt]++;
                ignoredTick = -1;
            }
        }
    }

    /**
     * PredictionA (and its relatives), Phase and the Timer checks on one connection, joined as the server joins a player: the
     * join's packets, attributes and teleport, one transaction, answered with the teleport's C06 half a tick later.
     */
    static final class Judge {
        /** The block a PhaseC or PhaseD detail names. */
        private static String at(World world, String detail) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("block (-?\\d+),(-?\\d+),(-?\\d+)").matcher(detail);
            if (!m.find()) {
                return "";
            }
            int state = world.states.state(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)));
            return " (" + (state >>> 4) + ":" + (state & 15) + ")";
        }

        final int[] tick = new int[1];
        final StringBuilder recent = new StringBuilder();
        final PredictionChecks prediction;
        final PlayerContext ctx;

        Judge(Scenario s, int seed, Result result, VanillaPlayer v, World world, long nanos) {
            CheckConfig cfg = CheckConfig.defaults();
            ViolationSink sink = viol -> {
                result.flags.merge(viol.check, 1, Integer::sum);
                if (result.details.size() < 6) {
                    result.details.add("seed " + seed + " tick " + tick[0] + " " + viol.check + " " + viol.detail + at(world, viol.detail)
                            + (DEBUG ? "\n" + recent : ""));
                }
            };
            prediction = new PredictionChecks(() -> cfg, sink);
            ctx = new PlayerContext(new UUID(1L, seed), "oracle");
            ctx.addTickListener(new TimerChecks(() -> cfg, sink));
            ctx.addListeners(prediction);
            // What a client surely uses, as the other checks take it; their other rules need a hand or a real target.
            ViolationSink uses = viol -> {
                if (viol.check == CheckType.AUTOBLOCK_C || viol.check == CheckType.BADPACKETS_G) {
                    sink.onViolation(viol);
                }
            };
            ctx.addListeners(new AutoBlockChecks(() -> cfg, sink));
            ctx.addListeners(new KillAuraChecks(() -> cfg, uses));
            ctx.addListeners(new BadPacketsChecks(() -> cfg, uses));
            PhaseChecks phase = new PhaseChecks(() -> cfg, sink);
            ctx.addTickListener(phase);
            ctx.addTickListener((p, n) -> {
                prediction.drain(world);
                phase.drain((x, y, z, acked) -> !world.blind && BlockShapes.fullCube(world.state(x, y, z) >>> 4), world,
                        false);
            });

            ctx.serverJoinGame(nanos, SELF);
            if (s.borderSize > 0.0D) {
                ctx.serverWorldBorder(nanos, ClientBorder.INITIALIZE, s.borderX, s.borderZ, s.borderSize, s.borderSize,
                        0L, 29999984);
            }
            world.border = ctx.border();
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
                    for (int seed = FIRST; seed < SEEDS; seed++) {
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
                    for (int seed = FIRST; seed < SEEDS; seed++) {
                        runWithServer(scenario(n), seed, r, 0);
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

    /**
     * As {@link #serverEchoesFlagNothing}, and the server now and then refuses a move as 1.8.8's "moved wrongly" does:
     * an absolute {@code S08} back to the last position it accepted (or halfway there), moves ignored until the answer.
     * The client clears its motion and answers with a {@code C06} that leaves its last reported position and look alone
     * ({@code handlePlayerPosLook}), so its next tick sends what changed since the tick before the setback; its box is
     * rebuilt from the target, against a wall often an ulp inside it, which its next move then ignores.
     */
    @TestFactory
    Stream<DynamicTest> serverSetbacksFlagNothing() {
        return Stream.of("stone", "ice", "room", "terrain", "terrain-sneak", "shapes-sneak", "slime")
                .filter(n -> ONLY.isEmpty() || n.equals(ONLY))
                .map(n -> DynamicTest.dynamicTest(n, () -> {
                    Result r = new Result(n + " (server setbacks)");
                    for (int seed = FIRST; seed < SEEDS; seed++) {
                        runWithServer(scenario(n), seed, r, SETBACK);
                    }
                    SETBACKS.add(r);
                    if (!r.flags.isEmpty() || r.failures > 0) {
                        fail(n + " flagged " + r.flags + " (PredictionA failures " + r.failures + " of "
                                + r.judged + " judged): " + r.details);
                    }
                    if (r.setbacks == 0) {
                        fail(n + ": the server never set the client back");
                    }
                    if (r.judged * 2 < r.ticks) {
                        fail(n + ": only " + r.judged + " of " + r.ticks + " ticks judged");
                    }
                }));
    }

    static Scenario scenario(String name) {
        return Stream.concat(Scenario.all().stream(), Scenario.sticky().stream()).filter(x -> x.name.equals(name)).findFirst()
                .orElseThrow(IllegalStateException::new);
    }

    /** Client-bound packets of {@link #runWithServer}: {@code {kind, values...}}. */
    private static final int S32 = 0;
    private static final int S1C = 1;
    private static final int S20 = 2;
    private static final int S08 = 3;
    private static final int S12 = 4;
    private static final int S27 = 5;
    private static final int S1D = 6;
    static final int S06 = 7;
    private static final int S08R = 8;
    private static final int BOW = 261;
    /** The other player the client hits. */
    private static final int TARGET = 2;

    // What the server of runWithServer does besides echoing flags and attributes (bits).
    /** Refuses a move now and then (an absolute S08). */
    static final int SETBACK = 1;
    /** Knocks the client back (S12), now and then twice in a row. */
    static final int KNOCK = 2;
    /** Explosions (S27, added to the motion). */
    static final int EXPLODE = 4;
    /** The client hits a player; a hit that counts stops the server's sprint too. */
    static final int HITS = 8;
    /** Speed, Slowness, Jump Boost and Blindness come and go. */
    static final int EFFECTS = 16;
    /** Food falls to 6 and comes back. */
    static final int HUNGER = 32;
    /** Packets to the client stall for 1-3 ticks now and then and then arrive together (TCP keeps their order). */
    static final int JITTER = 64;
    /** {@code /tp ~ ~ ~}: S08 with relative coordinates. */
    static final int RELATIVE = 128;
    /** Blocks, eats and draws ({@link ClientItems}) instead of tapping a bow. */
    static final int ITEMS = 256;
    /** Not the server's: the client moves as if it used no item (NoSlow). */
    static final int NO_SLOW = 512;
    /** Nor this: the client answers a setback and goes on from where it was. */
    static final int IGNORES = 1024;
    /** No block is known for 1-8 ticks now and then, half the times with a setback meanwhile: what it knew is lost. */
    static final int BLIND = 2048;
    /** With {@link #ITEMS}: sword and bow have Knockback, which the server takes off and puts back now and then. */
    static final int KNOCKBACK_ITEM = 4096;
    /** Not the server's: hits with a Knockback item slow the client only while it sprints. */
    static final int KEEPS_SPEED = 8192;
    /** Ender pearls: an absolute S08 to anywhere near, often into blocks. */
    static final int PEARL = 16384;
    /** Not the client's: with {@link #ITEMS}, right clicks go on while it uses its item (a packet AutoBlock). */
    static final int CLICKS_ON = 32768;
    private static final Map<Integer, List<Result>> EVENTS = new LinkedHashMap<>();

    static String eventNames(int events) {
        String[] names = {"setback", "knockback", "explosion", "hits", "effects", "hunger", "jitter", "relative",
            "items", "noslow", "ignores", "blind", "knockbackitem", "keepsspeed",
            "pearl", "clickson"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < names.length; i++) {
            if ((events & 1 << i) != 0) {
                sb.append(sb.length() > 0 ? "+" : "").append(names[i]);
            }
        }
        return sb.toString();
    }

    @TestFactory
    Stream<DynamicTest> serverEventsFlagNothing() {
        int[] sets = {KNOCK, EXPLODE, HITS, EFFECTS, HUNGER, JITTER, RELATIVE, KNOCK | HITS | JITTER,
                KNOCK | EXPLODE | EFFECTS | HUNGER | JITTER,
                SETBACK | KNOCK | EXPLODE | HITS | EFFECTS | HUNGER | JITTER,
                SETBACK | KNOCK | EXPLODE | JITTER | RELATIVE, ITEMS, HUNGER | ITEMS, HITS | JITTER | ITEMS,
                SETBACK | KNOCK | EXPLODE | HITS | EFFECTS | HUNGER | JITTER | ITEMS, SETBACK | BLIND,
                SETBACK | KNOCK | HITS | EFFECTS | JITTER | RELATIVE | BLIND, HITS | JITTER | ITEMS | KNOCKBACK_ITEM,
                SETBACK | KNOCK | EXPLODE | HITS | EFFECTS | HUNGER | JITTER | ITEMS | KNOCKBACK_ITEM};
        return Stream.of("stone", "ice", "room", "terrain", "terrain-sneak", "shapes", "shapes-sneak", "slime",
                        "water", "web", "ladders", "steps", "mixed", "speed-jump-boost")
                .filter(n -> Scenario.all().stream().anyMatch(x -> x.name.equals(n)))
                .flatMap(n -> java.util.Arrays.stream(sets).mapToObj(e -> DynamicTest.dynamicTest(
                        n + " " + eventNames(e), () -> {
                            if (!ONLY.isEmpty() && !ONLY.equals(n) && !ONLY.equals(eventNames(e))
                                    && !ONLY.equals(n + " " + eventNames(e))) {
                                return;
                            }
                            Result r = new Result(n + " " + eventNames(e));
                            for (int seed = FIRST; seed < SEEDS; seed++) {
                                runWithServer(scenario(n), seed, r, e);
                            }
                            // Scenario turns the camera and changes the keys on the same tick, at random: by chance that
                            // is a Movement fix (KillAuraH counts how often both happen together), never a hand.
                            r.flags.remove(CheckType.KILLAURA_H);
                            synchronized (EVENTS) {
                                EVENTS.computeIfAbsent(e, k -> new ArrayList<>()).add(r);
                            }
                            if ((e & ITEMS) != 0 && r.redraws == 0) {
                                fail(r.name + ": no worn bow came in the middle of a draw (" + r.shots + " shots)");
                            }
                            if (!r.flags.isEmpty() || r.failures > 0) {
                                fail(r.name + " flagged " + r.flags + " (PredictionA failures " + r.failures + " of "
                                        + r.judged + " judged): " + r.details);
                            }
                        })));
    }

    /** The harness can fail: the client of {@link #ITEMS} without the slowdown is flagged by PredictionA. */
    @TestFactory
    Stream<DynamicTest> noSlowIsFlagged() {
        return Stream.of("stone", "ice", "terrain")
                .filter(n -> ONLY.isEmpty() || n.equals(ONLY) || ONLY.equals("noslow"))
                .map(n -> DynamicTest.dynamicTest(n, () -> {
                    Result r = new Result(n + " (noslow)");
                    for (int seed = 0; seed < 2; seed++) {
                        runWithServer(scenario(n), seed, r, ITEMS | NO_SLOW);
                    }
                    System.out.println(r.name + " " + r.flags);
                    assertTrue(r.flags.containsKey(CheckType.PREDICTION_A), n + " " + r.flags);
                }));
    }

    /** So is one that clicks on with the item in use, by AutoBlockA. */
    @TestFactory
    Stream<DynamicTest> clicksDuringAUseAreFlagged() {
        return Stream.of("stone", "ice", "terrain")
                .filter(n -> ONLY.isEmpty() || n.equals(ONLY) || ONLY.equals("clickson"))
                .map(n -> DynamicTest.dynamicTest(n, () -> {
                    Result r = new Result(n + " (clicks on)");
                    for (int seed = 0; seed < 2; seed++) {
                        runWithServer(scenario(n), seed, r, ITEMS | JITTER | CLICKS_ON);
                    }
                    System.out.println(r.name + " " + r.flags);
                    assertTrue(r.flags.containsKey(CheckType.AUTOBLOCK_A), n + " " + r.flags);
                }));
    }

    /** Nor this one: it hits with a Knockback item without sprinting and keeps its speed. */
    @TestFactory
    Stream<DynamicTest> fullSpeedAfterAKnockbackHitIsFlagged() {
        return Stream.of("stone", "ice", "terrain")
                .filter(n -> ONLY.isEmpty() || n.equals(ONLY) || ONLY.equals("keepsspeed"))
                .map(n -> DynamicTest.dynamicTest(n, () -> {
                    Result r = new Result(n + " (keeps its speed)");
                    for (int seed = 0; seed < 4; seed++) {
                        runWithServer(scenario(n), seed, r, HITS | ITEMS | KNOCKBACK_ITEM | KEEPS_SPEED);
                    }
                    System.out.println(r.name + " " + r.failures + " of " + r.walkingHits);
                    assertTrue(r.flags.containsKey(CheckType.PREDICTION_A), n + " " + r.flags);
                }));
    }

    /**
     * A client that answers each setback and goes on from where it was: PredictionA fails the tick after the answer,
     * which starts from the server's position ({@code MovementPredictor.teleport}).
     */
    @TestFactory
    Stream<DynamicTest> ignoredSetbacksFail() {
        return Stream.of("stone", "ice", "terrain", "water", "web", "mixed")
                .filter(n -> ONLY.isEmpty() || n.equals(ONLY) || ONLY.equals("ignores"))
                .map(n -> DynamicTest.dynamicTest(n, () -> {
                    Result r = new Result(n + " (ignored setbacks)");
                    for (int seed = 0; seed < 4; seed++) {
                        runWithServer(scenario(n), seed, r, SETBACK | IGNORES);
                    }
                    System.out.println(r.name + " " + java.util.Arrays.toString(r.ignored) + " caught "
                            + java.util.Arrays.toString(r.caught));
                    // Nearer than 0.2 blocks (or in a cobweb) the client may have walked there from the target.
                    int away = 0;
                    int caught = 0;
                    for (int i = 2; i < r.ignored.length; i++) {
                        away += r.ignored[i];
                        caught += r.caught[i];
                    }
                    assertTrue(away > 0 && caught * 10 >= away * 9 || n.equals("web") && caught > 0,
                            r.name + ": " + caught + " of " + away + " seen");
                }));
    }

    /**
     * Single seeds, past the ones run by default, that flagged an unmodified client: {@code scenario | what the server
     * does ({@code -} no server, or its events) | seeds}. What each was is in {@code docs/checks/prediction.md} (round 3).
     */
    private static final String[] RARE = {
        "mixed | - | 37 193",
        "water | - | 178",
        "ladder-shaft | - | 28 62",
        "room | setback | 93",
        "room | hits | 76",
        "room | effects | 119",
        "terrain-sneak | explosion | 126",
        "terrain-sneak | hunger | 101",
        "terrain-sneak | jitter | 101",
        "shapes-sneak | explosion | 67 71 83 244",
        "web | explosion | 73 80 81",
        "web | knockback+hits+jitter | 28",
        "web | knockback+explosion+effects+hunger+jitter | 117 120",
        "web | setback+knockback+explosion+hits+effects+hunger+jitter | 69 85 86",
        "web | setback+knockback+explosion+jitter+relative | 69 70 74 217 311",
        "web | hits+jitter+items | 7901",
        "water | setback+knockback+explosion+hits+effects+hunger+jitter | 29",
        "ladders | hunger | 32",
        "steps | - | 63",
        "steps | effects | 71",
        "steps | relative | 104 7000",
        "steps | setback+blind | 2092",
        "water | setback+knockback+hits+effects+jitter+relative+blind | 2048",
        "steps | setback+knockback+explosion+jitter+relative | 101",
        "steps | setback+knockback+explosion+hits+effects+hunger+jitter | 79",
        "stone | setback | 111",
        "mixed | knockback+explosion+effects+hunger+jitter | 115",
        "mixed | hits | 123",
        "shapes-sneak | setback+blind | 115",
        "shapes-sneak | effects | 134 351",
        "mixed | effects | 352",
        "mixed | hunger | 231",
        "ice | setback+knockback+explosion+hits+effects+hunger+jitter+items | 142 202",
        "stone | setback+knockback+explosion+hits+effects+hunger+jitter+items | 161",
        "slime | items | 275",
        "speed-jump-boost | hits+jitter+items | 301",
        "mixed | relative | 105 5012 23022",
        "mixed | knockback+hits+jitter | 105",
        "speed-jump-boost | explosion | 82",
        "speed-jump-boost | effects | 96",
        "speed-jump-boost | relative | 98 7409",
        "speed-jump-boost | setback+knockback+explosion+hits+effects+hunger+jitter | 21",
        "room | relative | 20270 23304",
        "room | setback+knockback+explosion+hits+effects+hunger+jitter | 20146",
        "room | setback+knockback+explosion+jitter+relative | 20006",
        "room | setback+knockback+explosion+hits+effects+hunger+jitter+items | 21065",
        "terrain | hits+jitter+items | 21173",
        "terrain-sneak | setback+knockback+explosion+hits+effects+hunger+jitter+items | 21078",
        "shapes-sneak | knockback+explosion+effects+hunger+jitter | 21228",
        "shapes-sneak | setback+knockback+explosion+hits+effects+hunger+jitter | 21098",
        "terrain | relative | 22057",
        "terrain | setback+knockback+explosion+jitter+relative | 22068",
        "shapes-sneak | hits+jitter+items | 22184",
        "mixed | explosion | 22051",
        "mixed | items | 22216 22246",
        "mixed | hits+jitter+items | 22269",
        "terrain-sneak | relative | 8313 23114",
        "terrain-sneak | setback+knockback+hits+effects+jitter+relative+blind | 8301",
        "water | hits+jitter+items | 11000 23110"
    };

    /** The seeds of {@code name} in a table of {@code "name | seed seed"} that {@link #SEEDS} does not play already. */
    static IntStream rare(String[] table, String name) {
        return java.util.Arrays.stream(table).filter(line -> line.startsWith(name + " | "))
                .flatMapToInt(line -> java.util.Arrays.stream(line.substring(name.length() + 3).split(" "))
                        .mapToInt(Integer::parseInt)).filter(seed -> seed >= SEEDS);
    }

    @TestFactory
    Stream<DynamicTest> rareSeedsFlagNothing() {
        return java.util.Arrays.stream(RARE).map(line -> DynamicTest.dynamicTest(line, () -> {
            String[] part = line.split(" \\| ");
            if (!ONLY.isEmpty() && !ONLY.equals("rare") && !ONLY.equals(part[0])) {
                return;
            }
            Result r = new Result(line);
            int events = 0;
            for (int bits = 0; bits < 2 * BLIND; bits++) {
                events = eventNames(bits).equals(part[1]) ? bits : events;
            }
            for (String seed : part[2].split(" ")) {
                if (part[1].equals("-")) {
                    run(scenario(part[0]), Integer.parseInt(seed), r, 1.0D);
                } else {
                    assertTrue(events != 0, part[1]);
                    runWithServer(scenario(part[0]), Integer.parseInt(seed), r, events);
                }
            }
            r.flags.remove(CheckType.KILLAURA_H);
            if (!r.flags.isEmpty() || r.failures > 0) {
                fail(line + " flagged " + r.flags + " (PredictionA failures " + r.failures + " of " + r.judged
                        + " judged): " + r.details);
            }
        }));
    }

    /** The server's player in {@link #runWithServer}: its flags and what it last sent. */
    static final class Server {
        boolean sprint;
        boolean sneak;
        boolean using;
        int echoed;
        boolean speedSprint;
        /** Amplifiers (-1 none) of Speed, Slowness and {Jump Boost, Blindness}; the speed changed since its last S20. */
        int speed = -1;
        int slowness = -1;
        final int[] effect = {-1, -1};
        boolean speedDirty;
        short nextId = -2;
        /** The server tick running. */
        int tick;
        /** The position it last accepted, the look it last got; a teleport not answered yet and its target. */
        double ax;
        double ay;
        double az;
        float yaw;
        float pitch;
        boolean awaiting;
        double tx;
        double ty;
        double tz;
        int setbackIn;

        /** {@code PlayerConnection}: a flying packet at the teleport's position ends the wait. */
        void answer(double x, double y, double z) {
            if (awaiting && x == tx && y == ty && z == tz) {
                awaiting = false;
                ax = x;
                ay = y;
                az = z;
            }
        }

        int flags() {
            return (sneak ? 2 : 0) | (sprint ? 8 : 0) | (using ? 16 : 0);
        }
    }

    static void runWithServer(Scenario s, int seed, Result result, int events) {
        boolean setbacks = (events & SETBACK) != 0;
        Random r = new Random(s.name.hashCode() * 31L + seed + 7919L);
        VanillaWorld vw = new VanillaWorld();
        PhysicsOracleTest.States states = new PhysicsOracleTest.States();
        VanillaPlayer v = PhysicsOracleTest.setUp(s, r, vw, states);
        Scenario.Keys keys = s.new Keys(r);
        World world = new World(states, s.depthStrider, s.borderSize > 0.0D);
        int up = 1 + r.nextInt(2);
        int down = 1 + r.nextInt(2);
        Random ev = new Random(seed * 7349L + events * 31L + s.name.hashCode());
        int[] due = {0};
        Random blind = new Random(seed * 6997L + s.name.hashCode());
        int blindLeft = 0;
        Random looks = new Random(seed * 5381L + s.name.hashCode());

        long start = 1_000_000_000L;
        Judge judge = new Judge(s, seed, result, v, world, start);
        PlayerContext ctx = judge.ctx;
        start += TICK / 2;
        ctx.serverSpawnPlayer(start, TARGET, (int) (v.locX * 32), (int) (v.locY * 32), (int) (v.locZ * 32) + 64);
        Server srv = new Server();
        srv.speed = s.speed;
        srv.slowness = s.slowness;
        srv.effect[0] = s.jumpBoost;
        srv.ax = v.locX;
        srv.ay = v.locY;
        srv.az = v.locZ;
        srv.setbackIn = 10 + r.nextInt(40);
        Map<Integer, List<double[]>> toClient = new HashMap<>();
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
        ClientItems items = (events & ITEMS) == 0 ? null
                : new ClientItems(new Random(seed * 4391L + s.name.hashCode()), v, ctx, (events & KNOCKBACK_ITEM) != 0,
                        (events & CLICKS_ON) != 0);
        world.knockbackItem = (events & KNOCKBACK_ITEM) != 0;
        if (items != null) {
            items.join(0L);
        }
        int clientTicks = TICKS + FLUSH;
        for (int i = 0; i < clientTicks + up; i++) {
            if (i < clientTicks) {
                final int t = i;
                List<LongConsumer> out = new ArrayList<>();
                // Minecraft.runGameLoop: the packets that came, before the tick.
                StringBuilder got = new StringBuilder();
                boolean teleported = false;
                for (double[] p : toClient.getOrDefault(t, Collections.emptyList())) {
                    if (items != null && items.receive(p, got)) {
                        continue;
                    }
                    if (p[0] == S32) {
                        short id = (short) p[1];
                        out.add(n -> ctx.clientTransaction(n, 0, id, true));
                    } else if (p[0] == S1C) {
                        v.serverFlags((int) p[1]);
                        got.append(" S1C ").append((int) p[1]);
                    } else if (p[0] == S08) {
                        double wasX = v.locX;
                        double wasY = v.locY;
                        double wasZ = v.locZ;
                        double motX = v.motX;
                        double motY = v.motY;
                        double motZ = v.motZ;
                        // handlePlayerPosLook answers at once, from the packet handler (not a tick).
                        v.serverTeleport(p[1], p[2], p[3], (float) p[4], (float) p[5]);
                        double ax = v.locX;
                        double ay = v.getBoundingBox().b;
                        double az = v.locZ;
                        float ayaw = v.yaw;
                        float apitch = v.pitch;
                        out.add(n -> {
                            ctx.clientFlying(n, true, ax, ay, az, true, ayaw, apitch, false);
                            srv.answer(ax, ay, az);
                        });
                        got.append(String.format(Locale.ROOT, " S08 %.5f %.5f %.5f", p[1], p[2], p[3]));
                        if (t < TICKS) {
                            result.setbacks++;
                        }
                        teleported = true;
                        if ((events & IGNORES) != 0) {
                            double dx = wasX - ax;
                            double dy = wasY - ay;
                            double dz = wasZ - az;
                            v.setPosition(wasX, wasY, wasZ);
                            v.motX = motX;
                            v.motY = motY;
                            v.motZ = motZ;
                            result.ignored(t, Math.sqrt(dx * dx + dy * dy + dz * dz));
                        }
                    } else if (p[0] == S12) {
                        v.motX = p[1] / 8000.0D;
                        v.motY = p[2] / 8000.0D;
                        v.motZ = p[3] / 8000.0D;
                        got.append(String.format(Locale.ROOT, " S12 %.4f %.4f %.4f", v.motX, v.motY, v.motZ));
                    } else if (p[0] == S27) {
                        v.motX += (double) (float) p[1];
                        v.motY += (double) (float) p[2];
                        v.motZ += (double) (float) p[3];
                        got.append(String.format(Locale.ROOT, " S27 %.4f %.4f %.4f", p[1], p[2], p[3]));
                    } else if (p[0] == S1D) {
                        if (p[2] < 0) {
                            v.removeEffect((int) p[1]);
                        } else {
                            v.addEffect(new MobEffect((int) p[1], 1_000_000, (int) p[2]));
                        }
                        got.append(" S1D ").append((int) p[1]).append(':').append((int) p[2]);
                    } else if (p[0] == S06) {
                        v.food = (int) p[1];
                        got.append(" S06 ").append((int) p[1]);
                    } else if (p[0] == S08R) {
                        v.serverTeleportRelative(p[1], p[2], p[3], ((int) p[4] & 1) != 0, ((int) p[4] & 2) != 0,
                                ((int) p[4] & 4) != 0);
                        double ax = v.locX;
                        double ay = v.getBoundingBox().b;
                        double az = v.locZ;
                        float ayaw = v.yaw;
                        float apitch = v.pitch;
                        out.add(n -> {
                            ctx.clientFlying(n, true, ax, ay, az, true, ayaw, apitch, false);
                            srv.ax = ax;
                            srv.ay = ay;
                            srv.az = az;
                        });
                        got.append(String.format(Locale.ROOT, " S08R %.5f %.5f %.5f %d", p[1], p[2], p[3], (int) p[4]));
                    } else {
                        List<AttributeModifier> list = new ArrayList<>();
                        for (int m = 1; m < p.length; m += 2) {
                            list.add(modifier((int) p[m], (int) p[m + 1]));
                        }
                        v.serverMovementSpeed(list);
                        got.append(" S20 ").append(java.util.Arrays.toString(p));
                    }
                }
                Scenario.Input in = keys.next(v.locX, v.locZ);
                if ((events & HITS) != 0 && !drawing && ev.nextInt(6) == 0 && (items == null || !items.using())) {
                    // Minecraft.clickMouse: the swing, the attack, its slowdown; before the tick.
                    if (items != null) {
                        items.syncSlot(out);
                    }
                    boolean knockback = items != null && items.knockback();
                    result.walkingHits += knockback && !v.isSprinting() ? 1 : 0;
                    v.hit(knockback && (events & KEEPS_SPEED) == 0);
                    boolean counts = ev.nextBoolean();
                    got.append(" HIT");
                    out.add(n -> {
                        ctx.clientSwing(n);
                        ctx.clientAttack(n, TARGET);
                        if (counts) {
                            srv.sprint = false;
                        }
                    });
                }
                // Minecraft.runTick: the use key before the player's tick (rightClickMouse, onStoppedUsingItem).
                if (items != null) {
                    boolean before = items.using();
                    items.tick(out, got);
                    drawing = items.using();
                    if (before && !drawing) {
                        sprintUp = r.nextInt(3);
                    }
                } else if (--bowLeft <= 0) {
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
                // A hand does not turn a teleport's look back to the last one sent to the bit.
                v.yaw = teleported && in.yaw == lastYaw && v.yaw != lastYaw ? Math.nextUp(in.yaw) : in.yaw;
                v.forwardKey = in.forward;
                v.strafeKey = in.strafe;
                v.jumpKey = in.jump;
                v.sneakKey = in.sneak;
                v.usingItem = drawing && (events & NO_SLOW) == 0;
                v.sprintKey = sprintUp == 0;
                if (sprintUp > 0) {
                    sprintUp--;
                }
                if (s.shared) {
                    look(vw, v, looks);
                }
                v.tick();
                if (teleported && t < TICKS && !vw.getCubes(v, v.getBoundingBox()).isEmpty()) {
                    result.intoWall++;
                }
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
                            got, in, drawing ? " using" : "", sprint, v.sprintModifier(), PhysicsOracleTest.state(v),
                            moved ? " SENT" : ""));
                }
                out.add(n -> {
                    judge.tick[0] = t;
                    long failed = judge.prediction.failures();
                    if (DEBUG && items != null) {
                        judge.recent.append(String.format(Locale.ROOT, "  srv%d%s | pos %.4f %.4f %.4f%n", t, items.log,
                                x, y, z));
                        items.log.setLength(0);
                    }
                    ctx.clientFlying(n, moved, x, y, z, rotated, yaw, pitch, ground);
                    if (judge.prediction.failures() > failed) {
                        result.failed(t);
                    }
                    if (rotated) {
                        srv.yaw = yaw;
                        srv.pitch = pitch;
                    }
                    if (items != null) {
                        items.serverFlying();
                    }
                    if (!moved || srv.awaiting) {
                        return;
                    }
                    if (setbacks && --srv.setbackIn <= 0) {
                        // PlayerConnection: "moved wrongly", back to the last accepted position (its rotation % 360);
                        // or, on a level move, halfway there, as a setback to a predicted position lands (PredictionA's
                        // own): within a move of where the client was, so its next tick may end within 0.03 of it.
                        srv.setbackIn = 10 + r.nextInt(40);
                        boolean half = y == srv.ay && r.nextBoolean();
                        double sx = half ? (srv.ax + x) * 0.5D : srv.ax;
                        double sz = half ? (srv.az + z) * 0.5D : srv.az;
                        if (half && !vw.getCubes(v, new AxisAlignedBB(sx - 0.3D, y, sz - 0.3D, sx + 0.3D, y + 1.8D,
                                sz + 0.3D)).isEmpty()) {
                            // Not into a block: a predicted position never is.
                            sx = srv.ax;
                            sz = srv.az;
                        }
                        float sy = srv.yaw % 360.0F;
                        float sp = srv.pitch % 360.0F;
                        ctx.serverPlayerPosLook(n, sx, srv.ay, sz, sy, sp, 0);
                        due[0] = Math.max(due[0], srv.tick + down);
                        toClient.computeIfAbsent(due[0], k -> new ArrayList<>())
                                .add(new double[] {S08, sx, srv.ay, sz, sy, sp});
                        srv.awaiting = true;
                        srv.tx = sx;
                        srv.ty = srv.ay;
                        srv.tz = sz;
                    } else {
                        srv.ax = x;
                        srv.ay = y;
                        srv.az = z;
                    }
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
            srv.tick = i;
            if ((events & BLIND) != 0) {
                if (--blindLeft < 0 && blind.nextInt(25) == 0) {
                    blindLeft = 1 + blind.nextInt(8);
                    srv.setbackIn = blind.nextBoolean() ? 1 : srv.setbackIn;
                }
                world.blind = blindLeft > 0;
            }
            for (LongConsumer c : toServer.getOrDefault(i, Collections.emptyList())) {
                c.accept(n);
                n += 1_000L;
            }
            toServer.remove(i);
            n = start + (i + 1) * TICK + TICK / 2;
            // What the server's own tick (or a packet it handled) wrote before the tick's transaction, or after it.
            List<double[]> back = new ArrayList<>();
            boolean before = ev.nextBoolean();
            boolean itemsLater = items != null && items.nextBoolean();
            if (items != null && !itemsLater) {
                items.serverTick(n, back);
            }
            if (items != null) {
                srv.using = items.serverUsing();
            }
            if (before) {
                events(events, ev, ctx, n, srv, items, back);
            }
            short id = srv.nextId--;
            ctx.serverTransaction(n, 0, id, false);
            back.add(new double[] {S32, id});
            int flags = srv.flags();
            if (flags != srv.echoed) {
                srv.echoed = flags;
                ctx.serverSelfFlags(n, flags);
                back.add(new double[] {S1C, flags});
            }
            if (srv.sprint != srv.speedSprint || srv.speedDirty) {
                srv.speedSprint = srv.sprint;
                srv.speedDirty = false;
                int[] amp = {srv.speed, srv.slowness, srv.sprint ? 0 : -1};
                int count = 0;
                for (int a : amp) {
                    count += a >= 0 ? 1 : 0;
                }
                double[] packet = new double[1 + count * 2];
                packet[0] = S20;
                long[] most = new long[count];
                long[] least = new long[count];
                double[] amounts = new double[count];
                int[] ops = new int[count];
                int k = 0;
                for (int a = 0; a < 3; a++) {
                    if (amp[a] >= 0) {
                        AttributeModifier m = modifier(a, amp[a]);
                        most[k] = m.a().getMostSignificantBits();
                        least[k] = m.a().getLeastSignificantBits();
                        amounts[k] = m.d();
                        ops[k] = m.c();
                        packet[1 + k * 2] = a;
                        packet[2 + k * 2] = amp[a];
                        k++;
                    }
                }
                ctx.serverMovementSpeed(n, 0.10000000149011612D, most, least, amounts, ops);
                back.add(packet);
            }
            if (itemsLater) {
                items.serverTick(n + 500L, back);
            }
            if (!before) {
                events(events, ev, ctx, n + (ev.nextBoolean() ? 1_000L : TICK / 3), srv, items, back);
            }
            for (double[] p : back) {
                int stall = (events & JITTER) != 0 && ev.nextInt(25) == 0 ? 1 + ev.nextInt(3) : 0;
                due[0] = Math.max(due[0], i + down + stall);
                toClient.computeIfAbsent(due[0], x -> new ArrayList<>()).add(p);
            }
        }
        judge.count(result);
        if (items != null) {
            result.shots += items.shots;
            result.redraws += items.redraws;
        }
    }

    /**
     * The crosshair passes over a chest or anvil near the client ({@code World.rayTraceBlocks}, every frame): all of its
     * kind collide with that one's shape from now on.
     */
    static void look(VanillaWorld w, VanillaPlayer v, Random r) {
        if (r.nextInt(3) != 0) {
            return;
        }
        for (int tries = 0; tries < 12; tries++) {
            BlockPosition p = new BlockPosition(Math.floor(v.locX) + r.nextInt(7) - 3, Math.floor(v.locY) + r.nextInt(4) - 1,
                    Math.floor(v.locZ) + r.nextInt(7) - 3);
            Block b = w.getType(p).getBlock();
            int id = Block.getId(b);
            if (id == 54 || id == 146 || id == 145) {
                b.updateShape(w, p);
                return;
            }
        }
    }

    /** The movement speed modifiers of an S20: Speed (0), Slowness (1) by amplifier, the sprint's (2). */
    private static AttributeModifier modifier(int kind, int amplifier) {
        return kind == 0 ? new AttributeModifier(new UUID(SPEED_MOST, SPEED_LEAST), "speed",
                0.20000000298023224D * (amplifier + 1), 2)
                : kind == 1 ? new AttributeModifier(new UUID(SLOW_MOST, SLOW_LEAST), "slowness",
                -0.15000000596046448D * (amplifier + 1), 2)
                : new AttributeModifier(new UUID(SPRINT_MOST, SPRINT_LEAST), "sprint", 0.30000001192092896D, 2);
    }

    /** What the server does this tick besides its echoes: packets written now, in order. */
    private static void events(int events, Random r, PlayerContext ctx, long n, Server srv, ClientItems items,
                               List<double[]> back) {
        if ((events & KNOCK) != 0 && r.nextInt(15) == 0) {
            for (int k = r.nextInt(5) == 0 ? 2 : 1; k > 0; k--) {
                double a = r.nextDouble() * Math.PI * 2.0D;
                double h = r.nextInt(4) == 0 ? r.nextDouble() * 1.5D : 0.4D + 0.5D * r.nextInt(2);
                int x = (int) (Math.cos(a) * h * 8000.0D);
                int y = (int) ((r.nextInt(5) == 0 ? r.nextDouble() * 0.9D : 0.4000000059604645D) * 8000.0D);
                int z = (int) (Math.sin(a) * h * 8000.0D);
                ctx.serverEntityVelocity(n, SELF, x, y, z);
                back.add(new double[] {S12, x, y, z});
            }
        }
        if ((events & EXPLODE) != 0 && r.nextInt(20) == 0) {
            float x = (r.nextFloat() - 0.5F) * 2.0F;
            float y = r.nextFloat() * 0.8F;
            float z = (r.nextFloat() - 0.5F) * 2.0F;
            ctx.serverExplosion(n, x, y, z);
            back.add(new double[] {S27, x, y, z});
        }
        if ((events & EFFECTS) != 0 && r.nextInt(12) == 0) {
            int kind = r.nextInt(4);
            int amplifier = r.nextInt(3) - 1;
            if (kind == 0) {
                srv.speedDirty = srv.speed != amplifier;
                srv.speed = amplifier;
            } else if (kind == 1) {
                srv.speedDirty = srv.slowness != amplifier;
                srv.slowness = amplifier;
            } else {
                int id = kind == 2 ? 8 : 15;
                if (srv.effect[kind - 2] >= 0) {
                    // Bukkit's removal (and the end of an effect) before another level.
                    ctx.serverRemoveEntityEffect(n, SELF, id);
                    back.add(new double[] {S1D, id, -1});
                }
                srv.effect[kind - 2] = amplifier;
                if (amplifier >= 0) {
                    ctx.serverEntityEffect(n, SELF, id, amplifier);
                    back.add(new double[] {S1D, id, amplifier});
                }
            }
        }
        if ((events & HUNGER) != 0 && r.nextInt(20) == 0) {
            int food = r.nextBoolean() ? 6 : 7 + r.nextInt(14);
            if (items != null) {
                items.setFood(food);
            } else {
                ctx.serverHealth(n, 20.0F, food);
                back.add(new double[] {S06, food});
            }
        }
        if ((events & PEARL) != 0 && !srv.awaiting && r.nextInt(30) == 0) {
            srv.tx = srv.ax + (r.nextDouble() - 0.5D) * 5.0D;
            srv.ty = 64.0D + (r.nextInt(3) == 0 ? r.nextInt(3) : r.nextDouble() * 2.5D);
            srv.tz = srv.az + (r.nextDouble() - 0.5D) * 5.0D;
            srv.awaiting = true;
            ctx.serverPlayerPosLook(n, srv.tx, srv.ty, srv.tz, srv.yaw % 360.0F, srv.pitch % 360.0F, 0);
            back.add(new double[] {S08, srv.tx, srv.ty, srv.tz, srv.yaw % 360.0F, srv.pitch % 360.0F});
        }
        if ((events & RELATIVE) != 0 && r.nextInt(40) == 0) {
            int rel = r.nextInt(3) == 0 ? 1 + r.nextInt(7) : 7;
            double x = (rel & 1) != 0 ? r.nextInt(3) - 1 : srv.ax;
            double y = (rel & 2) != 0 ? r.nextInt(3) : srv.ay + 1.0D;
            double z = (rel & 4) != 0 ? r.nextInt(3) - 1 : srv.az;
            int bits = rel | PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH;
            ctx.serverPlayerPosLook(n, x, y, z, 0.0F, 0.0F, bits);
            back.add(new double[] {S08R, x, y, z, rel});
        }
    }

    static void run(Scenario s, int seed, Result result, double boost) {
        Random r = new Random(s.name.hashCode() * 31L + seed);
        VanillaWorld vw = new VanillaWorld();
        PhysicsOracleTest.States states = new PhysicsOracleTest.States();
        VanillaPlayer v = PhysicsOracleTest.setUp(s, r, vw, states);
        v.clientFlight = true;
        Scenario.Keys keys = s.new Keys(r);
        World world = new World(states, s.depthStrider, s.borderSize > 0.0D);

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
        if (!SETBACKS.isEmpty()) {
            md.append(String.format(Locale.ROOT, "%nThe same server setting the client back now and then (%d seeds):%n%n",
                    SEEDS))
                    .append("| Scenario | Ticks | Judged | Strict | Setbacks answered | Into a wall after one "
                            + "| PredictionA failures | Flags |\n|---|---:|---:|---:|---:|---:|---:|---|\n");
            for (Result r : SETBACKS) {
                md.append(String.format(Locale.ROOT, "| %s | %d | %d | %d | %d | %d | %d | %s |%n", r.name,
                        r.ticks, r.judged, r.strict, r.setbacks, r.intoWall, r.failures,
                        r.flags.isEmpty() ? "none" : r.flags));
            }
        }
        List<Result> detailed = new ArrayList<>(byName.values());
        detailed.addAll(ECHOES);
        detailed.addAll(SETBACKS);
        synchronized (EVENTS) {
            if (!EVENTS.isEmpty()) {
                md.append(String.format(Locale.ROOT, "%nThe same server knocking the client about (%d seeds, every "
                        + "scenario of the set together):%n%n", SEEDS))
                        .append("| What the server does | Scenarios | Ticks | Judged | Strict | PredictionA failures "
                                + "| Flags |\n|---|---:|---:|---:|---:|---:|---|\n");
            }
            for (Map.Entry<Integer, List<Result>> e : EVENTS.entrySet()) {
                long ticks = 0;
                long judged = 0;
                long strict = 0;
                long failures = 0;
                Map<CheckType, Integer> flags = new EnumMap<>(CheckType.class);
                for (Result r : e.getValue()) {
                    ticks += r.ticks;
                    judged += r.judged;
                    strict += r.strict;
                    failures += r.failures;
                    r.flags.forEach((c, n) -> flags.merge(c, n, Integer::sum));
                }
                md.append(String.format(Locale.ROOT, "| %s | %d | %d | %d | %d | %d | %s |%n", eventNames(e.getKey()),
                        e.getValue().size(), ticks, judged, strict, failures, flags.isEmpty() ? "none" : flags));
                detailed.addAll(e.getValue());
            }
        }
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
