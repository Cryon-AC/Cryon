package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.movement.PistonMotion;
import com.rajozost.anticheat.core.movement.PistonMove;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import net.minecraft.server.Block;
import net.minecraft.server.BlockPiston;
import net.minecraft.server.BlockPosition;
import net.minecraft.server.Blocks;
import net.minecraft.server.DispenserRegistry;
import net.minecraft.server.EnumDirection;
import net.minecraft.server.IBlockData;
import net.minecraft.server.TileEntity;
import net.minecraft.server.TileEntityPiston;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Piston oracle ({@code docs/PHYSICS-ORACLE.md}, "Pistons"): pistons fire next to a walking player in vanilla 1.8.8's
 * client world ({@code BlockPiston.onBlockEventReceived} with {@code isClientSide}, then the player's tick, then
 * {@code World.tickEntities}: every {@code TileEntityPiston} pushes or launches the player) and in the core's
 * {@link PistonMotion} with {@link PlayerPhysics}, on the same blocks. Position, motion and on-ground are compared after
 * the player's move and after the pushes, every tick; above {@link PhysicsOracleTest#TOLERANCE} on a tick the model did
 * not mark uncertain is a mismatch, and the model is put back on vanilla's state.
 *
 * <p>The model gets the moved blocks of each move in the order the structure helper listed them (read back from the
 * tile entities vanilla created), as the plugin gets them from the server's piston event. Each scenario runs with the
 * head's shared bounds as the full cube, the plate of an upward head and the plate of an eastward head
 * ({@link PistonMotion#headBounds}), forced on vanilla's {@code Blocks.PISTON_HEAD} before the move and before the tile
 * entities tick.
 */
class PistonOracleTest {

    static final int SEEDS = Integer.getInteger("oracle.seeds", 12);
    static final int TICKS = Integer.getInteger("oracle.ticks", 600);
    static final String ONLY = System.getProperty("oracle.only", "");

    private static final List<String> REPORT = Collections.synchronizedList(new ArrayList<>());
    private static final Method SET_BOUNDS;

    static {
        try {
            SET_BOUNDS = Block.class.getDeclaredMethod("a", float.class, float.class, float.class, float.class,
                    float.class, float.class);
            SET_BOUNDS.setAccessible(true);
        } catch (NoSuchMethodException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** One piston of a layout: position, facing, sticky. */
    static final class Piston {
        final int x;
        final int y;
        final int z;
        final int facing;
        final boolean sticky;

        Piston(int x, int y, int z, int facing, boolean sticky) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.facing = facing;
            this.sticky = sticky;
        }
    }

    static final class Layout {
        final String name;
        final Scenario scenario;
        final Piston[] pistons;
        /** Chance per tick that a piston that is not moving fires (extends or retracts). */
        double fire = 0.07;
        /** Chance that a piston still moving is retracted at once (its head placed without pushing). */
        double early = 0.01;

        Layout(String name, Scenario scenario, Piston... pistons) {
            this.name = name;
            this.scenario = scenario;
            this.pistons = pistons;
        }
    }

    /** Floor of stone at y 63, pistons and blocks around the start, the player kept within 2.5 blocks. */
    static List<Layout> all() {
        List<Layout> out = new ArrayList<>();
        Scenario.Layout floor = Scenario.floor(1, 0, 63, 7);
        // Horizontal pushes, every facing: the piston behind the start, the head where the player stands.
        String[] names = {"down", "up", "north", "south", "west", "east"};
        for (int f = 2; f <= 5; f++) {
            int ox = PistonMove.offsetX(f);
            int oz = PistonMove.offsetZ(f);
            Piston p = new Piston(-ox, 64, -oz, f, f % 2 == 0);
            out.add(new Layout("push-" + names[f], new Scenario("push-" + names[f], 0.5, 64.0, 0.5,
                    Scenario.both(floor, blocks(p))).radius(2.5).keys(0.25, 0.15, 0.4, 0.05), p));
        }
        // An elevator: a piston in the floor facing up under the start.
        Piston up = new Piston(0, 63, 0, 1, false);
        out.add(new Layout("push-up", new Scenario("push-up", 0.5, 64.0, 0.5, Scenario.both(floor, blocks(up)))
                .radius(2.0).keys(0.25, 0.15, 0.4, 0.05), up));
        // Down onto the player from above the head.
        Piston down = new Piston(0, 66, 0, 0, true);
        out.add(new Layout("push-down", new Scenario("push-down", 0.5, 64.0, 0.5,
                Scenario.both(floor, blocks(down))).radius(2.0).keys(0.3, 0.15, 0.4, 0.05), down));
        // A row of two stone blocks pushed into the player, a sticky piston pulling the first one back.
        Piston row = new Piston(-3, 64, 0, 5, true);
        out.add(new Layout("push-row", new Scenario("push-row", 0.5, 64.0, 0.5, Scenario.both(floor, (b, r) -> {
            blocks(row).build(b, r);
            b.put(-2, 64, 0, 1, 0);
            b.put(-1, 64, 0, 1, 0);
        })).radius(2.5).keys(0.25, 0.15, 0.4, 0.05), row));
        // A sticky piston under a block of the floor: the floor block rises under the player and is pulled back.
        Piston lift = new Piston(0, 62, 0, 1, true);
        out.add(new Layout("floor-lift", new Scenario("floor-lift", 0.5, 64.0, 0.5, (b, r) -> {
            floor.build(b, r);
            b.put(0, 62, 0, 29, 1);
        }).radius(2.0).keys(0.25, 0.15, 0.4, 0.05), lift));
        // A slime block in the floor pushed up: it launches.
        Piston slime = new Piston(0, 62, 0, 1, true);
        out.add(new Layout("slime-launch", new Scenario("slime-launch", 0.5, 64.0, 0.5, (b, r) -> {
            floor.build(b, r);
            b.put(0, 63, 0, 165, 0);
            b.put(0, 62, 0, 29, 1);
        }).radius(2.0).keys(0.2, 0.1, 0.4, 0.05), slime));
        // Two pistons facing each other across the start (pushes from both sides, a retracting base to walk into).
        Piston a = new Piston(-2, 64, 0, 5, false);
        Piston c = new Piston(2, 64, 0, 4, true);
        out.add(new Layout("crossfire", new Scenario("crossfire", 0.5, 64.0, 0.5, Scenario.both(floor, (b, r) -> {
            blocks(a).build(b, r);
            blocks(c).build(b, r);
        })).radius(2.5).keys(0.25, 0.15, 0.4, 0.05), a, c));
        return out;
    }

    private static Scenario.Layout blocks(Piston p) {
        return (b, r) -> b.put(p.x, p.y, p.z, p.sticky ? 29 : 33, p.facing);
    }

    @BeforeAll
    static void bootstrap() {
        DispenserRegistry.c();
    }

    static final class Result {
        final String name;
        int ticks;
        int moves;
        int pushes;
        int mismatches;
        int uncertain;
        double maxPos;
        final List<String> examples = new ArrayList<>();

        Result(String name) {
            this.name = name;
        }
    }

    @TestFactory
    Stream<DynamicTest> pistons() {
        List<DynamicTest> tests = new ArrayList<>();
        for (Layout l : all()) {
            if (!ONLY.isEmpty() && !l.name.equals(ONLY)) {
                continue;
            }
            for (int head : new int[]{PistonMotion.HEAD_FULL, 1, 5}) {
                String name = l.name + (head == PistonMotion.HEAD_FULL ? "" : head == 1 ? " (up plate)" : " (east plate)");
                tests.add(DynamicTest.dynamicTest(name, () -> {
                    Result r = new Result(name);
                    for (int seed = 0; seed < SEEDS; seed++) {
                        run(l, seed, TICKS, head, false, r);
                    }
                    record(r);
                    if (r.mismatches > 0) {
                        fail(r.mismatches + " of " + r.ticks + " ticks differ from vanilla, first:\n"
                                + r.examples.get(0));
                    }
                    if (r.pushes == 0) {
                        fail("no push reached the player in " + name);
                    }
                }));
            }
        }
        return tests.stream();
    }

    /** The oracle must be able to fail: a model without the pushes has to differ wherever a push reached vanilla. */
    @TestFactory
    Stream<DynamicTest> modelWithoutPushesIsCaught() {
        return all().stream().filter(l -> l.name.equals("push-east") || l.name.equals("push-up"))
                .map(l -> DynamicTest.dynamicTest(l.name, () -> {
                    Result r = new Result(l.name);
                    for (int seed = 0; seed < 2; seed++) {
                        run(l, seed, 600, PistonMotion.HEAD_FULL, true, r);
                    }
                    if (r.mismatches == 0) {
                        fail("a model without pushes passed " + l.name);
                    }
                }));
    }

    static void run(Layout l, int seed, int ticks, int head, boolean sabotage, Result result) {
        Scenario s = l.scenario;
        Random r = new Random(l.name.hashCode() * 31L + seed);
        VanillaWorld world = new VanillaWorld();
        PhysicsOracleTest.States states = new PhysicsOracleTest.States();
        VanillaPlayer v = PhysicsOracleTest.setUp(s, r, world, states);
        world.pushable = v;
        Scenario.Keys keys = s.new Keys(r);
        PistonMotion motion = new PistonMotion();
        motion.reset(states);
        motion.headBounds = head;
        PlayerPhysics p = new PlayerPhysics();
        p.x = v.locX;
        p.y = v.locY;
        p.z = v.locZ;
        boolean lastSprint = false;
        boolean[] extended = new boolean[l.pistons.length];
        int[] busy = new int[l.pistons.length];
        boolean[] headLeft = new boolean[l.pistons.length];
        String last = "";
        java.util.ArrayDeque<String> history = new java.util.ArrayDeque<>();
        for (int t = 0; t < ticks; t++) {
            // Frame start: the S24s the client handles before this tick.
            String fired = "";
            // The server's S23 for a head that a sticky retract without a pulled block left on the client (the
            // server's own neighbour update removes it there).
            for (int i = 0; i < l.pistons.length; i++) {
                Piston pi = l.pistons[i];
                if (headLeft[i]) {
                    headLeft[i] = false;
                    int hx = pi.x + PistonMove.offsetX(pi.facing);
                    int hy = pi.y + PistonMove.offsetY(pi.facing);
                    int hz = pi.z + PistonMove.offsetZ(pi.facing);
                    BlockPosition hp = new BlockPosition(hx, hy, hz);
                    if (world.getType(hp).getBlock() == Blocks.PISTON_HEAD) {
                        world.setTypeAndData(hp, Blocks.AIR.getBlockData(), 3);
                        motion.blockChange(hx, hy, hz, 0);
                        fired += " head-air " + hx + "," + hy + "," + hz;
                    }
                }
            }
            for (int i = 0; i < l.pistons.length; i++) {
                Piston pi = l.pistons[i];
                boolean moving = busy[i] > 0;
                if (moving) {
                    busy[i]--;
                }
                double chance = moving ? (extended[i] ? l.early : 0.0D) : l.fire;
                if (r.nextDouble() >= chance) {
                    continue;
                }
                boolean extend = !extended[i];
                forceHead(head);
                PistonMove move = fire(world, pi, extend);
                if (move == null) {
                    continue;
                }
                motion.start(move);
                headLeft[i] = !extend && pi.sticky && move.blocks() == 0;
                extended[i] = extend;
                busy[i] = 3;
                result.moves++;
                fired += (extend ? " extend " : " retract ") + pi.x + "," + pi.y + "," + pi.z + " blocks "
                        + move.blocks();
                history.addLast("t" + t + (extend ? " extend " : " retract ") + i + " blocks " + move.blocks());
                if (history.size() > 8) {
                    history.removeFirst();
                }
            }
            Scenario.Input in = keys.next(v.locX, v.locZ);
            v.yaw = in.yaw;
            v.forwardKey = in.forward;
            v.strafeKey = in.strafe;
            v.jumpKey = in.jump;
            v.sneakKey = in.sneak;
            v.usingItem = in.using;
            v.sprintKey = in.sprint;
            String before = PhysicsOracleTest.state(v);
            forceHead(head);
            v.tick();
            p.yaw = in.yaw;
            p.sprinting = v.isSprinting();
            p.airSprinting = lastSprint;
            p.sneaking = in.sneak;
            p.moveSpeed = (float) v.getAttributeInstance(net.minecraft.server.GenericAttributes.MOVEMENT_SPEED)
                    .getValue();
            p.uncertain = false;
            p.tick(motion, in.forward, in.strafe, in.jump, in.using);
            lastSprint = v.isSprinting();
            String afterMove = PhysicsOracleTest.state(v);
            boolean sameMove = same(v, p);
            boolean uncertainMove = p.uncertain;
            // World.tickEntities: the tile entities, in the order they were added.
            forceHead(head);
            world.tickEntities();
            int pushesBefore = motion.pushes;
            boolean motionUncertain = motion.uncertain;
            if (!sabotage) {
                motion.tickAfter(p);
            } else {
                // The sabotaged model keeps the blocks moving but never pushes.
                PlayerPhysics ghost = new PlayerPhysics();
                ghost.copyFrom(p);
                motion.tickAfter(ghost);
            }
            result.pushes += motion.pushes - pushesBefore;
            result.ticks++;
            boolean uncertain = uncertainMove || p.uncertain || motion.uncertain && !motionUncertain;
            if (uncertain) {
                result.uncertain++;
            }
            boolean sameAfter = same(v, p);
            double dPos = Math.max(Math.abs(v.locX - p.x), Math.max(Math.abs(v.locY - p.y), Math.abs(v.locZ - p.z)));
            if (!uncertain) {
                result.maxPos = Math.max(result.maxPos, dPos);
                if (!sameMove || !sameAfter) {
                    result.mismatches++;
                    if (result.examples.size() < 5) {
                        result.examples.add(String.format(Locale.ROOT,
                                "seed %d tick %d, %s%s%n  before  %s%n  vanilla after move   %s%n"
                                        + "  vanilla after pushes %s%n  model                %s%n  differs %s%n  last %s%n  moves %s%n"
                                        + "  vanilla blocks %s%n  model blocks   %s",
                                seed, t, in, fired, before, afterMove, PhysicsOracleTest.state(v),
                                PhysicsOracleTest.state(p), sameMove ? "after the pushes" : "after the move", last,
                                history, blocksAround(world, v), modelAround(motion, v)));
                    }
                }
            }
            if (!sameAfter) {
                PhysicsOracleTest.resync(p, v);
            }
            last = in + fired;
        }
    }

    private static String blocksAround(VanillaWorld w, VanillaPlayer v) {
        StringBuilder sb = new StringBuilder();
        for (int x = (int) Math.floor(v.locX) - 2; x <= (int) Math.floor(v.locX) + 2; x++) {
            for (int y = (int) Math.floor(v.locY) - 1; y <= (int) Math.floor(v.locY) + 2; y++) {
                for (int z = (int) Math.floor(v.locZ) - 2; z <= (int) Math.floor(v.locZ) + 2; z++) {
                    IBlockData st = w.getType(new BlockPosition(x, y, z));
                    Block b = st.getBlock();
                    if (Block.getId(b) != 0 && y != 63) {
                        sb.append(x).append(',').append(y).append(',').append(z).append('=').append(Block.getId(b))
                                .append(':').append(b.toLegacyData(st)).append(' ');
                    }
                }
            }
        }
        return sb.toString();
    }

    private static String modelAround(PistonMotion m, VanillaPlayer v) {
        StringBuilder sb = new StringBuilder();
        for (int x = (int) Math.floor(v.locX) - 2; x <= (int) Math.floor(v.locX) + 2; x++) {
            for (int y = (int) Math.floor(v.locY) - 1; y <= (int) Math.floor(v.locY) + 2; y++) {
                for (int z = (int) Math.floor(v.locZ) - 2; z <= (int) Math.floor(v.locZ) + 2; z++) {
                    int st = m.state(x, y, z);
                    if (st != 0 && y != 63) {
                        sb.append(x).append(',').append(y).append(',').append(z).append('=').append(st >> 4)
                                .append(':').append(st & 15).append(' ');
                    }
                }
            }
        }
        return sb.toString();
    }

    private static boolean same(VanillaPlayer v, PlayerPhysics p) {
        double dPos = Math.max(Math.abs(v.locX - p.x), Math.max(Math.abs(v.locY - p.y), Math.abs(v.locZ - p.z)));
        double dMot = Math.max(Math.abs(v.motX - p.motionX),
                Math.max(Math.abs(v.motY - p.motionY), Math.abs(v.motZ - p.motionZ)));
        return dPos <= PhysicsOracleTest.TOLERANCE && dMot <= PhysicsOracleTest.TOLERANCE && v.onGround == p.onGround;
    }

    /** The head's shared bounds on vanilla's side: the full cube or the facing's plate. */
    private static void forceHead(int head) {
        try {
            if (head == PistonMotion.HEAD_FULL) {
                SET_BOUNDS.invoke(Blocks.PISTON_HEAD, 0.0F, 0.0F, 0.0F, 1.0F, 1.0F, 1.0F);
            } else {
                Blocks.PISTON_HEAD.d(Blocks.PISTON_HEAD.fromLegacyData(head));
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Vanilla's client handles the piston's block event; the moved blocks are read back from the tile entities it
     * created (helper order is the reverse of their creation; the head and the retracting base are not moved blocks).
     * Null if the move did not happen.
     */
    private static PistonMove fire(VanillaWorld world, Piston pi, boolean extend) {
        BlockPosition pos = new BlockPosition(pi.x, pi.y, pi.z);
        IBlockData state = world.getType(pos);
        if (!(state.getBlock() instanceof BlockPiston)) {
            return null;
        }
        List<TileEntity> before = new ArrayList<>(world.tileEntityList);
        boolean done = ((BlockPiston) state.getBlock()).a(world, pos, state, extend ? 0 : 1,
                EnumDirection.fromType1(pi.facing).a());
        if (!done) {
            return null;
        }
        List<TileEntityPiston> created = new ArrayList<>();
        for (TileEntity te : world.tileEntityList) {
            if (te instanceof TileEntityPiston && !before.contains(te)) {
                created.add((TileEntityPiston) te);
            }
        }
        int ox = PistonMove.offsetX(pi.facing);
        int oy = PistonMove.offsetY(pi.facing);
        int oz = PistonMove.offsetZ(pi.facing);
        List<int[]> moved = new ArrayList<>();
        for (TileEntityPiston te : created) {
            IBlockData ps = te.b();
            Block b = ps.getBlock();
            BlockPosition at = te.getPosition();
            if (b == Blocks.PISTON_HEAD && extend && at.equals(pos.shift(EnumDirection.fromType1(pi.facing)))) {
                continue;
            }
            if (!extend && at.equals(pos)) {
                continue;
            }
            int sx = extend ? at.getX() - ox : at.getX() + ox;
            int sy = extend ? at.getY() - oy : at.getY() + oy;
            int sz = extend ? at.getZ() - oz : at.getZ() + oz;
            moved.add(0, new int[]{sx, sy, sz, Block.getId(b) << 4 | b.toLegacyData(ps)});
        }
        int[] flat = new int[moved.size() * 4];
        for (int i = 0; i < moved.size(); i++) {
            System.arraycopy(moved.get(i), 0, flat, i * 4, 4);
        }
        return new PistonMove(pi.x, pi.y, pi.z, pi.facing, extend, pi.sticky, flat);
    }

    private static void record(Result r) {
        REPORT.add(String.format(Locale.ROOT, "| %s | %d | %d | %d | %d | %d | %.3g |", r.name, r.ticks, r.moves,
                r.pushes, r.mismatches, r.uncertain, r.maxPos));
        for (String e : r.examples) {
            REPORT.add("\n```\n" + e + "\n```\n");
        }
    }

    @AfterAll
    static void report() throws IOException {
        StringBuilder md = new StringBuilder();
        md.append("# Piston oracle\n\n").append(String.format(Locale.ROOT,
                "Vanilla 1.8.8 client pistons vs `PistonMotion` + `PlayerPhysics`, %d seeds x %d ticks, tolerance "
                        + "%.0e.%n%n", SEEDS, TICKS, PhysicsOracleTest.TOLERANCE))
                .append("| Scenario | Ticks | Moves | Pushes | Mismatches | Uncertain | Max pos error |\n")
                .append("|---|---:|---:|---:|---:|---:|---:|\n");
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (String line : REPORT) {
            if (seen.put(line, Boolean.TRUE) == null) {
                md.append(line).append('\n');
            }
        }
        System.out.println(md);
        String out = System.getProperty("oracle.pistonReport");
        if (out != null) {
            Path f = Paths.get(out);
            Files.createDirectories(f.getParent());
            Files.write(f, md.toString().getBytes(StandardCharsets.UTF_8));
        }
    }
}
