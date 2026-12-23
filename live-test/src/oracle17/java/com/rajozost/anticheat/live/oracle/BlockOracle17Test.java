package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.LegacyBlocks;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.Materials;
import net.minecraft.block.Block;
import net.minecraft.block.BlockFence;
import net.minecraft.block.BlockFenceGate;
import net.minecraft.block.BlockWall;
import net.minecraft.block.material.Material;
import net.minecraft.entity.Entity;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BlockOracleTest} for the 1.7 branch: {@link BlockShapes#collect} with {@link BlockStates#legacy()} on against
 * vanilla 1.7.10's {@code Block.addCollisionBoxesToList} for every 1.7 block and metadata, and the block properties the
 * movement reads, from 1.7.10's own blocks. The states are 1.7 ids, as ViaRewind sends them
 * ({@code LegacyBlocks.map}).
 */
class BlockOracle17Test {

    private static final int[] PALETTE = {0, 0, 0, 0, 0, 0, 1, 20, 95, 85, 113, 139, 101, 102, 160, 107, 53, 44, 54,
            146, 64, 96, 65, 31, 78, 106, 89, 18, 79, 174, 86, 91, 103, 46, 52, 123, 88, 81, 30, 154, 118, 120, 138,
            26, 145, 33, 34, 29, 127, 171, 70, 72, 147, 148, 151, 117, 116, 122, 130};
    private static final int CONFIGS = Integer.getInteger("oracle.blockConfigs", 24);
    private static final int QUERIES = Integer.getInteger("oracle.blockQueries", 12);
    private static final int X = 8;
    private static final int Y = 64;
    private static final int Z = 8;
    private static final int[] SHARED = {54, 145, 146};

    @BeforeAll
    static void bootstrap() {
        Bootstrap.func_151354_b();
    }

    @Test
    void everyStateCollidesAsVanilla() {
        Result r = run(0.0D);
        System.out.println("Block oracle 1.7: " + r.states + " states, " + r.compared + " queries (" + r.withBoxes
                + " with boxes), " + r.failures.size() + " failures");
        r.failures.stream().limit(40).forEach(System.out::println);
        assertTrue(r.states > 1100, "states tested: " + r.states);
        assertEquals(0, r.failures.size(), "collision boxes that differ from vanilla 1.7.10 (first 40 above)");
    }

    @Test
    void grownBoxesAreCaught() {
        Result r = run(1.0E-9D);
        System.out.println("Block oracle 1.7 (boxes grown 1E-9): " + r.caughtStates + " of " + r.statesWithBoxes
                + " states with a box caught");
        assertEquals(r.statesWithBoxes, r.caughtStates);
    }

    @Test
    void everyNeighbourJoinsAsVanilla() {
        int[][] joining = {{85, 0}, {113, 0}, {101, 0}, {102, 0}, {160, 5}, {139, 0}, {139, 1}, {53, 0}, {53, 6},
                {109, 3}, {114, 4}, {54, 2}, {146, 5}};
        VanillaWorld17 w = new VanillaWorld17();
        View view = new View(w);
        List<AxisAlignedBB> vanilla = new ArrayList<>();
        BoxList core = new BoxList();
        List<String> failures = new ArrayList<>();
        int compared = 0;
        int[][] sides = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}};
        for (int[] j : joining) {
            Block block = Block.getBlockById(j[0]);
            for (int nst : REACHABLE) {
                int nid = nst >>> 4;
                int nmeta = nst & 15;
                {
                    for (int[] side : sides) {
                        clear(w);
                        w.set(X + side[0], Y, Z + side[1], nid, nmeta);
                        w.set(X, Y, Z, j[0], j[1]);
                        block.setBlockBoundsBasedOnState(w, X, Y, Z);
                        vanilla.clear();
                        block.addCollisionBoxesToList(w, X, Y, Z,
                                AxisAlignedBB.getBoundingBox(X - 2, Y - 2, Z - 2, X + 3, Y + 3, Z + 3), vanilla, null);
                        core.clear();
                        BlockShapes.collect(view, X, Y, Z, X - 2, Y - 2, Z - 2, X + 3, Y + 3, Z + 3, core);
                        double[] v = sorted(vanilla);
                        double[] c = sorted(core, 0.0D);
                        compared++;
                        if (core.uncertain() || !Arrays.equals(v, c)) {
                            failures.add(String.format("%d:%d with %d:%d at %d,%d: vanilla %s, model %s%s", j[0], j[1],
                                    nid, nmeta, side[0], side[1], fmt(v), fmt(c), core.uncertain() ? " uncertain" : ""));
                        }
                    }
                }
            }
        }
        System.out.println("Block joins 1.7: " + compared + " neighbourhoods, " + failures.size() + " failures");
        failures.stream().limit(40).forEach(System.out::println);
        assertTrue(compared > 60_000, "compared: " + compared);
        assertEquals(0, failures.size(), "joined shapes that differ from vanilla 1.7.10 (first 40 above)");
    }

    /**
     * Stairs next to stairs on every side, every facing and half of each (and air): the step's shape comes from the
     * stairs in front and behind, so every combination is tried.
     */
    @Test
    void everyStairNeighbourhoodIsVanillas() {
        VanillaWorld17 w = new VanillaWorld17();
        View view = new View(w);
        List<AxisAlignedBB> vanilla = new ArrayList<>();
        BoxList core = new BoxList();
        List<String> failures = new ArrayList<>();
        int compared = 0;
        int[] around = new int[17];
        for (int i = 0; i < 8; i++) {
            around[1 + i] = 53 << 4 | i;
            around[9 + i] = 67 << 4 | i;
        }
        Block block = Block.getBlockById(53);
        for (int meta = 0; meta < 8; meta++) {
            for (int n = 0; n < around.length; n++) {
                for (int s = 0; s < around.length; s++) {
                    for (int we = 0; we < around.length; we++) {
                        for (int e = 0; e < around.length; e++) {
                            w.set(X, Y, Z - 1, around[n] >>> 4, around[n] & 15);
                            w.set(X, Y, Z + 1, around[s] >>> 4, around[s] & 15);
                            w.set(X - 1, Y, Z, around[we] >>> 4, around[we] & 15);
                            w.set(X + 1, Y, Z, around[e] >>> 4, around[e] & 15);
                            w.set(X, Y, Z, 53, meta);
                            vanilla.clear();
                            block.addCollisionBoxesToList(w, X, Y, Z,
                                    AxisAlignedBB.getBoundingBox(X - 2, Y - 2, Z - 2, X + 3, Y + 3, Z + 3), vanilla, null);
                            core.clear();
                            BlockShapes.collect(view, X, Y, Z, X - 2, Y - 2, Z - 2, X + 3, Y + 3, Z + 3, core);
                            double[] v = sorted(vanilla);
                            double[] c = sorted(core, 0.0D);
                            compared++;
                            if ((core.uncertain() || !Arrays.equals(v, c)) && failures.size() < 200) {
                                failures.add(String.format("53:%d N %d S %d W %d E %d: vanilla %s, model %s", meta,
                                        around[n], around[s], around[we], around[e], fmt(v), fmt(c)));
                            }
                        }
                    }
                }
            }
        }
        System.out.println("Stair neighbourhoods 1.7: " + compared + ", " + failures.size() + " failures");
        failures.stream().limit(40).forEach(System.out::println);
        assertEquals(0, failures.size(), "stair shapes that differ from vanilla 1.7.10 (first 40 above)");
    }

    @Test
    void everyBlockHasVanillasProperties() {
        List<String> failures = new ArrayList<>();
        int blocks = 0;
        for (int id = 0; id < 256; id++) {
            if (!registered(id)) {
                continue;
            }
            Block b = Block.getBlockById(id);
            blocks++;
            Material m = b.getMaterial();
            check(failures, id, "known", BlockShapes.known(id), id != 36);
            if (BlockShapes.known(id)) {
                check(failures, id, "isNormalCube (pushOutOfBlocks)", BlockShapes.normalCube(id), b.isNormalCube());
            }
            check(failures, id, "Material.blocksMovement", BlockShapes.blocksMovement(id), m.blocksMovement());
            check(failures, id, "Material.isSolid", Materials.solidMaterial(id), m.isSolid());
            check(failures, id, "Material.water", Materials.water(id), m == Material.water);
            check(failures, id, "Material.lava", Materials.lava(id), m == Material.lava);
            check(failures, id, "Material.air", id == 0, m == Material.air);
            check(failures, id, "isOnLadder", Materials.ladder(id), b == Blocks.ladder || b == Blocks.vine);
            check(failures, id, "landing block below", Materials.fenceLike(id),
                    b instanceof BlockFence || b instanceof BlockWall || b instanceof BlockFenceGate);
            if (Materials.slipperiness(id) != b.slipperiness) {
                failures.add(id + " slipperiness: model " + Materials.slipperiness(id) + ", vanilla "
                        + b.slipperiness);
            }
        }
        System.out.println("Block properties 1.7: " + blocks + " blocks, " + failures.size() + " failures");
        failures.forEach(System.out::println);
        assertTrue(blocks > 170, "blocks: " + blocks);
        assertEquals(0, failures.size(), "block properties that differ from vanilla 1.7.10");
    }

    @Test
    void entityHooksAreTheModelledOnes() throws ReflectiveOperationException {
        Map<String, String> expected = new TreeMap<>();
        Class<?>[][] hooks = {
                {World.class, int.class, int.class, int.class, Entity.class},
                {World.class, int.class, int.class, int.class, Entity.class},
                {World.class, int.class, int.class, int.class, Entity.class, float.class},
                {World.class, int.class, int.class, int.class, Entity.class, Vec3.class}};
        String[] names = {"onEntityCollidedWithBlock", "onEntityWalking", "onFallenUpon", "velocityToAddToEntity"};
        String[] kinds = {"collided", "walked", "fallOn", "acceleration"};
        Map<String, String> found = new TreeMap<>();
        for (int id = 1; id < 256; id++) {
            if (!registered(id)) {
                continue;
            }
            Block b = Block.getBlockById(id);
            for (int h = 0; h < hooks.length; h++) {
                Class<?> c = b.getClass().getMethod(names[h], hooks[h]).getDeclaringClass();
                if (c != Block.class) {
                    found.merge(kinds[h] + " " + c.getSimpleName(), String.valueOf(id), (x, y) -> x + "," + y);
                }
            }
        }
        System.out.println("Entity hooks 1.7: " + found);
        // As in 1.8 (BlockOracleTest), without slime: only soul sand, cobweb and the liquids move a player.
        expected.put("collided BlockSoulSand", "motion x/z * 0.4");
        expected.put("collided BlockWeb", "setInWeb");
        expected.put("collided BlockCactus", "attackEntityFrom: false on the client's player");
        expected.put("collided BlockPortal", "setInPortal: the portal timer");
        expected.put("collided BlockEndPortal", "travelToDimension, server only");
        expected.put("collided BlockBasePressurePlate", "redstone, server only");
        expected.put("collided BlockTripWire", "redstone, server only");
        expected.put("collided BlockRailDetector", "redstone, server only");
        expected.put("collided BlockCauldron", "extinguishes, server only");
        expected.put("collided BlockButton", "arrows press wooden buttons, server only");
        expected.put("collided BlockTNT", "burning arrows, server only");
        expected.put("walked BlockRedstoneOre", "lights up");
        expected.put("walked BlockStairs", "the stairs' model block");
        expected.put("fallOn BlockFarmland", "tramples, server only");
        expected.put("acceleration BlockLiquid", "the flow (PlayerPhysics.waterPush)");
        expected.put("acceleration BlockStairs", "the stairs' model block: none");
        assertEquals(expected.keySet(), found.keySet(), "block classes overriding a movement hook");
    }

    /** The 1.7 states ViaRewind can send: {@code LegacyBlocks.map} of every 1.8 state (moving pistons left out). */
    private static final int[] REACHABLE = reachable();

    private static int[] reachable() {
        java.util.TreeSet<Integer> set = new java.util.TreeSet<>();
        for (int id = 0; id < States18.VALID_DATA.length; id++) {
            for (int data = 0; data < 16; data++) {
                if (id != 36 && States18.valid(id, data)) {
                    set.add(LegacyBlocks.map(id << 4 | data));
                }
            }
        }
        return set.stream().mapToInt(Integer::intValue).toArray();
    }

    private static boolean registered(int id) {
        if (id == 0) {
            return true;
        }
        Block b = Block.getBlockById(id);
        return b != null && b != Blocks.air && Block.getIdFromBlock(b) == id;
    }

    private static void check(List<String> failures, int id, String what, boolean model, boolean vanilla) {
        if (model != vanilla) {
            failures.add(id + " " + what + ": model " + model + ", vanilla " + vanilla);
        }
    }

    private static final class Result {
        int states;
        int statesWithBoxes;
        int caughtStates;
        long compared;
        long withBoxes;
        final List<String> failures = new ArrayList<>();
        /** States with a failure (the first one of each is listed). */
        final java.util.Set<Integer> failedStates = new java.util.TreeSet<>();
    }

    /** The core's view: the 1.7 blocks, the 1.7 branch on. */
    private static final class View implements BlockStates {
        final VanillaWorld17 w;
        int shared = OWN_BOUNDS;

        View(VanillaWorld17 w) {
            this.w = w;
        }

        @Override
        public int state(int x, int y, int z) {
            return stateAt(w, x, y, z);
        }

        @Override
        public boolean legacy() {
            return true;
        }

        @Override
        public int sharedBounds(int id) {
            return shared;
        }
    }

    private static Result run(double grow) {
        Random random = new Random(20261222L);
        VanillaWorld17 w = new VanillaWorld17();
        View view = new View(w);
        Result r = new Result();
        List<AxisAlignedBB> vanilla = new ArrayList<>();
        List<AxisAlignedBB> sink = new ArrayList<>();
        BoxList core = new BoxList();
        for (int st : REACHABLE) {
            int id = st >>> 4;
            int meta = st & 15;
            if (id == 0) {
                continue;
            }
            // 1.8 cubes LegacyBlocks leaves (prismarine, sea lantern, red sandstone) are some 1.7 cube: VanillaWorld17
            // places stone, and both sides read the world.
            w.set(X, Y, Z, id, meta);
            Block block = w.getBlock(X, Y, Z);
            boolean shared = Arrays.stream(SHARED).anyMatch(s -> s == id);
            {
                boolean hasBoxes = false;
                boolean caught = false;
                for (int k = 0; k < CONFIGS; k++) {
                    clear(w);
                    if (k % 4 != 0) {
                        neighbours(w, random, id);
                    }
                    w.set(X, Y, Z, id, meta);
                    if (door(id) && k % 3 != 2) {
                        boolean upper = (meta & 8) != 0;
                        w.set(X, upper ? Y - 1 : Y + 1, Z, id, upper ? random.nextInt(8) : 8 | random.nextInt(4));
                    }
                    for (int q = 0; q < QUERIES; q++) {
                        boolean disturbed = q % 2 == 1;
                        if (disturbed) {
                            disturb(w, block, random, sink);
                        } else {
                            block.setBlockBoundsBasedOnState(w, X, Y, Z);
                        }
                        double[] m = query(random, q);
                        vanilla.clear();
                        String error = null;
                        try {
                            block.addCollisionBoxesToList(w, X, Y, Z,
                                    AxisAlignedBB.getBoundingBox(m[0], m[1], m[2], m[3], m[4], m[5]), vanilla, null);
                        } catch (RuntimeException e) {
                            error = e.toString();
                        }
                        double[] v = sorted(vanilla);
                        double[] c = null;
                        int variants = !shared ? 1 : id == 145 ? BlockShapes.ANVIL_VARIANTS : BlockShapes.CHEST_VARIANTS;
                        for (int s = shared && disturbed ? 0 : -1; s < (shared && disturbed ? variants : 0); s++) {
                            view.shared = s < 0 ? BlockStates.OWN_BOUNDS : s;
                            core.clear();
                            BlockShapes.collect(view, X, Y, Z, m[0], m[1], m[2], m[3], m[4], m[5], core);
                            c = sorted(core, grow);
                            if (!core.uncertain() && Arrays.equals(v, c)) {
                                break;
                            }
                        }
                        view.shared = BlockStates.OWN_BOUNDS;
                        r.compared++;
                        if (v.length > 0) {
                            r.withBoxes++;
                            hasBoxes = true;
                        }
                        if (error != null || core.uncertain() || !Arrays.equals(v, c)) {
                            caught = true;
                            if (grow == 0.0D && r.failedStates.add(id << 4 | meta)) {
                                r.failures.add(String.format("%d:%d%s query %s: vanilla %s, model %s%s%s around %s", id,
                                        meta, disturbed ? " (bounds set elsewhere)" : "", Arrays.toString(m), fmt(v),
                                        fmt(c), core.uncertain() ? " uncertain" : "", error == null ? "" : " " + error,
                                        around(w)));
                            }
                        }
                    }
                }
                r.states++;
                if (hasBoxes) {
                    r.statesWithBoxes++;
                    if (caught) {
                        r.caughtStates++;
                    }
                }
            }
        }
        return r;
    }

    private static double[] query(Random random, int q) {
        if (q < 2) {
            return new double[]{X - 2, Y - 2, Z - 2, X + 3, Y + 3, Z + 3};
        }
        double[] m = new double[6];
        double[] o = {X, Y, Z};
        for (int a = 0; a < 3; a++) {
            double lo;
            double hi;
            if (random.nextBoolean()) {
                lo = (random.nextInt(48) - 16) / 16.0;
                hi = lo + random.nextInt(26) / 16.0;
            } else {
                lo = -0.7 + random.nextDouble() * 2.4;
                hi = lo + random.nextDouble() * 1.2;
            }
            m[a] = o[a] + lo;
            m[a + 3] = o[a] + hi;
        }
        return m;
    }

    private static void disturb(VanillaWorld17 w, Block block, Random random, List<AxisAlignedBB> sink) {
        sink.clear();
        int id = Block.getIdFromBlock(block);
        switch (random.nextInt(3)) {
            case 0:
                block.setBlockBoundsForItemRender();
                break;
            case 1: {
                int fx = X + 6;
                int fz = Z + 6;
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        w.set(fx + dx, Y, fz + dz, 0, 0);
                    }
                }
                w.set(fx, Y, fz, id, random.nextInt(16));
                int side = random.nextInt(6);
                if (side < 4) {
                    w.set(fx + (side == 2 ? -1 : side == 3 ? 1 : 0), Y, fz + (side == 0 ? -1 : side == 1 ? 1 : 0), id,
                            random.nextInt(6));
                }
                if (random.nextBoolean()) {
                    block.setBlockBoundsBasedOnState(w, fx, Y, fz);
                } else {
                    block.addCollisionBoxesToList(w, fx, Y, fz,
                            AxisAlignedBB.getBoundingBox(-1e3, -1e3, -1e3, 1e3, 1e3, 1e3), sink, null);
                }
                break;
            }
            default:
                break;
        }
    }

    private static void neighbours(VanillaWorld17 w, Random random, int id) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    int roll = random.nextInt(8);
                    int st;
                    if (roll == 1) {
                        st = REACHABLE[random.nextInt(REACHABLE.length)];
                    } else {
                        st = reachableOf(roll == 0 ? id : PALETTE[random.nextInt(PALETTE.length)], random);
                    }
                    w.set(X + dx, Y + dy, Z + dz, st >>> 4, st & 15);
                }
            }
        }
    }

    /** A state of the 1.7 block {@code id} ViaRewind can send, air if none. */
    private static int reachableOf(int id, Random random) {
        int n = 0;
        int pick = 0;
        for (int st : REACHABLE) {
            if (st >>> 4 == id && random.nextInt(++n) == 0) {
                pick = st;
            }
        }
        return pick;
    }

    private static boolean door(int id) {
        return id == 64 || id == 71;
    }

    /** The non-air neighbours, {@code dx,dy,dz=id:meta}. */
    private static String around(VanillaWorld17 w) {
        StringBuilder sb = new StringBuilder();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int st = stateAt(w, X + dx, Y + dy, Z + dz);
                    if (st != 0 && (dx | dy | dz) != 0) {
                        sb.append(dx).append(',').append(dy).append(',').append(dz).append('=').append(st >>> 4)
                                .append(':').append(st & 15).append(' ');
                    }
                }
            }
        }
        return sb.toString().trim();
    }

    private static int stateAt(VanillaWorld17 w, int x, int y, int z) {
        return Block.getIdFromBlock(w.getBlock(x, y, z)) << 4 | w.getBlockMetadata(x, y, z);
    }

    private static void clear(VanillaWorld17 w) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    w.set(X + dx, Y + dy, Z + dz, 0, 0);
                }
            }
        }
    }

    private static final Comparator<double[]> BOX_ORDER = (p, q) -> {
        for (int i = 0; i < 6; i++) {
            int c = Double.compare(p[i], q[i]);
            if (c != 0) {
                return c;
            }
        }
        return 0;
    };

    private static double[] sorted(List<AxisAlignedBB> boxes) {
        List<double[]> l = new ArrayList<>();
        for (AxisAlignedBB b : boxes) {
            l.add(new double[]{b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ});
        }
        return flat(l);
    }

    private static double[] sorted(BoxList boxes, double grow) {
        List<double[]> l = new ArrayList<>();
        for (int i = 0; i < boxes.size(); i++) {
            l.add(new double[]{boxes.minX(i) - grow, boxes.minY(i) - grow, boxes.minZ(i) - grow,
                    boxes.maxX(i) + grow, boxes.maxY(i) + grow, boxes.maxZ(i) + grow});
        }
        return flat(l);
    }

    private static double[] flat(List<double[]> l) {
        l.sort(BOX_ORDER);
        double[] out = new double[l.size() * 6];
        for (int i = 0; i < l.size(); i++) {
            System.arraycopy(l.get(i), 0, out, i * 6, 6);
        }
        return out;
    }

    private static String fmt(double[] boxes) {
        if (boxes == null) {
            return "-";
        }
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < boxes.length; i += 6) {
            sb.append(i == 0 ? "" : " ").append(String.format("(%s %s %s / %s %s %s)", boxes[i] - X,
                    boxes[i + 1] - Y, boxes[i + 2] - Z, boxes[i + 3] - X, boxes[i + 4] - Y, boxes[i + 5] - Z));
        }
        return sb.append(']').toString();
    }
}
