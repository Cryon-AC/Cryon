package com.rajozost.anticheat.core.sight;

import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.function.IntFunction;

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
    private static final boolean[] DOOR = ids(64, 71, 193, 194, 195, 196, 197);
    private static final int[] GATES = {107, 183, 184, 185, 186, 187};
    private static final int[] STAIRS = {53, 67, 108, 109, 114, 128, 134, 135, 136, 156, 163, 164, 180};
    private static final boolean[] STAIR = ids(STAIRS);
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
    private static final boolean[] OPAQUE_FULL = ids(1, 2, 3, 4, 5, 7, 12, 13, 14, 15, 16, 17, 19, 21, 22, 23, 24, 25, 35,
            41, 42, 43, 45, 47, 48, 49, 56, 57, 58, 61, 62, 73, 74, 80, 82, 84, 87, 97, 98, 99, 100, 110, 112, 121, 125,
            129, 133, 152, 153, 155, 158, 159, 162, 168, 170, 172, 173, 179, 181);
    /**
     * Blocks that certainly connect to no fence, pane or wall: air and blocks far from a full cube (plants, slabs,
     * stairs, rails, redstone parts, signs, doors, trapdoors, carpets, snow layers). Fences, gates, panes and walls
     * themselves are decided by kind. Anything else is not known to a pane or a wall ({@link #connected}).
     */
    private static final boolean[] NEVER_JOINS = ids(0, 6, 26, 27, 28, 31, 32, 37, 38, 39, 40, 44, 50, 53, 55, 59, 63, 64,
            65, 66, 67, 68, 69, 70, 71, 72, 75, 76, 77, 78, 83, 93, 94, 96, 104, 105, 106, 108, 109, 111, 114, 115, 126,
            128, 131, 132, 134, 135, 136, 140, 141, 142, 143, 144, 147, 148, 149, 150, 151, 156, 157, 163, 164, 167, 171,
            175, 176, 177, 178, 180, 182, 193, 194, 195, 196, 197);

    private static final double[] FULL = {0, 0, 0, 1, 1, 1};
    private static final double[] NO_BOXES = {};
    /** {@link #arms} joined on both sides along z, or along x. */
    private static final int ALONG_Z = 1 | 2;
    private static final int ALONG_X = 4 | 8;

    static {
        List<double[]> shapes = new ArrayList<>();
        shapes.add(NO_BOXES);
        Builder b = new Builder(shapes);
        // Cobweb, cactus (its collision box is smaller, its bounds are not), soul sand, command block, double plants.
        b.all(FULL, 30, 81, 88, 137, 175);
        b.all(box(0.1, 0, 0.1, 0.9, 0.8, 0.9), 6, 31, 32); // saplings, tall grass and ferns, dead bush
        b.all(post(0.2, 0.6), 37, 38); // flowers
        b.all(post(0.2, 0.4), 39, 40); // mushrooms
        b.all(post(0.375, 1), 83); // sugar cane
        b.all(layer(0.5625), 26); // bed
        b.all(layer(0.0625), 55, 171); // redstone wire, carpet
        b.all(layer(0.25), 59, 115, 141, 142); // wheat, nether wart, carrots, potatoes
        b.all(layer(0.9375), 60); // farmland
        b.all(post(0.4375, 0.875), 54, 130, 146); // chests; a double chest reaches the neighbour's side
        b.all(post(0.25, 1), 63, 176); // standing sign and banner
        b.facing(68, 0.28125, 0.78125); // wall sign
        b.facing(177, 0, 0.78125); // wall banner
        b.facing(65, 0, 1); // ladder
        // Without the neighbours: what every connection leaves (connected(): the real bounds).
        b.connecting(KIND_WOOD_FENCE, post(0.125, 1), 85, 188, 189, 190, 191, 192);
        b.connecting(KIND_NETHER_FENCE, post(0.125, 1), 113);
        b.connecting(KIND_PANE, post(0.0625, 1), 101, 102, 160); // iron bars and panes: the middle
        b.connecting(KIND_WALL, post(0.1875, 0.8125), 139); // cobblestone wall: post and straight piece
        for (int c = 0; c < 16; c++) {
            // BlockFence: the post grows to each connected side.
            CONNECTED[KIND_WOOD_FENCE][c] = CONNECTED[KIND_NETHER_FENCE][c] = b.intern(arms(c, 0.125, 1));
            // BlockPane: one box over the connected arms; the whole block with none.
            CONNECTED[KIND_PANE][c] = b.intern(arms(c == 0 ? 15 : c, 0.0625, 1));
            // BlockWall: a straight piece is lower and narrower than the post.
            CONNECTED[KIND_WALL][c] = b.intern(c == ALONG_Z || c == ALONG_X ? arms(c, 0.1875, 0.8125) : arms(c, 0.25, 1));
        }
        b.each(data -> bar(data, 1), GATES); // open or closed: the bounds follow the axis only
        b.each(data -> half((data & 8) != 0), 44, 126, 182); // slabs
        // BlockStairs.collisionRayTrace: six of eight octants, whatever the neighbours: the half at the bottom (or top)
        // and the step's quarter on the side it faces (0 east, 1 west, 2 south, 3 north).
        b.each(data -> join(half((data & 4) != 0), side(data & 3 ^ 2, 0, 1, (data & 4) != 0 ? 0 : 0.5,
                (data & 4) != 0 ? 0.5 : 1, 0.5)), STAIRS);
        // Trapdoors: closed on the bottom or top, open against the side of the facing.
        b.each(data -> (data & 4) != 0 ? side(data & 3, 0, 1, 0, 1, 0.1875)
                : (data & 8) == 0 ? layer(0.1875) : box(0, 0.8125, 0, 1, 1, 1), 96, 167);
        b.each(data -> layer(((data & 7) + 1) * 0.125), 78); // snow layers
        b.each(data -> post(0.125, ((data & 7) + 1) * 0.125), 104, 105); // stems
        b.each(data -> (data & 1) == 0 ? box(0.125, 0, 0, 0.875, 1, 1) : box(0, 0, 0.125, 1, 1, 0.875), 145); // anvil
        // Cake: (1 + 2 * bites) / 16 eaten from the west.
        b.each(data -> data < 7 ? box((1 + 2 * data) / 16.0, 0, 0.0625, 0.9375, 0.5, 0.9375) : NO_BOXES, 92);
        b.all(layer(0.125), 93, 94, 149, 150); // repeaters and comparators
        b.each(data -> data < 2 ? post(0.4375, data == 0 ? 0.0625 : 0.03125) : NO_BOXES, 70, 72); // pressure plates
        b.each(data -> post(0.4375, data == 0 ? 0.0625 : 0.03125), 147, 148); // weighted ones
        b.all(layer(0.015625), 111); // lily pad
        b.all(layer(0.75), 116); // enchanting table
        b.all(post(0.4375, 1), 122); // dragon egg
        b.all(post(0.1875, 0.375), 140); // flower pot
        b.all(layer(0.375), 151, 178); // daylight sensors
        b.each(data -> data == 1 || data == 2 ? bar(data + 1, 1) : NO_BOXES, 90); // nether portal
        // Vines: one plate per side; several sides span their bounding box.
        b.each(data -> Integer.bitCount(data) > 1 ? FULL : vines(data), 106);
        // Buttons: hanging, on a wall (1 to 4), standing; pressed ones are thinner.
        b.each(data -> {
            double t = (data & 8) == 0 ? 0.125 : 0.0625;
            int facing = data & 7;
            return facing > 5 ? NO_BOXES : facing == 0 ? box(0.3125, 1 - t, 0.375, 0.6875, 1, 0.625)
                    : facing == 5 ? box(0.3125, 0, 0.375, 0.6875, t, 0.625)
                    : side(4 - facing, 0.3125, 0.6875, 0.375, 0.625, t);
        }, 77, 143);
        // Skulls: on the floor, or on a wall facing 2 north, 3 south, 4 west, 5 east.
        b.each(data -> (data & 7) < 2 || (data & 7) > 5 ? post(0.25, 0.5)
                : side((data & 7) - 2, 0.25, 0.75, 0.25, 0.75, 0.5), 144);
        for (int key = 0; key < 16; key++) {
            // BlockDoor.setBounds: 0 east, 1 south, 2 west, 3 north; an open one stands a quarter turn on, by its hinge.
            int facing = (key & 4) == 0 ? key : key + ((key & 8) == 0 ? 1 : 3);
            DOORS[key] = b.intern(side(new int[]{3, 1, 2, 0}[facing & 3], 0, 1, 0, 1, 0.1875));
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
        // Stairs trace their corner shapes (BlockStairs.collisionRayTrace over the actual state's boxes): the step may be
        // an eighth, the half is always there (stairs(): the whole step).
        b.each(data -> half((data & 4) != 0), STAIRS);
        // A gate between cobblestone walls is lower (IN_WALL: 13/16, 1.13+ too; gate(): the rest).
        b.each(data -> bar(data, 0.8125), GATES);
        b.all(NO_BOXES, 37, 38); // flowers: moved by up to 4/16 with the position (getOffset)
        b.all(post(0.1875, 0.875), 139); // cobblestone wall: a straight piece is 14/16 high
        for (int c = 0; c < 16; c++) {
            for (int kind = KIND_WOOD_FENCE; kind <= KIND_WALL; kind++) {
                double half = kind == KIND_PANE ? 0.0625 : kind == KIND_WALL ? 0.1875 : 0.125;
                double height = kind == KIND_WALL ? 0.875 : 1;
                CONNECTED_V1_9[kind][c] = b.intern(arms(c, half, height));
                CONNECTED_V1_13[kind][c] = b.intern(runs(c, half, height));
            }
            POSTED_V1_9[c] = b.intern(arms(c, 0.25, 1));
            POSTED_V1_13[c] = b.intern(join(runs(c, 0.1875, 0.875), post(0.25, 1)));
        }
        // Clean bounds from 1.9 on (1.8.9's change while collision boxes are listed): the parts 1.13+ keep.
        b.all(rim(0.1875), 118); // cauldron: its four sides
        b.all(join(rim(0.625), box(0, 0.625, 0, 1, 0.6875, 1)), 154); // hopper: the bowl's sides and floor
        b.all(layer(0.8125), 120); // end portal frame
        b.all(layer(0.125), 27, 28, 66, 157); // rails, ascending ones from there up
        b.all(post(0.3125, 0.0625), 55); // redstone dust: the dot every connection keeps
        b.all(post(0.4375, 0.015625), 111); // lily pad: 1/16 in from each side
        // Crops grow from 2/16 (wheat by 2/16 an age, carrots and potatoes by 1/16): 1.8.9's 4/16 from age 1 or 2.
        b.each(data -> layer((data & 7) == 0 ? 0.125 : 0.25), 59);
        b.each(data -> layer(Math.min(0.25, 0.125 + (data & 7) * 0.0625)), 141, 142);
        // 1.13: shapes of the flattened states ViaVersion sends.
        System.arraycopy(BY_STATE_V1_9, 0, BY_STATE_V1_13, 0, STATES);
        b.table = BY_STATE_V1_13;
        b.all(post(0.375, 0.75), 6); // saplings
        b.all(post(0.375, 0.8), 31, 32); // grass, ferns, shrubs, dead bush
        b.all(post(0.1875, 0.375), 39, 40); // mushrooms
        b.all(post(0.4375, 1), 81); // cactus: its outline is no longer the whole block
        b.all(NO_BOXES, 104, 105); // stems: 2/16 wide, attached ones lean towards the fruit
        b.each(data -> (data & 1) == 0 // anvil: base, foot, neck and top
                ? join(post(0.375, 0.25), box(0.25, 0.25, 0.1875, 0.75, 0.3125, 0.8125),
                        box(0.375, 0.3125, 0.25, 0.625, 0.625, 0.75), box(0.1875, 0.625, 0, 0.8125, 1, 1))
                : join(post(0.375, 0.25), box(0.1875, 0.25, 0.25, 0.8125, 0.3125, 0.75),
                        box(0.25, 0.3125, 0.375, 0.75, 0.625, 0.625), box(0, 0.625, 0.1875, 1, 1, 0.8125)), 145);
        b.each(RayShapes::vines, 106); // on several sides: the plates, not their bounding box
        for (int data : new int[]{0, 5, 8, 13}) {
            // Ceiling and floor buttons: turned by the facing ViaVersion picks, only the middle is certain.
            double t = (data & 8) == 0 ? 0.125 : 0.0625;
            double[] button = (data & 7) == 0 ? box(0.375, 1 - t, 0.375, 0.625, 1, 0.625) : post(0.125, t);
            b.put(77, data, button);
            b.put(143, data, button);
        }
        // 1.14+: beds stand on legs (BedBlock: the base from 3/16 up).
        System.arraycopy(BY_STATE_V1_13, 0, BY_STATE_V1_14, 0, STATES);
        b.table = BY_STATE_V1_14;
        b.all(box(0, 0.1875, 0, 1, 0.5625, 1), 26);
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
        return id >= 0 && id < 256 && STAIR[id];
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
     * it. Along {@code axis} the ray moves by more than that from the plane to the target ({@link BlockWalls#DEEP_GAP}).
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
            if (BlockWalls.meets(ox, oy, oz, dx, dy, dz, boxes, i)) {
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

    /** The set of these block ids. */
    private static boolean[] ids(int... ids) {
        boolean[] set = new boolean[256];
        for (int id : ids) {
            set[id] = true;
        }
        return set;
    }

    /** The bottom of the block up to {@code height}. */
    private static double[] layer(double height) {
        return box(0, 0, 0, 1, height, 1);
    }

    /** The lower or upper half of the block. */
    private static double[] half(boolean upper) {
        return upper ? box(0, 0.5, 0, 1, 1, 1) : layer(0.5);
    }

    /** Around the block's middle, {@code half} wide each way, from the ground up. */
    private static double[] post(double half, double height) {
        return arms(0, half, height);
    }

    /** Across the middle, 4/16 thick: along x for even data, along z for odd. */
    private static double[] bar(int data, double height) {
        return arms((data & 1) == 0 ? ALONG_X : ALONG_Z, 0.125, height);
    }

    /**
     * A plate {@code t} thick against one side of the block: 0 south (+z), 1 north, 2 east (+x), 3 west; from {@code a0}
     * to {@code a1} along that side and {@code y0} to {@code y1} up.
     */
    private static double[] side(int side, double a0, double a1, double y0, double y1, double t) {
        double near = (side & 1) == 0 ? 1 - t : 0;
        return side < 2 ? box(a0, y0, near, a1, y1, near + t) : box(near, y0, a0, near + t, y1, a1);
    }

    /** The plates of a vine: south, west, north and east by its data's bits. */
    private static double[] vines(int data) {
        double[] plates = NO_BOXES;
        for (int bit = 0; bit < 4; bit++) {
            if ((data >> bit & 1) != 0) {
                plates = join(plates, side(new int[]{0, 3, 1, 2}[bit], 0, 1, 0, 1, 0.0625));
            }
        }
        return plates;
    }

    /** All four sides of a bowl 2/16 thick, from {@code y0} up. */
    private static double[] rim(double y0) {
        return join(side(0, 0, 1, y0, 1, 0.125), side(1, 0, 1, y0, 1, 0.125), side(2, 0, 1, y0, 1, 0.125),
                side(3, 0, 1, y0, 1, 0.125));
    }

    /**
     * A post {@code half} wide each way, grown to each connected side ({@code north | south << 1 | west << 2 |
     * east << 3}): one box, as 1.8.9's fences and 1.9-1.12's fences, panes and walls.
     */
    private static double[] arms(int c, double half, double height) {
        return box((c & 4) != 0 ? 0 : 0.5 - half, 0, (c & 1) != 0 ? 0 : 0.5 - half, (c & 8) != 0 ? 1 : 0.5 + half, height,
                (c & 2) != 0 ? 1 : 0.5 + half);
    }

    /** 1.13+'s arms along x and along z, a box each. */
    private static double[] runs(int c, double half, double height) {
        double[] x = arms(c & ALONG_X, half, height);
        double[] z = arms(c & ALONG_Z, half, height);
        return (c & ALONG_Z) == 0 ? x : (c & ALONG_X) == 0 ? z : join(x, z);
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

        void all(double[] boxes, int... ids) {
            each(data -> boxes, ids);
        }

        void each(IntFunction<double[]> byData, int... ids) {
            for (int id : ids) {
                for (int data = 0; data < 16; data++) {
                    put(id, data, byData.apply(data));
                }
            }
        }

        /** Blocks whose bounds reach towards their neighbours; {@code boxes}: without them. */
        void connecting(int kind, double[] boxes, int... ids) {
            all(boxes, ids);
            for (int id : ids) {
                KIND[id] = (byte) kind;
            }
        }

        /** Wall-mounted plates 2/16 thick: data 2 north wall side, 3 south, 4 west, 5 east. */
        void facing(int id, double y0, double y1) {
            for (int data = 2; data < 6; data++) {
                put(id, data, side(data - 2, 0, 1, y0, y1, 0.125));
            }
        }

        void put(int id, int data, double[] boxes) {
            table[id << 4 | data] = boxes.length == 0 ? NONE : intern(boxes);
        }

        short intern(double[] boxes) {
            for (int i = 1; i < shapes.size(); i++) {
                if (Arrays.equals(shapes.get(i), boxes)) {
                    return (short) i;
                }
            }
            shapes.add(boxes);
            return (short) (shapes.size() - 1);
        }
    }
}
