package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.blocks.ClickEffects;
import com.rajozost.anticheat.core.blocks.OwnBody;
import com.rajozost.anticheat.core.blocks.PlayerBlocks;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.movement.BlockHardness;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import net.minecraft.server.AxisAlignedBB;
import net.minecraft.server.Block;
import net.minecraft.server.BlockPosition;
import net.minecraft.server.DispenserRegistry;
import net.minecraft.server.EnumDirection;
import net.minecraft.server.IBlockData;
import net.minecraft.server.Item;
import net.minecraft.server.ItemStack;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongConsumer;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Blocks that change on the client's time: the legit vanilla 1.8.9 client digs, places and clicks blocks around itself
 * (its own world changes at once, by vanilla's own {@code ItemBlock} and {@code onBlockActivated}, before the move of
 * the same tick), and a server 1-2 ticks away each way carries them out, refuses them, breaks a block a few ticks
 * late, or lets another player change blocks near it. The server's answers and changes ({@code S23}) reach the client
 * in order with a transaction every tick.
 *
 * <p>PredictionA reads the server's world through {@link BlockSync}, marked as {@code InboundBridge},
 * {@code ClientBlockChanges}, {@code OutboundBridge} and {@code WallService} mark it, and judges on the main thread
 * at the start of the server's tick, before the packets that arrived since are handled. {@link View#state} is
 * {@code BukkitPredictionWorld.read} without pistons. Nothing may flag.
 */
class BlockChangesTest {

    private static final int DIG = 1;
    private static final int PLACE = 2;
    private static final int CLICK = 4;
    private static final int REFUSE = 8;
    private static final int OTHERS = 16;
    private static final int LATE = 32;
    private static final int JITTER = 64;
    /** Up to a hundred blocks at once, some only sent a tick later (WorldEdit, an explosion, a regenerating arena). */
    private static final int MASS = 128;
    /** PredictionA reads {@code PlayerBlocks} instead of {@link BlockSync}, compared with the client's own blocks. */
    private static final int OWN = 256;
    /** Columns the client loses and gets again, also its own, after which a teleport puts it above the blocks. */
    private static final int COLUMNS = 512;
    /** What is placed reaches past the two cells the server answers a click for, and {@code Unanswered} sends the rest. */
    private static final int FAR = 1024;
    /** Buckets and lily pads used in the air, which the server answers with no block; {@code Unanswered} does. */
    private static final int USE = 2048;
    /** Somebody else sets a block where the player stands, one it gets stuck in ({@link StuckTest}). */
    static final int TRAP = 4096;
    /** Every other item the client sets a block with itself ({@code ShapedItems}), and some it leaves to the server. */
    private static final int SHAPED = 8192;
    private static final int[] TRAPS = {145 << 4, 145 << 4 | 1, 54 << 4 | 2, 78 << 4 | 3, 78 << 4 | 7, 44 << 4, 44 << 4 | 8,
            53 << 4, 53 << 4 | 5, 85 << 4, 102 << 4, 139 << 4, 1 << 4, 12 << 4, 118 << 4, 154 << 4, 88 << 4, 30 << 4, 0, 0, 0};
    private static final String[] NAMES = {"dig", "place", "click", "refuse", "others", "late", "jitter", "mass", "own",
            "columns", "far", "use", "trap", "shaped"};
    private static final int[] SETS = {DIG, PLACE, OTHERS, DIG | REFUSE, PLACE | REFUSE, DIG | LATE, DIG | PLACE,
            CLICK | REFUSE, DIG | PLACE | CLICK | REFUSE | OTHERS | LATE | JITTER};
    private static final int[] MASS_SETS = {MASS, MASS | JITTER,
            DIG | PLACE | CLICK | REFUSE | OTHERS | LATE | JITTER | MASS, COLUMNS, COLUMNS | OTHERS | JITTER,
            COLUMNS | DIG | PLACE | CLICK | REFUSE | OTHERS | LATE | JITTER | MASS};
    private static final int[] FAR_SETS = {FAR | PLACE, FAR | PLACE | REFUSE, FAR | PLACE | CLICK | REFUSE | JITTER,
            FAR | PLACE | REFUSE | OTHERS | LATE | JITTER};
    private static final int[] USE_SETS = {USE, USE | REFUSE, USE | REFUSE | JITTER, USE | PLACE | REFUSE | OTHERS | JITTER};
    private static final int[] SHAPED_SETS = {SHAPED | PLACE, SHAPED | PLACE | REFUSE, SHAPED | DIG | PLACE | REFUSE | JITTER,
            SHAPED | DIG | PLACE | CLICK | REFUSE | OTHERS | LATE | JITTER};
    private static final int[] USE_ITEMS = {325, 325, 326, 326, 327, 111};
    private static final long TICK = VanillaClientTest.TICK;
    private static final int TICKS = VanillaClientTest.TICKS;
    private static final int SELF = VanillaClientTest.SELF;
    private static final int OTHER = 2;
    /** A floor nobody digs through, under every scenario's own. */
    private static final int BOTTOM = 58;
    private static final int BEDROCK = 7;
    /** Items placed: the plain blocks builders use most, then shapes PredictionA follows less. */
    private static final int[] ITEMS = {1, 1, 1, 24, 35, 20, 79, 165, 30, 44, 85, 53, 65, 88, 96, 102, 171, 78};
    /** Doors, tall plants, beds (which a client leaves to the server) and snow layers. */
    private static final int[] FAR_ITEMS = {324, 324, 330, 427, 431, 175, 355, 78, 1};
    private static final int[] SHAPED_ITEMS = {29, 33, 44, 46, 50, 53, 54, 67, 69, 76, 81, 85, 96, 101, 102, 106, 107, 108, 109,
            111, 113, 114, 116, 120, 122, 126, 126, 128, 130, 131, 134, 135, 136, 139, 145, 145, 146, 148, 151, 154, 156, 160,
            163, 164, 167, 170, 180, 182, 182, 183, 184, 185, 186, 187, 188, 189, 190, 191, 192, 259, 259, 287, 290, 295, 323,
            328, 331, 338, 351, 354, 356, 361, 372, 379, 380, 383, 385, 390, 391, 397, 404, 416, 425};
    private static final int[] KINDS = {0, 0, 1 << 4, 24 << 4, 44 << 4, 85 << 4, 30 << 4, 65 << 4 | 2, 53 << 4 | 1, 9 << 4};
    private static final List<Tally> RESULTS = Collections.synchronizedList(new ArrayList<>());

    @BeforeAll
    static void bootstrap() {
        DispenserRegistry.c();
    }

    private static final class Tally {
        final VanillaClientTest.Result result;
        long digs;
        long places;
        long clicks;
        long refused;
        long others;
        /** Ticks the client's box or the cells under it held another state than the server's world. */
        long differs;
        final ClientTruth.Count truth = new ClientTruth.Count();

        Tally(String name) {
            result = new VanillaClientTest.Result(name);
        }
    }

    private static String names(int events) {
        StringBuilder sb = new StringBuilder();
        IntStream.range(0, NAMES.length).filter(i -> (events & 1 << i) != 0)
                .forEach(i -> sb.append(sb.length() > 0 ? "+" : "").append(NAMES[i]));
        return sb.toString();
    }

    /** Runs that flagged once and lie beyond the seeds CI plays: scenario and events, seed. */
    private static final String[] RARE = {
        "water others | 21",
        "water place+refuse | 26 7312",
        "ice dig+place+click+refuse+others+late+jitter | 39",
        "shapes place+refuse | 101",
        "shapes others | 12",
        "web dig+late | 111",
        "doors-trapdoors dig+place+click+refuse+others+late+jitter | 102",
        "web dig+place | 301",
        "terrain dig+place+click+refuse+others+late+jitter | 314",
        "shapes dig+place+click+refuse+others+late+jitter | 412",
        "ice others | 7010",
        "doors-trapdoors dig+refuse | 7102",
        "fences-panes-walls dig+place | 8007",
        "fences-panes-walls others | 7503",
        "web dig+place+click+refuse+others+late+jitter | 8009",
        "stone dig+place+click+refuse+others+late+jitter | 13068",
        "terrain place+refuse | 13015",
        "doors-trapdoors place | 13040",
        "ice dig+place+click+refuse+others+late+jitter+own | 140",
        "water dig+place+click+refuse+others+late+jitter+own | 143",
        "water dig+late+own | 254",
        "terrain mass+own | 251",
        "slime mass+own | 217",
        "slime dig+place+click+refuse+others+late+jitter+mass+own | 128 229",
        "ladders dig+place+click+refuse+others+late+jitter+mass+own+columns | 705 31021",
        "fences-panes-walls dig+place+click+refuse+others+late+jitter+mass+own+columns | 502 701",
        "shapes place+refuse+own+far | 14",
        "shapes place+refuse+others+jitter+own+use | 13 31033",
        "stone dig+place+click+refuse+others+late+jitter+mass+own+columns | 16",
        "fences-panes-walls jitter+mass+own | 22",
        "ice dig+place+click+refuse+others+late+jitter+mass+own+columns | 32",
        "ladders place+own | 59",
        "shapes own+use | 31082",
        "shapes place+refuse+own | 31108",
        "slime dig+place+click+refuse+others+late+jitter+mass+own+columns | 9001 31029 31061",
        "ladders dig+place+click+refuse+others+late+jitter+mass+own | 31030 31060",
        "shapes jitter+mass+own | 31032",
        "stone place+refuse+others+jitter+own+use | 31031",
        "ladders refuse+own+use | 31065",
        "web dig+place+click+refuse+others+late+jitter+mass+own+columns | 31034"
    };

    @TestFactory
    Stream<DynamicTest> blockChangesFlagNothing() {
        return runs(SETS);
    }

    /** The same with each player's own blocks: never a wrong one, and PredictionA still flags nothing. */
    @TestFactory
    Stream<DynamicTest> ownBlocksAreTheClients() {
        return runs(Stream.of(SETS, MASS_SETS, FAR_SETS, USE_SETS, SHAPED_SETS).flatMapToInt(IntStream::of).map(e -> e | OWN).toArray());
    }

    private static Stream<DynamicTest> runs(int[] sets) {
        return runs(Stream.of("stone", "ice", "steps", "terrain", "shapes", "web", "water", "doors-trapdoors",
                "fences-panes-walls", "slime", "ladders"), sets);
    }

    static Stream<DynamicTest> runs(Stream<String> scenarios, int[] sets) {
        return scenarios
                .flatMap(name -> IntStream.of(sets).mapToObj(e -> name + " " + names(e) + " " + e))
                .filter(n -> VanillaClientTest.ONLY.isEmpty() || n.startsWith(VanillaClientTest.ONLY))
                .map(n -> DynamicTest.dynamicTest(n.substring(0, n.lastIndexOf(' ')), () -> {
                    Tally t = new Tally(n.substring(0, n.lastIndexOf(' ')));
                    int events = Integer.parseInt(n.substring(n.lastIndexOf(' ') + 1));
                    IntStream.concat(IntStream.range(VanillaClientTest.FIRST, VanillaClientTest.SEEDS),
                            VanillaClientTest.rare(RARE, t.result.name)).forEach(seed -> new Run(
                                    VanillaClientTest.scenario(n.substring(0, n.indexOf(' '))), seed, events, t).play());
                    RESULTS.add(t);
                    VanillaClientTest.Result r = t.result;
                    r.flags.remove(CheckType.KILLAURA_H);
                    if (t.truth.wrong > 0) {
                        fail(r.name + ": " + t.truth + ": " + t.truth.first);
                    }
                    if (!r.flags.isEmpty() || r.failures > 0) {
                        fail(r.name + " flagged " + r.flags + " (PredictionA failures " + r.failures + " of "
                                + r.judged + " judged): " + r.details);
                    }
                }));
    }

    @AfterAll
    static void report() {
        long[] sum = new long[9];
        ClientTruth.Count truth = new ClientTruth.Count();
        for (Tally t : RESULTS) {
            long[] v = {t.result.ticks, t.result.judged, t.result.strict, t.result.failures, t.digs, t.places,
                    t.clicks, t.others, t.differs};
            truth.add(t.truth);
            for (int i = 0; i < v.length; i++) {
                sum[i] += v[i];
            }
            System.out.println(String.format(Locale.ROOT, "BLOCKS %-60s judged %.3f strict %.3f failures %d digs %d "
                            + "places %d clicks %d refused %d others %d differs %d", t.result.name,
                    (double) v[1] / v[0], (double) v[2] / v[0], v[3], v[4], v[5], v[6], t.refused, v[7], v[8]));
        }
        System.out.println(String.format(Locale.ROOT, "Blocks changing on the client's time: %d runs, %d ticks, %d "
                + "judged, %d strictly, %d failures; %d digs, %d places, %d clicks, %d changes by others; %d ticks at "
                + "blocks the server held differently", RESULTS.size(), sum[0], sum[1], sum[2], sum[3], sum[4], sum[5],
                sum[6], sum[7], sum[8]));
        System.out.println("Own blocks: " + truth);
    }

    /** {@code RecentChanges}: the last change of a block by a block event. */
    private static final class Change {
        final int by;
        final long nanos;
        final int prior;

        Change(int by, long nanos, int prior) {
            this.by = by;
            this.nanos = nanos;
            this.prior = prior;
        }
    }

    static int state(VanillaWorld w, BlockPosition p) {
        if (p.getY() < 0 || p.getY() > 255) {
            return 0;
        }
        IBlockData d = w.getType(p);
        int id = Block.getId(d.getBlock());
        return id == 0 ? 0 : id << 4 | d.getBlock().toLegacyData(d);
    }

    /** {@code BukkitPredictionWorld} over the server's world. */
    private static final class View implements PredictionWorld, BlockSync.StartBreaks {
        final VanillaWorld world;
        final BlockSync sync;
        /** What it reads instead, or null. */
        PlayerBlocks own;
        final Map<BlockPosition, Change> recent = new HashMap<>();
        long now;
        private long acked;
        private long tickNanos;

        View(VanillaWorld world, BlockSync sync) {
            this.world = world;
            this.sync = sync;
        }

        void mark(BlockPosition p, int by, long nanos, int prior) {
            Change last = recent.get(p);
            boolean second = last != null && nanos - last.nanos < BlockSync.WINDOW_NANOS;
            recent.put(p, new Change(by, nanos, second ? -1 : prior));
        }

        @Override
        public void at(long ackedSequence) {
            at(ackedSequence, tickNanos);
        }

        @Override
        public void at(long ackedSequence, long tickNanos) {
            if (tickNanos != this.tickNanos) {
                sync.clientTick();
            }
            acked = ackedSequence;
            this.tickNanos = tickNanos;
        }

        @Override
        public int state(int x, int y, int z) {
            if (y < 0 || y > 255) {
                return 0;
            }
            if (own != null) {
                return own.state(x, y, z, acked, tickNanos);
            }
            BlockPosition p = new BlockPosition(x, y, z);
            int world = BlockChangesTest.state(this.world, p);
            int state = BlockShapes.dataMatters(world >>> 4) ? world : world & ~15;
            Change c = recent.get(p);
            if (c != null && now - c.nanos < BlockSync.WINDOW_NANOS && c.by != SELF) {
                if (c.prior < 0) {
                    return UNKNOWN;
                }
                int sent = sync.otherChange(x, y, z, state, c.prior, c.nanos, acked, now);
                return sent < 0 ? UNKNOWN : sent > 0 ? state : BlockStates.either(state, c.prior);
            }
            int client = sync.clientState(x, y, z, state, this, acked, now, tickNanos);
            return client < 0 ? UNKNOWN : client;
        }

        @Override
        public long decidedBy(int x, int y, int z) {
            return own == null ? 0L : own.decidedBy(x, y, z, acked, tickNanos);
        }

        @Override
        public boolean columnLoaded(int x, int z) {
            return own == null || own.column(x, z, acked, tickNanos) != PlayerBlocks.EMPTY;
        }

        @Override
        public long columnDecidedBy(int x, int z) {
            return own == null ? 0L : own.columnDecidedBy(x, z, acked, tickNanos);
        }

        @Override
        public boolean mayBreakAtStart(int state) {
            return BlockHardness.mayBreakAtStart(state >> 4, -1);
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
            return 0;
        }
    }

    private static final class Run {
        private final Scenario scenario;
        private final int seed;
        private final int events;
        private final Tally tally;
        private final VanillaClientTest.Result result;
        private final Random r;
        private final VanillaWorld world = new VanillaWorld();
        private final VanillaWorld server = new VanillaWorld();
        private final VanillaPlayer v;
        private final VanillaPlayer sv;
        private final Scenario.Keys keys;
        private final PlayerContext ctx;
        private final PredictionChecks prediction;
        private final BlockSync sync = new BlockSync();
        private final View view = new View(server, sync);
        private ClientTruth truth;
        private final Random looks = new Random(5381L);
        private final StringBuilder recent = new StringBuilder();
        private int tick;

        private final Map<Integer, List<Runnable>> toClient = new HashMap<>();
        private final Map<Integer, List<LongConsumer>> toServer = new HashMap<>();
        private final List<Runnable> written = new ArrayList<>();
        private List<LongConsumer> out = new ArrayList<>();
        /** What the main thread handles in its next tick, and later ones by tick. */
        private final List<LongConsumer> main = new ArrayList<>();
        private final Map<Integer, List<LongConsumer>> later = new HashMap<>();
        private final Set<BlockPosition> dirty = new LinkedHashSet<>();
        /** Columns the client was not sent, or that were taken from it, and when it gets them back. */
        private final Map<Long, Integer> gone = new HashMap<>();
        private int serverTick;
        private int tickNow;
        /** The server tick of a teleport after a column came back. */
        private int again = -1;
        /** The player lets go of the keys after a teleport. */
        private int idleUntil;
        private int due;
        private short nextId = -2;

        Run(Scenario s, int seed, int events, Tally tally) {
            this.scenario = s;
            this.seed = seed;
            this.events = events;
            this.tally = tally;
            this.result = tally.result;
            this.r = new Random(s.name.hashCode() * 31L + seed + 104729L * events);
            long layout = r.nextLong();
            this.v = PhysicsOracleTest.setUp(s, new Random(layout), world, new PhysicsOracleTest.States());
            this.sv = PhysicsOracleTest.setUp(s, new Random(layout), server, new PhysicsOracleTest.States());
            for (int x = -16; x <= 16; x++) {
                for (int z = -16; z <= 16; z++) {
                    world.set(x, BOTTOM, z, BEDROCK, 0);
                    server.set(x, BOTTOM, z, BEDROCK, 0);
                }
            }
            world.pushable = v;
            server.pushable = sv;
            truth = new ClientTruth(server, dirty, tally.truth, "seed " + seed, seed % 4 == 3 ? 200 : 0);
            truth.world.near((int) v.locX, (int) v.locY, (int) v.locZ);
            view.own = (events & OWN) != 0 ? truth.player : null;
            this.keys = s.new Keys(r);
            CheckConfig cfg = CheckConfig.defaults();
            ViolationSink sink = viol -> {
                result.flags.merge(viol.check, 1, Integer::sum);
                if (result.details.size() < 3) {
                    result.details.add("seed " + seed + " tick " + tick + " " + viol.check + " " + viol.detail
                            + (VanillaClientTest.DEBUG ? "\n" + around() + recent : ""));
                }
            };
            this.prediction = new PredictionChecks(() -> cfg, sink);
            this.ctx = new PlayerContext(new UUID(1L, seed), "oracle");
            ctx.addTickListener(new TimerChecks(() -> cfg, sink));
            ctx.addListeners(prediction);
        }

        void play() {
            long start = 1_000_000_000L;
            join(start);
            start += TICK / 2 + BlockSync.WINDOW_NANOS;
            int up = 1 + r.nextInt(2);
            int down = 1 + r.nextInt(2);
            int clientTicks = TICKS + VanillaClientTest.FLUSH;
            for (int i = 0; i < clientTicks + up + 1; i++) {
                serverTick = i;
                if (i < clientTicks) {
                    out = new ArrayList<>();
                    clientTick(i);
                    toServer.put(i + up, out);
                    if (i < TICKS) {
                        result.ticks++;
                    }
                }
                long n = start + (i + 1) * TICK;
                for (LongConsumer c : toServer.getOrDefault(i, Collections.emptyList())) {
                    c.accept(n);
                    n += 1_000L;
                }
                toServer.remove(i);
                serverTick(start + (i + 1) * TICK + TICK / 2);
                for (Runnable p : written) {
                    int stall = (events & JITTER) != 0 && r.nextInt(25) == 0 ? 1 + r.nextInt(3) : 0;
                    due = Math.max(due, i + down + stall);
                    toClient.computeIfAbsent(due, x -> new ArrayList<>()).add(p);
                }
                written.clear();
            }
            result.judged += prediction.judged();
            result.strict += prediction.strict();
            result.failures += prediction.failures();
            result.maxOffset = Math.max(result.maxOffset, prediction.maxPassed());
        }

        private void join(long nanos) {
            ctx.serverJoinGame(nanos, SELF);
            ctx.serverGameMode(nanos, ConnectionEvents.GAME_MODE_SURVIVAL);
            ctx.serverHealth(nanos, 20.0F, 20);
            ctx.serverAbilities(nanos, 0, 0.05F, 0.1F);
            ctx.serverMovementSpeed(nanos, 0.10000000149011612D, new long[0], new long[0], new double[0], new int[0]);
            for (int x = -3; x <= 3; x++) {
                for (int z = -3; z <= 3; z++) {
                    sync.chunkLoaded(x, z, ctx.latency().sentSequence(), nanos);
                }
            }
            ctx.serverPlayerPosLook(nanos, v.locX, v.locY, v.locZ, 0.0F, 0.0F, 0);
            ctx.serverTransaction(nanos, 0, (short) -1, false);
            ctx.clientTransaction(nanos + 1L, 0, (short) -1, true);
            ctx.clientFlying(nanos + 2L, true, v.locX, v.locY, v.locZ, true, 0.0F, 0.0F, false);
        }

        // ---- the client ---------------------------------------------------------------------------------------------

        private double lastX;
        private double lastY;
        private double lastZ;
        private float lastYaw;
        private float lastPitch;
        private int positionTicks;
        private boolean clientSprint;
        private boolean clientSneak;
        private BlockPosition digging;
        private int digLeft;

        /** A cell near the player: its own column and those beside it, from two below the feet to the head. */
        private BlockPosition near() {
            return new BlockPosition(Math.floor(v.locX) + r.nextInt(5) - 2,
                    Math.max(BOTTOM, Math.floor(v.locY) + r.nextInt(5) - 2), Math.floor(v.locZ) + r.nextInt(5) - 2);
        }

        private void clientTick(int t) {
            int from = recent.length();
            recent.append("  t").append(t);
            tickNow = t;
            for (Runnable p : toClient.getOrDefault(t, Collections.emptyList())) {
                p.run();
            }
            toClient.remove(t);
            // Minecraft.runTick: the clicks before the player's tick.
            if (digging != null) {
                digTick();
            } else if ((events & DIG) != 0 && r.nextInt(6) == 0) {
                startDig();
            } else if ((events & PLACE) != 0 && r.nextInt(6) == 0) {
                int[] items = (events & FAR) != 0 ? FAR_ITEMS : (events & SHAPED) != 0 ? SHAPED_ITEMS : ITEMS;
                click(items[r.nextInt(items.length)]);
            } else if ((events & CLICK) != 0 && r.nextInt(6) == 0) {
                click(0);
            }
            if ((events & USE) != 0 && r.nextInt(6) == 0) {
                useInAir(USE_ITEMS[r.nextInt(USE_ITEMS.length)]);
            }
            Scenario.Input in = keys.next(v.locX, v.locZ);
            // The clicks were made along the last yaw here; a real client turns between ticks.
            float clickYaw = v.yaw;
            v.yaw = in.yaw;
            v.forwardKey = in.forward;
            v.strafeKey = in.strafe;
            v.jumpKey = in.jump;
            v.sneakKey = in.sneak;
            v.sprintKey = in.sprint;
            if (t < idleUntil) {
                v.forwardKey = 0;
                v.strafeKey = 0;
                v.jumpKey = false;
                v.sneakKey = false;
                v.sprintKey = false;
            }
            Object blocks = truth.before(world, v.locX, v.locY, v.locZ);
            if (scenario.shared) {
                VanillaClientTest.look(world, v, looks);
            }
            v.tick();
            if (differs()) {
                tally.differs++;
            }
            boolean sprinting = v.isSprinting();
            if (sprinting != clientSprint) {
                clientSprint = sprinting;
                out.add(n -> ctx.clientEntityAction(n, sprinting ? ConnectionEvents.ACTION_START_SPRINTING
                        : ConnectionEvents.ACTION_STOP_SPRINTING));
            }
            boolean sneaking = v.isSneaking();
            if (sneaking != clientSneak) {
                clientSneak = sneaking;
                out.add(n -> {
                    ctx.clientEntityAction(n, sneaking ? ConnectionEvents.ACTION_START_SNEAKING
                            : ConnectionEvents.ACTION_STOP_SNEAKING);
                    main.add(m -> sv.setSneaking(sneaking));
                });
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
            if (VanillaClientTest.DEBUG) {
                recent.append(String.format(Locale.ROOT, " | %s | %s %s %s mot %s %s %s ground %b%s%n", in, x, y, z,
                        v.motX, v.motY, v.motZ, ground, moved ? " SENT" : ""));
                if (recent.length() > 60000) {
                    recent.delete(0, recent.indexOf("\n", 30000) + 1);
                }
            } else {
                recent.setLength(from);
            }
            out.add(n -> {
                tick = t;
                truth.player.flying(clickYaw, pitch, n);
                truth.sent(blocks, ctx.latency().ackedSequence(), n);
                ctx.clientFlying(n, moved, x, y, z, rotated, yaw, pitch, ground);
                if (moved) {
                    main.add(m -> sv.setLocation(x, y, z, yaw, pitch));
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
        }

        /** Debug: the cells near the client whose client, server and predicted states are not all the same. */
        private String around() {
            StringBuilder sb = new StringBuilder();
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = -2; dy <= 3; dy++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        BlockPosition p = new BlockPosition(Math.floor(v.locX) + dx, Math.floor(v.locY) + dy,
                                Math.floor(v.locZ) + dz);
                        int c = state(world, p);
                        int s = state(server, p);
                        int w = view.state(p.getX(), p.getY(), p.getZ());
                        if (c != s || (BlockShapes.dataMatters(s >>> 4) ? s : s & ~15) != w) {
                            sb.append("  ").append(p).append(" client ").append(c >>> 4).append(':').append(c & 15)
                                    .append(" server ").append(s >>> 4).append(':').append(s & 15).append(" view ")
                                    .append(Integer.toHexString(w)).append('\n');
                        }
                    }
                }
            }
            return sb.toString();
        }

        /** Sets a box of one block near the client. */
        private void mass() {
            int state = KINDS[r.nextInt(KINDS.length)];
            int x0 = (int) Math.floor(v.locX) - 3 + r.nextInt(4);
            int y0 = Math.max(BOTTOM + 1, (int) Math.floor(v.locY) - 2 + r.nextInt(5));
            int z0 = (int) Math.floor(v.locZ) - 3 + r.nextInt(4);
            int wide = 2 + r.nextInt(6);
            int high = 1 + r.nextInt(3);
            for (int i = 0; i < wide * wide * high; i++) {
                BlockPosition p = new BlockPosition(x0 + i % wide, y0 + i / (wide * wide), z0 + i / wide % wide);
                if (state(server, p) >>> 4 != BEDROCK && state(server, p) != state) {
                    server.set(p.getX(), p.getY(), p.getZ(), state >>> 4, state & 15);
                    dirty.add(p);
                }
            }
        }

        /** {@code PlayerChunkMap.flush}: per chunk an {@code S22}, or from 64 blocks its sections. */
        private void flush(long n) {
            Map<Long, List<BlockPosition>> chunks = new LinkedHashMap<>();
            for (BlockPosition p : dirty) {
                if (gone.containsKey(column(p.getX() >> 4, p.getZ() >> 4))) {
                    continue;
                }
                chunks.computeIfAbsent((long) (p.getX() >> 4) << 32 | p.getZ() >> 4 & 0xFFFFFFFFL, k -> new ArrayList<>())
                        .add(p);
            }
            for (List<BlockPosition> blocks : chunks.values()) {
                if (blocks.size() >= 64) {
                    sections(n, blocks);
                    continue;
                }
                truth.player.packet(n);
                int from = written.size();
                for (BlockPosition p : blocks) {
                    send(n, p);
                }
                List<Runnable> packet = new ArrayList<>(written.subList(from, written.size()));
                written.subList(from, written.size()).clear();
                written.add(() -> packet.forEach(Runnable::run));
            }
            dirty.clear();
        }

        private long column(int x, int z) {
            return (long) x << 32 | z & 0xFFFFFFFFL;
        }

        /** {@code PlayerChunkMap}: a column taken from the client ({@code S21} without sections) or sent to it. */
        private void columns(long n) {
            for (long c : new ArrayList<>(gone.keySet())) {
                if (gone.get(c) == serverTick + 1 && r.nextBoolean()) {
                    // As a teleport to a place whose column comes a tick later.
                    teleport(n);
                }
                if (gone.get(c) <= serverTick) {
                    gone.remove(c);
                    int cx = (int) (c >> 32);
                    int cz = (int) c;
                    boolean under = (int) Math.floor(sv.locX) >> 4 == cx && (int) Math.floor(sv.locZ) >> 4 == cz;
                    truth.player.columnSent(cx, cz, true, ctx.latency().sentSequence(), n);
                    Map<BlockPosition, Integer> sent = content(cx, cz, 0xFF);
                    written.add(() -> {
                        recent.append(" COLUMN ").append(cx).append(',').append(cz);
                        world.column(cx, cz, true);
                        sent.forEach((p, s) -> world.set(p.getX(), p.getY(), p.getZ(), s >>> 4, s & 15));
                    });
                    if (under) {
                        // Out of the ground it sank into: at once, or when the server has seen that.
                        again = serverTick + r.nextInt(4);
                    }
                }
            }
            if (again == serverTick) {
                teleport(n + 1_000L);
            }
            if (r.nextInt(30) == 0) {
                int cx = (int) Math.floor(sv.locX + r.nextInt(5) - 2) >> 4;
                int cz = (int) Math.floor(sv.locZ + r.nextInt(5) - 2) >> 4;
                if (gone.putIfAbsent(column(cx, cz), serverTick + 1 + r.nextInt(12)) == null) {
                    truth.player.columnSent(cx, cz, false, ctx.latency().sentSequence(), n);
                    written.add(() -> {
                        recent.append(" GONE ").append(cx).append(',').append(cz);
                        world.column(cx, cz, false);
                    });
                }
            }
        }

        /** To the first place above the player with room for it. */
        private void teleport(long n) {
            double x = sv.locX;
            double z = sv.locZ;
            int top = BOTTOM + 1;
            for (int y = BOTTOM + 1; y < BOTTOM + 30; y++) {
                for (int i = 0; i < 9; i++) {
                    if (state(server, new BlockPosition(Math.floor(x) + i % 3 - 1, y, Math.floor(z) + i / 3 - 1)) != 0) {
                        top = y + 2;
                    }
                }
            }
            // Onto the ground, or a block above it.
            double y = r.nextBoolean() && sv.world.getCubes(sv, new AxisAlignedBB(x - 0.3D, top - 1.0D, z - 0.3D, x + 0.3D,
                    top + 0.8D, z + 0.3D)).isEmpty() ? top - 1.0D : top;
            ctx.serverPlayerPosLook(n, x, y, z, 0.0F, 0.0F, 0);
            written.add(() -> {
                recent.append(" S08 ").append(x).append(' ').append(y).append(' ').append(z);
                v.serverTeleport(x, y, z, 0.0F, 0.0F);
                double ay = v.getBoundingBox().b;
                idleUntil = r.nextInt(3) == 0 ? 0 : tickNow + r.nextInt(16);
                out.add(m -> {
                    truth.player.flying(0.0F, 0.0F, m);
                    ctx.clientFlying(m, true, x, ay, z, true, 0.0F, 0.0F, false);
                    main.add(l -> sv.setLocation(x, ay, z, 0.0F, 0.0F));
                });
            });
        }

        private Map<BlockPosition, Integer> content(int cx, int cz, int mask) {
            Map<BlockPosition, Integer> sent = new HashMap<>();
            for (int sy = 0; sy < 16; sy++) {
                for (int i = 0; (mask >> sy & 1) != 0 && i < 4096; i++) {
                    BlockPosition p = new BlockPosition(cx << 4 | i & 15, sy << 4 | i >> 8, cz << 4 | i >> 4 & 15);
                    sent.put(p, state(server, p));
                }
            }
            return sent;
        }

        /** An {@code S21} with every section of the chunk that has one of the blocks. */
        private void sections(long n, List<BlockPosition> blocks) {
            int cx = blocks.get(0).getX() >> 4;
            int cz = blocks.get(0).getZ() >> 4;
            int mask = 0;
            for (BlockPosition p : blocks) {
                mask |= 1 << (p.getY() >> 4);
            }
            sync.chunkUpdated(cx, cz, mask, ctx.latency().sentSequence(), n);
            truth.player.sectionsSent(cx, cz, mask, ctx.latency().sentSequence(), n);
            Map<BlockPosition, Integer> sent = content(cx, cz, mask);
            written.add(() -> sent.forEach((p, s) -> world.set(p.getX(), p.getY(), p.getZ(), s >>> 4, s & 15)));
        }

        private boolean differs() {
            int bx = (int) Math.floor(v.locX);
            int by = (int) Math.floor(v.locY);
            int bz = (int) Math.floor(v.locZ);
            for (int y = by - 1; y <= by + 1; y++) {
                BlockPosition p = new BlockPosition(bx, y, bz);
                if (state(world, p) != state(server, p)) {
                    return true;
                }
            }
            return false;
        }

        /** {@code PlayerControllerMP.clickBlock}: a block that breaks at once goes with the START. */
        private void startDig() {
            BlockPosition p = near();
            Block b = world.getType(p).getBlock();
            int id = Block.getId(b);
            // Not bedrock, a door (its other half follows on the server only), a liquid or a bed.
            if (id == 0 || id >= 7 && id <= 11 || ClickEffects.activatable(id) && id != 96 && id != 107 && id != 92) {
                return;
            }
            float damage = b.getDamage(v, world, p);
            tally.digs++;
            recent.append(" START ").append(p).append(' ').append(id);
            if (damage >= 1.0F) {
                dig(p, false);
                world.setAir(p);
                return;
            }
            dig(p, false);
            digging = p;
            // The tool is not modelled: how long the dig takes is.
            digLeft = 1 + r.nextInt(8);
        }

        private void digTick() {
            BlockPosition p = digging;
            if (world.getType(p).getBlock() == net.minecraft.server.Blocks.AIR || r.nextInt(12) == 0) {
                digging = null;
                out.add(n -> {
                    ctx.clientDigging(n, 1);
                    sync.blockDug(p.getX(), p.getY(), p.getZ(), false, true, -1, ctx.latency().sentSequence(), n,
                            ctx.latency().ackedSequence());
                });
                recent.append(" ABORT");
                return;
            }
            if (--digLeft > 0) {
                return;
            }
            digging = null;
            dig(p, true);
            recent.append(" FINISH");
            world.setAir(p);
        }

        /** {@code C07} START or FINISH, as {@code InboundBridge} marks it. */
        private void dig(BlockPosition p, boolean finish) {
            boolean breaks = finish || world.getType(p).getBlock().getDamage(v, world, p) >= 1.0F;
            out.add(n -> {
                ctx.clientDigging(n, finish ? 2 : 0);
                sync.blockDug(p.getX(), p.getY(), p.getZ(), finish, true, state(server, p),
                        ctx.latency().sentSequence(), n,
                        ctx.latency().ackedSequence());
                truth.player.dug(p.getX(), p.getY(), p.getZ(), finish, false, ctx.latency().ackedSequence(), n);
                main.add(m -> {
                    if (!breaks) {
                        return;
                    }
                    if ((events & LATE) != 0 && finish && r.nextInt(3) == 0) {
                        // PlayerInteractManager.a: a dig the server counts too short goes on until it is done.
                        later.computeIfAbsent(serverTick + 1 + r.nextInt(6), k -> new ArrayList<>())
                                .add(l -> serverBreak(l, p));
                        return;
                    }
                    serverBreak(m, p);
                });
            });
        }

        /** {@code PlayerInteractManager.breakBlock}. */
        private void serverBreak(long n, BlockPosition p) {
            int before = state(server, p);
            if (before == 0) {
                return;
            }
            if ((events & REFUSE) != 0 && r.nextInt(2) == 0) {
                tally.refused++;
                view.mark(p, SELF, n, -1);
                send(n, p);
                return;
            }
            view.mark(p, SELF, n, BlockShapes.dataMatters(before >>> 4) ? before : before & ~15);
            server.setAir(p);
            dirty.add(p);
        }

        /** {@code PlayerControllerMP.onPlayerRightClick} with {@code item} (0: an empty hand). */
        private void click(int item) {
            BlockPosition p = null;
            for (int k = 0; k < 20; k++) {
                BlockPosition c = near();
                int id = Block.getId(world.getType(c).getBlock());
                if (id != 0 && (id < 8 || id > 11) && (item != 0 || ClickEffects.activatable(id))) {
                    p = c;
                    break;
                }
            }
            if (p == null) {
                return;
            }
            BlockPosition at = p;
            EnumDirection side = EnumDirection.values()[r.nextInt(6)];
            float cx = r.nextInt(16) / 16.0F;
            float cy = r.nextInt(16) / 16.0F;
            float cz = r.nextInt(16) / 16.0F;
            int next = Block.getId(world.getType(p.shift(side)).getBlock());
            if (item == 78 && (events & FAR) == 0 && next != 0 && (next < 8 || next > 11) && next != 78) {
                // ItemSnow goes on to the cell behind a block that is no room for it. The server sends that one to nobody,
                // so a refused layer stays there for good without FAR.
                return;
            }
            if (item == 0) {
                tally.clicks++;
            } else {
                tally.places++;
            }
            boolean sneaking = clientSneak;
            recent.append(" CLICK ").append(at).append(' ').append(side).append(" item ").append(item);
            // The packet has sixteenths, cut off: the client itself clicked a little above, or just there.
            use(world, v, at, side, cx, cx < 0.25F ? cy : cy + 1.0F / 32.0F, cz, item, sneaking);
            out.add(n -> {
                ctx.clientBlockPlace(n, side.a());
                mark(n, at, side.a(), item);
                truth.player.clicked(at.getX(), at.getY(), at.getZ(), side.a(), cy, item, 0, ctx.self().sneaking(),
                        OwnBody.at(ctx, item, at.getX(), at.getY(), at.getZ(), side.a(), n), ctx.latency().ackedSequence(), n);
                main.add(m -> serverClick(m, at, side, cx, cy, cz, item));
            });
        }

        /** {@code PlayerControllerMP.sendUseItem}: the packet, then the client's own use along its look. */
        private void useInAir(int item) {
            v.pitch = r.nextInt(181) - 90;
            recent.append(" USE ").append(item).append(" pitch ").append(v.pitch);
            Item i = Item.getById(item);
            tally.clicks++;
            i.a(new ItemStack(i, 1), world, v);
            out.add(n -> {
                ctx.clientBlockPlace(n, ConnectionEvents.PLACE_FACE_USE_ITEM);
                truth.player.used(item, ctx.self().x(), ctx.self().y(), ctx.self().z(), ctx.latency().ackedSequence(), n);
                main.add(m -> serverUse(i));
            });
        }

        /** The server uses it too, along the look it had before that tick's packet, or refuses and says nothing. */
        private void serverUse(Item item) {
            if ((events & REFUSE) != 0 && r.nextInt(2) == 0) {
                tally.refused++;
                return;
            }
            Map<BlockPosition, Integer> before = new HashMap<>();
            for (int k = 0; k < 14 * 14 * 14; k++) {
                BlockPosition p = new BlockPosition(Math.floor(sv.locX) + k % 14 - 7, Math.floor(sv.locY) + k / 196 - 6,
                        Math.floor(sv.locZ) + k / 14 % 14 - 7);
                before.put(p, state(server, p));
            }
            item.a(new ItemStack(item, 1), server, sv);
            before.forEach((p, s) -> {
                if (state(server, p) != s) {
                    dirty.add(p);
                }
            });
        }

        /** {@code onBlockActivated} unless sneaking with an item, else {@code ItemStack.onItemUse}. */
        private boolean use(VanillaWorld w, VanillaPlayer p, BlockPosition at, EnumDirection side, float cx, float cy,
                float cz, int item, boolean sneaking) {
            IBlockData d = w.getType(at);
            if ((!sneaking || item == 0) && d.getBlock().interact(w, at, d, p, side, cx, cy, cz)) {
                return false;
            }
            if (item == 0) {
                return false;
            }
            Item i = Item.getById(item);
            return i.interactWith(new ItemStack(i, 1), p, w, at, side, cx, cy, cz);
        }

        /** {@code ClientBlockChanges.placed}. */
        private void mark(long now, BlockPosition p, int face, int held) {
            long sent = ctx.latency().sentSequence();
            long acked = ctx.latency().ackedSequence();
            int x = p.getX();
            int y = p.getY();
            int z = p.getZ();
            boolean sneaking = ctx.self().sneaking();
            int here = !sneaking || held == 0 ? BlockSync.ACTIVATE_HERE : BlockSync.ACTIVATE_NONE;
            int below = here == BlockSync.ACTIVATE_HERE ? BlockSync.ACTIVATE_BELOW : here;
            int ex = x + (face == 4 ? -1 : face == 5 ? 1 : 0);
            int ey = y + (face == 0 ? -1 : face == 1 ? 1 : 0);
            int ez = z + (face == 2 ? -1 : face == 3 ? 1 : 0);
            if (ClickEffects.inert(held)) {
                sync.blockClicked(x, y - 1, z, below, sent, now, acked);
                sync.blockClicked(x, y, z, here, sent, now, acked);
                sync.blockClicked(x, y + 1, z, BlockSync.ACTIVATE_NONE, sent, now, acked);
                sync.blockClicked(ex, ey, ez, BlockSync.ACTIVATE_NONE, sent, now, acked);
            } else if (ClickEffects.simplePlace(held)) {
                sync.blockClicked(x, y - 1, z, below, sent, now, acked);
                sync.blockClicked(x, y + 1, z, BlockSync.ACTIVATE_NONE, sent, now, acked);
                sync.blockPlaced(x, y, z, held << 4, here, sent, now, acked);
                sync.blockPlaced(ex, ey, ez, held << 4, BlockSync.ACTIVATE_NONE, sent, now, acked);
            } else {
                if (held == 78) {
                    sync.snowClicked(x, y, z, face, sent, now, acked);
                }
                sync.blockClicked(x, y - 1, z, below, sent, now, acked);
                sync.blockChanged(x, y, z, here, sent, now, acked);
                sync.blockClicked(x, y + 1, z, BlockSync.ACTIVATE_NONE, sent, now, acked);
                sync.blockChanged(ex, ey, ez, sent, now, acked);
                sync.blockChanged(ex, ey + 1, ez, sent, now, acked);
            }
        }

        // ---- the server ---------------------------------------------------------------------------------------------

        /** {@code PlayerConnection.a(PacketPlayInBlockPlace)}: the click, then both cells sent back. */
        private void serverClick(long n, BlockPosition p, EnumDirection side, float cx, float cy, float cz, int item) {
            boolean refuse = (events & REFUSE) != 0 && r.nextInt(2) == 0;
            BlockPosition next = p.shift(side);
            if (refuse && r.nextInt(3) == 0) {
                // Not handled at all (spawn protection, a teleport not answered yet): no event, both cells sent back.
                tally.refused++;
            } else if (!interactEvent(n, p, item, refuse && r.nextBoolean())) {
                tally.refused++;
                int id = Block.getId(server.getType(p).getBlock());
                if (id == 64 || id == 71 || id >= 193 && id <= 197) {
                    // CraftBukkit's PlayerInteractManager.interact: a denied door's other half is sent back too.
                    send(n, (state(server, p) & 8) == 0 ? p.up() : p.down());
                }
            } else {
                Map<BlockPosition, Integer> before = new HashMap<>();
                BlockPosition[] cells = {p.down(), p, p.up(), next, next.up(), next.down(), next.shift(side)};
                for (BlockPosition c : cells) {
                    before.put(c, state(server, c));
                }
                if (use(server, sv, p, side, cx, cy, cz, item, sv.isSneaking())) {
                    placeEvent(n, before, refuse, SELF);
                }
                for (Map.Entry<BlockPosition, Integer> e : before.entrySet()) {
                    if (state(server, e.getKey()) != e.getValue()) {
                        dirty.add(e.getKey());
                    }
                }
            }
            send(n, p);
            send(n, next);
        }

        /** {@code BlockChangeListener.onInteract}: false if the event denied the click. */
        private boolean interactEvent(long n, BlockPosition p, int item, boolean deny) {
            int s = state(server, p);
            int id = s >>> 4;
            if (ClickEffects.activatable(id) && !deny && (!sv.isSneaking() || item == 0)) {
                BlockPosition target = p;
                int act = ClickEffects.activation(s, true, false);
                if (act == ClickEffects.KEEPS && (s & 8) != 0 && (id == 64 || id >= 193 && id <= 197)) {
                    target = p.down();
                    s = state(server, target);
                    act = ClickEffects.activation(s, false, true);
                }
                if (act == ClickEffects.TOGGLES || act == ClickEffects.EATS) {
                    sync.activationSeen(target.getX(), target.getY(), target.getZ(), s);
                    view.mark(target, SELF, n, s);
                    return true;
                }
            }
            if (!(ClickEffects.inert(item) && !ClickEffects.activatable(id))) {
                view.mark(p, SELF, n, -1);
            }
            return !deny;
        }

        /** {@code BlockPlaceEvent} after the block is set, taken back if cancelled ({@code BlockChangeListener.onPlace}). */
        private void placeEvent(long n, Map<BlockPosition, Integer> before, boolean cancel, int by) {
            BlockPosition placed = null;
            for (Map.Entry<BlockPosition, Integer> e : before.entrySet()) {
                if (state(server, e.getKey()) != e.getValue()) {
                    placed = e.getKey();
                }
            }
            if (placed == null) {
                return;
            }
            int was = before.get(placed);
            boolean airLike = ClickEffects.airLike(was >>> 4);
            if (cancel) {
                before.forEach((p, s) -> server.set(p.getX(), p.getY(), p.getZ(), s >>> 4, s & 15));
                server.set(placed.getX(), placed.getY(), placed.getZ(), was >>> 4, was & 15);
                tally.refused++;
                view.mark(placed, by == SELF && sync.placing(placed.getX(), placed.getY(), placed.getZ()) ? SELF : 0, n,
                        -1);
                return;
            }
            view.mark(placed, by, n, airLike ? 0 : -1);
            if (by == SELF) {
                sync.placeConfirmed(placed.getX(), placed.getY(), placed.getZ(), airLike, was);
            }
        }

        /** Another player near this one digs or places. */
        private void other(long n) {
            BlockPosition p = near();
            int id = Block.getId(server.getType(p).getBlock());
            tally.others++;
            if (id == 0 || id >= 8 && id <= 11) {
                int[] plain = {1, 24, 20, 30, 44, 85};
                int item = plain[r.nextInt(plain.length)];
                // A click on the floor below takes the cell above it, or its own if it is replaceable (water, grass).
                Map<BlockPosition, Integer> before = new HashMap<>();
                before.put(p, state(server, p));
                before.put(p.down(), state(server, p.down()));
                Item i = Item.getById(item);
                if (i.interactWith(new ItemStack(i, 1), sv, server, p.down(), EnumDirection.UP, 0.5F, 1.0F, 0.5F)) {
                    placeEvent(n, before, false, OTHER);
                    dirty.addAll(before.keySet());
                }
            } else if (id != BEDROCK && (!ClickEffects.activatable(id) || id == 96)) {
                int before = state(server, p);
                view.mark(p, OTHER, n, BlockShapes.dataMatters(id) ? before : before & ~15);
                server.setAir(p);
                dirty.add(p);
            }
        }

        /** An {@code S23} with the world's state, as {@code OutboundBridge} marks it. */
        private void send(long n, BlockPosition p) {
            int s = state(server, p);
            sync.blockSent(p.getX(), p.getY(), p.getZ(), s, ctx.latency().sentSequence(), n,
                    ctx.latency().ackedSequence());
            truth.player.sent(p.getX(), p.getY(), p.getZ(), s, ctx.latency().sentSequence());
            written.add(() -> {
                world.set(p.getX(), p.getY(), p.getZ(), s >>> 4, s & 15);
                recent.append(" S23 ").append(p).append(' ').append(s >>> 4);
            });
        }

        private void serverTick(long n) {
            long n0 = n;
            // The scheduler (Pinger, then the drains) runs before the packets that arrived since the last tick.
            short id = nextId--;
            truth.drain(serverTick - 1);
            if ((events & (FAR | USE)) != 0) {
                truth.player.answer(n, (x, y, z, s) -> send(n0, new BlockPosition(x, y, z)));
            }
            ctx.serverTransaction(n, 0, id, false);
            truth.player.tickBegins(serverTick, ctx.latency().sentSequence());
            written.add(() -> out.add(m -> ctx.clientTransaction(m, 0, id, true)));
            sync.reconcile((x, y, z) -> state(server, new BlockPosition(x, y, z)));
            view.now = n;
            prediction.drain(view);
            truth.settle(v.locX, v.locY, v.locZ);
            n += 1_000L;
            for (LongConsumer c : new ArrayList<>(main)) {
                c.accept(n);
                n += 1_000L;
            }
            main.clear();
            for (LongConsumer c : later.getOrDefault(serverTick, Collections.emptyList())) {
                c.accept(n);
                n += 1_000L;
            }
            later.remove(serverTick);
            if ((events & OTHERS) != 0 && r.nextInt(6) == 0) {
                other(n);
                n += 1_000L;
            }
            if ((events & TRAP) != 0 && r.nextInt(12) == 0) {
                BlockPosition p = new BlockPosition(Math.floor(sv.locX) + (r.nextInt(3) == 0 ? r.nextInt(3) - 1 : 0),
                        Math.max(BOTTOM + 1, Math.floor(sv.locY) + r.nextInt(2)), Math.floor(sv.locZ));
                int was = state(server, p);
                int now = TRAPS[r.nextInt(TRAPS.length)];
                view.mark(p, OTHER, n, BlockShapes.dataMatters(was >>> 4) ? was : was & ~15);
                server.set(p.getX(), p.getY(), p.getZ(), now >>> 4, now & 15);
                dirty.add(p);
                tally.others++;
            }
            if ((events & MASS) == 0) {
                for (BlockPosition p : dirty) {
                    if (!gone.containsKey(column(p.getX() >> 4, p.getZ() >> 4))) {
                        truth.player.packet(n);
                        send(n, p);
                    }
                }
                dirty.clear();
            } else {
                if (r.nextInt(3) == 0) {
                    mass();
                }
                flush(n);
                if (r.nextInt(8) == 0) {
                    mass();
                }
            }
            if ((events & COLUMNS) != 0) {
                columns(n + 1_000L);
            }
        }
    }
}
