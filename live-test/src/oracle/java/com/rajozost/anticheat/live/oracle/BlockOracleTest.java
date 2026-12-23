package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.Materials;
import net.minecraft.server.AxisAlignedBB;
import net.minecraft.server.Block;
import net.minecraft.server.BlockCobbleWall;
import net.minecraft.server.BlockFence;
import net.minecraft.server.BlockFenceGate;
import net.minecraft.server.BlockPosition;
import net.minecraft.server.Blocks;
import net.minecraft.server.DispenserRegistry;
import net.minecraft.server.Entity;
import net.minecraft.server.IBlockData;
import net.minecraft.server.Material;
import net.minecraft.server.Vec3D;
import net.minecraft.server.World;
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
 * Every 1.8 block state against Mojang's own 1.8.8 blocks (the 1.8.9 client's are the same bytecode,
 * docs/PHYSICS-ORACLE.md): {@link BlockShapes#collect} against {@code Block.addCollisionBoxesToList} in random
 * neighbourhoods and for query boxes on the 1/16 grid (strict intersection), with the block's shared bounds as the
 * client's other code leaves them; and every property the movement code reads from a block id ({@code Material},
 * slipperiness, the landing block, ladders, the blocks whose entity hooks change a player's motion).
 */
class BlockOracleTest {

    private static final int[] PALETTE = {0, 0, 0, 0, 0, 0, 1, 20, 95, 85, 113, 188, 139, 101, 102, 160, 107, 183, 53,
            44, 54, 146, 64, 96, 65, 31, 78, 106, 89, 169, 18, 79, 174, 86, 91, 103, 46, 52, 123, 88, 81, 30, 154,
            118, 120, 165, 166, 138, 26, 145, 33, 34, 29, 127, 171, 70, 72, 147, 148, 151, 178, 117, 116, 122, 130};
    private static final int CONFIGS = Integer.getInteger("oracle.blockConfigs", 24);
    private static final int QUERIES = Integer.getInteger("oracle.blockQueries", 12);
    private static final int X = 8;
    private static final int Y = 64;
    private static final int Z = 8;
    /** Ids whose collision box is the shared bounds of the last one set ({@link BlockStates#sharedBounds}). */
    private static final int[] SHARED = {54, 145, 146};

    @BeforeAll
    static void bootstrap() {
        DispenserRegistry.c();
    }

    @Test
    void everyStateCollidesAsVanilla() {
        Result r = run(0.0D);
        System.out.println("Block oracle: " + r.states + " states, " + r.compared + " queries (" + r.withBoxes
                + " with boxes), " + r.failures.size() + " failures");
        r.failures.stream().limit(40).forEach(System.out::println);
        assertTrue(r.states > 1300, "states tested: " + r.states);
        assertEquals(0, r.failures.size(), "collision boxes that differ from vanilla (first 40 above)");
    }

    /** The comparison must be able to fail: a box grown by 1E-9 on each side is caught for every state with a box. */
    @Test
    void grownBoxesAreCaught() {
        Result r = run(1.0E-9D);
        System.out.println("Block oracle (boxes grown 1E-9): " + r.caughtStates + " of " + r.statesWithBoxes
                + " states with a box caught");
        assertEquals(r.statesWithBoxes, r.caughtStates);
    }

    /**
     * The blocks whose shape joins a neighbour (fences, panes, bars, walls, stairs, chests) next to every state of
     * every block, on each side: which neighbours they join is decided by the neighbour's class, material and cube
     * flags, so every one is tried rather than a sample.
     */
    @Test
    void everyNeighbourJoinsAsVanilla() {
        int[][] joining = {{85, 0}, {113, 0}, {188, 0}, {189, 0}, {190, 0}, {191, 0}, {192, 0}, {101, 0}, {102, 0},
                {160, 5}, {139, 0}, {139, 1}, {53, 0}, {53, 6}, {109, 3}, {114, 4}, {54, 2}, {146, 5}};
        VanillaWorld w = new VanillaWorld();
        View view = new View(w);
        BlockPosition pos = new BlockPosition(X, Y, Z);
        List<AxisAlignedBB> vanilla = new ArrayList<>();
        BoxList core = new BoxList();
        List<String> failures = new ArrayList<>();
        int compared = 0;
        int[][] sides = {{0, -1}, {0, 1}, {-1, 0}, {1, 0}};
        for (int[] j : joining) {
            Block block = Block.getById(j[0]);
            for (int nid = 0; nid < 256; nid++) {
                Block nb = Block.getById(nid);
                if (nid != 0 && (nb == null || Block.getId(nb) != nid)) {
                    continue;
                }
                for (int ndata = 0; ndata < 16; ndata++) {
                    for (int[] side : sides) {
                        clear(w);
                        int n = w.set(X + side[0], Y, Z + side[1], nid, ndata);
                        if (n < 0 || (n & 0xF) != ndata) {
                            continue;
                        }
                        int state = w.set(X, Y, Z, j[0], j[1]);
                        IBlockData placed = w.getType(pos);
                        block.updateShape(w, pos);
                        vanilla.clear();
                        AxisAlignedBB all = new AxisAlignedBB(X - 2, Y - 2, Z - 2, X + 3, Y + 3, Z + 3);
                        block.a(w, pos, placed, all, vanilla, null);
                        core.clear();
                        BlockShapes.collect(view, X, Y, Z, X - 2, Y - 2, Z - 2, X + 3, Y + 3, Z + 3, core);
                        double[] v = sorted(vanilla);
                        double[] c = sorted(core, 0.0D);
                        compared++;
                        if (core.uncertain() || !Arrays.equals(v, c)) {
                            failures.add(String.format("%d:%d with %d:%d at %d,%d: vanilla %s, model %s%s", j[0],
                                    state & 15, nid, ndata, side[0], side[1], fmt(v), fmt(c),
                                    core.uncertain() ? " uncertain" : ""));
                        }
                    }
                }
            }
        }
        System.out.println("Block joins: " + compared + " neighbourhoods, " + failures.size() + " failures");
        failures.stream().limit(40).forEach(System.out::println);
        assertTrue(compared > 80_000, "compared: " + compared);
        assertEquals(0, failures.size(), "joined shapes that differ from vanilla (first 40 above)");
    }

    /**
     * Stairs next to stairs on every side, every facing and half of each (and air): the step's shape comes from the
     * stairs in front and behind, so every combination is tried.
     */
    @Test
    void everyStairNeighbourhoodIsVanillas() {
        VanillaWorld w = new VanillaWorld();
        View view = new View(w);
        BlockPosition pos = new BlockPosition(X, Y, Z);
        List<AxisAlignedBB> vanilla = new ArrayList<>();
        BoxList core = new BoxList();
        List<String> failures = new ArrayList<>();
        int compared = 0;
        int[] around = new int[17];
        for (int i = 0; i < 8; i++) {
            around[1 + i] = 53 << 4 | i;
            around[9 + i] = 67 << 4 | i;
        }
        Block block = Block.getById(53);
        AxisAlignedBB all = new AxisAlignedBB(X - 2, Y - 2, Z - 2, X + 3, Y + 3, Z + 3);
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
                            block.a(w, pos, w.getType(pos), all, vanilla, null);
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
        System.out.println("Stair neighbourhoods: " + compared + ", " + failures.size() + " failures");
        failures.stream().limit(40).forEach(System.out::println);
        assertEquals(0, failures.size(), "stair shapes that differ from vanilla (first 40 above)");
    }

    /** {@link States18} is the list of 1.8 states the 1.7 oracle reads. */
    @Test
    void statesListIsCurrent() {
        VanillaWorld w = new VanillaWorld();
        int[] masks = new int[198];
        for (int id = 0; id < masks.length; id++) {
            Block b = Block.getById(id);
            if (id != 0 && (b == null || Block.getId(b) != id)) {
                continue;
            }
            for (int data = 0; data < 16; data++) {
                int st = w.set(X, Y, Z, id, data);
                if (st >= 0 && (st & 15) == data && (id != 0 || data == 0)) {
                    masks[id] |= 1 << data;
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < masks.length; i++) {
            sb.append(i % 12 == 0 ? "\n            " : " ").append(String.format("0x%04x,", masks[i]));
        }
        assertTrue(Arrays.equals(masks, States18.VALID_DATA), "States18.VALID_DATA should be:" + sb);
    }

    /** What the movement code reads from a block id, for every block 1.8 has. */
    @Test
    void everyBlockHasVanillasProperties() {
        List<String> failures = new ArrayList<>();
        int blocks = 0;
        for (int id = 0; id < 256; id++) {
            Block b = Block.getById(id);
            if (id != 0 && (b == null || Block.getId(b) != id)) {
                assertTrue(!BlockShapes.known(id), "an id 1.8 does not have is known: " + id);
                continue;
            }
            blocks++;
            Material m = b.getMaterial();
            check(failures, id, "known", BlockShapes.known(id), id != 36);
            if (BlockShapes.known(id)) {
                check(failures, id, "isNormalCube (isOpenBlockSpace)", BlockShapes.normalCube(id), b.isOccluding());
            }
            check(failures, id, "Material.blocksMovement", BlockShapes.blocksMovement(id), m.isSolid());
            check(failures, id, "Material.isSolid", Materials.solidMaterial(id), m.isBuildable());
            check(failures, id, "Material.water", Materials.water(id), m == Material.WATER);
            check(failures, id, "Material.lava", Materials.lava(id), m == Material.LAVA);
            check(failures, id, "Material.air", id == 0, m == Material.AIR);
            check(failures, id, "isOnLadder", Materials.ladder(id), b == Blocks.LADDER || b == Blocks.VINE);
            check(failures, id, "landing block below air", Materials.fenceLike(id),
                    b instanceof BlockFence || b instanceof BlockCobbleWall || b instanceof BlockFenceGate);
            if (Materials.slipperiness(id) != b.frictionFactor) {
                failures.add(id + " slipperiness: model " + Materials.slipperiness(id) + ", vanilla "
                        + b.frictionFactor);
            }
        }
        System.out.println("Block properties: " + blocks + " blocks, " + failures.size() + " failures");
        failures.forEach(System.out::println);
        assertTrue(blocks > 190, "blocks: " + blocks);
        assertEquals(0, failures.size(), "block properties that differ from vanilla");
    }

    /**
     * Every block class that overrides an entity hook {@code moveEntity} calls for a player: each was read in the
     * decompiled client and either changes motion as the model does (soul sand, cobweb, slime, liquids) or only
     * touches things the movement does not depend on (damage, redstone, fire, portals, statistics, the farmland it
     * tramples on the server).
     */
    @Test
    void entityHooksAreTheModelledOnes() throws ReflectiveOperationException {
        Map<String, String> expected = new TreeMap<>();
        // Entity.doBlockCollisions: onEntityCollidedWithBlock(World, BlockPos, IBlockState, Entity).
        expected.put("collided BlockSlowSand", "soul sand: motion x/z * 0.4 (PlayerPhysics.blockCollisions)");
        expected.put("collided BlockWeb", "cobweb: setInWeb (PlayerPhysics.blockCollisions)");
        expected.put("collided BlockCactus", "attackEntityFrom: false on EntityPlayerSP");
        expected.put("collided BlockPortal", "setPortal: the portal timer");
        expected.put("collided BlockEnderPortal", "travelToTheEnd, server only");
        expected.put("collided BlockPressurePlateAbstract", "redstone, server only");
        expected.put("collided BlockTripwire", "redstone, server only");
        expected.put("collided BlockMinecartDetector", "redstone, server only");
        expected.put("collided BlockCauldron", "extinguishes, server only");
        expected.put("collided BlockButtonAbstract", "arrows press wooden buttons, server only");
        expected.put("collided BlockTNT", "burning arrows, server only");
        // moveEntity: onEntityCollidedWithBlock(World, BlockPos, Entity) for the block walked on.
        expected.put("walked BlockSlime", "slime: motion x/z * (0.4 + |motionY| * 0.2) (PlayerPhysics.move)");
        expected.put("walked BlockRedstoneOre", "lights up: lit redstone ore, the same cube");
        expected.put("walked BlockStairs", "the stairs' model block: planks, stone, bricks, sandstone, quartz");
        // updateFallState: onFallenUpon / onLanded.
        expected.put("fallOn BlockSlime", "fall damage only");
        expected.put("fallOn BlockSoil", "tramples, server only");
        expected.put("landed BlockSlime", "slime: bounce (PlayerPhysics.move)");
        // handleWaterMovement / handleLavaMovement: modifyAcceleration.
        expected.put("acceleration BlockFluids", "the flow (PlayerPhysics.waterPush)");
        expected.put("acceleration BlockStairs", "the stairs' model block: none");

        Class<?>[][] hooks = {
                {World.class, BlockPosition.class, IBlockData.class, Entity.class},
                {World.class, BlockPosition.class, Entity.class},
                {World.class, BlockPosition.class, Entity.class, float.class},
                {World.class, Entity.class},
                {World.class, BlockPosition.class, Entity.class, Vec3D.class}};
        String[] names = {"a", "a", "fallOn", "a", "a"};
        String[] kinds = {"collided", "walked", "fallOn", "landed", "acceleration"};
        Map<String, String> found = new TreeMap<>();
        for (int id = 1; id < 256; id++) {
            Block b = Block.getById(id);
            if (b == null || Block.getId(b) != id) {
                continue;
            }
            for (int h = 0; h < hooks.length; h++) {
                Class<?> c = b.getClass().getMethod(names[h], hooks[h]).getDeclaringClass();
                if (c != Block.class) {
                    found.merge(kinds[h] + " " + c.getSimpleName(), String.valueOf(id), (x, y) -> x + "," + y);
                }
            }
        }
        System.out.println("Entity hooks: " + found);
        assertEquals(expected.keySet(), found.keySet(), "block classes overriding a movement hook");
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
    }

    /** The core's view of the world: the states as the client is sent them. */
    private static final class View implements BlockStates {
        final VanillaWorld w;
        int shared = OWN_BOUNDS;

        View(VanillaWorld w) {
            this.w = w;
        }

        @Override
        public int state(int x, int y, int z) {
            return stateAt(w, x, y, z);
        }

        @Override
        public int sharedBounds(int id) {
            return shared;
        }
    }

    private static Result run(double grow) {
        Random random = new Random(20261222L);
        VanillaWorld w = new VanillaWorld();
        View view = new View(w);
        BlockPosition pos = new BlockPosition(X, Y, Z);
        Result r = new Result();
        List<AxisAlignedBB> vanilla = new ArrayList<>();
        List<AxisAlignedBB> sink = new ArrayList<>();
        BoxList core = new BoxList();
        for (int id = 1; id < 256; id++) {
            Block block = Block.getById(id);
            if (block == null || Block.getId(block) != id || id == 36) {
                continue;
            }
            final int blockId = id;
            boolean shared = Arrays.stream(SHARED).anyMatch(s -> s == blockId);
            for (int data = 0; data < 16; data++) {
                boolean stateTested = false;
                boolean hasBoxes = false;
                boolean caught = false;
                for (int k = 0; k < CONFIGS; k++) {
                    clear(w);
                    if (k % 4 != 0) {
                        neighbours(w, random, id);
                    }
                    int state = w.set(X, Y, Z, id, data);
                    if (state < 0 || (state & 0xF) != data) {
                        break;
                    }
                    if (door(id) && k % 3 != 2) {
                        // The other half: above a lower half, below an upper one, with random data of its kind.
                        boolean upper = (data & 8) != 0;
                        w.set(X, upper ? Y - 1 : Y + 1, Z, id, upper ? random.nextInt(8) : 8 | random.nextInt(4));
                    }
                    stateTested = true;
                    IBlockData placed = w.getType(pos);
                    // Half the queries with the block's own bounds (as the client's own last ray-trace of it would
                    // leave them), half after other code set them.
                    for (int q = 0; q < QUERIES; q++) {
                        boolean disturbed = q % 2 == 1;
                        if (disturbed) {
                            disturb(w, block, random, sink);
                        } else {
                            block.updateShape(w, pos);
                        }
                        double[] m = query(random, q);
                        AxisAlignedBB mask = new AxisAlignedBB(m[0], m[1], m[2], m[3], m[4], m[5]);
                        vanilla.clear();
                        String error = null;
                        try {
                            block.a(w, pos, placed, mask, vanilla, null);
                        } catch (RuntimeException e) {
                            error = e.toString();
                        }
                        double[] v = sorted(vanilla);
                        double[] c = null;
                        int variants = !shared ? 1 : id == 145 ? BlockShapes.ANVIL_VARIANTS : BlockShapes.CHEST_VARIANTS;
                        // With shared bounds after other code, any variant may be the one set; the block's own one
                        // is what the model gives otherwise.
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
                            if (grow == 0.0D && r.failures.size() < 200) {
                                r.failures.add(String.format("%d:%d%s query %s: vanilla %s, model %s%s%s", id, data,
                                        disturbed ? " (bounds set elsewhere)" : "", Arrays.toString(m),
                                        fmt(v), fmt(c), core.uncertain() ? " uncertain" : "",
                                        error == null ? "" : " " + error));
                            }
                        }
                    }
                }
                if (stateTested) {
                    r.states++;
                    if (hasBoxes) {
                        r.statesWithBoxes++;
                        if (caught) {
                            r.caughtStates++;
                        }
                    }
                }
            }
        }
        return r;
    }

    /**
     * A query box: the whole neighbourhood, or bounds on the 1/16 grid around the block (touching a face is not
     * intersecting), or anywhere near it.
     */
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

    /** The client's other code sets the block's shared bounds: other states and neighbourhoods, item bounds. */
    private static void disturb(VanillaWorld w, Block block, Random random, List<AxisAlignedBB> sink) {
        sink.clear();
        AxisAlignedBB all = new AxisAlignedBB(-1e3, -1e3, -1e3, 1e3, 1e3, 1e3);
        int id = Block.getId(block);
        switch (random.nextInt(3)) {
            case 0:
                block.j();
                break;
            case 1: {
                // Another state of the same block elsewhere, maybe joined to one of its kind.
                BlockPosition far = new BlockPosition(X + 6, Y, Z + 6);
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        w.set(far.getX() + dx, Y, far.getZ() + dz, 0, 0);
                    }
                }
                if (w.set(far.getX(), Y, far.getZ(), id, random.nextInt(16)) >= 0) {
                    int side = random.nextInt(6);
                    if (side < 4) {
                        w.set(far.getX() + (side == 2 ? -1 : side == 3 ? 1 : 0), Y,
                                far.getZ() + (side == 0 ? -1 : side == 1 ? 1 : 0), id, random.nextInt(6));
                    }
                    IBlockData other = w.getType(far);
                    if (random.nextBoolean()) {
                        block.updateShape(w, far);
                    } else {
                        block.a(w, far, other, all, sink, null);
                    }
                }
                break;
            }
            default:
                break;
        }
    }

    private static void neighbours(VanillaWorld w, Random random, int id) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dy == 0 && dz == 0) {
                        continue;
                    }
                    int roll = random.nextInt(8);
                    int nid = roll == 0 ? id : roll == 1 ? random.nextInt(198) : PALETTE[random.nextInt(PALETTE.length)];
                    if (nid != 0 && Block.getById(nid) == Block.getById(0)) {
                        nid = 0;
                    }
                    if (w.set(X + dx, Y + dy, Z + dz, nid, random.nextInt(16)) < 0) {
                        w.set(X + dx, Y + dy, Z + dz, nid, 0);
                    }
                }
            }
        }
    }

    private static boolean door(int id) {
        return id == 64 || id == 71 || (id >= 193 && id <= 197);
    }

    private static int stateAt(VanillaWorld w, int x, int y, int z) {
        IBlockData d = w.getType(new BlockPosition(x, y, z));
        Block b = d.getBlock();
        return Block.getId(b) << 4 | b.toLegacyData(d);
    }

    private static void clear(VanillaWorld w) {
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
            l.add(new double[]{b.a, b.b, b.c, b.d, b.e, b.f});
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
            sb.append(i == 0 ? "" : " ").append(String.format("(%s %s %s / %s %s %s)", rel(boxes[i], X),
                    rel(boxes[i + 1], Y), rel(boxes[i + 2], Z), rel(boxes[i + 3], X), rel(boxes[i + 4], Y),
                    rel(boxes[i + 5], Z)));
        }
        return sb.append(']').toString();
    }

    private static String rel(double v, int o) {
        return Double.toString(v - o);
    }
}
