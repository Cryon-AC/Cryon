package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * 1.8.9 collision boxes of every block ({@code Block.addCollisionBoxesToList}, with the neighbour-dependent shapes of
 * stairs, fences, walls, panes, doors and chests), written from the 1.8.9 client's block classes. Shapes it cannot
 * know exactly (moving pistons, an unknown id) mark the list uncertain instead of guessing. Where the client computes a
 * box in float arithmetic from the block position (cactus, cake, fence gates), so does this class.
 */
public final class BlockShapes {

    private static final byte NONE = 0;
    private static final byte FULL = 1;
    private static final byte SPECIAL = 2;
    private static final byte UNSURE = 3;

    private static final byte[] KIND = new byte[256];
    /**
     * {@code Material.isOpaque() && isFullCube()}, not gourds: fences and walls join them, and without the power sources
     * they are {@code isNormalCube}.
     */
    private static final boolean[] OPAQUE_CUBE = new boolean[256];
    /** {@code Block.isFullBlock()}: {@code isOpaqueCube()} when the block was constructed; panes join them. */
    private static final boolean[] FULL_BLOCK = new boolean[256];
    /** Cubes every 1.9+ fence, wall and pane joins ({@link #modernJoin}). */
    private static final boolean[] PLAIN = new boolean[256];

    static {
        for (int i = 0; i < 256; i++) {
            KIND[i] = UNSURE;
        }
        int[] none = {0, 6, 8, 9, 10, 11, 27, 28, 30, 31, 32, 37, 38, 39, 40, 50, 51, 55, 59, 63, 66, 68, 69, 70, 72,
            75, 76, 77, 83, 90, 104, 105, 106, 115, 119, 131, 132, 141, 142, 143, 147, 148, 157, 175, 176,
            177};
        for (int id : none) {
            if (id < 256) {
                KIND[id] = NONE;
            }
        }
        int[] full = {1, 2, 3, 4, 5, 7, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 35, 41, 42, 43, 45,
            46, 47, 48, 49, 52, 56, 57, 58, 60, 61, 62, 73, 74, 79, 80, 82, 84, 86, 87, 89, 91, 95, 97, 98, 99, 100,
            103, 110, 112, 121, 123, 124, 125, 129, 133, 137, 138, 152, 153, 155, 158, 159, 161, 162, 165, 166, 168,
            169, 170, 172, 173, 174, 179, 181};
        for (int id : full) {
            KIND[id] = FULL;
        }
        int[] special = {26, 29, 33, 34, 44, 53, 54, 64, 65, 67, 71, 78, 81, 85, 88, 92, 93, 94, 96, 101, 102, 107, 108,
            109, 111, 113, 114, 116, 117, 118, 120, 122, 126, 127, 128, 130, 134, 135, 136, 139, 140, 144, 145, 146, 149,
            150, 151, 154, 156, 160, 163, 164, 167, 171, 178, 180, 182, 183, 184, 185, 186, 187, 188, 189, 190, 191,
            192, 193, 194, 195, 196, 197};
        for (int id : special) {
            KIND[id] = SPECIAL;
        }
        // Opaque material and full cube (isFullCube is only overridden by shapes that are not one). Left out: glass,
        // leaves, ice, glowstone, sea lantern, beacon, TNT (translucent materials), pumpkins and melons (gourd),
        // farmland and pistons (not full cubes). In: slime (clay), packed ice, spawner, soul sand and the end portal
        // frame (they only override isOpaqueCube, or nothing).
        int[] opaque = {1, 2, 3, 4, 5, 7, 12, 13, 14, 15, 16, 17, 19, 21, 22, 23, 24, 25, 35, 41, 42, 43, 45, 47, 48,
            49, 52, 56, 57, 58, 61, 62, 73, 74, 80, 82, 84, 87, 88, 97, 98, 99, 100, 110, 112, 120, 121, 123, 124,
            125, 129, 133, 137, 152, 153, 155, 158, 159, 162, 165, 168, 170, 172, 173, 174, 179, 181};
        for (int id : opaque) {
            OPAQUE_CUBE[id] = true;
        }
        // isOpaqueCube() is true unless overridden. Overridden false: glass, stained glass, ice, slime
        // (BlockBreakable), beacon, spawner, barrier, and every shape that is not a full cube. Leaves answer
        // !fancyGraphics, which is still false while Block's constructor runs: they count. Soul sand does not override.
        for (int id = 0; id < 256; id++) {
            FULL_BLOCK[id] = KIND[id] == FULL;
        }
        int[] notFull = {20, 95, 79, 165, 138, 52, 166, 60};
        for (int id : notFull) {
            FULL_BLOCK[id] = false;
        }
        FULL_BLOCK[88] = true;
        // Plain cubes: every fence, wall and pane joins them in every 1.9+ release (1.9-1.11: opaque full cube, full
        // block; 1.12: a solid face and no exception; 1.13+: ViaVersion's connection table, all four faces). Left out,
        // because some release or ViaVersion answers otherwise or not certainly: note blocks, double slabs, spawners,
        // soul sand, mushroom blocks, end portal frames, slime; bark-only logs ({@link #plain}).
        for (int id = 0; id < 256; id++) {
            PLAIN[id] = KIND[id] == FULL && OPAQUE_CUBE[id] && FULL_BLOCK[id];
        }
        for (int id : new int[] {25, 43, 52, 88, 99, 100, 120, 125, 165, 181}) {
            PLAIN[id] = false;
        }
    }

    private BlockShapes() {
    }

    /** True if the block id never collides (air, plants, liquids, cobweb, rails, ...). */
    public static boolean passable(int id) {
        return id >= 0 && id < 256 && KIND[id] == NONE;
    }

    /**
     * Ids whose material does not block movement ({@code Material.blocksMovement} false): air, liquids, plants, vines,
     * circuits (rails, torches, redstone, ladders, levers, buttons, repeaters, flower pots, skulls), snow layers,
     * carpets, fire, portals and cobweb.
     */
    private static final boolean[] NOT_BLOCKING = new boolean[256];

    static {
        int[] ids = {0, 6, 8, 9, 10, 11, 27, 28, 30, 31, 32, 37, 38, 39, 40, 50, 51, 55, 59, 65, 66, 69, 75, 76, 77,
            78, 83, 90, 93, 94, 104, 105, 106, 111, 115, 119, 127, 131, 132, 140, 141, 142, 143, 144, 149, 150, 157,
            171, 175};
        for (int id : ids) {
            NOT_BLOCKING[id] = true;
        }
    }

    /** {@code Material.blocksMovement} of the block's material (unknown ids block). */
    public static boolean blocksMovement(int id) {
        return id < 0 || id >= 256 || !NOT_BLOCKING[id];
    }

    /**
     * {@code Block.isNormalCube}: an opaque full cube that gives no redstone power (not the redstone block). Pumpkins,
     * jack o'lanterns and melons (gourd) and barriers are normal cubes, though fences and walls do not join them.
     * Unknown ids count as one, so a caller that skips on a normal cube also skips on them.
     */
    public static boolean normalCube(int id) {
        if (id < 0 || id >= 256) {
            return true;
        }
        return KIND[id] == UNSURE || (OPAQUE_CUBE[id] && id != 152) || id == 86 || id == 91 || id == 103 || id == 166;
    }

    /** True if this class knows the block's shape and properties (false for moving pistons and unknown ids). */
    public static boolean known(int id) {
        return id >= 0 && id < 256 && KIND[id] != UNSURE;
    }

    /** True if the movement code reads the block's data (shapes, liquid levels), not only its id. */
    public static boolean dataMatters(int id) {
        return id >= 0 && id < 256 && (KIND[id] == SPECIAL || (id >= 8 && id <= 11));
    }

    /** True if the block's collision box is the whole cell in every state. */
    public static boolean fullCube(int id) {
        return id >= 0 && id < 256 && KIND[id] == FULL;
    }

    /**
     * Adds the collision boxes of the block at {@code x, y, z} that intersect the query box
     * ({@code World.getCollidingBoundingBoxes}: strictly, touching does not count).
     */
    public static void collect(BlockStates w, int x, int y, int z, double qMinX, double qMinY, double qMinZ,
                               double qMaxX, double qMaxY, double qMaxZ, BoxList out) {
        int state = w.state(x, y, z);
        if (state == BlockStates.UNKNOWN) {
            out.markUncertain();
            return;
        }
        int id = state >>> 4;
        int meta = state & 15;
        if (id >= 256) {
            table(w, state, x, y, z, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, out);
            return;
        }
        if (id == 36) {
            // A moving piston block: its box comes from the client's TileEntityPiston, if the world models it.
            if (!w.movingBoxes(x, y, z, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, out)) {
                out.markUncertain();
            }
            return;
        }
        Adder a = out.adder;
        a.set(x, y, z, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, out);
        switch (KIND[id]) {
            case NONE:
                return;
            case FULL:
                if (id == FARMLAND && w.protocol() >= Protocols.V1_10) {
                    farmland(w.protocol(), a);
                    return;
                }
                a.box(0, 0, 0, 1, 1, 1);
                return;
            case UNSURE:
                out.markUncertain();
                return;
            default:
                special(w, x, y, z, id, meta, a);
        }
    }

    /** A modern server's block: its boxes are asked of the server itself, joined and turned as the state says. */
    private static void table(BlockStates w, int state, int x, int y, int z, double qMinX, double qMinY,
                              double qMinZ, double qMaxX, double qMaxY, double qMaxZ, BoxList out) {
        BlockTable table = w.table();
        if (table == null || !BlockTable.holds(state)) {
            out.markUncertain();
            return;
        }
        Adder a = out.adder;
        a.set(x, y, z, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, out);
        if (table.is(state, BlockTable.UNSURE)) {
            PlayerShapes.add(table, state, y, out, a);
            return;
        }
        double[] b = table.boxes(state);
        for (int i = 0; i < b.length; i += 6) {
            a.box(b[i], b[i + 1], b[i + 2], b[i + 3], b[i + 4], b[i + 5]);
        }
        if (table.kind(state) == BlockTable.PISTON) {
            PlayerShapes.arm(w, table, table.facing(state), x, y, z, a);
        }
    }

    private static void special(BlockStates w, int x, int y, int z, int id, int meta, Adder a) {
        switch (id) {
            case 44: case 126: case 182: // slabs
                if ((meta & 8) != 0) {
                    a.box(0, 0.5, 0, 1, 1, 1);
                } else {
                    a.box(0, 0, 0, 1, 0.5, 1);
                }
                return;
            case 53: case 67: case 108: case 109: case 114: case 128: case 134: case 135: case 136: case 156:
            case 163: case 164: case 180:
                if (!stairs(w, x, y, z, meta, a) && w.protocol() >= Protocols.V1_13 && !w.viaJoins()) {
                    // 1.13+ keeps the shape it is sent: ViaVersion's joins give 1.12's (StairConnectionHandler is
                    // getStairsShape), without them every stair is straight. A corner is not known then.
                    a.uncertain();
                }
                return;
            case 85: case 113: case 188: case 189: case 190: case 191: case 192:
                if (w.protocol() >= Protocols.V1_9) {
                    modernFence(w, x, y, z, id, a);
                } else {
                    fence(w, x, y, z, id, a);
                }
                return;
            case 107: case 183: case 184: case 185: case 186: case 187: // fence gates
                if ((meta & 4) == 0) {
                    int facing = meta & 3; // 0 south, 1 west, 2 north, 3 east
                    // BlockFenceGate.getCollisionBoundingBox: float arithmetic on the position. 1.7.10 tests the whole
                    // metadata (l != 2 && l != 0): a powered gate (data 8, which 1.8 sends) facing south or north
                    // has the box across x.
                    double top = (double) ((float) y + 1.5F);
                    if (w.legacy() ? meta == 0 || meta == 2 : facing == 0 || facing == 2) {
                        a.abs(x, y, (double) ((float) z + 0.375F), x + 1, top, (double) ((float) z + 0.625F));
                    } else {
                        a.abs((double) ((float) x + 0.375F), y, z, (double) ((float) x + 0.625F), top, z + 1);
                    }
                }
                return;
            case 139:
                if (w.protocol() >= Protocols.V1_9) {
                    modernWall(w, x, y, z, a);
                } else {
                    wall(w, x, y, z, a);
                }
                return;
            case 101: case 102: case 160:
                if (w.protocol() >= Protocols.V1_9) {
                    modernPane(w, x, y, z, a);
                } else {
                    pane(w, x, y, z, a);
                }
                return;
            case 64: case 71: case 193: case 194: case 195: case 196: case 197:
                if (w.protocol() >= Protocols.V1_9) {
                    modernDoor(w, x, y, z, id, meta, a);
                } else {
                    door(w, x, y, z, meta, a);
                }
                return;
            case 96: case 167:
                trapdoor(meta, a);
                return;
            case 65:
                // 1.9+ ladders are 3/16 deep (BlockLadder's boxes, 1.13+ Block.box(..., 3.0D)).
                ladder(meta, w.protocol() >= Protocols.V1_9 ? 0.1875D : 0.125D, a);
                return;
            case 78: { // snow layer: (layers - 1) / 8 high, so one layer is a box of height 0
                int layers = (meta & 7) + 1;
                a.box(0, 0, 0, 1, (layers - 1) * (double) 0.125F, 1);
                return;
            }
            case 171: // 1.7.10's BlockCarpet box is 0 high
                a.box(0, 0, 0, 1, w.legacy() ? 0.0D : (double) 0.0625F, 1);
                return;
            case 81: // BlockCactus.getCollisionBoundingBox, float arithmetic on the position
                a.abs((double) ((float) x + 0.0625F), y, (double) ((float) z + 0.0625F),
                        (double) ((float) (x + 1) - 0.0625F), (double) ((float) (y + 1) - 0.0625F),
                        (double) ((float) (z + 1) - 0.0625F));
                return;
            case 88:
                a.box(0, 0, 0, 1, 0.875, 1);
                return;
            case 92: { // BlockCake.getCollisionBoundingBox, float arithmetic on the position
                float f1 = (float) (1 + (meta & 7) * 2) / 16.0F;
                a.abs((double) ((float) x + f1), y, (double) ((float) z + 0.0625F), (double) ((float) (x + 1) - 0.0625F),
                        (double) (w.legacy() ? (float) y + 0.5F - 0.0625F : (float) y + 0.5F),
                        (double) ((float) (z + 1) - 0.0625F));
                return;
            }
            case 111:
                a.box(0, 0, 0, 1, (double) 0.015625F, 1);
                return;
            case 26:
                a.box(0, 0, 0, 1, 0.5625, 1);
                return;
            case 54: case 146:
                if (w.protocol() >= Protocols.V1_9) {
                    modernChest(w, x, y, z, id, meta, a);
                } else {
                    chest(w, x, y, z, id, a);
                }
                return;
            case 130:
                a.box(0.0625, 0, 0.0625, 0.9375, 0.875, 0.9375);
                return;
            case 116:
                a.box(0, 0, 0, 1, 0.75, 1);
                return;
            case 120:
                a.box(0, 0, 0, 1, 0.8125, 1);
                if ((meta & 4) != 0) {
                    a.box(0.3125, 0.8125, 0.3125, 0.6875, 1, 0.6875);
                }
                return;
            case 117:
                a.box(0.4375, 0, 0.4375, 0.5625, 0.875, 0.5625);
                a.box(0, 0, 0, 1, 0.125, 1);
                return;
            case 118:
                a.box(0, 0, 0, 1, 0.3125, 1);
                walls(a);
                return;
            case 154:
                a.box(0, 0, 0, 1, 0.625, 1);
                walls(a);
                return;
            case 145: { // anvil: facing getHorizontal(meta & 3), 1 west / 3 east are the x axis
                int v = w.sharedBounds(id);
                if (v == BlockStates.ANY_BOUNDS) {
                    for (int any = 0; any < ANVIL_VARIANTS; any++) {
                        anvilBox(any, a);
                    }
                    return;
                }
                anvilBox(v == BlockStates.OWN_BOUNDS ? anvilVariant(meta) : v, a);
                return;
            }
            case 151: case 178:
                a.box(0, 0, 0, 1, 0.375, 1);
                return;
            case 93: case 94: case 149: case 150:
                a.box(0, 0, 0, 1, 0.125, 1);
                return;
            case 140:
                a.box(0.3125, 0, 0.3125, 0.6875, 0.375, 0.6875);
                return;
            case 122:
                a.box(0.0625, 0, 0.0625, 0.9375, 1, 0.9375);
                return;
            case 144:
                skull(meta, a);
                return;
            case 29: case 33:
                piston(meta, a);
                return;
            case 34:
                pistonHead(meta, a);
                return;
            case 127:
                cocoa(meta, a);
                return;
            default:
                a.uncertain();
        }
    }

    // ---- stairs (BlockStairs.setBaseCollisionBounds, func_176306_h, func_176304_i) -------------------------------

    private static final int EAST = 0;
    private static final int WEST = 1;
    private static final int SOUTH = 2;
    private static final int NORTH = 3;

    /** Blocks (1.8's ids) whose shape depends on the blocks beside them: fences, walls, panes and stairs. */
    public static boolean joins(int id) {
        return anyFence(id) || id == 139 || anyPane(id) || isStairs(id);
    }

    private static boolean isStairs(int id) {
        switch (id) {
            case 53: case 67: case 108: case 109: case 114: case 128: case 134: case 135: case 136: case 156:
            case 163: case 164: case 180:
                return true;
            default:
                return false;
        }
    }

    /**
     * The stair's boxes; true if its shape is straight (no outer or inner corner: 1.12's {@code StairsShape.STRAIGHT},
     * the shape ViaVersion gives a 1.13+ client without its joins).
     */
    private static boolean stairs(BlockStates w, int x, int y, int z, int meta, Adder a) {
        boolean top = (meta & 4) != 0;
        int facing = meta & 3; // 0 east, 1 west, 2 south, 3 north
        if (top) {
            a.box(0, 0.5, 0, 1, 1, 1);
        } else {
            a.box(0, 0, 0, 1, 0.5, 1);
        }
        double f = top ? 0.0 : 0.5;
        double f1 = top ? 0.5 : 1.0;
        // Main quarter.
        double f2 = 0;
        double f3 = 1;
        double f4 = 0;
        double f5 = 0.5;
        boolean full = true;
        int back;
        if (facing == EAST) {
            f2 = 0.5;
            f5 = 1;
            back = w.state(x + 1, y, z);
            if (sameHalfStairs(back, top)) {
                int f6 = back & 3;
                if (f6 == NORTH && !sameStair(w.state(x, y, z + 1), meta)) {
                    f5 = 0.5;
                    full = false;
                } else if (f6 == SOUTH && !sameStair(w.state(x, y, z - 1), meta)) {
                    f4 = 0.5;
                    full = false;
                }
            }
        } else if (facing == WEST) {
            f3 = 0.5;
            f5 = 1;
            back = w.state(x - 1, y, z);
            if (sameHalfStairs(back, top)) {
                int f6 = back & 3;
                if (f6 == NORTH && !sameStair(w.state(x, y, z + 1), meta)) {
                    f5 = 0.5;
                    full = false;
                } else if (f6 == SOUTH && !sameStair(w.state(x, y, z - 1), meta)) {
                    f4 = 0.5;
                    full = false;
                }
            }
        } else if (facing == SOUTH) {
            f4 = 0.5;
            f5 = 1;
            back = w.state(x, y, z + 1);
            if (sameHalfStairs(back, top)) {
                int f6 = back & 3;
                if (f6 == WEST && !sameStair(w.state(x + 1, y, z), meta)) {
                    f3 = 0.5;
                    full = false;
                } else if (f6 == EAST && !sameStair(w.state(x - 1, y, z), meta)) {
                    f2 = 0.5;
                    full = false;
                }
            }
        } else {
            back = w.state(x, y, z - 1);
            if (sameHalfStairs(back, top)) {
                int f6 = back & 3;
                if (f6 == WEST && !sameStair(w.state(x + 1, y, z), meta)) {
                    f3 = 0.5;
                    full = false;
                } else if (f6 == EAST && !sameStair(w.state(x - 1, y, z), meta)) {
                    f2 = 0.5;
                    full = false;
                }
            }
        }
        if (back == BlockStates.UNKNOWN) {
            a.uncertain();
        }
        a.box(f2, f, f4, f3, f1, f5);
        if (!full) {
            return false;
        }
        // Inner corner.
        f2 = 0;
        f3 = 0.5;
        f4 = 0.5;
        f5 = 1;
        boolean corner = false;
        int front;
        if (facing == EAST) {
            front = w.state(x - 1, y, z);
            if (sameHalfStairs(front, top)) {
                int f6 = front & 3;
                if (f6 == NORTH && !sameStair(w.state(x, y, z - 1), meta)) {
                    f4 = 0;
                    f5 = 0.5;
                    corner = true;
                } else if (f6 == SOUTH && !sameStair(w.state(x, y, z + 1), meta)) {
                    f4 = 0.5;
                    f5 = 1;
                    corner = true;
                }
            }
        } else if (facing == WEST) {
            front = w.state(x + 1, y, z);
            if (sameHalfStairs(front, top)) {
                f2 = 0.5;
                f3 = 1;
                int f6 = front & 3;
                if (f6 == NORTH && !sameStair(w.state(x, y, z - 1), meta)) {
                    f4 = 0;
                    f5 = 0.5;
                    corner = true;
                } else if (f6 == SOUTH && !sameStair(w.state(x, y, z + 1), meta)) {
                    f4 = 0.5;
                    f5 = 1;
                    corner = true;
                }
            }
        } else if (facing == SOUTH) {
            front = w.state(x, y, z - 1);
            if (sameHalfStairs(front, top)) {
                f4 = 0;
                f5 = 0.5;
                int f6 = front & 3;
                if (f6 == WEST && !sameStair(w.state(x - 1, y, z), meta)) {
                    corner = true;
                } else if (f6 == EAST && !sameStair(w.state(x + 1, y, z), meta)) {
                    f2 = 0.5;
                    f3 = 1;
                    corner = true;
                }
            }
        } else {
            front = w.state(x, y, z + 1);
            if (sameHalfStairs(front, top)) {
                int f6 = front & 3;
                if (f6 == WEST && !sameStair(w.state(x - 1, y, z), meta)) {
                    corner = true;
                } else if (f6 == EAST && !sameStair(w.state(x + 1, y, z), meta)) {
                    f2 = 0.5;
                    f3 = 1;
                    corner = true;
                }
            }
        }
        if (front == BlockStates.UNKNOWN) {
            a.uncertain();
        }
        if (corner) {
            a.box(f2, f, f4, f3, f1, f5);
        }
        return !corner;
    }

    private static boolean sameHalfStairs(int state, boolean top) {
        return state != BlockStates.UNKNOWN && isStairs(state >>> 4) && ((state & 4) != 0) == top;
    }

    /** {@code BlockStairs.isSameStair}: stairs with the same facing and half (any material). */
    private static boolean sameStair(int state, int meta) {
        return state != BlockStates.UNKNOWN && isStairs(state >>> 4) && (state & 7) == (meta & 7);
    }

    // ---- fences, walls, panes -------------------------------------------------------------------------------------

    private static boolean isFenceGate(int id) {
        return id == 107 || (id >= 183 && id <= 187);
    }

    private static boolean woodFence(int id) {
        return id == 85 || (id >= 188 && id <= 192);
    }

    /** {@code BlockFence.canConnectTo}: a fence of the same material, any gate, an opaque full cube (not a gourd). */
    private static boolean fenceJoins(int state, int fenceId, Adder a) {
        if (state == BlockStates.UNKNOWN) {
            a.uncertain();
            return false;
        }
        int id = state >>> 4;
        if (id == 166) {
            return false;
        }
        boolean sameFence = fenceId == 113 ? id == 113 : woodFence(id);
        return sameFence || isFenceGate(id) || (id < 256 && OPAQUE_CUBE[id]);
    }

    private static void fence(BlockStates w, int x, int y, int z, int id, Adder a) {
        boolean n = fenceJoins(w.state(x, y, z - 1), id, a);
        boolean s = fenceJoins(w.state(x, y, z + 1), id, a);
        boolean we = fenceJoins(w.state(x - 1, y, z), id, a);
        boolean e = fenceJoins(w.state(x + 1, y, z), id, a);
        double f = 0.375;
        double f1 = 0.625;
        double f2 = 0.375;
        double f3 = 0.625;
        if (n) {
            f2 = 0;
        }
        if (s) {
            f3 = 1;
        }
        if (n || s) {
            a.box(f, 0, f2, f1, 1.5, f3);
        }
        f2 = 0.375;
        f3 = 0.625;
        if (we) {
            f = 0;
        }
        if (e) {
            f1 = 1;
        }
        if (we || e || !n && !s) {
            a.box(f, 0, f2, f1, 1.5, f3);
        }
    }

    /** {@code BlockWall.canConnectTo}: another wall, any gate, an opaque full cube (not a gourd). */
    private static boolean wallJoins(int state, Adder a) {
        if (state == BlockStates.UNKNOWN) {
            a.uncertain();
            return false;
        }
        int id = state >>> 4;
        if (id == 166) {
            return false;
        }
        return id == 139 || isFenceGate(id) || (id < 256 && OPAQUE_CUBE[id]);
    }

    private static void wall(BlockStates w, int x, int y, int z, Adder a) {
        boolean n = wallJoins(w.state(x, y, z - 1), a);
        boolean s = wallJoins(w.state(x, y, z + 1), a);
        boolean we = wallJoins(w.state(x - 1, y, z), a);
        boolean e = wallJoins(w.state(x + 1, y, z), a);
        double f = 0.25;
        double f1 = 0.75;
        double f2 = 0.25;
        double f3 = 0.75;
        if (n) {
            f2 = 0;
        }
        if (s) {
            f3 = 1;
        }
        if (we) {
            f = 0;
        }
        if (e) {
            f1 = 1;
        }
        if (n && s && !we && !e) {
            f = 0.3125;
            f1 = 0.6875;
        } else if (!n && !s && we && e) {
            f2 = 0.3125;
            f3 = 0.6875;
        }
        // getCollisionBoundingBox: maxY = 1.5 whatever the rendered height.
        a.box(f, 0, f2, f1, 1.5, f3);
    }

    /** {@code BlockPane.canPaneConnectToBlock}: a full block ({@link #FULL_BLOCK}), glass, stained glass, any pane or bars. */
    private static boolean paneJoins(int state, Adder a) {
        if (state == BlockStates.UNKNOWN) {
            a.uncertain();
            return false;
        }
        int id = state >>> 4;
        return (id < 256 && FULL_BLOCK[id]) || id == 20 || id == 95 || id == 101 || id == 102 || id == 160;
    }

    private static void pane(BlockStates w, int x, int y, int z, Adder a) {
        boolean n = paneJoins(w.state(x, y, z - 1), a);
        boolean s = paneJoins(w.state(x, y, z + 1), a);
        boolean we = paneJoins(w.state(x - 1, y, z), a);
        boolean e = paneJoins(w.state(x + 1, y, z), a);
        if ((!we || !e) && (we || e || n || s)) {
            if (we && !e) {
                a.box(0, 0, 0.4375, 0.5, 1, 0.5625);
            } else if (!we && e) {
                a.box(0.5, 0, 0.4375, 1, 1, 0.5625);
            }
        } else {
            a.box(0, 0, 0.4375, 1, 1, 0.5625);
        }
        if ((!n || !s) && (we || e || n || s)) {
            if (n && !s) {
                a.box(0.4375, 0, 0, 0.5625, 1, 0.5);
            } else if (!n && s) {
                a.box(0.4375, 0, 0.5, 0.5625, 1, 1);
            }
        } else {
            a.box(0.4375, 0, 0, 0.5625, 1, 1);
        }
    }

    // ---- 1.9+ fences, walls, panes (ModernBlocks) ------------------------------------------------------------------

    private static final int FENCE = 0;
    private static final int WALL = 1;
    private static final int PANE = 2;

    private static boolean anyFence(int id) {
        return id == 113 || woodFence(id);
    }

    private static boolean anyPane(int id) {
        return id == 101 || id == 102 || id == 160;
    }

    /**
     * A cube every 1.9+ fence, wall and pane joins: {@link #PLAIN}, and a log only with its bark on two sides. Each is
     * also an occluding state in ViaVersion's table (a vine on its side stays a vine, {@link ModernBlocks}).
     */
    static boolean plain(int state) {
        int id = state >>> 4;
        return PLAIN[id] && !((id == 17 || id == 162) && (state & 12) == 12);
    }

    /**
     * Whether a 1.9+ client joins the fence, wall or pane ({@code kind}, id {@code self}) to the neighbour
     * {@code state}: 1 yes, 0 no, -1 not certain (the shape is then uncertain). Only the answers every rule gives:
     * 1.9-1.11 ({@code canConnectTo}: same fence material, a wall to a wall, a pane to a pane, glass or a full block,
     * an opaque full cube), 1.12 (block face shapes; a block of another kind: not certain) and 1.13+ (ViaVersion's
     * connection handlers and table: same as 1.9-1.11 for these blocks). Blocks without a box, carpet and half slabs
     * join nothing; gates, stairs, barriers, glass for a fence or wall and every other block are not certain.
     */
    static int modernJoin(int kind, int self, int state, int protocol) {
        if (state == BlockStates.UNKNOWN || BlockStates.twoStates(state)) {
            return -1;
        }
        int id = state >>> 4;
        if (id >= 256) {
            return -1;
        }
        if (KIND[id] == NONE || id == 171 || id == 44 || id == 126 || id == 182) {
            return 0;
        }
        if (plain(state)) {
            return 1;
        }
        boolean v112 = protocol >= Protocols.V1_12 && protocol < Protocols.V1_13;
        switch (kind) {
            case FENCE:
                if (anyFence(id)) {
                    return (id == 113) == (self == 113) ? 1 : 0;
                }
                return id == 139 || anyPane(id) ? (v112 ? -1 : 0) : -1;
            case WALL:
                if (id == 139) {
                    return 1;
                }
                return anyFence(id) || anyPane(id) ? (v112 ? -1 : 0) : -1;
            default:
                if (anyPane(id)) {
                    return 1;
                }
                if (id == 20 || id == 95) {
                    return v112 ? -1 : 1;
                }
                return anyFence(id) || id == 139 ? (v112 ? -1 : 0) : -1;
        }
    }

    /**
     * The joins of a 1.9+ fence, wall or pane, as bits (1 north, 2 south, 4 west, 8 east), or -1 if a join is not
     * certain, or the client is 1.13+ and the joins ViaVersion shows it are not known ({@link BlockStates#viaJoins}).
     */
    private static int modernJoins(BlockStates w, int x, int y, int z, int kind, int self) {
        int protocol = w.protocol();
        if (protocol >= Protocols.V1_13 && !w.viaJoins()) {
            return -1;
        }
        int n = modernJoin(kind, self, w.state(x, y, z - 1), protocol);
        int s = modernJoin(kind, self, w.state(x, y, z + 1), protocol);
        int we = modernJoin(kind, self, w.state(x - 1, y, z), protocol);
        int e = modernJoin(kind, self, w.state(x + 1, y, z), protocol);
        if ((n | s | we | e) < 0) {
            return -1;
        }
        return n | s << 1 | we << 2 | e << 3;
    }

    /** A center post and an arm to each joined side, {@code half} wide either side of the middle, {@code top} high. */
    private static void posts(int joins, double post, double half, double top, Adder a) {
        if (post > 0) {
            a.box(0.5 - post, 0, 0.5 - post, 0.5 + post, top, 0.5 + post);
        }
        double lo = 0.5 - half;
        double hi = 0.5 + half;
        if ((joins & 1) != 0) {
            a.box(lo, 0, 0, hi, top, hi);
        }
        if ((joins & 2) != 0) {
            a.box(lo, 0, lo, hi, top, 1);
        }
        if ((joins & 4) != 0) {
            a.box(0, 0, lo, hi, top, hi);
        }
        if ((joins & 8) != 0) {
            a.box(lo, 0, lo, 1, top, hi);
        }
    }

    /**
     * 1.9+ fence: a post 4/16 wide and an arm to each joined side, 1.5 high, in every release (1.9-1.12
     * {@code BlockFence} pillar and side boxes, 1.13+ {@code FenceBlock} shapes).
     */
    private static void modernFence(BlockStates w, int x, int y, int z, int id, Adder a) {
        int joins = modernJoins(w, x, y, z, FENCE, id);
        if (joins < 0) {
            a.uncertain();
            return;
        }
        posts(joins, 0.125, 0.125, 1.5, a);
    }

    /**
     * 1.9+ wall. 1.9-1.12: one box, as 1.8's ({@code BlockWall.CLIP_AABB_BY_INDEX}). 1.13+: arms 6/16 wide to the
     * joined sides and a post 8/16 wide, all 1.5 high, the post left out only on a straight wall with air above
     * (ViaVersion's {@code WallConnectionHandler.up}; a block above that ViaVersion does not store is not certain).
     */
    private static void modernWall(BlockStates w, int x, int y, int z, Adder a) {
        int joins = modernJoins(w, x, y, z, WALL, 139);
        if (joins < 0) {
            a.uncertain();
            return;
        }
        if (w.protocol() < Protocols.V1_13) {
            wallBox(joins, a);
            return;
        }
        boolean post = true;
        if (joins == 3 || joins == 12) {
            int above = w.state(x, y + 1, z);
            if (above == 0) {
                post = false;
            } else if (above == BlockStates.UNKNOWN || BlockStates.twoStates(above) || !viaStored(above)) {
                a.uncertain();
                return;
            }
        }
        posts(joins, post ? 0.25 : 0, 0.1875, 1.5, a);
    }

    /** Blocks ViaVersion keeps for its joins (plain cubes, fences, walls, panes), so it reads them the same always. */
    private static boolean viaStored(int state) {
        int id = state >>> 4;
        return id < 256 && (plain(state) || anyFence(id) || anyPane(id) || id == 139);
    }

    private static void wallBox(int joins, Adder a) {
        boolean n = (joins & 1) != 0;
        boolean s = (joins & 2) != 0;
        boolean we = (joins & 4) != 0;
        boolean e = (joins & 8) != 0;
        double f = we ? 0 : 0.25;
        double f1 = e ? 1 : 0.75;
        double f2 = n ? 0 : 0.25;
        double f3 = s ? 1 : 0.75;
        if (joins == 3) {
            f = 0.3125;
            f1 = 0.6875;
        } else if (joins == 12) {
            f2 = 0.3125;
            f3 = 0.6875;
        }
        a.box(f, 0, f2, f1, 1.5, f3);
    }

    /**
     * 1.9+ pane and iron bars: a post 2/16 wide and an arm to each joined side, 1 high. A pane joined to nothing is
     * the post alone up to 1.12; a 1.13+ client gets it with all four arms (ViaVersion's {@code GlassConnectionHandler}
     * for a 1.8 server).
     */
    private static void modernPane(BlockStates w, int x, int y, int z, Adder a) {
        int joins = modernJoins(w, x, y, z, PANE, 102);
        if (joins < 0) {
            a.uncertain();
            return;
        }
        if (joins == 0 && w.protocol() >= Protocols.V1_13) {
            joins = 15;
        }
        posts(joins, 0.0625, 0.0625, 1, a);
    }

    // ---- doors, trapdoors, ladders, chests, skulls, pistons ---------------------------------------------------------

    private static void door(BlockStates w, int x, int y, int z, int meta, Adder a) {
        int lower;
        int upper;
        if ((meta & 8) != 0) {
            upper = meta;
            int below = w.state(x, y - 1, z);
            if (below == BlockStates.UNKNOWN) {
                a.uncertain();
                return;
            }
            lower = below & 15;
        } else {
            lower = meta;
            int above = w.state(x, y + 1, z);
            if (above == BlockStates.UNKNOWN) {
                a.uncertain();
                return;
            }
            upper = above & 15;
        }
        doorBox(doorSide(lower, upper), a);
    }

    /** The four door boxes, 3/16 thick: along the west, north, east or south side of the cell. */
    private static final int DOOR_WEST = 0;
    private static final int DOOR_NORTH = 1;
    private static final int DOOR_EAST = 2;
    private static final int DOOR_SOUTH = 3;

    /**
     * {@code BlockDoor.setBoundBasedOnMeta}: the side the door covers, from the lower half's data (facing, open) and the
     * upper half's (hinge).
     */
    private static int doorSide(int lower, int upper) {
        int facing = lower & 3; // 0 east, 1 south, 2 west, 3 north (getHorizontal(meta & 3).rotateYCCW())
        boolean open = (lower & 4) != 0;
        boolean right = (upper & 1) != 0;
        if (facing == 0) {
            return !open ? DOOR_WEST : !right ? DOOR_NORTH : DOOR_SOUTH;
        } else if (facing == 1) {
            return !open ? DOOR_NORTH : !right ? DOOR_EAST : DOOR_WEST;
        } else if (facing == 2) {
            return !open ? DOOR_EAST : !right ? DOOR_SOUTH : DOOR_NORTH;
        }
        return !open ? DOOR_SOUTH : !right ? DOOR_WEST : DOOR_EAST;
    }

    private static void doorBox(int side, Adder a) {
        double f = 0.1875;
        switch (side) {
            case DOOR_WEST:
                a.box(0, 0, 0, f, 1, 1);
                return;
            case DOOR_NORTH:
                a.box(0, 0, 0, 1, 1, f);
                return;
            case DOOR_EAST:
                a.box(1 - f, 0, 0, 1, 1, 1);
                return;
            default:
                a.box(0, 0, 1 - f, 1, 1, 1);
        }
    }

    /**
     * 1.9+ doors. 1.9-1.12 join the halves only of the same door ({@code getActualState}: {@code getBlock() == this});
     * 1.13+ keeps the states it is sent: ViaVersion's joins give each half the joined state
     * ({@code DoorConnectionHandler}, from any door), without them each half keeps its own data, the lower half with
     * the right hinge, the upper half facing east and closed. Halves that are not one door are not followed.
     */
    private static void modernDoor(BlockStates w, int x, int y, int z, int id, int meta, Adder a) {
        boolean top = (meta & 8) != 0;
        int other = w.state(x, y + (top ? -1 : 1), z);
        if (other == BlockStates.UNKNOWN || BlockStates.twoStates(other) || other >>> 4 != id
                || ((other & 8) != 0) == top) {
            a.uncertain();
            return;
        }
        int lower = top ? other & 15 : meta;
        int upper = top ? meta : other & 15;
        int side = doorSide(lower, upper);
        if (w.protocol() >= Protocols.V1_13 && !w.viaJoins()
                && side != (top ? DOOR_WEST : doorSide(lower, 1))) {
            a.uncertain();
        }
        doorBox(side, a);
    }

    private static void trapdoor(int meta, Adder a) {
        double f = 0.1875;
        if ((meta & 4) != 0) {
            switch (meta & 3) { // 0 north, 1 south, 2 west, 3 east
                case 0:
                    a.box(0, 0, 1 - f, 1, 1, 1);
                    return;
                case 1:
                    a.box(0, 0, 0, 1, 1, f);
                    return;
                case 2:
                    a.box(1 - f, 0, 0, 1, 1, 1);
                    return;
                default:
                    a.box(0, 0, 0, f, 1, 1);
                    return;
            }
        }
        if ((meta & 8) != 0) {
            a.box(0, 1 - f, 0, 1, 1, 1);
        } else {
            a.box(0, 0, 0, 1, f, 1);
        }
    }

    private static void ladder(int meta, double f, Adder a) {
        // getStateFromMeta: EnumFacing.getFront(meta) (meta % 6), up and down become north.
        switch (meta % 6) {
            case 5: // east
                a.box(0, 0, 0, f, 1, 1);
                return;
            case 4: // west
                a.box(1 - f, 0, 0, 1, 1, 1);
                return;
            case 3: // south
                a.box(0, 0, 0, 1, 1, f);
                return;
            default: // north
                a.box(0, 0, 1 - f, 1, 1, 1);
        }
    }

    /** Chest bounds: 0 alone, 1-4 joined to the north, south, west or east ({@code BlockChest.setBlockBoundsBasedOnState}). */
    public static final int CHEST_VARIANTS = 5;
    /** Anvil bounds: 0 the full cube {@code Block} starts with (none ray-traced yet), 1 the x axis, 2 the z axis. */
    public static final int ANVIL_VARIANTS = 3;

    /** Whether the client's chests or anvils at {@code state} may have another shape than their own there. */
    static boolean anyBounds(BlockStates w, int state) {
        int id = state >>> 4;
        return (id == 54 || id == 146 || id == 145) && w.sharedBounds(id) == BlockStates.ANY_BOUNDS;
    }

    private static void chest(BlockStates w, int x, int y, int z, int id, Adder a) {
        int v = w.sharedBounds(id);
        if (v == BlockStates.ANY_BOUNDS) {
            for (int any = 0; any < CHEST_VARIANTS; any++) {
                chestBox(any, a);
            }
            return;
        }
        chestBox(v == BlockStates.OWN_BOUNDS ? chestVariant(w, x, y, z, id, a) : v, a);
    }

    /**
     * 1.9+ chests: each its own bounds ({@code BlockChest.getBoundingBox}, no shared bounds). 1.13+ keeps the chest type
     * it is sent: ViaVersion's joins ({@code ChestConnectionHandler}, the neighbours in 1.12's order) give 1.12's side
     * only for a chest facing across the join; without the joins every chest is single.
     */
    private static void modernChest(BlockStates w, int x, int y, int z, int id, int meta, Adder a) {
        int v = chestVariant(w, x, y, z, id, a);
        if (v != 0 && w.protocol() >= Protocols.V1_13) {
            int facing = meta & 7; // 2 north, 3 south, 4 west, 5 east
            boolean across = v <= 2 ? facing == 4 || facing == 5 : facing == 2 || facing == 3;
            if (!w.viaJoins() || !across) {
                a.uncertain();
            }
        }
        chestBox(v, a);
    }

    /** The chest's own bounds: the first neighbour of the same block, north, south, west, east. */
    private static int chestVariant(BlockStates w, int x, int y, int z, int id, Adder a) {
        if (sameId(w.state(x, y, z - 1), id, a)) {
            return 1;
        } else if (sameId(w.state(x, y, z + 1), id, a)) {
            return 2;
        } else if (sameId(w.state(x - 1, y, z), id, a)) {
            return 3;
        } else if (sameId(w.state(x + 1, y, z), id, a)) {
            return 4;
        }
        return 0;
    }

    private static void chestBox(int v, Adder a) {
        a.box(v == 3 ? 0 : 0.0625, 0, v == 1 ? 0 : 0.0625, v == 4 ? 1 : 0.9375, 0.875, v == 2 ? 1 : 0.9375);
    }

    static final int FARMLAND = 60;

    /**
     * Farmland from 1.10: 15/16 high from 1.11; 1.10-1.10.2 share a protocol number but not the box (full in some,
     * 15/16 in others), so not known there. Up to 1.9.4 the full cube.
     */
    private static void farmland(int protocol, Adder a) {
        if (protocol < Protocols.V1_11) {
            a.uncertain();
        }
        a.box(0, 0, 0, 1, 0.9375, 1);
    }

    /** {@link #fullCube} for a client of {@code protocol} (farmland is not one from 1.10). */
    public static boolean fullCube(int id, int protocol) {
        return fullCube(id) && (id != FARMLAND || protocol < Protocols.V1_10);
    }

    /**
     * 1.12 and 1.12.2: a horizontal side of the block that lets a waterfall beside it pull down
     * ({@code BlockLiquid.causesDownwardCurrent}: {@code BlockFaceShape.SOLID} and not one of
     * {@code Block.isExceptBlockForAttachWithPiston}): cubes and soul sand, not ice, leaves, glass, glowstone, beacon,
     * sea lantern or farmland. Read from the client for every id.
     */
    static boolean solidFace(int id) {
        switch (id) {
            case 88:
                return true;
            case 18: case 161: // leaves
            case 20: case 95: // glass
            case 60: case 79: case 89: case 138: case 169:
                return false;
            default:
                return fullCube(id) && blocksMovement(id);
        }
    }

    /**
     * 1.14+ {@code BlockState.isFaceSturdy} (the whole side has a support shape) for side {@code d}: 0 north, 1 east,
     * 2 south, 3 west. The support shape is the collision shape but for leaves (none) and, from 1.16, soul sand and eight
     * layers of snow (a whole block). {@code boxes} is scratch, uncertain where the block is not known.
     */
    static boolean sturdySide(BlockStates w, int x, int y, int z, int id, int meta, int d, BoxList boxes) {
        switch (id) {
            case 18: case 161:
                return false;
            case 78:
                return (meta & 7) == 7 && w.protocol() >= Protocols.V1_16;
            case 88:
                return w.protocol() >= Protocols.V1_16;
            case 118: case 154:
                // Cauldron, hopper: open between the feet, or under the rim.
                return false;
            default:
                collect(w, x, y, z, x, y, z, x + 1.0D, y + 1.0D, z + 1.0D, boxes);
                return boxes.coversSide(x, y, z, d);
        }
    }

    /** The anvil's own bounds ({@code BlockAnvil.setBlockBoundsBasedOnState}). */
    private static int anvilVariant(int meta) {
        int f = meta & 3;
        return f == 1 || f == 3 ? 1 : 2;
    }

    private static void anvilBox(int v, Adder a) {
        if (v == 1) {
            a.box(0, 0, 0.125, 1, 1, 0.875);
        } else if (v == 2) {
            a.box(0.125, 0, 0, 0.875, 1, 1);
        } else {
            a.box(0, 0, 0, 1, 1, 1);
        }
    }

    private static boolean sameId(int state, int id, Adder a) {
        if (state == BlockStates.UNKNOWN) {
            a.uncertain();
            return false;
        }
        return state >>> 4 == id;
    }

    private static void skull(int meta, Adder a) {
        switch (meta & 7) {
            case 2:
                a.box(0.25, 0.25, 0.5, 0.75, 0.75, 1);
                return;
            case 3:
                a.box(0.25, 0.25, 0, 0.75, 0.75, 0.5);
                return;
            case 4:
                a.box(0.5, 0.25, 0.25, 1, 0.75, 0.75);
                return;
            case 5:
                a.box(0, 0.25, 0.25, 0.5, 0.75, 0.75);
                return;
            default:
                a.box(0.25, 0, 0.25, 0.75, 0.5, 0.75);
        }
    }

    private static void piston(int meta, Adder a) {
        if ((meta & 8) == 0) {
            a.box(0, 0, 0, 1, 1, 1);
            return;
        }
        switch (meta & 7) { // extended: the base is shortened by the head's 0.25
            case 0:
                a.box(0, 0.25, 0, 1, 1, 1);
                return;
            case 1:
                a.box(0, 0, 0, 1, 0.75, 1);
                return;
            case 2:
                a.box(0, 0, 0.25, 1, 1, 1);
                return;
            case 3:
                a.box(0, 0, 0, 1, 1, 0.75);
                return;
            case 4:
                a.box(0.25, 0, 0, 1, 1, 1);
                return;
            case 5:
                a.box(0, 0, 0, 0.75, 1, 1);
                return;
            default:
                a.uncertain();
        }
    }

    /**
     * {@code BlockPistonExtension.addCollisionBoxesToList}: the head plate, then the arm (applyCoreBounds, including
     * its west case, which 1.8.9 builds on the wrong axes).
     */
    private static void pistonHead(int meta, Adder a) {
        switch (meta & 7) { // EnumFacing.getFront: down, up, north, south, west, east
            case 0:
                a.box(0, 0, 0, 1, 0.25, 1);
                a.box(0.375, 0.25, 0.375, 0.625, 1, 0.625);
                return;
            case 1:
                a.box(0, 0.75, 0, 1, 1, 1);
                a.box(0.375, 0, 0.375, 0.625, 0.75, 0.625);
                return;
            case 2:
                a.box(0, 0, 0, 1, 1, 0.25);
                a.box(0.25, 0.375, 0.25, 0.75, 0.625, 1);
                return;
            case 3:
                a.box(0, 0, 0.75, 1, 1, 1);
                a.box(0.25, 0.375, 0, 0.75, 0.625, 0.75);
                return;
            case 4:
                a.box(0, 0, 0, 0.25, 1, 1);
                a.box(0.375, 0.25, 0.25, 0.625, 0.75, 1);
                return;
            case 5:
                a.box(0.75, 0, 0, 1, 1, 1);
                a.box(0, 0.375, 0.25, 0.75, 0.625, 0.75);
                return;
            default:
                // No facing: the bounds left by the last block of this class (not knowable).
                a.uncertain();
        }
    }

    /** {@code BlockCocoa.setBlockBoundsBasedOnState}: the pod grows with its age (meta >> 2), facing getHorizontal. */
    private static void cocoa(int meta, Adder a) {
        int age = (meta & 15) >> 2;
        if (age > 2) {
            a.uncertain();
            return;
        }
        int j = 4 + age * 2;
        int k = 5 + age * 2;
        float f = (float) j / 2.0F;
        double low = (double) ((12.0F - (float) k) / 16.0F);
        switch (meta & 3) { // getHorizontal: south, west, north, east
            case 0:
                a.box((double) ((8.0F - f) / 16.0F), low, (double) ((15.0F - (float) j) / 16.0F),
                        (double) ((8.0F + f) / 16.0F), 0.75, 0.9375);
                return;
            case 1:
                a.box(0.0625, low, (double) ((8.0F - f) / 16.0F), (double) ((1.0F + (float) j) / 16.0F), 0.75,
                        (double) ((8.0F + f) / 16.0F));
                return;
            case 2:
                a.box((double) ((8.0F - f) / 16.0F), low, 0.0625, (double) ((8.0F + f) / 16.0F), 0.75,
                        (double) ((1.0F + (float) j) / 16.0F));
                return;
            default:
                a.box((double) ((15.0F - (float) j) / 16.0F), low, (double) ((8.0F - f) / 16.0F), 0.9375, 0.75,
                        (double) ((8.0F + f) / 16.0F));
        }
    }

    /** Cauldron and hopper walls. */
    private static void walls(Adder a) {
        double f = 0.125;
        a.box(0, 0, 0, f, 1, 1);
        a.box(0, 0, 0, 1, 1, f);
        a.box(1 - f, 0, 0, 1, 1, 1);
        a.box(0, 0, 1 - f, 1, 1, 1);
    }

    /** Offsets local boxes to the block and keeps those intersecting the query. One per {@link BoxList}, reused. */
    static final class Adder {
        int x;
        int y;
        int z;
        double qMinX;
        double qMinY;
        double qMinZ;
        double qMaxX;
        double qMaxY;
        double qMaxZ;
        BoxList out;

        void set(int x, int y, int z, double qMinX, double qMinY, double qMinZ, double qMaxX, double qMaxY,
                 double qMaxZ, BoxList out) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.qMinX = qMinX;
            this.qMinY = qMinY;
            this.qMinZ = qMinZ;
            this.qMaxX = qMaxX;
            this.qMaxY = qMaxY;
            this.qMaxZ = qMaxZ;
            this.out = out;
        }

        void box(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            double ax = x + minX;
            double ay = y + minY;
            double az = z + minZ;
            double bx = x + maxX;
            double by = y + maxY;
            double bz = z + maxZ;
            if (bx > qMinX && ax < qMaxX && by > qMinY && ay < qMaxY && bz > qMinZ && az < qMaxZ) {
                out.add(ax, ay, az, bx, by, bz);
            }
        }

        /** A box already in world coordinates (computed as the client does). */
        void abs(double ax, double ay, double az, double bx, double by, double bz) {
            if (bx > qMinX && ax < qMaxX && by > qMinY && ay < qMaxY && bz > qMinZ && az < qMaxZ) {
                out.add(ax, ay, az, bx, by, bz);
            }
        }

        void uncertain() {
            out.markUncertain();
        }
    }
}
