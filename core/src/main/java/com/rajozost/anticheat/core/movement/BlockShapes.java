package com.rajozost.anticheat.core.movement;

/**
 * 1.8.9 collision boxes of every block ({@code Block.addCollisionBoxesToList}, with the neighbour-dependent shapes of
 * stairs, fences, walls, panes, doors and chests), written from the 1.8.9 client's block classes. Shapes it cannot
 * know exactly (moving pistons, piston heads, cocoa, an unknown id) mark the list uncertain instead of guessing.
 */
public final class BlockShapes {

    private static final byte NONE = 0;
    private static final byte FULL = 1;
    private static final byte SPECIAL = 2;
    private static final byte UNSURE = 3;

    private static final byte[] KIND = new byte[256];
    /** Opaque full cubes ({@code Material.isOpaque() && isFullCube()}, not gourds): fences, walls and panes join them. */
    private static final boolean[] OPAQUE_CUBE = new boolean[256];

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
        int[] special = {26, 29, 33, 44, 53, 54, 64, 65, 67, 71, 78, 81, 85, 88, 92, 93, 94, 96, 101, 102, 107, 108,
            109, 111, 113, 114, 116, 117, 118, 120, 122, 126, 128, 130, 134, 135, 136, 139, 140, 144, 145, 146, 149,
            150, 151, 154, 156, 160, 163, 164, 167, 171, 178, 180, 182, 183, 184, 185, 186, 187, 188, 189, 190, 191,
            192, 193, 194, 195, 196, 197};
        for (int id : special) {
            KIND[id] = SPECIAL;
        }
        // Opaque full cubes. Left out: glass, leaves, ice, glowstone, sea lantern, beacon, TNT (translucent
        // materials), pumpkins and melons (gourd), slime, spawner (not opaque cubes).
        int[] opaque = {1, 2, 3, 4, 5, 7, 12, 13, 14, 15, 16, 17, 19, 21, 22, 23, 24, 25, 35, 41, 42, 43, 45, 47, 48,
            49, 56, 57, 58, 60, 61, 62, 73, 74, 80, 82, 84, 87, 97, 98, 99, 100, 110, 112, 121, 123, 124, 125, 129,
            133, 137, 152, 153, 155, 158, 159, 162, 168, 170, 172, 173, 179, 181};
        for (int id : opaque) {
            OPAQUE_CUBE[id] = true;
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
     * {@code Block.isNormalCube}: an opaque full cube that gives no redstone power. Unknown ids count as one, so a
     * caller that skips on a normal cube also skips on them.
     */
    public static boolean normalCube(int id) {
        if (id < 0 || id >= 256) {
            return true;
        }
        return KIND[id] == UNSURE || (OPAQUE_CUBE[id] && id != 152);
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
            out.markUncertain();
            return;
        }
        Adder a = ADDER.get();
        a.set(x, y, z, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, out);
        switch (KIND[id]) {
            case NONE:
                return;
            case FULL:
                a.box(0, 0, 0, 1, 1, 1);
                return;
            case UNSURE:
                out.markUncertain();
                return;
            default:
                special(w, x, y, z, id, meta, a);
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
                stairs(w, x, y, z, meta, a);
                return;
            case 85: case 113: case 188: case 189: case 190: case 191: case 192:
                fence(w, x, y, z, id, a);
                return;
            case 107: case 183: case 184: case 185: case 186: case 187: // fence gates
                if ((meta & 4) == 0) {
                    int facing = meta & 3; // 0 south, 1 west, 2 north, 3 east
                    if (facing == 0 || facing == 2) {
                        a.box(0, 0, 0.375, 1, 1.5, 0.625);
                    } else {
                        a.box(0.375, 0, 0, 0.625, 1.5, 1);
                    }
                }
                return;
            case 139:
                wall(w, x, y, z, a);
                return;
            case 101: case 102: case 160:
                pane(w, x, y, z, a);
                return;
            case 64: case 71: case 193: case 194: case 195: case 196: case 197:
                door(w, x, y, z, meta, a);
                return;
            case 96: case 167:
                trapdoor(meta, a);
                return;
            case 65:
                ladder(meta, a);
                return;
            case 78: { // snow layer: (layers - 1) / 8 high, so one layer is a box of height 0
                int layers = (meta & 7) + 1;
                a.box(0, 0, 0, 1, (layers - 1) * (double) 0.125F, 1);
                return;
            }
            case 171:
                a.box(0, 0, 0, 1, (double) 0.0625F, 1);
                return;
            case 81:
                a.box(0.0625, 0, 0.0625, 0.9375, 0.9375, 0.9375);
                return;
            case 88:
                a.box(0, 0, 0, 1, 0.875, 1);
                return;
            case 92: { // cake
                double f1 = (double) ((float) (1 + meta * 2) / 16.0F);
                a.box(f1, 0, 0.0625, 0.9375, 0.5, 0.9375);
                return;
            }
            case 111:
                a.box(0, 0, 0, 1, (double) 0.015625F, 1);
                return;
            case 26:
                a.box(0, 0, 0, 1, 0.5625, 1);
                return;
            case 54: case 146:
                chest(w, x, y, z, id, a);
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
                int f = meta & 3;
                if (f == 1 || f == 3) {
                    a.box(0, 0, 0.125, 1, 1, 0.875);
                } else {
                    a.box(0.125, 0, 0, 0.875, 1, 1);
                }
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
            default:
                a.uncertain();
        }
    }

    // ---- stairs (BlockStairs.setBaseCollisionBounds, func_176306_h, func_176304_i) -------------------------------

    private static final int EAST = 0;
    private static final int WEST = 1;
    private static final int SOUTH = 2;
    private static final int NORTH = 3;

    private static boolean isStairs(int id) {
        switch (id) {
            case 53: case 67: case 108: case 109: case 114: case 128: case 134: case 135: case 136: case 156:
            case 163: case 164: case 180:
                return true;
            default:
                return false;
        }
    }

    private static void stairs(BlockStates w, int x, int y, int z, int meta, Adder a) {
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
            return;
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

    /** {@code BlockPane.canPaneConnectToBlock}: an opaque full cube, glass, stained glass, or any pane or bars. */
    private static boolean paneJoins(int state, Adder a) {
        if (state == BlockStates.UNKNOWN) {
            a.uncertain();
            return false;
        }
        int id = state >>> 4;
        return (id < 256 && OPAQUE_CUBE[id]) || id == 20 || id == 95 || id == 101 || id == 102 || id == 160;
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
        int facing = lower & 3; // 0 east, 1 south, 2 west, 3 north (getHorizontal(meta & 3).rotateYCCW())
        boolean open = (lower & 4) != 0;
        boolean right = (upper & 1) != 0;
        double f = 0.1875;
        if (facing == 0) {
            if (!open) {
                a.box(0, 0, 0, f, 1, 1);
            } else if (!right) {
                a.box(0, 0, 0, 1, 1, f);
            } else {
                a.box(0, 0, 1 - f, 1, 1, 1);
            }
        } else if (facing == 1) {
            if (!open) {
                a.box(0, 0, 0, 1, 1, f);
            } else if (!right) {
                a.box(1 - f, 0, 0, 1, 1, 1);
            } else {
                a.box(0, 0, 0, f, 1, 1);
            }
        } else if (facing == 2) {
            if (!open) {
                a.box(1 - f, 0, 0, 1, 1, 1);
            } else if (!right) {
                a.box(0, 0, 1 - f, 1, 1, 1);
            } else {
                a.box(0, 0, 0, 1, 1, f);
            }
        } else {
            if (!open) {
                a.box(0, 0, 1 - f, 1, 1, 1);
            } else if (!right) {
                a.box(0, 0, 0, f, 1, 1);
            } else {
                a.box(1 - f, 0, 0, 1, 1, 1);
            }
        }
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

    private static void ladder(int meta, Adder a) {
        double f = 0.125;
        switch (meta) {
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

    private static void chest(BlockStates w, int x, int y, int z, int id, Adder a) {
        double minX = 0.0625;
        double minZ = 0.0625;
        double maxX = 0.9375;
        double maxZ = 0.9375;
        if (sameId(w.state(x, y, z - 1), id, a)) {
            minZ = 0;
        } else if (sameId(w.state(x, y, z + 1), id, a)) {
            maxZ = 1;
        } else if (sameId(w.state(x - 1, y, z), id, a)) {
            minX = 0;
        } else if (sameId(w.state(x + 1, y, z), id, a)) {
            maxX = 1;
        }
        a.box(minX, 0, minZ, maxX, 0.875, maxZ);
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

    /** Cauldron and hopper walls. */
    private static void walls(Adder a) {
        double f = 0.125;
        a.box(0, 0, 0, f, 1, 1);
        a.box(0, 0, 0, 1, 1, f);
        a.box(1 - f, 0, 0, 1, 1, 1);
        a.box(0, 0, 1 - f, 1, 1, 1);
    }

    /** Offsets local boxes to the block and keeps those intersecting the query. One per thread, reused. */
    private static final ThreadLocal<Adder> ADDER = ThreadLocal.withInitial(Adder::new);

    private static final class Adder {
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

        void uncertain() {
            out.markUncertain();
        }
    }
}
