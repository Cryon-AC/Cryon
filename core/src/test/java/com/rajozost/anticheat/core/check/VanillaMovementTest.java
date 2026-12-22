package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Basic legit 1.8.9 movement in small built worlds, run through every movement check: a client moved by the 1.8.9
 * movement code ({@link PlayerPhysics}) with random keys, sneak, sprint and jumps, sending what a vanilla client sends
 * (sprint and sneak actions, positions only past 0.03 or every 20 ticks, transactions, knockback applied when it
 * arrives). The checks see the world through views built like the plugin's ({@code BukkitMotionView}). Not one check
 * may flag. Each scenario is one thing a normal player does: sneaking over edges, jumping under a ceiling, stairs and
 * slabs, water, ladders, ice, slime, soul sand, cobweb, knockback.
 */
class VanillaMovementTest {

    private static final long MS = 1_000_000L;
    private static final long TICK = 50 * MS;
    private static final int SELF = 7;
    /** Floor top: stone at y <= 63. */
    private static final int FLOOR = 64;
    private static final int SECONDS = 60;
    private static final int SEEDS = 6;

    // ---- block ids ---------------------------------------------------------------------------------------------
    static final int STONE = 1;
    static final int WATER = 9;
    static final int WEB = 30;
    static final int SLAB = 44;
    static final int STAIRS = 67;
    static final int LADDER = 65;
    static final int ICE = 79;
    static final int SOUL_SAND = 88;
    static final int TRAPDOOR = 96;
    static final int SLIME = 165;
    static final int PACKED_ICE = 174;
    static final int FENCE = 85;
    static final int WALL = 139;

    /** {@code BukkitMotionView.PASSABLE}, by id. */
    private static final boolean[] PASSABLE = ids(0, 31, 32, 37, 38, 39, 40, 6, 175, 50, 75, 76, 55, 63, 68, 69, 77,
            143, 70, 72, 147, 148, 66, 27, 28, 157, 59, 141, 142, 83, 132, 131, 176, 177, 51);
    /** {@code BukkitMotionView.TALL}. */
    private static final boolean[] TALL = ids(85, 113, 188, 189, 190, 191, 192, 107, 183, 184, 185, 186, 187, 139);
    /** {@code BukkitMotionView.PUSHING}. */
    private static final boolean[] PUSHING = ids(8, 9, 10, 11, 34, 36, 88, 30);
    /** {@code BukkitMotionView.SLIPPERY}. */
    private static final boolean[] SLIPPERY = ids(79, 174, 165);

    private static boolean[] ids(int... ids) {
        boolean[] b = new boolean[256];
        for (int id : ids) {
            b[id] = true;
        }
        return b;
    }

    /** A built world: stone up to {@link #FLOOR} - 1 and whatever a scenario places; the checks' views of it. */
    static final class World implements PredictionWorld, MotionView, BlockView {
        private final Map<Long, Integer> blocks = new HashMap<>();

        void set(int x, int y, int z, int id, int data) {
            blocks.put(key(x, y, z), id << 4 | data);
        }

        void fill(int x0, int y0, int z0, int x1, int y1, int z1, int id, int data) {
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        set(x, y, z, id, data);
                    }
                }
            }
        }

        private static long key(int x, int y, int z) {
            return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
        }

        @Override
        public int state(int x, int y, int z) {
            Integer s = blocks.get(key(x, y, z));
            if (s != null) {
                return s;
            }
            return y < FLOOR ? STONE << 4 : 0;
        }

        int id(int x, int y, int z) {
            return state(x, y, z) >>> 4;
        }

        @Override
        public void at(long ackedSequence) {
        }


        @Override
        public int depthStrider() {
            return 0;
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        // MotionView, as BukkitMotionView (every block settled, nothing else near).

        @Override
        public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long a) {
            int y0 = floor(minY);
            for (int x = floor(minX); x <= floor(maxX); x++) {
                for (int z = floor(minZ); z <= floor(maxZ); z++) {
                    if (TALL[id(x, y0 - 1, z)]) {
                        return false;
                    }
                    for (int y = y0; y <= floor(maxY); y++) {
                        if (!PASSABLE[id(x, y, z)]) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        @Override
        public boolean calm(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long a) {
            for (int x = floor(minX); x <= floor(maxX); x++) {
                for (int z = floor(minZ); z <= floor(maxZ); z++) {
                    for (int y = floor(minY); y <= floor(maxY); y++) {
                        if (PUSHING[id(x, y, z)]) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        @Override
        public boolean stuck(double x, double y, double z, long a) {
            int by = floor(y + 0.5D);
            double inset = 0.6D * 0.35D;
            for (int i = 0; i < 4; i++) {
                int bx = floor(x + ((i & 1) == 0 ? -inset : inset));
                int bz = floor(z + ((i & 2) == 0 ? -inset : inset));
                for (int dy = 0; dy <= 1; dy++) {
                    int id = id(bx, by + dy, bz);
                    if (!BlockShapes.passable(id) && !(id >= 8 && id <= 11)) {
                        return true;
                    }
                }
            }
            return false;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long a) {
            return !SLIPPERY[id(floor(x), floor(y) - 1, floor(z))];
        }

        @Override
        public boolean unsupported(double minX, double minZ, double maxX, double maxZ, double minFeetY,
                                   double maxFeetY, long a) {
            for (int x = floor(minX); x <= floor(maxX); x++) {
                for (int z = floor(minZ); z <= floor(maxZ); z++) {
                    for (int y = floor(minFeetY) - 1; y <= floor(maxFeetY); y++) {
                        if (!PASSABLE[id(x, y, z)]) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        // BlockView (Phase): full cubes.

        @Override
        public boolean solid(int x, int y, int z, long ackedSequence) {
            return BlockShapes.fullCube(id(x, y, z));
        }

        private static int floor(double v) {
            int i = (int) v;
            return v < i ? i - 1 : i;
        }
    }

    /** The keys of one tick. */
    static final class Keys {
        int forward;
        int strafe;
        boolean jump;
        boolean sneak;
        boolean sprint;
        /** Right mouse held with a sword: blocking ({@code C08} on press, {@code C07} release on let go). */
        boolean use;
        float yaw;
        float pitch;
    }

    /** Chooses the keys of each tick; may also send knockback (returns it as {vx, vy, vz} in 1/8000, or null). */
    interface Script {
        int[] tick(int t, Random rnd, PlayerPhysics p, Keys k);
    }

    static final class Run {
        final Map<CheckType, Integer> flags = new EnumMap<>(CheckType.class);
        final List<String> details = new ArrayList<>();
        long ticks;
        long speedJudged;
        long flyJudged;
        long predictionJudged;
    }

    /** Runs a scenario: the player starts at {@code x, y, z} in {@code world} and follows {@code script}. */
    static Run run(World world, double x, double y, double z, long seed, int lagTicks, Script script) {
        return run(world, x, y, z, seed, lagTicks, script, false);
    }

    /** With {@code cheat} the client skips the item's x0.2 and keeps sprinting while it blocks (NoSlow). */
    static Run run(World world, double x, double y, double z, long seed, int lagTicks, Script script, boolean cheat) {
        Random rnd = new Random(seed);
        Run r = new Run();
        int[] tick = {0};
        CheckConfig cfg = CheckConfig.defaults();
        ViolationSink sink = v -> {
            r.flags.merge(v.check, 1, Integer::sum);
            if (r.details.size() < 8) {
                r.details.add("tick " + tick[0] + " " + v.check.id() + " " + v.detail);
            }
        };
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        SpeedChecks speed = new SpeedChecks(() -> cfg, sink);
        FlyChecks fly = new FlyChecks(() -> cfg, sink);
        NoSlowChecks noSlow = new NoSlowChecks(() -> cfg, sink);
        KeepSprintChecks keepSprint = new KeepSprintChecks(() -> cfg, sink);
        VelocityChecks velocity = new VelocityChecks(() -> cfg, sink);
        PhaseChecks phase = new PhaseChecks(() -> cfg, sink);
        PredictionChecks prediction = new PredictionChecks(() -> cfg, sink);
        TimerChecks timer = new TimerChecks(() -> cfg, sink);
        ctx.addTickListener(speed);
        ctx.addMotionListener(speed);
        ctx.addTickListener(fly);
        ctx.addMotionListener(fly);
        ctx.addTickListener(noSlow);
        ctx.addMotionListener(noSlow);
        ctx.addItemUseListener(noSlow);
        ctx.addFlagListener(noSlow);
        ctx.addAttackListener(keepSprint);
        ctx.addTickListener(keepSprint);
        ctx.addMotionListener(keepSprint);
        ctx.addFlagListener(keepSprint);
        ctx.addAttackListener(velocity);
        ctx.addTickListener(velocity);
        ctx.addMotionListener(velocity);
        ctx.addItemUseListener(velocity);
        ctx.addTickListener(phase);
        ctx.addTickListener(prediction);
        ctx.addMotionListener(prediction);
        ctx.addItemUseListener(prediction);
        ctx.addFlagListener(prediction);
        ctx.addHealthListener(prediction);
        ctx.addTickListener(timer);
        ctx.addTickListener((p, n) -> {
            velocity.drain(world);
            keepSprint.drain(world);
            noSlow.drain(world);
            speed.drain(world);
            fly.drain(world);
            phase.drain(world, false);
            prediction.drain(world);
        });

        ctx.serverJoinGame(0L, SELF);
        ctx.serverHealth(0L, 20.0F, 20);
        PlayerPhysics p = new PlayerPhysics();
        p.x = x;
        p.y = y;
        p.z = z;
        p.onGround = true;
        Keys k = new Keys();
        boolean sprinting = false;
        boolean using = false;
        boolean sentSprint = false;
        boolean sentSneak = false;
        double lastX = x;
        double lastY = y;
        double lastZ = z;
        int sinceSent = 0;
        short tx = 0;
        // The first position, as the answer to the join's teleport would be.
        ctx.clientFlying(MS, true, x, y, z, true, 0.0F, 0.0F, true);
        // Server packets reach the client lagTicks ticks later: {deliver at tick, transaction id, vx, vy, vz, kb?}.
        java.util.ArrayDeque<int[]> downlink = new java.util.ArrayDeque<>();
        for (int t = 0; t < SECONDS * 20; t++) {
            tick[0] = t;
            long now = (t + 1) * TICK;
            int[] kb = script.tick(t, rnd, p, k);
            // Server: knockback (if any), then a transaction; the client handles both at the start of a later tick.
            short id = tx--;
            if (kb != null) {
                ctx.serverEntityVelocity(now, SELF, kb[0], kb[1], kb[2]);
            }
            ctx.serverTransaction(now, 0, id, false);
            downlink.addLast(kb == null ? new int[]{t + lagTicks, id} : new int[]{t + lagTicks, id, kb[0], kb[1], kb[2]});
            long client = now + 20 * MS;
            while (!downlink.isEmpty() && downlink.peekFirst()[0] <= t) {
                int[] d = downlink.pollFirst();
                if (d.length > 2) {
                    p.motionX = d[2] / 8000.0D;
                    p.motionY = d[3] / 8000.0D;
                    p.motionZ = d[4] / 8000.0D;
                }
                ctx.clientTransaction(client, 0, (short) d[1], true);
            }

            // Minecraft.runTick: the use key sends C08 (the sword blocks at once) or, let go, C07 release.
            if (k.use && !using) {
                using = true;
                ctx.traceItemUse(client, ConnectionEvents.USE_BLOCK);
                ctx.clientBlockPlace(client, ConnectionEvents.PLACE_FACE_USE_ITEM);
            } else if (!k.use && using) {
                using = false;
                ctx.clientDigging(client, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            }
            boolean slowed = using && !cheat;
            // EntityPlayerSP.onLivingUpdate: sneak, then sprint (moveForward after the sneak's x0.3 and the item's x0.2
            // must be >= 0.8; no sprint start while using an item).
            p.sneaking = k.sneak;
            boolean wasSprinting = sprinting;
            if (!sprinting && k.sprint && k.forward > 0 && !k.sneak && !slowed && !p.collidedHorizontally) {
                sprinting = true;
            }
            if (sprinting && (k.forward <= 0 || k.sneak || slowed || p.collidedHorizontally)) {
                sprinting = false;
            }
            p.airSprinting = wasSprinting;
            p.sprinting = sprinting;
            p.moveSpeed = sprinting ? (float) (0.1D * (1.0D + (double) 0.3F)) : 0.1F;
            p.yaw = k.yaw;
            p.tick(world, k.forward, k.strafe, k.jump, slowed);

            // onUpdateWalkingPlayer: sprint and sneak actions, then the flying packet.
            if (sprinting != sentSprint) {
                sentSprint = sprinting;
                ctx.clientEntityAction(client, sprinting ? PlayerContext.ACTION_START_SPRINTING
                        : PlayerContext.ACTION_STOP_SPRINTING);
            }
            if (k.sneak != sentSneak) {
                sentSneak = k.sneak;
                ctx.clientEntityAction(client, k.sneak ? PlayerContext.ACTION_START_SNEAKING
                        : PlayerContext.ACTION_STOP_SNEAKING);
            }
            double dx = p.x - lastX;
            double dy = p.y - lastY;
            double dz = p.z - lastZ;
            boolean moved = dx * dx + dy * dy + dz * dz > 9.0E-4D || ++sinceSent >= 20;
            if (moved) {
                lastX = p.x;
                lastY = p.y;
                lastZ = p.z;
                sinceSent = 0;
            }
            if (System.getProperty("sim.debug") != null && seed == 5 && t >= 465 && t <= 480) System.out.printf("DBG t=%d kb=%s y=%.4f my=%.4f water=%b ground=%b coll=%b moved=%b x=%.3f z=%.3f jump=%b%n", t, java.util.Arrays.toString(kb), p.y, p.motionY, p.inWater, p.onGround, p.collidedHorizontally, moved, p.x, p.z, k.jump);
            ctx.clientFlying(client, moved, p.x, p.y, p.z, true, k.yaw, k.pitch, p.onGround);
            r.ticks++;
        }
        r.speedJudged = speed.judged();
        r.flyJudged = fly.judged();
        r.predictionJudged = prediction.judged();
        return r;
    }

    // ---- scripts -----------------------------------------------------------------------------------------------

    /**
     * Random play around {@code cx, cz}: turns, mostly forward with some strafing, sprint key held, jumps and sneaks
     * with the given chances, turned back towards the centre beyond {@code radius}.
     */
    static Script wander(double cx, double cz, double radius, double jump, double sneakToggle, double kbChance) {
        boolean[] sneak = {false};
        return (t, rnd, p, k) -> {
            double ox = p.x - cx;
            double oz = p.z - cz;
            if (ox * ox + oz * oz > radius * radius) {
                // Face the centre: yaw 0 looks towards +z, 90 towards -x.
                k.yaw = (float) Math.toDegrees(Math.atan2(ox, -oz)) + (float) rnd.nextGaussian() * 10.0F;
            } else {
                k.yaw += (float) rnd.nextGaussian() * 15.0F;
            }
            k.pitch = 10.0F;
            if (rnd.nextInt(10) == 0) {
                k.forward = rnd.nextInt(6) == 0 ? rnd.nextInt(3) - 1 : 1;
                k.strafe = rnd.nextInt(3) - 1;
            }
            if (rnd.nextDouble() < sneakToggle) {
                sneak[0] = !sneak[0];
            }
            k.sneak = sneak[0];
            k.sprint = true;
            k.jump = rnd.nextDouble() < jump || (k.jump && rnd.nextInt(3) != 0);
            if (kbChance > 0.0D && rnd.nextDouble() < kbChance) {
                double a = rnd.nextDouble() * Math.PI * 2.0D;
                return new int[]{(int) (Math.cos(a) * 0.4D * 8000), (int) (0.36D * 8000),
                        (int) (Math.sin(a) * 0.4D * 8000)};
            }
            return null;
        };
    }

    // ---- scenarios ---------------------------------------------------------------------------------------------

    private static DynamicTest scenario(String name, Consumer<World> build, double x, double y, double z,
                                        java.util.function.LongFunction<Script> script) {
        return DynamicTest.dynamicTest(name, () -> {
            long speedJudged = 0;
            long flyJudged = 0;
            long predictionJudged = 0;
            for (long seed = 1; seed <= SEEDS; seed++) {
                World w = new World();
                build.accept(w);
                // Ping 0-250 ms: the server's packets arrive 0-5 ticks later.
                int lag = (int) (seed - 1);
                Run r = run(w, x, y, z, seed, lag, script.apply(seed));
                if (!r.flags.isEmpty()) {
                    fail(name + " seed " + seed + " lag " + lag + ": " + r.flags + " " + r.details);
                }
                speedJudged += r.speedJudged;
                flyJudged += r.flyJudged;
                predictionJudged += r.predictionJudged;
            }
            System.out.printf("VanillaMovement %s: %d ticks, judged Speed %d, Fly %d, Prediction %d%n", name,
                    SEEDS * SECONDS * 20L, speedJudged, flyJudged, predictionJudged);
            assertTrue(predictionJudged > 0, "PredictionA judged nothing");
        });
    }

    /** {@code base} with the sword blocked in runs of 5-40 ticks, released for 2-20 ticks in between. */
    static Script blocking(Script base) {
        int[] left = {0};
        return (t, rnd, p, k) -> {
            int[] kb = base.tick(t, rnd, p, k);
            if (--left[0] <= 0) {
                k.use = !k.use;
                left[0] = k.use ? 5 + rnd.nextInt(36) : 2 + rnd.nextInt(19);
            }
            return kb;
        };
    }

    @TestFactory
    List<DynamicTest> blockingNeverFlags() {
        List<DynamicTest> tests = new ArrayList<>();
        tests.add(scenario("sword blocks in the open", w -> {
        }, 0.5, FLOOR, 0.5, s -> blocking(wander(0.0, 0.0, 5.0, 0.15, 0.01, 0.0))));
        tests.add(scenario("sword blocks with knockback into walls", w -> {
            w.fill(-4, FLOOR, -4, 4, FLOOR + 3, -4, STONE, 0);
            w.fill(-4, FLOOR, 4, 4, FLOOR + 3, 4, STONE, 0);
            w.fill(-4, FLOOR, -4, -4, FLOOR + 3, 4, STONE, 0);
            w.fill(4, FLOOR, -4, 4, FLOOR + 3, 4, STONE, 0);
        }, 0.5, FLOOR, 0.5, s -> blocking(wander(0.0, 0.0, 2.0, 0.15, 0.01, 0.05))));
        tests.add(scenario("sword blocks on ice", w -> w.fill(-6, FLOOR - 1, -6, 6, FLOOR - 1, 6, ICE, 0),
                0.5, FLOOR, 0.5, s -> blocking(wander(0.0, 0.0, 4.0, 0.15, 0.01, 0.0))));
        // A move that ends on slime loses 0.6 of its speed (BlockSlime) before the next one, wherever it began.
        tests.add(scenario("sword blocks on and off slime", w -> {
            for (int x = -6; x <= 6; x += 3) {
                w.fill(x, FLOOR - 1, -6, x, FLOOR - 1, 6, SLIME, 0);
            }
        }, 0.5, FLOOR, 0.5, s -> blocking(wander(0.0, 0.0, 4.5, 0.05, 0.0, 0.0))));
        tests.add(scenario("sword blocks in water", w -> w.fill(-3, FLOOR - 2, -3, 3, FLOOR - 1, 3, WATER, 0),
                0.5, FLOOR, 0.5, s -> blocking(wander(0.0, 0.0, 4.5, 0.5, 0.01, 0.0))));
        tests.add(scenario("sword blocks on stairs and slabs", w -> {
            for (int z = -4; z <= 4; z++) {
                w.set(2, FLOOR, z, STAIRS, 0);
                w.set(3, FLOOR, z, STONE, 0);
                w.set(3, FLOOR + 1, z, STAIRS, 0);
                w.set(4, FLOOR + 1, z, STONE, 0);
            }
        }, 0.5, FLOOR, 0.5, s -> blocking(wander(1.0, 1.0, 3.5, 0.15, 0.01, 0.0))));
        // Sneaking on and off at the edges of a platform one block up: Entity.moveEntity holds the move, not the motion.
        tests.add(scenario("sword blocks sneaking at block edges", w -> w.fill(-3, FLOOR, -3, 2, FLOOR, 2, STONE, 0),
                0.5, FLOOR + 1, 0.5, s -> blocking(wander(0.0, 0.0, 4.5, 0.15, 0.1, 0.0))));
        tests.add(scenario("sword blocks sneaking on a one block path", w -> {
            w.fill(-8, FLOOR, 0, 8, FLOOR, 0, STONE, 0);
            w.fill(0, FLOOR, -8, 0, FLOOR, 8, STONE, 0);
        }, 0.5, FLOOR + 1, 0.5, s -> blocking(wander(0.5, 0.5, 6.0, 0.1, 0.1, 0.0))));
        return tests;
    }

    /** NoSlowB catches a client that blocks without the slowdown, also where NoSlowA cannot judge (ice, water, walls). */
    @TestFactory
    List<DynamicTest> noSlowIsCaught() {
        List<DynamicTest> tests = new ArrayList<>();
        Object[][] worlds = {
                {"open", (Consumer<World>) w -> { }},
                {"ice", (Consumer<World>) w -> w.fill(-6, FLOOR - 1, -6, 6, FLOOR - 1, 6, ICE, 0)},
                {"water", (Consumer<World>) w -> w.fill(-3, FLOOR - 2, -3, 3, FLOOR - 1, 3, WATER, 0)},
                {"knockback into walls", (Consumer<World>) w -> {
                    w.fill(-4, FLOOR, -4, 4, FLOOR + 3, -4, STONE, 0);
                    w.fill(-4, FLOOR, 4, 4, FLOOR + 3, 4, STONE, 0);
                    w.fill(-4, FLOOR, -4, -4, FLOOR + 3, 4, STONE, 0);
                    w.fill(4, FLOOR, -4, 4, FLOOR + 3, 4, STONE, 0);
                }},
        };
        for (Object[] o : worlds) {
            String name = (String) o[0];
            @SuppressWarnings("unchecked")
            Consumer<World> build = (Consumer<World>) o[1];
            tests.add(DynamicTest.dynamicTest("NoSlow " + name, () -> {
                for (long seed = 1; seed <= 3; seed++) {
                    World w = new World();
                    build.accept(w);
                    double kb = name.startsWith("knockback") ? 0.05D : 0.0D;
                    Run r = run(w, 0.5, FLOOR, 0.5, seed, (int) seed, blocking(wander(0.0, 0.0,
                            name.equals("water") ? 4.5 : 3.0, name.equals("water") ? 0.5 : 0.15, 0.0, kb)), true);
                    int flags = r.flags.getOrDefault(CheckType.NOSLOW_B, 0);
                    System.out.printf("VanillaMovement NoSlow %s seed %d: NoSlowB %d, NoSlowA %d%n", name, seed,
                            flags, r.flags.getOrDefault(CheckType.NOSLOW_A, 0));
                    assertTrue(flags > 0, "NoSlowB missed NoSlow " + name + " seed " + seed + ": " + r.flags);
                }
            }));
        }
        return tests;
    }

    @TestFactory
    List<DynamicTest> legitMovementNeverFlags() {
        List<DynamicTest> tests = new ArrayList<>();
        // A 6x6 platform one block up: sneaking towards and over its edges, jumping, sometimes falling off.
        tests.add(scenario("sneak over block edges", w -> w.fill(-3, FLOOR, -3, 2, FLOOR, 2, STONE, 0),
                0.5, FLOOR + 1, 0.5, s -> wander(0.0, 0.0, 3.5, 0.15, 0.02, 0.0)));
        // The same, sneaking all the time (held at the edges, jumping at them).
        tests.add(scenario("sneak held at edges", w -> w.fill(-3, FLOOR, -3, 2, FLOOR, 2, STONE, 0),
                0.5, FLOOR + 1, 0.5, s -> {
                    Script base = wander(0.0, 0.0, 4.5, 0.2, 0.0, 0.0);
                    return (t, rnd, p, k) -> {
                        int[] kb = base.tick(t, rnd, p, k);
                        k.sneak = true;
                        return kb;
                    };
                }));
        // A 2-high room: every jump hits the ceiling (0.2 up), sprinting and sneaking.
        tests.add(scenario("jumps under a 2-high ceiling", w -> w.fill(-6, FLOOR + 2, -6, 6, FLOOR + 2, 6, STONE, 0),
                0.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 4.0, 0.4, 0.03, 0.0)));
        // Closed top trapdoors 1.8125 above the floor: a jump rises 0.0125.
        tests.add(scenario("jumps under top trapdoors", w -> w.fill(-6, FLOOR + 1, -6, 6, FLOOR + 1, 6, TRAPDOOR, 8),
                0.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 4.0, 0.4, 0.03, 0.0)));
        // Sneaking over the edges of a platform under a 2-high ceiling (the reported case).
        tests.add(scenario("sneak edges under a ceiling", w -> {
            w.fill(-3, FLOOR, -3, 2, FLOOR, 2, STONE, 0);
            w.fill(-7, FLOOR + 3, -7, 7, FLOOR + 3, 7, STONE, 0);
        }, 0.5, FLOOR + 1, 0.5, s -> wander(0.0, 0.0, 3.5, 0.3, 0.03, 0.0)));
        // Stairs and slabs up and down: east-facing stairs at x=2, a slab step at z=2, a stone block behind each.
        tests.add(scenario("stairs and slabs", w -> {
            for (int z = -4; z <= 4; z++) {
                w.set(2, FLOOR, z, STAIRS, 0);
                w.set(3, FLOOR, z, STONE, 0);
                w.set(3, FLOOR + 1, z, STAIRS, 0);
                w.set(4, FLOOR + 1, z, STONE, 0);
            }
            for (int x = -4; x <= 1; x++) {
                w.set(x, FLOOR, 2, SLAB, 0);
                w.set(x, FLOOR, 3, STONE, 0);
                w.set(x, FLOOR + 1, 3, SLAB, 0);
            }
        }, 0.5, FLOOR, 0.5, s -> wander(1.0, 1.0, 3.5, 0.15, 0.01, 0.0)));
        // A 2-deep pool with stone around: swimming, jumping out over the edge.
        tests.add(scenario("water and leaving it", w -> w.fill(-3, FLOOR - 2, -3, 3, FLOOR - 1, 3, WATER, 0),
                0.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 4.5, 0.5, 0.01, 0.0)));
        // A ladder on a wall: climbing (forward into it + jump), going down, sneaking on it.
        tests.add(scenario("ladder", w -> {
            w.fill(-2, FLOOR, 2, 2, FLOOR + 6, 2, STONE, 0);
            w.fill(-1, FLOOR, 1, 1, FLOOR + 6, 1, LADDER, 2);
        }, 0.5, FLOOR, 0.5, s -> {
            Script base = wander(0.0, 0.0, 2.5, 0.2, 0.02, 0.0);
            return (t, rnd, p, k) -> {
                int[] kb = base.tick(t, rnd, p, k);
                if ((t / 60) % 2 == 0) {
                    k.yaw = (float) rnd.nextGaussian() * 20.0F;
                    k.forward = 1;
                    k.strafe = 0;
                }
                return kb;
            };
        }));
        tests.add(scenario("ice", w -> w.fill(-6, FLOOR - 1, -6, 6, FLOOR - 1, 6, ICE, 0),
                0.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 4.0, 0.15, 0.01, 0.0)));
        tests.add(scenario("packed ice", w -> w.fill(-6, FLOOR - 1, -6, 6, FLOOR - 1, 6, PACKED_ICE, 0),
                0.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 4.0, 0.15, 0.01, 0.0)));
        tests.add(scenario("slime", w -> w.fill(-6, FLOOR - 1, -6, 6, FLOOR - 1, 6, SLIME, 0),
                0.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 4.0, 0.15, 0.01, 0.0)));
        tests.add(scenario("soul sand", w -> w.fill(-6, FLOOR - 1, -6, 6, FLOOR - 1, 6, SOUL_SAND, 0),
                0.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 4.0, 0.15, 0.01, 0.0)));
        tests.add(scenario("cobweb", w -> w.fill(-1, FLOOR, -1, 1, FLOOR + 1, 1, WEB, 0),
                3.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 3.0, 0.15, 0.01, 0.0)));
        tests.add(scenario("knockback in the open", w -> {
        }, 0.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 5.0, 0.15, 0.01, 0.03)));
        // Punch bow shot at oneself in a pool: knockback up to 0.5 up and 1.6 sideways, in and out of the water.
        tests.add(scenario("punch bow knockback in water", w -> w.fill(-3, FLOOR - 2, -3, 3, FLOOR - 1, 3, WATER, 0),
                0.5, FLOOR - 1, 0.5, s -> {
                    Script base = wander(0.0, 0.0, 2.5, 0.5, 0.01, 0.0);
                    return (t, rnd, p, k) -> {
                        int[] kb = base.tick(t, rnd, p, k);
                        if (rnd.nextDouble() < 0.04D) {
                            double a = rnd.nextDouble() * Math.PI * 2.0D;
                            double h = rnd.nextDouble() * 1.6D;
                            return new int[]{(int) (Math.cos(a) * h * 8000), (int) ((0.3D + rnd.nextDouble() * 0.2D) * 8000),
                                    (int) (Math.sin(a) * h * 8000)};
                        }
                        return kb;
                    };
                }));
        tests.add(scenario("knockback into walls", w -> {
            w.fill(-4, FLOOR, -4, 4, FLOOR + 3, -4, STONE, 0);
            w.fill(-4, FLOOR, 4, 4, FLOOR + 3, 4, STONE, 0);
            w.fill(-4, FLOOR, -4, -4, FLOOR + 3, 4, STONE, 0);
            w.fill(4, FLOOR, -4, 4, FLOOR + 3, 4, STONE, 0);
        }, 0.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 2.0, 0.15, 0.01, 0.05)));
        return tests;
    }

    /**
     * Movement audit edge cases (ai:claude-2 red team, #41): surfaces combined with jumps, ceilings, edges and
     * knockback, at 0-250 ms. Not one movement check may flag.
     */
    @TestFactory
    List<DynamicTest> edgeCasesNeverFlag() {
        List<DynamicTest> tests = new ArrayList<>();
        // Sprint-jumping on ice under a 2-high ceiling (head-hitter ice momentum).
        tests.add(scenario("ice jumps under a ceiling", w -> {
            w.fill(-6, FLOOR - 1, -6, 6, FLOOR - 1, 6, ICE, 0);
            w.fill(-6, FLOOR + 2, -6, 6, FLOOR + 2, 6, STONE, 0);
        }, 0.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 4.0, 0.5, 0.02, 0.0)));
        // Ice with knockback: the slide after the hit.
        tests.add(scenario("knockback on ice", w -> w.fill(-6, FLOOR - 1, -6, 6, FLOOR - 1, 6, ICE, 0),
                0.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 4.0, 0.3, 0.01, 0.04)));
        // Soul sand over ice: the 0.4 slowdown with the ice's friction from the block below.
        tests.add(scenario("soul sand over ice", w -> {
            w.fill(-6, FLOOR - 2, -6, 6, FLOOR - 2, 6, ICE, 0);
            w.fill(-6, FLOOR - 1, -6, 6, FLOOR - 1, 6, SOUL_SAND, 0);
        }, 0.5, FLOOR - 0.125, 0.5, s -> wander(0.0, 0.0, 4.0, 0.3, 0.02, 0.0)));
        // Slime with jumps (bounces) and knockback.
        tests.add(scenario("slime bounces with knockback", w -> w.fill(-6, FLOOR - 1, -6, 6, FLOOR - 1, 6, SLIME, 0),
                0.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 4.0, 0.4, 0.02, 0.04)));
        // Cobwebs at feet and head height, jumping into them.
        tests.add(scenario("cobwebs with jumps", w -> {
            w.fill(-1, FLOOR, -1, 1, FLOOR, 1, WEB, 0);
            w.fill(2, FLOOR + 1, -1, 3, FLOOR + 1, 1, WEB, 0);
        }, 4.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 3.5, 0.4, 0.01, 0.0)));
        // Fences and walls (1.5 high, connected) as obstacles: walking and jumping into them.
        tests.add(scenario("fences and walls", w -> {
            for (int i = -4; i <= 4; i++) {
                w.set(i, FLOOR, 3, FENCE, 0);
                w.set(-3, FLOOR, i, WALL, 0);
            }
            w.set(1, FLOOR, -2, FENCE, 0);
            w.set(2, FLOOR, -2, WALL, 0);
        }, 0.5, FLOOR, 0.5, s -> wander(0.0, 0.0, 3.5, 0.3, 0.02, 0.0)));
        // Knockback on the edges of a platform one block up: hit off it, sneaking at its edges.
        tests.add(scenario("knockback at block edges", w -> w.fill(-3, FLOOR, -3, 2, FLOOR, 2, STONE, 0),
                0.5, FLOOR + 1, 0.5, s -> wander(0.0, 0.0, 3.5, 0.2, 0.3, 0.05)));
        // Knockback on stairs and slabs.
        tests.add(scenario("knockback on stairs and slabs", w -> {
            for (int z = -4; z <= 4; z++) {
                w.set(2, FLOOR, z, STAIRS, 0);
                w.set(3, FLOOR, z, STONE, 0);
                w.set(3, FLOOR + 1, z, STAIRS, 0);
                w.set(4, FLOOR + 1, z, STONE, 0);
            }
            for (int x = -4; x <= 1; x++) {
                w.set(x, FLOOR, 2, SLAB, 0);
            }
        }, 0.5, FLOOR, 0.5, s -> wander(1.0, 1.0, 3.5, 0.2, 0.02, 0.04)));
        return tests;
    }
}
