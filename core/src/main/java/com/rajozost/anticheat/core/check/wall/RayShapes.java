package com.rajozost.anticheat.core.check.wall;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;

/**
 * Where the 1.8.9 mouse-over ray stops in a block that is not a full cube: the boxes of {@code Block.collisionRayTrace}
 * (the block's own bounds after {@code setBlockBoundsBasedOnState}, the stair's six octants), cut down to the part that
 * holds in every neighbour state. {@code World.rayTraceBlocks} as {@code getMouseOver} calls it stops on every block
 * with {@code canCollideCheck(state, false)}: slabs, stairs, fences, panes, walls, gates, doors, trapdoors, signs,
 * plants, cobwebs and more, not only full cubes.
 *
 * <p>A ray that enters one of these boxes has hit the block no later than there: the block's real shape contains it.
 * Left out on purpose: blocks whose bounds other code changes between ray traces (cauldron, hopper, brewing stand and
 * end portal frame set their bounds while listing collision boxes and leave them there), blocks that set their bounds
 * inside the ray trace from state the tables here do not hold (torches, and rails, whose ascending box vanilla's trace
 * does not always stop in), levers, cocoa, tripwire, moving and piston blocks, and the blocks WallA leaves out (slime,
 * beacon, barrier). Liquids and fire never stop the ray. Checked against Mojang's own
 * {@code World.rayTrace} for every state in {@code RayShapeOracleTest}.
 *
 * <p>States are {@code id << 4 | data}. Shapes are indexes into one table, {@link #NONE} for none.
 */
public final class RayShapes {

    /** No shape known: the ray is not proven to stop here. */
    public static final int NONE = 0;

    private static final int STATES = 256 << 4;
    /** Shape index by state; 0 none. */
    private static final short[] BY_STATE = new short[STATES];
    /** Boxes per shape, {@code minX, minY, minZ, maxX, maxY, maxZ} each, in block-local coordinates. */
    private static final double[][] SHAPES;
    /** Shapes of closed and open doors by {@code facing | open << 2 | hingeBit << 3}. */
    private static final short[] DOORS = new short[16];
    private static final boolean[] DOOR = new boolean[256];
    /** Ids with a shape in some state (doors included), and ids whose shape depends on the data. */
    private static final boolean[] SHAPED = new boolean[256];
    private static final boolean[] DATA_MATTERS = new boolean[256];
    /**
     * Near-face depths of every box, by {@code axis * 2} (positive direction: the box's minimum) or
     * {@code axis * 2 + 1} (negative: its maximum), in the order a ray along that direction meets them.
     */
    private static final double[][] DEPTHS = new double[6][];
    /** Per shape and direction, the bits of {@link #DEPTHS} its boxes' near faces lie at. */
    private static final long[][] DEPTH_MASKS;
    /** Fences, panes and cobblestone walls: their bounds reach towards the neighbours they connect to. */
    private static final int KIND_NONE = 0;
    private static final int KIND_WOOD_FENCE = 1;
    private static final int KIND_NETHER_FENCE = 2;
    private static final int KIND_PANE = 3;
    private static final int KIND_WALL = 4;
    private static final byte[] KIND = new byte[256];
    /** Shapes by kind and {@code north | south << 1 | west << 2 | east << 3}. */
    private static final short[][] CONNECTED = new short[5][16];
    /**
     * Blocks that are certainly opaque full cubes for 1.8.9's connection rules ({@code Material.isOpaque} and
     * {@code isFullCube}, not a gourd; {@code isFullBlock} for panes). Glass, leaves, ice, glowstone, sea lanterns,
     * TNT, lamps, spawners, pumpkins and melons are left out: they are not, or not on every client.
     */
    private static final boolean[] OPAQUE_FULL = new boolean[256];
    /**
     * Blocks that certainly connect to no fence, pane or wall: air and blocks far from a full cube (plants, slabs,
     * stairs, rails, redstone parts, signs, doors, trapdoors, carpets, snow layers). Fences, gates, panes and walls
     * themselves are decided by kind. Anything else is not known to a pane or a wall ({@link #connected}).
     */
    private static final boolean[] NEVER_JOINS = new boolean[256];

    private static final double[] FULL = {0, 0, 0, 1, 1, 1};

    static {
        List<double[]> shapes = new ArrayList<>();
        shapes.add(new double[0]);
        Builder b = new Builder(shapes);
        b.all(30, FULL); // cobweb
        b.all(81, FULL); // cactus: its collision box is smaller, its bounds are not
        b.all(88, FULL); // soul sand
        b.all(137, FULL); // command block
        b.all(175, FULL); // double plants, both halves
        b.all(6, box(0.1, 0, 0.1, 0.9, 0.8, 0.9)); // saplings
        b.all(31, box(0.1, 0, 0.1, 0.9, 0.8, 0.9)); // tall grass, ferns
        b.all(32, box(0.1, 0, 0.1, 0.9, 0.8, 0.9)); // dead bush
        b.all(37, box(0.3, 0, 0.3, 0.7, 0.6, 0.7)); // flowers
        b.all(38, box(0.3, 0, 0.3, 0.7, 0.6, 0.7));
        b.all(39, box(0.3, 0, 0.3, 0.7, 0.4, 0.7)); // mushrooms
        b.all(40, box(0.3, 0, 0.3, 0.7, 0.4, 0.7));
        b.all(83, box(0.125, 0, 0.125, 0.875, 1, 0.875)); // sugar cane
        b.all(26, box(0, 0, 0, 1, 0.5625, 1)); // bed
        b.all(55, box(0, 0, 0, 1, 0.0625, 1)); // redstone wire
        for (int id : new int[]{59, 115, 141, 142}) {
            b.all(id, box(0, 0, 0, 1, 0.25, 1)); // wheat, nether wart, carrots, potatoes
        }
        b.all(60, box(0, 0, 0, 1, 0.9375, 1)); // farmland
        for (int id : new int[]{54, 130, 146}) {
            // Chests and ender chests; a double chest reaches the neighbour's side.
            b.all(id, box(0.0625, 0, 0.0625, 0.9375, 0.875, 0.9375));
        }
        b.all(63, box(0.25, 0, 0.25, 0.75, 1, 0.75)); // standing sign
        b.all(176, box(0.25, 0, 0.25, 0.75, 1, 0.75)); // standing banner
        b.facing(68, 0.28125, 0.78125, 0.125); // wall sign
        b.facing(177, 0, 0.78125, 0.125); // wall banner
        b.facing(65, 0, 1, 0.125); // ladder
        // Without the neighbours: what every connection leaves (connected(): the real bounds).
        for (int id : new int[]{85, 188, 189, 190, 191, 192}) {
            b.all(id, box(0.375, 0, 0.375, 0.625, 1, 0.625)); // fence post
            KIND[id] = KIND_WOOD_FENCE;
        }
        b.all(113, box(0.375, 0, 0.375, 0.625, 1, 0.625));
        KIND[113] = KIND_NETHER_FENCE;
        for (int id : new int[]{101, 102, 160}) {
            b.all(id, box(0.4375, 0, 0.4375, 0.5625, 1, 0.5625)); // iron bars and panes: the middle
            KIND[id] = KIND_PANE;
        }
        b.all(139, box(0.3125, 0, 0.3125, 0.6875, 0.8125, 0.6875)); // cobblestone wall: post and straight piece
        KIND[139] = KIND_WALL;
        for (int id : new int[]{1, 2, 3, 4, 5, 7, 12, 13, 14, 15, 16, 17, 19, 21, 22, 23, 24, 25, 35, 41, 42, 43, 45,
                47, 48, 49, 56, 57, 58, 61, 62, 73, 74, 80, 82, 84, 87, 97, 98, 99, 100, 110, 112, 121, 125, 129, 133,
                152, 153, 155, 158, 159, 162, 168, 170, 172, 173, 179, 181}) {
            OPAQUE_FULL[id] = true;
        }
        for (int id : new int[]{0, 6, 26, 27, 28, 31, 32, 37, 38, 39, 40, 44, 50, 53, 55, 59, 63, 64, 65, 66, 67, 68,
                69, 70, 71, 72, 75, 76, 77, 78, 83, 93, 94, 96, 104, 105, 106, 108, 109, 111, 114, 115, 126, 128, 131,
                132, 134, 135, 136, 140, 141, 142, 143, 144, 147, 148, 149, 150, 151, 156, 157, 163, 164, 167, 171, 175,
                176, 177, 178, 180, 182, 193, 194, 195, 196, 197}) {
            NEVER_JOINS[id] = true;
        }
        for (int c = 0; c < 16; c++) {
            boolean n = (c & 1) != 0;
            boolean so = (c & 2) != 0;
            boolean w = (c & 4) != 0;
            boolean e = (c & 8) != 0;
            // BlockFence: the post grows to each connected side.
            double[] fence = box(w ? 0 : 0.375, 0, n ? 0 : 0.375, e ? 1 : 0.625, 1, so ? 1 : 0.625);
            CONNECTED[KIND_WOOD_FENCE][c] = (short) b.intern(fence);
            CONNECTED[KIND_NETHER_FENCE][c] = (short) b.intern(fence);
            CONNECTED[KIND_PANE][c] = (short) b.intern(pane(n, so, w, e));
            CONNECTED[KIND_WALL][c] = (short) b.intern(wall(n, so, w, e));
        }
        for (int id : new int[]{107, 183, 184, 185, 186, 187}) {
            // Fence gates, open or closed: the bounds follow the axis only.
            for (int data = 0; data < 16; data++) {
                b.put(id, data, (data & 1) == 0 ? box(0, 0, 0.375, 1, 1, 0.625) : box(0.375, 0, 0, 0.625, 1, 1));
            }
        }
        for (int id : new int[]{44, 126, 182}) {
            for (int data = 0; data < 16; data++) {
                b.put(id, data, (data & 8) == 0 ? box(0, 0, 0, 1, 0.5, 1) : box(0, 0.5, 0, 1, 1, 1)); // slabs
            }
        }
        for (int id : new int[]{53, 67, 108, 109, 114, 128, 134, 135, 136, 156, 163, 164, 180}) {
            for (int data = 0; data < 16; data++) {
                b.put(id, data, stairs(data));
            }
        }
        for (int id : new int[]{96, 167}) {
            for (int data = 0; data < 16; data++) {
                b.put(id, data, trapdoor(data));
            }
        }
        for (int data = 0; data < 16; data++) {
            b.put(78, data, box(0, 0, 0, 1, ((data & 7) + 1) * 0.125, 1)); // snow layers
            b.put(104, data, box(0.375, 0, 0.375, 0.625, ((data & 7) + 1) * 0.125, 0.625)); // stems
            b.put(105, data, box(0.375, 0, 0.375, 0.625, ((data & 7) + 1) * 0.125, 0.625));
            b.put(145, data, (data & 1) == 0 ? box(0.125, 0, 0, 0.875, 1, 1) : box(0, 0, 0.125, 1, 1, 0.875)); // anvil
            if (data < 7) {
                // Cake: (1 + 2 * bites) / 16 eaten from the west.
                b.put(92, data, box((1 + 2 * data) / 16.0, 0, 0.0625, 0.9375, 0.5, 0.9375));
            }
        }
        for (int id : new int[]{93, 94, 149, 150}) {
            b.all(id, box(0, 0, 0, 1, 0.125, 1)); // repeaters and comparators
        }
        for (int id : new int[]{70, 72}) {
            b.put(id, 0, box(0.0625, 0, 0.0625, 0.9375, 0.0625, 0.9375)); // pressure plates
            b.put(id, 1, box(0.0625, 0, 0.0625, 0.9375, 0.03125, 0.9375));
        }
        for (int id : new int[]{147, 148}) {
            for (int data = 0; data < 16; data++) {
                b.put(id, data, box(0.0625, 0, 0.0625, 0.9375, data == 0 ? 0.0625 : 0.03125, 0.9375));
            }
        }
        b.all(111, box(0, 0, 0, 1, 0.015625, 1)); // lily pad
        b.all(116, box(0, 0, 0, 1, 0.75, 1)); // enchanting table
        b.all(122, box(0.0625, 0, 0.0625, 0.9375, 1, 0.9375)); // dragon egg
        b.all(140, box(0.3125, 0, 0.3125, 0.6875, 0.375, 0.6875)); // flower pot
        b.all(151, box(0, 0, 0, 1, 0.375, 1)); // daylight sensors
        b.all(178, box(0, 0, 0, 1, 0.375, 1));
        b.all(171, box(0, 0, 0, 1, 0.0625, 1)); // carpet
        b.put(90, 1, box(0, 0, 0.375, 1, 1, 0.625)); // nether portal
        b.put(90, 2, box(0.375, 0, 0, 0.625, 1, 1));
        // Vines: one plate per side; several sides span their bounding box.
        b.put(106, 1, box(0, 0, 0.9375, 1, 1, 1));
        b.put(106, 2, box(0, 0, 0, 0.0625, 1, 1));
        b.put(106, 4, box(0, 0, 0, 1, 1, 0.0625));
        b.put(106, 8, box(0.9375, 0, 0, 1, 1, 1));
        for (int data : new int[]{3, 5, 6, 7, 9, 10, 11, 12, 13, 14, 15}) {
            b.put(106, data, FULL);
        }
        for (int data = 0; data < 16; data++) {
            int facing = data & 7;
            double t = (data & 8) == 0 ? 0.125 : 0.0625; // pressed buttons are thinner
            double[] button;
            switch (facing) {
                case 0:
                    button = box(0.3125, 1 - t, 0.375, 0.6875, 1, 0.625);
                    break;
                case 1:
                    button = box(0, 0.375, 0.3125, t, 0.625, 0.6875);
                    break;
                case 2:
                    button = box(1 - t, 0.375, 0.3125, 1, 0.625, 0.6875);
                    break;
                case 3:
                    button = box(0.3125, 0.375, 0, 0.6875, 0.625, t);
                    break;
                case 4:
                    button = box(0.3125, 0.375, 1 - t, 0.6875, 0.625, 1);
                    break;
                case 5:
                    button = box(0.3125, 0, 0.375, 0.6875, t, 0.625);
                    break;
                default:
                    button = null;
            }
            if (button != null) {
                b.put(77, data, button);
                b.put(143, data, button);
            }
        }
        for (int data = 0; data < 16; data++) {
            b.put(144, data, skull(data & 7));
        }
        for (int id : new int[]{64, 71, 193, 194, 195, 196, 197}) {
            DOOR[id] = true;
        }
        for (int key = 0; key < 16; key++) {
            DOORS[key] = (short) b.intern(door(key & 3, (key & 4) != 0, (key & 8) != 0));
        }
        SHAPES = shapes.toArray(new double[0][]);
        for (int id = 0; id < 256; id++) {
            boolean any = DOOR[id];
            boolean varies = DOOR[id];
            for (int data = 0; data < 16; data++) {
                any |= BY_STATE[id << 4 | data] != NONE;
                varies |= BY_STATE[id << 4 | data] != BY_STATE[id << 4];
            }
            SHAPED[id] = any;
            DATA_MATTERS[id] = varies;
        }
        DEPTH_MASKS = new long[SHAPES.length][6];
        for (int d = 0; d < 6; d++) {
            int axis = d >> 1;
            boolean positive = (d & 1) == 0;
            TreeSet<Double> faces = new TreeSet<>();
            for (double[] boxes : SHAPES) {
                for (int i = 0; i < boxes.length; i += 6) {
                    faces.add(boxes[i + axis + (positive ? 0 : 3)]);
                }
            }
            if (faces.size() > 64) {
                throw new IllegalStateException("more than 64 near-face depths on one axis");
            }
            double[] depths = new double[faces.size()];
            int n = 0;
            for (double v : positive ? faces : faces.descendingSet()) {
                depths[n++] = v;
            }
            DEPTHS[d] = depths;
            for (int shape = 1; shape < SHAPES.length; shape++) {
                double[] boxes = SHAPES[shape];
                for (int i = 0; i < boxes.length; i += 6) {
                    double face = boxes[i + axis + (positive ? 0 : 3)];
                    for (int k = 0; k < depths.length; k++) {
                        if (depths[k] == face) {
                            DEPTH_MASKS[shape][d] |= 1L << k;
                        }
                    }
                }
            }
        }
    }

    private RayShapes() {
    }

    /**
     * The shape of {@code state} ({@code id << 4 | data}), or {@link #NONE}. Doors need both halves: {@link #door}.
     */
    public static int shape(int state) {
        return state < 0 || state >= STATES ? NONE : BY_STATE[state];
    }

    /** True if {@code id} is a door: its shape needs the other half ({@link #door}). */
    public static boolean door(int id) {
        return id >= 0 && id < DOOR.length && DOOR[id];
    }

    /** True if some state of {@code id} has a shape: the other ids never stop the ray outside full cubes. */
    public static boolean shaped(int id) {
        return id >= 0 && id < 256 && SHAPED[id];
    }

    /** True if the shape of {@code id} depends on its data (and, for doors, on the other half's). */
    public static boolean dataMatters(int id) {
        return id >= 0 && id < 256 && DATA_MATTERS[id];
    }

    /** True if the shape of {@code id} grows towards its neighbours: fences, panes, iron bars, cobblestone walls. */
    public static boolean connects(int id) {
        return id >= 0 && id < 256 && KIND[id] != KIND_NONE;
    }

    /**
     * A fence's, pane's or cobblestone wall's shape with its horizontal neighbours' states ({@code id << 4 | data}, or
     * -1 where the client's block is not certain). A fence only grows: an unknown neighbour counts as not connected. A
     * pane's and a wall's bounds can shrink with a connection (an unconnected pane fills the block, a straight wall
     * is lower than its post), so with any unknown neighbour they keep what every case shares ({@link #shape}).
     */
    public static int connected(int state, int north, int south, int west, int east) {
        int id = state >>> 4;
        int kind = id >= 0 && id < 256 ? KIND[id] : KIND_NONE;
        if (kind == KIND_NONE) {
            return shape(state);
        }
        int jn = joins(kind, north);
        int js = joins(kind, south);
        int jw = joins(kind, west);
        int je = joins(kind, east);
        if ((kind == KIND_PANE || kind == KIND_WALL) && (jn < 0 || js < 0 || jw < 0 || je < 0)) {
            return shape(state);
        }
        // A fence's unknown neighbour counts as not connected: its bounds only grow with connections.
        return CONNECTED[kind][(jn > 0 ? 1 : 0) | (js > 0 ? 2 : 0) | (jw > 0 ? 4 : 0) | (je > 0 ? 8 : 0)];
    }

    /** 1.8.9's {@code canConnectTo} / {@code canPaneConnectToBlock}: 1 connects, 0 does not, -1 not known. */
    private static int joins(int kind, int neighbour) {
        if (neighbour < 0 || neighbour >>> 4 >= 256) {
            return -1;
        }
        int id = neighbour >>> 4;
        boolean joins;
        switch (kind) {
            case KIND_WOOD_FENCE:
            case KIND_NETHER_FENCE:
                joins = KIND[id] == kind || gate(id);
                break;
            case KIND_PANE:
                joins = KIND[id] == KIND_PANE || id == 20 || id == 95;
                break;
            default:
                joins = id == 139 || gate(id);
                break;
        }
        if (joins || OPAQUE_FULL[id]) {
            return 1;
        }
        // Fences, gates, panes and walls of another kind: decided by kind above (a pane never joins a fence).
        return NEVER_JOINS[id] || KIND[id] != KIND_NONE || gate(id) ? 0 : -1;
    }

    private static boolean gate(int id) {
        return id == 107 || (id >= 183 && id <= 187);
    }

    /**
     * A door half's shape from both halves' states ({@code BlockDoor.getActualState}: the lower half holds the facing
     * and whether it is open, the upper half the hinge). {@link #NONE} if they are not two halves of one door.
     */
    public static int door(int state, int other) {
        int id = state >>> 4;
        if (!door(id) || other >>> 4 != id) {
            return NONE;
        }
        boolean upper = (state & 8) != 0;
        if (((other & 8) != 0) == upper) {
            return NONE;
        }
        int lower = upper ? other & 0xF : state & 0xF;
        int top = upper ? state & 0xF : other & 0xF;
        return DOORS[(lower & 3) | (lower & 4) | (top & 1) << 3];
    }

    /** Number of near-face depths along {@code axis} in this direction ({@link #depth}). */
    static int depths(int axis, boolean positive) {
        return DEPTHS[axis * 2 + (positive ? 0 : 1)].length;
    }

    /**
     * Block-local coordinate of near-face depth {@code index} along {@code axis}: where a ray moving in this direction
     * enters some box. Indexes run in the order such a ray meets them.
     */
    static double depth(int axis, boolean positive, int index) {
        return DEPTHS[axis * 2 + (positive ? 0 : 1)][index];
    }

    /** Bit {@code i} set if a box of {@code shape} has its near face at {@link #depth} {@code i}. */
    static long depthMask(int shape, int axis, boolean positive) {
        return shape <= NONE || shape >= SHAPES.length ? 0L : DEPTH_MASKS[shape][axis * 2 + (positive ? 0 : 1)];
    }

    /**
     * True if every line that crosses the plane at {@code depth} along {@code axis} inside the rectangle
     * {@code [b0, b1] x [c0, c1]} (block-local; the other axes in {@link WallGeometry}'s order: {@code axis + 1}, then
     * {@code axis + 2}), moving in the {@code positive} direction or against it, entered one box of {@code shape}
     * through that box's near face on {@code axis}, at or before the plane. {@code slopeB} and {@code slopeC} bound
     * {@code |db/da|} and {@code |dc/da|} of those lines: a box whose near face lies {@code s} before the plane must
     * hold the rectangle grown by {@code s * slope}.
     *
     * <p>Only that face counts: vanilla ({@code Vec3.getIntermediateWith*Value}) ignores a face when the ray barely
     * moves along its axis, so a ray that grazes in through a side face may register the block only where it leaves
     * it. Along {@code axis} the ray moves by more than that from the plane to the target ({@link WallGeometry#DEEP_GAP}).
     */
    static boolean covers(int shape, int axis, boolean positive, double depth, double b0, double b1, double c0,
                          double c1, double slopeB, double slopeC) {
        if (shape <= NONE || shape >= SHAPES.length) {
            return false;
        }
        double[] boxes = SHAPES[shape];
        int b = (axis + 1) % 3;
        int c = (axis + 2) % 3;
        for (int i = 0; i < boxes.length; i += 6) {
            double back = positive ? depth - boxes[i + axis] : boxes[i + axis + 3] - depth;
            if (back < -DEPTH_ROUNDING) {
                continue;
            }
            back = Math.max(0.0D, back);
            double mb = back * slopeB;
            double mc = back * slopeC;
            if (boxes[i + b] <= b0 - mb && b1 + mb <= boxes[i + b + 3]
                    && boxes[i + c] <= c0 - mc && c1 + mc <= boxes[i + c + 3]) {
                return true;
            }
        }
        return false;
    }

    /** True if the segment {@code o + t * d}, t in [0, 1] (block-local), meets a box of {@code shape}. */
    static boolean meets(int shape, double ox, double oy, double oz, double dx, double dy, double dz) {
        if (shape <= NONE || shape >= SHAPES.length) {
            return false;
        }
        double[] boxes = SHAPES[shape];
        for (int i = 0; i < boxes.length; i += 6) {
            if (WallGeometry.meets(ox, oy, oz, dx, dy, dz, boxes, i)) {
                return true;
            }
        }
        return false;
    }

    /** A plane at a box's near face may come back from {@code layer + depth - layer} this far off. */
    private static final double DEPTH_ROUNDING = 1.0e-9D;

    /** The boxes of {@code shape} (a copy, six values each), for tests and tools; empty for {@link #NONE}. */
    public static double[] boxes(int shape) {
        return shape <= NONE || shape >= SHAPES.length ? new double[0] : SHAPES[shape].clone();
    }

    /**
     * Stairs ({@code BlockStairs.collisionRayTrace}): six of eight octants, independent of neighbours. The half at
     * the bottom (or top, data bit 4) and the step's quarter on the side it faces (data 0 east, 1 west, 2 south,
     * 3 north).
     */
    private static double[] stairs(int data) {
        boolean top = (data & 4) != 0;
        double[] base = top ? box(0, 0.5, 0, 1, 1, 1) : box(0, 0, 0, 1, 0.5, 1);
        double y0 = top ? 0 : 0.5;
        double[] step;
        switch (data & 3) {
            case 0:
                step = box(0.5, y0, 0, 1, y0 + 0.5, 1);
                break;
            case 1:
                step = box(0, y0, 0, 0.5, y0 + 0.5, 1);
                break;
            case 2:
                step = box(0, y0, 0.5, 1, y0 + 0.5, 1);
                break;
            default:
                step = box(0, y0, 0, 1, y0 + 0.5, 0.5);
                break;
        }
        double[] both = Arrays.copyOf(base, 12);
        System.arraycopy(step, 0, both, 6, 6);
        return both;
    }

    /** Trapdoors: closed on the bottom or top (data bit 8), open against the side of its facing (bits 0-1). */
    private static double[] trapdoor(int data) {
        double t = 0.1875;
        if ((data & 4) == 0) {
            return (data & 8) == 0 ? box(0, 0, 0, 1, t, 1) : box(0, 1 - t, 0, 1, 1, 1);
        }
        switch (data & 3) {
            case 0:
                return box(0, 0, 1 - t, 1, 1, 1);
            case 1:
                return box(0, 0, 0, 1, 1, t);
            case 2:
                return box(1 - t, 0, 0, 1, 1, 1);
            default:
                return box(0, 0, 0, t, 1, 1);
        }
    }

    /** Doors ({@code BlockDoor.setBounds}): facing 0 east, 1 south, 2 west, 3 north; hinge bit of the upper half. */
    private static double[] door(int facing, boolean open, boolean hinge) {
        double t = 0.1875;
        if (!open) {
            switch (facing) {
                case 0:
                    return box(0, 0, 0, t, 1, 1);
                case 1:
                    return box(0, 0, 0, 1, 1, t);
                case 2:
                    return box(1 - t, 0, 0, 1, 1, 1);
                default:
                    return box(0, 0, 1 - t, 1, 1, 1);
            }
        }
        switch (facing) {
            case 0:
                return hinge ? box(0, 0, 1 - t, 1, 1, 1) : box(0, 0, 0, 1, 1, t);
            case 1:
                return hinge ? box(0, 0, 0, t, 1, 1) : box(1 - t, 0, 0, 1, 1, 1);
            case 2:
                return hinge ? box(0, 0, 0, 1, 1, t) : box(0, 0, 1 - t, 1, 1, 1);
            default:
                return hinge ? box(1 - t, 0, 0, 1, 1, 1) : box(0, 0, 0, t, 1, 1);
        }
    }

    /**
     * {@code BlockPane.setBlockBoundsBasedOnState}: one box spanning the connected arms; with no connection at all,
     * or with arms on both sides of an axis, the whole length of that axis.
     */
    private static double[] pane(boolean n, boolean s, boolean w, boolean e) {
        boolean any = n || s || w || e;
        double x0 = 0.4375;
        double x1 = 0.5625;
        double z0 = 0.4375;
        double z1 = 0.5625;
        if ((!w || !e) && any) {
            if (w) {
                x0 = 0;
            } else if (e) {
                x1 = 1;
            }
        } else {
            x0 = 0;
            x1 = 1;
        }
        if ((!n || !s) && any) {
            if (n) {
                z0 = 0;
            } else if (s) {
                z1 = 1;
            }
        } else {
            z0 = 0;
            z1 = 1;
        }
        return box(x0, 0, z0, x1, 1, z1);
    }

    /** {@code BlockWall.setBlockBoundsBasedOnState}: the post grows to each side; a straight piece is lower. */
    private static double[] wall(boolean n, boolean s, boolean w, boolean e) {
        double x0 = w ? 0 : 0.25;
        double x1 = e ? 1 : 0.75;
        double z0 = n ? 0 : 0.25;
        double z1 = s ? 1 : 0.75;
        double y1 = 1;
        if (n && s && !w && !e) {
            y1 = 0.8125;
            x0 = 0.3125;
            x1 = 0.6875;
        } else if (!n && !s && w && e) {
            y1 = 0.8125;
            z0 = 0.3125;
            z1 = 0.6875;
        }
        return box(x0, 0, z0, x1, y1, z1);
    }

    /** Skulls: on the floor (data 1), or on a wall facing 2 north, 3 south, 4 west, 5 east. */
    private static double[] skull(int facing) {
        switch (facing) {
            case 2:
                return box(0.25, 0.25, 0.5, 0.75, 0.75, 1);
            case 3:
                return box(0.25, 0.25, 0, 0.75, 0.75, 0.5);
            case 4:
                return box(0.5, 0.25, 0.25, 1, 0.75, 0.75);
            case 5:
                return box(0, 0.25, 0.25, 0.5, 0.75, 0.75);
            default:
                return box(0.25, 0, 0.25, 0.75, 0.5, 0.75);
        }
    }

    /**
     * Vanilla computes bounds such as {@code 0.5F - 0.4F} in float: a value that is not a multiple of 1/1024 is moved
     * {@link #FLOAT_SLACK} into the box, so the box stays inside vanilla's whichever way float rounded it.
     */
    private static double[] box(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return new double[]{in(minX, 1), in(minY, 1), in(minZ, 1), in(maxX, -1), in(maxY, -1), in(maxZ, -1)};
    }

    private static final double FLOAT_SLACK = 1.0e-6D;

    private static double in(double v, int sign) {
        return v * 1024.0D == Math.rint(v * 1024.0D) ? v : v + sign * FLOAT_SLACK;
    }

    /** Fills {@link #BY_STATE} with interned shapes. */
    private static final class Builder {
        private final List<double[]> shapes;

        Builder(List<double[]> shapes) {
            this.shapes = shapes;
        }

        void all(int id, double[] boxes) {
            for (int data = 0; data < 16; data++) {
                put(id, data, boxes);
            }
        }

        /** Wall-mounted plates: data 2 north wall side, 3 south, 4 west, 5 east, {@code t} thick. */
        void facing(int id, double y0, double y1, double t) {
            put(id, 2, box(0, y0, 1 - t, 1, y1, 1));
            put(id, 3, box(0, y0, 0, 1, y1, t));
            put(id, 4, box(1 - t, y0, 0, 1, y1, 1));
            put(id, 5, box(0, y0, 0, t, y1, 1));
        }

        void put(int id, int data, double[] boxes) {
            BY_STATE[id << 4 | data] = (short) intern(boxes);
        }

        int intern(double[] boxes) {
            for (int i = 1; i < shapes.size(); i++) {
                if (Arrays.equals(shapes.get(i), boxes)) {
                    return i;
                }
            }
            shapes.add(boxes.clone());
            return shapes.size() - 1;
        }
    }
}
