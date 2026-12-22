package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.version.Protocols;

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
 * <p>Releases ViaVersion translates for pick with their own block shapes (decompiled clients, docs/CLIENT-1.9.md):
 * 1.9-1.12 trace {@code Block.getBoundingBox} of the state the client builds from its neighbours, 1.13+ clip the
 * OUTLINE shape ({@code GameRenderer.pick}) of the state ViaVersion sends. {@link #shape(int, int)} keeps each box
 * inside that release's shape in every state the client can hold for the 1.8 state: the shapes that hold without the
 * neighbours (a fence's post, a stair's half, a gate as low as beside a wall), the parts newer releases still cover
 * (plants and lily pads narrowed, young crops lower, 1.14+ beds on legs), and none where the shape moves or leans
 * (flowers, 1.13+ stems, open doors and upper door halves). With the neighbours,
 * {@link #connected(int, int, int, int, int, int, int)}, {@link #stairs(int, int, int)},
 * {@link #gate(int, int, int, int)} and {@link #door(int, int, int, int)} add what those certainly give: a 1.9-1.12 client joins blocks itself, a 1.13+
 * client holds the joined state ViaVersion sends ({@code serverside-blockconnections}, {@link #LINKS_ALL}).
 *
 * <p>States are {@code id << 4 | data}. Shapes are indexes into one table, {@link #NONE} for none.
 */
public final class RayShapes {

    /** No shape known: the ray is not proven to stop here. */
    public static final int NONE = 0;

    private static final int STATES = 256 << 4;
    /** Shape index by state; 0 none. */
    private static final short[] BY_STATE = new short[STATES];
    /** {@link #BY_STATE} for 1.9-1.12, 1.13 and 1.14+ clients ({@link #shape(int, int)}). */
    private static final short[] BY_STATE_V1_9 = new short[STATES];
    private static final short[] BY_STATE_V1_13 = new short[STATES];
    private static final short[] BY_STATE_V1_14 = new short[STATES];
    /** Boxes per shape, {@code minX, minY, minZ, maxX, maxY, maxZ} each, in block-local coordinates. */
    private static final double[][] SHAPES;
    /** Shapes of closed and open doors by {@code facing | open << 2 | hingeBit << 3}. */
    private static final short[] DOORS = new short[16];
    private static final boolean[] DOOR = new boolean[256];
    /** Ids with a shape in some state (doors included), and ids whose shape depends on the data. */
    private static final boolean[] SHAPED = new boolean[256];
    private static final boolean[] DATA_MATTERS = new boolean[256];
    /** {@link #DATA_MATTERS} in some release newer than 1.8 (young crops are lower there). */
    private static final boolean[] DATA_MATTERS_NEWER = new boolean[256];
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
     * The same for 1.9-1.12 (one box over the connected arms) and 1.13+ (the runs along x and z), each inside the
     * release's shape for every wider connection too: only the sides that certainly join are set.
     */
    private static final short[][] CONNECTED_V1_9 = new short[5][16];
    private static final short[][] CONNECTED_V1_13 = new short[5][16];
    /** Cobblestone walls that certainly keep their post (not a straight piece), 1.9-1.12 and 1.13+. */
    private static final short[] POSTED_V1_9 = new short[16];
    private static final short[] POSTED_V1_13 = new short[16];
    private static final boolean[] STAIRS = new boolean[256];

    /** A 1.13+ client's block states are not known to follow the neighbours: ViaVersion on a proxy, or its fix off. */
    public static final int LINKS_NONE = 0;
    /** ViaVersion joins door halves and stairs, but fences only to their own block (reduce-blockstorage-memory). */
    public static final int LINKS_DOORS = 1;
    /** ViaVersion sends 1.13+ clients every block joined to its neighbours (serverside-blockconnections). */
    public static final int LINKS_ALL = 2;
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
    private static final double[] NO_BOXES = {};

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
            STAIRS[id] = true;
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
        releases(b);
        SHAPES = shapes.toArray(new double[0][]);
        for (int id = 0; id < 256; id++) {
            boolean any = DOOR[id];
            boolean varies = DOOR[id];
            boolean variesNewer = DOOR[id];
            for (int data = 0; data < 16; data++) {
                int state = id << 4 | data;
                any |= BY_STATE[state] != NONE;
                varies |= BY_STATE[state] != BY_STATE[id << 4];
                for (short[] table : new short[][]{BY_STATE_V1_9, BY_STATE_V1_13, BY_STATE_V1_14}) {
                    any |= table[state] != NONE;
                    variesNewer |= table[state] != table[id << 4];
                }
            }
            SHAPED[id] = any;
            DATA_MATTERS[id] = varies;
            DATA_MATTERS_NEWER[id] = variesNewer;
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

    /**
     * Fills the tables of newer releases from 1.8.9's, each box cut to what that release's shape holds in every state
     * the client can show for the 1.8 state (1.12.2's {@code getBoundingBox}, 1.13.2-1.21.11's {@code getShape}).
     */
    private static void releases(Builder b) {
        // 1.9-1.12: the client's own getActualState; shapes as 1.8.9's but these.
        System.arraycopy(BY_STATE, 0, BY_STATE_V1_9, 0, STATES);
        b.table = BY_STATE_V1_9;
        for (int id : new int[]{53, 67, 108, 109, 114, 128, 134, 135, 136, 156, 163, 164, 180}) {
            for (int data = 0; data < 16; data++) {
                // Stairs trace their corner shapes (BlockStairs.collisionRayTrace over the actual state's boxes): the
                // step may be an eighth, the half is always there (stairs(): the whole step).
                b.put(id, data, (data & 4) == 0 ? box(0, 0, 0, 1, 0.5, 1) : box(0, 0.5, 0, 1, 1, 1));
            }
        }
        for (int id : new int[]{107, 183, 184, 185, 186, 187}) {
            for (int data = 0; data < 16; data++) {
                // A gate between cobblestone walls is lower (IN_WALL: 13/16, 1.13+ too; gate(): the rest).
                b.put(id, data, (data & 1) == 0 ? box(0, 0, 0.375, 1, 0.8125, 0.625)
                        : box(0.375, 0, 0, 0.625, 0.8125, 1));
            }
        }
        b.all(37, NO_BOXES); // flowers: moved by up to 4/16 with the position (getOffset)
        b.all(38, NO_BOXES);
        b.all(139, box(0.3125, 0, 0.3125, 0.6875, 0.875, 0.6875)); // cobblestone wall: a straight piece is 14/16 high
        for (int c = 0; c < 16; c++) {
            boolean n = (c & 1) != 0;
            boolean so = (c & 2) != 0;
            boolean w = (c & 4) != 0;
            boolean e = (c & 8) != 0;
            for (int kind = KIND_WOOD_FENCE; kind <= KIND_WALL; kind++) {
                double half = kind == KIND_PANE ? 0.0625 : kind == KIND_WALL ? 0.1875 : 0.125;
                double height = kind == KIND_WALL ? 0.875 : 1;
                CONNECTED_V1_9[kind][c] = (short) b.intern(arms(n, so, w, e, half, height));
                CONNECTED_V1_13[kind][c] = (short) b.intern(runs(n, so, w, e, half, height));
            }
            POSTED_V1_9[c] = (short) b.intern(arms(n, so, w, e, 0.25, 1));
            POSTED_V1_13[c] = (short) b.intern(join(runs(n, so, w, e, 0.1875, 0.875),
                    box(0.25, 0, 0.25, 0.75, 1, 0.75)));
        }
        // Clean bounds from 1.9 on (1.8.9's change while collision boxes are listed): the parts 1.13+ keep.
        b.all(118, join(box(0, 0.1875, 0, 1, 1, 0.125), box(0, 0.1875, 0.875, 1, 1, 1), // cauldron: its four sides
                box(0, 0.1875, 0, 0.125, 1, 1), box(0.875, 0.1875, 0, 1, 1, 1)));
        b.all(154, join(box(0, 0.625, 0, 1, 1, 0.125), box(0, 0.625, 0.875, 1, 1, 1), // hopper: the bowl's sides
                box(0, 0.625, 0, 0.125, 1, 1), box(0.875, 0.625, 0, 1, 1, 1), box(0, 0.625, 0, 1, 0.6875, 1)));
        b.all(120, box(0, 0, 0, 1, 0.8125, 1)); // end portal frame
        for (int id : new int[]{27, 28, 66, 157}) {
            b.all(id, box(0, 0, 0, 1, 0.125, 1)); // rails, ascending ones from there up
        }
        b.all(55, box(0.1875, 0, 0.1875, 0.8125, 0.0625, 0.8125)); // redstone dust: the dot every connection keeps
        b.all(111, box(0.0625, 0, 0.0625, 0.9375, 0.015625, 0.9375)); // lily pad: 1/16 in from each side
        for (int data = 0; data < 16; data++) {
            int age = data & 7;
            // Crops grow from 2/16 (wheat by 2/16 an age, carrots and potatoes by 1/16): 1.8.9's 4/16 from age 1 or 2.
            b.put(59, data, box(0, 0, 0, 1, age == 0 ? 0.125 : 0.25, 1));
            double root = age == 0 ? 0.125 : age == 1 ? 0.1875 : 0.25;
            b.put(141, data, box(0, 0, 0, 1, root, 1));
            b.put(142, data, box(0, 0, 0, 1, root, 1));
        }
        // 1.13: shapes of the flattened states ViaVersion sends.
        System.arraycopy(BY_STATE_V1_9, 0, BY_STATE_V1_13, 0, STATES);
        b.table = BY_STATE_V1_13;
        b.all(6, box(0.125, 0, 0.125, 0.875, 0.75, 0.875)); // saplings
        b.all(31, box(0.125, 0, 0.125, 0.875, 0.8, 0.875)); // grass, ferns, shrubs
        b.all(32, box(0.125, 0, 0.125, 0.875, 0.8, 0.875)); // dead bush
        b.all(39, box(0.3125, 0, 0.3125, 0.6875, 0.375, 0.6875)); // mushrooms
        b.all(40, box(0.3125, 0, 0.3125, 0.6875, 0.375, 0.6875));
        b.all(81, box(0.0625, 0, 0.0625, 0.9375, 1, 0.9375)); // cactus: its outline is no longer the whole block
        b.all(104, NO_BOXES); // stems: 2/16 wide, attached ones lean towards the fruit
        b.all(105, NO_BOXES);
        for (int data = 0; data < 16; data++) {
            // Anvil: base, foot, neck and top.
            double[] base = box(0.125, 0, 0.125, 0.875, 0.25, 0.875);
            b.put(145, data, (data & 1) == 0
                    ? join(base, box(0.25, 0.25, 0.1875, 0.75, 0.3125, 0.8125), box(0.375, 0.3125, 0.25, 0.625, 0.625, 0.75),
                            box(0.1875, 0.625, 0, 0.8125, 1, 1))
                    : join(base, box(0.1875, 0.25, 0.25, 0.8125, 0.3125, 0.75), box(0.25, 0.3125, 0.375, 0.75, 0.625, 0.625),
                            box(0, 0.625, 0.1875, 1, 1, 0.8125)));
            if (Integer.bitCount(data) > 1) {
                // Vines on several sides: the plates, not their bounding box.
                double[] plates = NO_BOXES;
                for (int side = 1; side < 16; side <<= 1) {
                    if ((data & side) != 0) {
                        plates = join(plates, b.boxes(106, side));
                    }
                }
                b.put(106, data, plates);
            }
            int facing = data & 7;
            if (facing == 0 || facing == 5) {
                // Ceiling and floor buttons: turned by the facing ViaVersion picks, only the middle is certain.
                double t = (data & 8) == 0 ? 0.125 : 0.0625;
                double[] button = facing == 0 ? box(0.375, 1 - t, 0.375, 0.625, 1, 0.625)
                        : box(0.375, 0, 0.375, 0.625, t, 0.625);
                b.put(77, data, button);
                b.put(143, data, button);
            }
        }
        // 1.14+: beds stand on legs (BedBlock: the base from 3/16 up).
        System.arraycopy(BY_STATE_V1_13, 0, BY_STATE_V1_14, 0, STATES);
        b.table = BY_STATE_V1_14;
        b.all(26, box(0, 0.1875, 0, 1, 0.5625, 1));
        b.table = BY_STATE;
    }

    private RayShapes() {
    }

    private static short[] table(int protocol) {
        if (!Protocols.newerThan18(protocol)) {
            return BY_STATE;
        }
        return protocol >= Protocols.V1_14 ? BY_STATE_V1_14 : protocol >= Protocols.V1_13 ? BY_STATE_V1_13 : BY_STATE_V1_9;
    }

    /**
     * The shape of {@code state} for a client of {@code protocol} (the 1.8 and 1.7 ones: {@link #shape(int)}), or
     * {@link #NONE}. A fence's, pane's, wall's or stair's is the one without neighbours ({@link #connected},
     * {@link #stairs(int, int, int)}).
     */
    public static int shape(int state, int protocol) {
        return state < 0 || state >= STATES ? NONE : table(protocol)[state];
    }

    /** {@link #dataMatters(int)} for a client of {@code protocol}. */
    public static boolean dataMatters(int id, int protocol) {
        return Protocols.newerThan18(protocol) ? id >= 0 && id < 256 && DATA_MATTERS_NEWER[id] : dataMatters(id);
    }

    /** What the block states of a client of {@code protocol} hold of their neighbours, {@code via}: what Via sends. */
    private static int links(int protocol, int via) {
        return protocol < Protocols.V1_13 ? LINKS_ALL : via;
    }

    /**
     * {@link #connected(int, int, int, int, int)} for a client of {@code protocol}; {@code links}: what this server's
     * ViaVersion joins for 1.13+ clients ({@link #LINKS_ALL}). Newer releases only add arms with connections, so a side
     * counts when its neighbour certainly joins in every release (the block itself, solid blocks, a gate across the
     * side, glass for panes) and the rest keeps what every connection leaves. The neighbours' states need their data
     * where the neighbour is a gate.
     */
    public static int connected(int state, int north, int south, int west, int east, int protocol, int links) {
        if (!Protocols.newerThan18(protocol)) {
            return connected(state, north, south, west, east);
        }
        int id = state >>> 4;
        int kind = id >= 0 && id < 256 ? KIND[id] : KIND_NONE;
        if (kind == KIND_NONE || links(protocol, links) != LINKS_ALL) {
            return shape(state, protocol);
        }
        int jn = joinsNewer(kind, north, true);
        int js = joinsNewer(kind, south, true);
        int jw = joinsNewer(kind, west, false);
        int je = joinsNewer(kind, east, false);
        int sides = (jn > 0 ? 1 : 0) | (js > 0 ? 2 : 0) | (jw > 0 ? 4 : 0) | (je > 0 ? 8 : 0);
        boolean flat = protocol < Protocols.V1_13;
        // One side of an axis joined and the other not: a corner or an end, which keeps the post in every release.
        if (kind == KIND_WALL && (jn >= 0 && js >= 0 && jn != js || jw >= 0 && je >= 0 && jw != je)) {
            return (flat ? POSTED_V1_9 : POSTED_V1_13)[sides];
        }
        return (flat ? CONNECTED_V1_9 : CONNECTED_V1_13)[kind][sides];
    }

    /**
     * 1 if {@code neighbour} joins a block of {@code kind} beside it in every release from 1.9 on (1.9-1.11's
     * {@code canConnectTo}, 1.12's face shapes, ViaVersion's data for 1.13+), 0 if it joins in none (air), else -1.
     */
    private static int joinsNewer(int kind, int neighbour, boolean alongZ) {
        if (neighbour < 0 || neighbour >>> 4 >= 256) {
            return -1;
        }
        int id = neighbour >>> 4;
        if (id == 0) {
            return 0;
        }
        if (KIND[id] == kind || OPAQUE_FULL[id] || kind == KIND_PANE && (id == 20 || id == 95)) {
            return 1;
        }
        // 1.12+ join a gate only at the ends of its bar (data 0 and 2: along x).
        return kind != KIND_PANE && gate(id) && ((neighbour & 1) == 0) != alongZ ? 1 : -1;
    }

    /** True if a neighbour {@code id} joins by its data for a client of {@code protocol} (gates and stairs, 1.9+). */
    public static boolean linkData(int id, int protocol) {
        return Protocols.newerThan18(protocol) && (gate(id) || stair(id));
    }

    /**
     * A fence gate's shape for a client of {@code protocol} from the blocks at both ends of its bar (west and east for
     * data 0 and 2, else north and south; -1 where not certain): 1.9+ lower it only beside a cobblestone wall.
     */
    public static int gate(int state, int one, int other, int protocol) {
        if (!gate(state >>> 4) || !Protocols.newerThan18(protocol) || one < 0 || other < 0 || one >>> 4 == 139
                || other >>> 4 == 139) {
            return shape(state, protocol);
        }
        return BY_STATE[state];
    }

    /** True if {@code id} is a stair: newer releases need the block ahead ({@link #stairs(int, int, int)}). */
    public static boolean stair(int id) {
        return id >= 0 && id < 256 && STAIRS[id];
    }

    /** The x step (or z step, {@code alongZ}) towards a stair's high side, by its data. */
    public static int stairAhead(int data, boolean alongZ) {
        int facing = data & 3;
        return facing >> 1 != (alongZ ? 1 : 0) ? 0 : (facing & 1) == 0 ? 1 : -1;
    }

    /**
     * A stair's shape for a client of {@code protocol} from the state on its high side ({@link #stairAhead}; -1 where
     * the client's block is not certain). Newer releases trace the corner shapes, and only a stair of the same half
     * across that side makes an outer corner (an eighth instead of the step): with anything else there, the step is
     * whole, as in every inner corner.
     */
    public static int stairs(int state, int ahead, int protocol) {
        int id = state >>> 4;
        if (!stair(id) || !Protocols.newerThan18(protocol)) {
            return shape(state, protocol);
        }
        boolean corner = ahead < 0 || stair(ahead >>> 4) && ((ahead ^ state) & 4) == 0 && ((ahead ^ state) & 2) != 0;
        return corner ? shape(state, protocol) : BY_STATE[state];
    }

    /**
     * {@link #door(int, int)} for a client of {@code protocol}. 1.13+ hold each half as a full state, which ViaVersion
     * builds from both halves when it joins blocks ({@code links}). Without that, the lower half's own data gives the
     * facing and whether it is open, which is all a closed door's shape needs; open doors and upper halves:
     * {@link #NONE}.
     */
    public static int door(int state, int other, int protocol, int links) {
        int shape = door(state, other);
        if (shape == NONE || links(protocol, links) != LINKS_NONE) {
            return shape;
        }
        return (state & 8) == 0 && (state & 4) == 0 ? shape : NONE;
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

    /** True if {@code id} is a fence gate. */
    public static boolean gate(int id) {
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

    /** Shapes there are, {@link #NONE} included. */
    public static int count() {
        return SHAPES.length;
    }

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
        return join(base, step);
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

    /** A post {@code half} wide each way, grown to each connected side: 1.9-1.12's box for fences, panes and walls. */
    private static double[] arms(boolean n, boolean s, boolean w, boolean e, double half, double height) {
        return box(w ? 0 : 0.5 - half, 0, n ? 0 : 0.5 - half, e ? 1 : 0.5 + half, height, s ? 1 : 0.5 + half);
    }

    /** 1.13+'s arms along x and along z, a box each. */
    private static double[] runs(boolean n, boolean s, boolean w, boolean e, double half, double height) {
        double[] x = arms(false, false, w, e, half, height);
        double[] z = arms(n, s, false, false, half, height);
        if (!n && !s) {
            return x;
        }
        if (!w && !e) {
            return z;
        }
        return join(x, z);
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

    /** One shape of all these boxes. */
    private static double[] join(double[]... shapes) {
        int n = 0;
        for (double[] shape : shapes) {
            n += shape.length;
        }
        double[] all = new double[n];
        n = 0;
        for (double[] shape : shapes) {
            System.arraycopy(shape, 0, all, n, shape.length);
            n += shape.length;
        }
        return all;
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
        /** The table {@link #put} fills: {@link #BY_STATE}, or a newer release's in {@link #releases}. */
        short[] table = BY_STATE;

        Builder(List<double[]> shapes) {
            this.shapes = shapes;
        }

        double[] boxes(int id, int data) {
            return shapes.get(table[id << 4 | data]);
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
            table[id << 4 | data] = (short) (boxes.length == 0 ? NONE : intern(boxes));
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
