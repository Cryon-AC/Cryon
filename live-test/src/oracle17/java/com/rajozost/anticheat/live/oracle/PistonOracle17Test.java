package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.movement.PistonMotion;
import com.rajozost.anticheat.core.movement.PistonMove;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import net.minecraft.block.Block;
import net.minecraft.block.BlockPistonBase;
import net.minecraft.entity.SharedMonsterAttributes;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityPiston;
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
 * The 1.7.10 piston oracle ({@code docs/PHYSICS-ORACLE.md}, "Pistons"): the layouts of the 1.8.8 piston oracle in
 * vanilla 1.7.10's client world ({@code BlockPistonBase.onBlockEventReceived} with {@code isRemote}, then the player's
 * tick, then {@code World.updateEntities}: every {@code TileEntityPiston} pushes the player) and in the core's
 * {@link PistonMotion} with {@link PlayerPhysics}'s 1.7 branch, on the same blocks (as ViaRewind sends them: the slime
 * block is lime stained glass, so it does not launch). Feet position, motion and on-ground are compared after the
 * player's move and after the pushes, every tick; a mismatch puts the model back on vanilla's state. Each layout runs
 * with the head's shared bounds as the full cube, the plate of an upward head and the plate of an eastward head.
 */
class PistonOracle17Test {

    static final int SEEDS = Integer.getInteger("oracle.seeds", 12);
    static final int TICKS = Integer.getInteger("oracle.ticks", 600);
    static final String ONLY = System.getProperty("oracle.only", "");

    private static final List<String> REPORT = Collections.synchronizedList(new ArrayList<>());
    private static final Method SET_BOUNDS;

    static {
        try {
            SET_BOUNDS = Block.class.getDeclaredMethod("setBlockBounds", float.class, float.class, float.class,
                    float.class, float.class, float.class);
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
        Bootstrap.func_151354_b();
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
                        fail(r.mismatches + " of " + r.ticks + " ticks differ from vanilla 1.7.10, first:\n"
                                + r.examples.get(0));
                    }
                    if (r.pushes == 0 && !l.name.equals("slime-launch")) {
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
        VanillaWorld17 world = new VanillaWorld17();
        PhysicsOracle17Test.States states = new PhysicsOracle17Test.States();
        VanillaPlayer17 v = PhysicsOracle17Test.setUp(s, r, world, states);
        world.pushable = v;
        Scenario.Keys keys = s.new Keys(r);
        PistonMotion motion = new PistonMotion();
        motion.reset(states);
        motion.headBounds = head;
        PlayerPhysics p = new PlayerPhysics();
        p.x = v.posX;
        p.y = v.feet();
        p.z = v.posZ;
        boolean lastSprint = false;
        boolean[] extended = new boolean[l.pistons.length];
        int[] busy = new int[l.pistons.length];
        boolean[] headLeft = new boolean[l.pistons.length];
        String last = "";
        java.util.ArrayDeque<String> history = new java.util.ArrayDeque<>();
        for (int t = 0; t < ticks; t++) {
            String fired = "";
            for (int i = 0; i < l.pistons.length; i++) {
                Piston pi = l.pistons[i];
                if (headLeft[i]) {
                    headLeft[i] = false;
                    int hx = pi.x + PistonMove.offsetX(pi.facing);
                    int hy = pi.y + PistonMove.offsetY(pi.facing);
                    int hz = pi.z + PistonMove.offsetZ(pi.facing);
                    if (world.getBlock(hx, hy, hz) == Blocks.piston_head) {
                        world.setBlock(hx, hy, hz, Blocks.air, 0, 3);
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
            Scenario.Input in = keys.next(v.posX, v.posZ);
            v.rotationYaw = in.yaw;
            v.forwardKey = in.forward;
            v.strafeKey = in.strafe;
            v.jumpKey = in.jump;
            v.sneakKey = in.sneak;
            v.usingItem = in.using;
            v.sprintKey = in.sprint;
            String before = PhysicsOracle17Test.state(v);
            forceHead(head);
            v.tick();
            p.yaw = in.yaw;
            p.sprinting = v.isSprinting();
            p.airSprinting = lastSprint;
            p.sneaking = in.sneak;
            p.moveSpeed = (float) v.getEntityAttribute(SharedMonsterAttributes.movementSpeed).getAttributeValue();
            p.uncertain = false;
            p.tick(motion, in.forward, in.strafe, in.jump, in.using);
            lastSprint = v.isSprinting();
            String afterMove = PhysicsOracle17Test.state(v);
            boolean sameMove = same(v, p);
            boolean uncertainMove = p.uncertain;
            // World.updateEntities: the tile entities, in the order they were added.
            forceHead(head);
            world.updateEntities();
            int pushesBefore = motion.pushes;
            boolean motionUncertain = motion.uncertain;
            if (!sabotage) {
                motion.tickAfter(p);
            } else {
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
            double dPos = Math.max(Math.abs(v.posX - p.x), Math.max(Math.abs(v.feet() - p.y), Math.abs(v.posZ - p.z)));
            if (!uncertain) {
                result.maxPos = Math.max(result.maxPos, dPos);
                if (!sameMove || !sameAfter) {
                    result.mismatches++;
                    if (result.examples.size() < 5) {
                        result.examples.add(String.format(Locale.ROOT,
                                "seed %d tick %d, %s%s%n  before  %s%n  vanilla after move   %s%n"
                                        + "  vanilla after pushes %s%n  model                %s%n  differs %s%n  last %s%n  moves %s%n"
                                        + "  vanilla blocks %s%n  model blocks   %s",
                                seed, t, in, fired, before, afterMove, PhysicsOracle17Test.state(v),
                                PhysicsOracle17Test.state(p), sameMove ? "after the pushes" : "after the move", last,
                                history, blocksAround(world, v), modelAround(motion, v)));
                    }
                }
            }
            if (!sameAfter) {
                PhysicsOracle17Test.resync(p, v);
            }
            last = in + fired;
        }
    }

    private static String blocksAround(VanillaWorld17 w, VanillaPlayer17 v) {
        StringBuilder sb = new StringBuilder();
        for (int x = (int) Math.floor(v.posX) - 2; x <= (int) Math.floor(v.posX) + 2; x++) {
            for (int y = (int) Math.floor(v.feet()) - 1; y <= (int) Math.floor(v.feet()) + 2; y++) {
                for (int z = (int) Math.floor(v.posZ) - 2; z <= (int) Math.floor(v.posZ) + 2; z++) {
                    int id = Block.getIdFromBlock(w.getBlock(x, y, z));
                    if (id != 0 && y != 63) {
                        sb.append(x).append(',').append(y).append(',').append(z).append('=').append(id)
                                .append(':').append(w.getBlockMetadata(x, y, z)).append(' ');
                    }
                }
            }
        }
        return sb.toString();
    }

    private static String modelAround(PistonMotion m, VanillaPlayer17 v) {
        StringBuilder sb = new StringBuilder();
        for (int x = (int) Math.floor(v.posX) - 2; x <= (int) Math.floor(v.posX) + 2; x++) {
            for (int y = (int) Math.floor(v.feet()) - 1; y <= (int) Math.floor(v.feet()) + 2; y++) {
                for (int z = (int) Math.floor(v.posZ) - 2; z <= (int) Math.floor(v.posZ) + 2; z++) {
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

    private static boolean same(VanillaPlayer17 v, PlayerPhysics p) {
        double dPos = Math.max(Math.abs(v.posX - p.x), Math.max(Math.abs(v.feet() - p.y), Math.abs(v.posZ - p.z)));
        double dMot = Math.max(Math.abs(v.motionX - p.motionX),
                Math.max(Math.abs(v.motionY - p.motionY), Math.abs(v.motionZ - p.motionZ)));
        return dPos <= PhysicsOracle17Test.TOLERANCE && dMot <= PhysicsOracle17Test.TOLERANCE
                && v.onGround == p.onGround;
    }

    /** The head's shared bounds on vanilla's side: the full cube or the facing's plate. */
    private static void forceHead(int head) {
        float[] b;
        if (head == PistonMotion.HEAD_FULL) {
            b = new float[]{0.0F, 0.0F, 0.0F, 1.0F, 1.0F, 1.0F};
        } else if (head == 1) {
            b = new float[]{0.0F, 0.75F, 0.0F, 1.0F, 1.0F, 1.0F};
        } else if (head == 5) {
            b = new float[]{0.75F, 0.0F, 0.0F, 1.0F, 1.0F, 1.0F};
        } else {
            throw new IllegalArgumentException("head " + head);
        }
        try {
            SET_BOUNDS.invoke(Blocks.piston_head, b[0], b[1], b[2], b[3], b[4], b[5]);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Vanilla 1.7.10's client handles the piston's block event; the moved blocks are read back from the tile entities
     * it created (the head and the retracting base are not moved blocks). Null if the move did not happen.
     */
    private static PistonMove fire(VanillaWorld17 world, Piston pi, boolean extend) {
        Block block = world.getBlock(pi.x, pi.y, pi.z);
        if (!(block instanceof BlockPistonBase)) {
            return null;
        }
        List<Object> before = new ArrayList<>(world.loadedTileEntityList);
        boolean done = block.onBlockEventReceived(world, pi.x, pi.y, pi.z, extend ? 0 : 1, pi.facing);
        if (!done) {
            return null;
        }
        List<TileEntityPiston> created = new ArrayList<>();
        for (Object te : world.loadedTileEntityList) {
            if (te instanceof TileEntityPiston && !before.contains(te)) {
                created.add((TileEntityPiston) te);
            }
        }
        int ox = PistonMove.offsetX(pi.facing);
        int oy = PistonMove.offsetY(pi.facing);
        int oz = PistonMove.offsetZ(pi.facing);
        List<int[]> moved = new ArrayList<>();
        for (TileEntityPiston te : created) {
            Block b = te.getStoredBlockID();
            TileEntity at = te;
            if (b == Blocks.piston_head && extend && at.xCoord == pi.x + ox && at.yCoord == pi.y + oy
                    && at.zCoord == pi.z + oz) {
                continue;
            }
            if (!extend && at.xCoord == pi.x && at.yCoord == pi.y && at.zCoord == pi.z) {
                continue;
            }
            int sx = extend ? at.xCoord - ox : at.xCoord + ox;
            int sy = extend ? at.yCoord - oy : at.yCoord + oy;
            int sz = extend ? at.zCoord - oz : at.zCoord + oz;
            moved.add(0, new int[]{sx, sy, sz, Block.getIdFromBlock(b) << 4 | te.getBlockMetadata()});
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
        md.append("# Piston oracle, 1.7.10\n\n").append(String.format(Locale.ROOT,
                "Vanilla 1.7.10 client pistons vs `PistonMotion` + `PlayerPhysics` (1.7 branch), %d seeds x %d ticks, "
                        + "tolerance %.0e.%n%n", SEEDS, TICKS, PhysicsOracle17Test.TOLERANCE))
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
