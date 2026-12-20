package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.check.wall.RayShapes;
import net.minecraft.server.AxisAlignedBB;
import net.minecraft.server.Block;
import net.minecraft.server.BlockPosition;
import net.minecraft.server.DispenserRegistry;
import net.minecraft.server.IBlockData;
import net.minecraft.server.MovingObjectPosition;
import net.minecraft.server.Vec3D;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link RayShapes} against Mojang's own 1.8.8 {@code World.rayTrace} with the arguments {@code getMouseOver} passes
 * ({@code World.rayTraceBlocks(eye, end, false, false, true)}): for every block state with a shape, in random
 * neighbourhoods, every ray that enters one of the shape's boxes (through a face vanilla does not skip,
 * {@link #FACE_MOVE}) must be stopped by vanilla no later than there.
 * Before each ray the block's shared bounds are disturbed as the client's other code does (collision boxes listed for
 * the same and other states, the item-render bounds), so a shape that only holds for freshly set bounds fails.
 */
class RayShapeOracleTest {

    /**
     * Neighbours drawn at random: air often, the blocks fences, panes and walls connect to, and any other block, so a
     * connection the tables claim wrongly shows.
     */
    private static final int[] PALETTE = {0, 0, 0, 0, 0, 0, 1, 20, 95, 85, 113, 188, 139, 101, 102, 160, 107, 183, 53,
            44, 54, 64, 96, 65, 31, 78, 106, 89, 169, 18, 79, 174, 86, 91, 103, 46, 52, 123, 88, 81, 30, 154, 118, 120,
            165, 166, 138};
    private static final int CONFIGS = Integer.getInteger("oracle.rayConfigs", 24);
    private static final int RAYS = Integer.getInteger("oracle.rays", 60);
    /**
     * How far past a box's entry vanilla may stop the ray (blocks): a ray that enters a face right at its edge is
     * rounded onto the next face, a few 1E-5 later. The wall checks keep every plane they prove at least
     * {@code WallGeometry.DEEP_GAP} (1E-3) before the target and grow its rectangle by {@code EPSILON} (1E-4), so a
     * ray stopped this close to the entry is stopped before the target.
     */
    private static final double LATE = 1.0e-4;
    /**
     * Vanilla ({@code Vec3D.a/b/c}, MCP {@code getIntermediateWith*Value}) skips a face when the segment's delta on its
     * axis squared is below 1E-7 (3.2E-4 blocks): a ray that grazes in through such a face is registered where it
     * leaves the box. Box entries are counted only through a face whose axis the ray still moves by this much from the
     * entry to its end. The wall checks rely only on entries through the near face on their plane's axis, with the ray
     * moving at least {@code WallGeometry.DEEP_GAP} (1E-3) along it from there to the target.
     */
    private static final double FACE_MOVE = 5.0e-4;
    private static final int X = 8;
    private static final int Y = 64;
    private static final int Z = 8;

    @BeforeAll
    static void bootstrap() {
        DispenserRegistry.c();
    }

    @Test
    void everyShapeStopsVanillasRayNoLaterThanItsBoxes() {
        Result r = run(false);
        System.out.println("RayShapes oracle: " + r.states + " states with a shape, " + r.rays + " rays entering a box, "
                + r.failures.size() + " failures, latest vanilla stop after a box entry " + String.format("%.2e", r.maxLate)
                + " blocks");
        r.failures.stream().limit(40).forEach(System.out::println);
        assertTrue(r.states > 300, "states tested: " + r.states);
        assertTrue(r.rays > 100_000, "rays tested: " + r.rays);
        assertEquals(0, r.failures.size(), "rays vanilla let through a shape's box (first 40 above)");
    }

    /** The comparison must be able to fail: every box grown by 0.02 on each side is caught for most shapes. */
    @Test
    void grownShapesAreCaught() {
        Result r = run(true);
        System.out.println("RayShapes oracle (boxes grown 0.02): " + r.caughtStates + " of " + r.states
                + " states caught");
        assertTrue(r.caughtStates > r.states * 3 / 4, r.caughtStates + " of " + r.states);
    }

    private static final class Result {
        int states;
        int caughtStates;
        double maxLate;
        long rays;
        final List<String> failures = new ArrayList<>();
    }

    private static Result run(boolean grow) {
        Random random = new Random(20261220L);
        VanillaWorld w = new VanillaWorld();
        BlockPosition pos = new BlockPosition(X, Y, Z);
        Result r = new Result();
        List<AxisAlignedBB> sink = new ArrayList<>();
        for (int id = 1; id < 256; id++) {
            Block block = Block.getById(id);
            if (block == null || Block.getId(block) != id) {
                continue;
            }
            for (int data = 0; data < 16; data++) {
                boolean door = RayShapes.door(id);
                if (!door && RayShapes.shape(id << 4 | data) == RayShapes.NONE) {
                    continue;
                }
                boolean stateTested = false;
                boolean caught = false;
                for (int k = 0; k < CONFIGS; k++) {
                    clear(w);
                    if (k % 3 != 0) {
                        neighbours(w, random, id);
                    }
                    int state = w.set(X, Y, Z, id, data);
                    if (state < 0 || (state & 0xF) != data) {
                        break;
                    }
                    int shape;
                    if (door) {
                        // The other half: above a lower half, below an upper one, with random data of its kind.
                        boolean upper = (data & 8) != 0;
                        int otherY = upper ? Y - 1 : Y + 1;
                        int otherData = upper ? random.nextInt(8) : 8 | random.nextInt(4);
                        int other = w.set(X, otherY, Z, id, otherData);
                        shape = other < 0 ? RayShapes.NONE : RayShapes.door(state, other);
                    } else if (RayShapes.connects(id)) {
                        shape = RayShapes.connected(state, stateAt(w, X, Y, Z - 1), stateAt(w, X, Y, Z + 1),
                                stateAt(w, X - 1, Y, Z), stateAt(w, X + 1, Y, Z));
                    } else {
                        shape = RayShapes.shape(state);
                    }
                    if (shape == RayShapes.NONE) {
                        continue;
                    }
                    double[] boxes = RayShapes.boxes(shape);
                    if (grow) {
                        for (int i = 0; i < boxes.length; i += 6) {
                            for (int a = 0; a < 3; a++) {
                                boxes[i + a] -= 0.02;
                                boxes[i + a + 3] += 0.02;
                            }
                        }
                    }
                    stateTested = true;
                    IBlockData placed = w.getType(pos);
                    for (int n = 0; n < RAYS; n++) {
                        disturb(w, block, placed, random, sink);
                        double[] s = start(random);
                        double[] e = beyond(s, end(random));
                        double t = entry(s, e, boxes);
                        if (Double.isNaN(t)) {
                            continue;
                        }
                        r.rays++;
                        MovingObjectPosition hit = w.rayTrace(new Vec3D(s[0], s[1], s[2]), new Vec3D(e[0], e[1], e[2]),
                                false, false, true);
                        double len = Math.sqrt(sq(e[0] - s[0]) + sq(e[1] - s[1]) + sq(e[2] - s[2]));
                        double vanilla = hit == null || hit.type != MovingObjectPosition.EnumMovingObjectType.BLOCK
                                ? Double.POSITIVE_INFINITY
                                : Math.sqrt(sq(hit.pos.a - s[0]) + sq(hit.pos.b - s[1]) + sq(hit.pos.c - s[2])) / len;
                        if (vanilla != Double.POSITIVE_INFINITY && vanilla > t) {
                            r.maxLate = Math.max(r.maxLate, (vanilla - t) * len);
                        }
                        if (vanilla > t + LATE / len) {
                            caught = true;
                            if (!grow && r.failures.size() < 200) {
                                r.failures.add(String.format("%d:%d shape %d: ray %s -> %s enters at t=%.6f, vanilla %s",
                                        id, data, shape, fmt(s), fmt(e), t,
                                        vanilla == Double.POSITIVE_INFINITY ? "no hit" : String.format("t=%.6f", vanilla)));
                            }
                        }
                    }
                }
                if (stateTested) {
                    r.states++;
                    if (caught) {
                        r.caughtStates++;
                    }
                }
            }
        }
        return r;
    }

    /** The client's other code leaves shared bounds behind: collision boxes of this and other states, item bounds. */
    private static void disturb(VanillaWorld w, Block block, IBlockData placed, Random random,
                                List<AxisAlignedBB> sink) {
        sink.clear();
        AxisAlignedBB all = new AxisAlignedBB(-1e3, -1e3, -1e3, 1e3, 1e3, 1e3);
        switch (random.nextInt(4)) {
            case 0:
                block.a(w, new BlockPosition(X, Y, Z), placed, all, sink, null);
                break;
            case 1:
                block.j();
                break;
            case 2:
                // Another state of the same block elsewhere (a different neighbourhood, data, open state).
                BlockPosition far = new BlockPosition(X + 6, Y, Z + 6);
                int data = random.nextInt(16);
                if (w.set(far.getX(), far.getY(), far.getZ(), Block.getId(block), data) >= 0) {
                    IBlockData other = w.getType(far);
                    block.updateShape(w, far);
                    block.a(w, far, other, all, sink, null);
                }
                break;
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

    /** The block at a cell as the client is sent it ({@code id << 4 | data}). */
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

    /** Outside the block's 3x3x3 neighbourhood. */
    private static double[] start(Random random) {
        double[] d = direction(random);
        double rad = 2.7 + random.nextDouble() * 1.5;
        return new double[]{X + 0.5 + d[0] * rad, Y + 0.5 + d[1] * rad, Z + 0.5 + d[2] * rad};
    }

    /** A point at or near the block, often on its faces' planes and edges (the cases rounding decides). */
    private static double[] end(Random random) {
        double[] p = new double[3];
        for (int a = 0; a < 3; a++) {
            double v = -0.3 + random.nextDouble() * 1.6;
            if (random.nextInt(6) == 0) {
                v = random.nextInt(17) / 16.0;
            }
            p[a] = v;
        }
        return new double[]{X + p[0], Y + p[1], Z + p[2]};
    }

    /**
     * The segment continued 1.5 blocks past {@code p}: {@code getMouseOver} traces blocks to 4.5 (5.0 in creative),
     * at least 1.5 past any wall in front of a target within the 3.0 entity reach. Vanilla's block walk can stop short
     * of a box the segment ends in by a hair, which no attack's ray does.
     */
    private static double[] beyond(double[] s, double[] p) {
        double len = Math.sqrt(sq(p[0] - s[0]) + sq(p[1] - s[1]) + sq(p[2] - s[2]));
        double k = 1.0 + 1.5 / len;
        return new double[]{s[0] + (p[0] - s[0]) * k, s[1] + (p[1] - s[1]) * k, s[2] + (p[2] - s[2]) * k};
    }

    private static double[] direction(Random random) {
        double x;
        double y;
        double z;
        double n;
        do {
            x = random.nextDouble() * 2 - 1;
            y = random.nextDouble() * 2 - 1;
            z = random.nextDouble() * 2 - 1;
            n = x * x + y * y + z * z;
        } while (n < 1e-6 || n > 1);
        n = Math.sqrt(n);
        return new double[]{x / n, y / n, z / n};
    }

    /** Segment parameter where the segment first enters a box (block at X, Y, Z), NaN if it misses or starts inside. */
    private static double entry(double[] s, double[] e, double[] boxes) {
        double best = Double.NaN;
        double[] o = {X, Y, Z};
        for (int i = 0; i < boxes.length; i += 6) {
            double t0 = 0;
            double t1 = 1;
            int face = -1;
            boolean inside = true;
            for (int a = 0; a < 3; a++) {
                double lo = o[a] + boxes[i + a];
                double hi = o[a] + boxes[i + a + 3];
                double d = e[a] - s[a];
                if (s[a] < lo || s[a] > hi) {
                    inside = false;
                }
                if (d == 0) {
                    if (s[a] < lo || s[a] > hi) {
                        t0 = 2;
                    }
                    continue;
                }
                double ta = (lo - s[a]) / d;
                double tb = (hi - s[a]) / d;
                if (Math.min(ta, tb) > t0) {
                    t0 = Math.min(ta, tb);
                    face = a;
                }
                t1 = Math.min(t1, Math.max(ta, tb));
            }
            if (inside) {
                return Double.NaN;
            }
            // Strictly inside the segment and through the box's interior, not along a face or an edge, through a face
            // vanilla does not skip.
            if (face < 0 || Math.abs(e[face] - s[face]) * (1 - t0) < FACE_MOVE) {
                continue;
            }
            if (t0 < t1 - 1e-6 && t0 <= 1 && (Double.isNaN(best) || t0 < best)) {
                best = t0;
            }
        }
        return best;
    }

    private static double sq(double v) {
        return v * v;
    }

    private static String fmt(double[] p) {
        return String.format("(%.4f, %.4f, %.4f)", p[0], p[1], p[2]);
    }
}
