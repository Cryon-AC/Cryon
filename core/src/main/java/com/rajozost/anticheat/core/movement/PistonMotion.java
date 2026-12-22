package com.rajozost.anticheat.core.movement;

/**
 * The 1.8.9 client's own piston moves around one player: what {@code BlockPistonBase.onBlockEventReceived} does to its
 * world when it handles an {@code S24} (moving blocks, id 36, each with a {@code TileEntityPiston}), the collision box
 * of every moving block at its progress ({@code BlockPistonMoving.getCollisionBoundingBox}), and the pushes each
 * {@code TileEntityPiston.update} gives the player after the player's own move in every client tick
 * ({@code World.updateEntities} ticks entities first, then tile entities, in the order they were added).
 *
 * <p>As a {@link BlockStates} it is the world as the client holds it during the moves: the cells the moves changed,
 * the rest from the world it wraps. Moving blocks collide through {@link #movingBoxes}.
 *
 * <p>The shared bounds of {@code BlockPistonExtension} (the head): its collision box is the head block's current
 * bounds, which are the full cube after any collision query on a head and the facing's plate after a ray trace or
 * shape update of one ({@code BlockPistonExtension.addCollisionBoxesToList} ends with {@code setBlockBounds(0..1)},
 * {@code setBlockBoundsBasedOnState} sets the plate of the head it was called for, whatever its facing). Which one the
 * client holds is not known: {@link #headBounds} says which one is modelled. Moved blocks other than full cubes, piston bases and heads take their box from their own
 * (shared) bounds too: a tick that would need one is {@link #uncertain}.
 *
 * <p>Fixed capacity, no allocation after construction. Not thread-safe.
 */
public final class PistonMotion implements BlockStates {

    /** Moving blocks at once: two moves of the push limit, their heads and bases. */
    private static final int MAX_MOVING = 32;
    /** Cells the moves changed at once. */
    private static final int MAX_CELLS = 64;

    private BlockStates world;

    // TileEntityPiston: position, pistonState, facing, extending, progress, lastProgress.
    private final int[] tx = new int[MAX_MOVING];
    private final int[] ty = new int[MAX_MOVING];
    private final int[] tz = new int[MAX_MOVING];
    private final int[] tState = new int[MAX_MOVING];
    private final int[] tFacing = new int[MAX_MOVING];
    private final boolean[] tExtending = new boolean[MAX_MOVING];
    private final float[] tProgress = new float[MAX_MOVING];
    private final float[] tLast = new float[MAX_MOVING];
    private final boolean[] tAlive = new boolean[MAX_MOVING];
    private int moving;

    private final int[] cx = new int[MAX_CELLS];
    private final int[] cy = new int[MAX_CELLS];
    private final int[] cz = new int[MAX_CELLS];
    private final int[] cs = new int[MAX_CELLS];
    private int cells;
    private int minX;
    private int minY;
    private int minZ;
    private int maxX;
    private int maxY;
    private int maxZ;

    /** {@link #headBounds}: the full cube. */
    public static final int HEAD_FULL = -1;
    /**
     * The head's shared bounds: {@link #HEAD_FULL}, or the plate of a head with this facing (0-5) that the client last
     * ray-traced, which need not be the moving head's own facing.
     */
    public int headBounds = HEAD_FULL;
    /**
     * Set when a move or push could not be modelled exactly (more blocks than the capacity, a moved block whose
     * collision box is its shared bounds); the caller then does not judge. Cleared by {@link #reset} only.
     */
    public boolean uncertain;
    /** Pushes and slime launches that reached the player since {@link #reset}. */
    public int pushes;
    /**
     * Set when a push or a collision with a moving head depended on {@link #headBounds} (another of its values would
     * have answered otherwise). Not copied by {@link #copyFrom}; the caller clears it.
     */
    public boolean headSensitive;

    /** Forgets every move: the client's world is {@code world} again. */
    public void reset(BlockStates world) {
        this.world = world;
        moving = 0;
        cells = 0;
        uncertain = false;
        pushes = 0;
        headBounds = HEAD_FULL;
        headSensitive = false;
    }

    /** The world this overlay wraps (the moves stay). */
    public void wrap(BlockStates world) {
        this.world = world;
    }

    /** Copies another overlay's moves (same wrapped world), so a hypothesis can be branched without allocation. */
    public void copyFrom(PistonMotion o) {
        world = o.world;
        moving = o.moving;
        System.arraycopy(o.tx, 0, tx, 0, moving);
        System.arraycopy(o.ty, 0, ty, 0, moving);
        System.arraycopy(o.tz, 0, tz, 0, moving);
        System.arraycopy(o.tState, 0, tState, 0, moving);
        System.arraycopy(o.tFacing, 0, tFacing, 0, moving);
        System.arraycopy(o.tExtending, 0, tExtending, 0, moving);
        System.arraycopy(o.tProgress, 0, tProgress, 0, moving);
        System.arraycopy(o.tLast, 0, tLast, 0, moving);
        System.arraycopy(o.tAlive, 0, tAlive, 0, moving);
        cells = o.cells;
        System.arraycopy(o.cx, 0, cx, 0, cells);
        System.arraycopy(o.cy, 0, cy, 0, cells);
        System.arraycopy(o.cz, 0, cz, 0, cells);
        System.arraycopy(o.cs, 0, cs, 0, cells);
        minX = o.minX;
        minY = o.minY;
        minZ = o.minZ;
        maxX = o.maxX;
        maxY = o.maxY;
        maxZ = o.maxZ;
        headBounds = o.headBounds;
        uncertain = o.uncertain;
        pushes = o.pushes;
        headSensitive = false;
    }

    /** True if both hold the same moves at the same progress and the same changed cells (in the same order). */
    public boolean sameAs(PistonMotion o) {
        if (cells != o.cells || uncertain != o.uncertain) {
            return false;
        }
        for (int i = 0; i < cells; i++) {
            if (cx[i] != o.cx[i] || cy[i] != o.cy[i] || cz[i] != o.cz[i] || cs[i] != o.cs[i]) {
                return false;
            }
        }
        int j = 0;
        for (int i = 0; i < moving; i++) {
            if (!tAlive[i]) {
                continue;
            }
            while (j < o.moving && !o.tAlive[j]) {
                j++;
            }
            if (j == o.moving || tx[i] != o.tx[j] || ty[i] != o.ty[j] || tz[i] != o.tz[j] || tState[i] != o.tState[j]
                    || tFacing[i] != o.tFacing[j] || tExtending[i] != o.tExtending[j]
                    || tProgress[i] != o.tProgress[j] || tLast[i] != o.tLast[j]) {
                return false;
            }
            j++;
        }
        while (j < o.moving && !o.tAlive[j]) {
            j++;
        }
        return j == o.moving;
    }

    /** True while a moving block is left (its tile entity has not placed the block yet). */
    public boolean active() {
        for (int i = 0; i < moving; i++) {
            if (tAlive[i]) {
                return true;
            }
        }
        return false;
    }

    /**
     * The client handles the move's {@code S24} ({@code BlockPistonBase.onBlockEventReceived} with
     * {@code isRemote}: no power test, the move as the client's world allows it, which is the server's list here).
     */
    public void start(PistonMove m) {
        int ox = PistonMove.offsetX(m.facing);
        int oy = PistonMove.offsetY(m.facing);
        int oz = PistonMove.offsetZ(m.facing);
        if (m.extending) {
            doMove(m, true);
            set(m.x, m.y, m.z, m.baseState() | 8);
            return;
        }
        // A head still moving in front is placed at once (clearPistonTileEntity).
        finishAt(m.x + ox, m.y + oy, m.z + oz);
        set(m.x, m.y, m.z, 36 << 4 | m.facing | (m.sticky ? 8 : 0));
        add(m.x, m.y, m.z, m.baseState(), m.facing, false);
        if (m.sticky) {
            int px = m.x + 2 * ox;
            int py = m.y + 2 * oy;
            int pz = m.z + 2 * oz;
            int t = find(px, py, pz);
            if (t >= 0 && tExtending[t] && tFacing[t] == m.facing) {
                // A block still being pushed there is placed at once and not pulled.
                finish(t);
            } else if (m.blocks() > 0) {
                doMove(m, false);
            } else if (world.legacy()) {
                // 1.7.10's sticky retract without a pulled block sets the head's cell to air itself (1.8 leaves the
                // head until the server's block change).
                set(m.x + ox, m.y + oy, m.z + oz, 0);
                if (state(px, py, pz) != 0) {
                    // A block the server did not pull may be one the 1.7 client pulls (a barrier it sees as glass).
                    uncertain = true;
                }
            }
        } else {
            set(m.x + ox, m.y + oy, m.z + oz, 0);
        }
    }

    /** A moved block's state as the client holds it: as ViaRewind maps it for a 1.7 client. */
    private int client(int state) {
        return world.legacy() ? LegacyBlocks.map(state) : state;
    }

    /** {@code BlockPistonBase.doMove}: the helper's blocks, last first, become moving blocks one cell along. */
    private void doMove(PistonMove m, boolean extending) {
        int ox = PistonMove.offsetX(m.facing);
        int oy = PistonMove.offsetY(m.facing);
        int oz = PistonMove.offsetZ(m.facing);
        if (!extending) {
            set(m.x + ox, m.y + oy, m.z + oz, 0);
        }
        for (int i = m.brokenBlocks() - 1; i >= 0; i--) {
            set(m.brokenX(i), m.brokenY(i), m.brokenZ(i), 0);
        }
        int dx = extending ? ox : -ox;
        int dy = extending ? oy : -oy;
        int dz = extending ? oz : -oz;
        for (int i = m.blocks() - 1; i >= 0; i--) {
            int bx = m.blockX(i);
            int by = m.blockY(i);
            int bz = m.blockZ(i);
            set(bx, by, bz, 0);
            set(bx + dx, by + dy, bz + dz, 36 << 4 | m.facing);
            add(bx + dx, by + dy, bz + dz, client(m.blockState(i)), m.facing, extending);
        }
        if (extending) {
            set(m.x + ox, m.y + oy, m.z + oz, 36 << 4 | m.facing | (m.sticky ? 8 : 0));
            add(m.x + ox, m.y + oy, m.z + oz, m.headState(), m.facing, true);
        }
    }

    /**
     * {@code World.updateEntities} after the player's move: every moving block's {@code TileEntityPiston.update} in
     * the order they were added, each pushing (or, a slime block, launching) the player if its box holds the player's.
     */
    public void tickAfter(PlayerPhysics p) {
        int n = moving;
        for (int i = 0; i < n; i++) {
            if (!tAlive[i]) {
                continue;
            }
            tLast[i] = tProgress[i];
            if (tLast[i] >= 1.0F) {
                push(i, 1.0F, 0.25F, p);
                tAlive[i] = false;
                place(i);
                continue;
            }
            tProgress[i] += 0.5F;
            if (tProgress[i] >= 1.0F) {
                tProgress[i] = 1.0F;
            }
            if (tExtending[i]) {
                push(i, tProgress[i], tProgress[i] - tLast[i] + 0.0625F, p);
            }
        }
    }

    /**
     * The server's own block arrived before the client's tile entities finished ({@code S23} on a moving block:
     * {@code BlockPistonMoving.breakBlock} runs {@code clearPistonTileEntity}): every moving block is placed at once,
     * without a push.
     */
    public void finishAll() {
        for (int i = 0; i < moving; i++) {
            if (tAlive[i]) {
                finish(i);
            }
        }
    }

    private void finishAt(int x, int y, int z) {
        int t = find(x, y, z);
        if (t >= 0) {
            finish(t);
        }
    }

    /** {@code TileEntityPiston.clearPistonTileEntity}. */
    private void finish(int t) {
        if (tLast[t] < 1.0F) {
            tProgress[t] = 1.0F;
            tLast[t] = 1.0F;
            tAlive[t] = false;
            place(t);
        }
    }

    /** The tile entity is removed and the moving block becomes its block (if it still is a moving block). */
    private void place(int t) {
        if (state(tx[t], ty[t], tz[t]) >>> 4 == 36) {
            set(tx[t], ty[t], tz[t], tState[t]);
        }
    }

    /** {@code TileEntityPiston.updatePushedObjects}. */
    private void push(int t, float progress, float amount, PlayerPhysics p) {
        float f = tExtending[t] ? 1.0F - progress : progress - 1.0F;
        double[] b = scratch;
        int box = box(t, f, b);
        if (box == NO_BOX) {
            return;
        }
        if (box == UNKNOWN_BOX) {
            // The box of a block whose shape is its shared bounds: whether it holds the player is not known.
            if (near(t, p)) {
                uncertain = true;
            }
            return;
        }
        double pMinX = p.x - PlayerPhysics.HALF_WIDTH;
        double pMinY = p.y;
        double pMinZ = p.z - PlayerPhysics.HALF_WIDTH;
        double pMaxX = p.x + PlayerPhysics.HALF_WIDTH;
        double pMaxY = p.y + PlayerPhysics.HEIGHT;
        double pMaxZ = p.z + PlayerPhysics.HALF_WIDTH;
        boolean holds = pMaxX > b[0] && pMinX < b[3] && pMaxY > b[1] && pMinY < b[4] && pMaxZ > b[2]
                && pMinZ < b[5];
        if (tState[t] >>> 4 == 34 && !headSensitive
                && headDiffers(t, f, pMinX, pMinY, pMinZ, pMaxX, pMaxY, pMaxZ, true, holds)) {
            headSensitive = true;
        }
        if (!holds) {
            return;
        }
        pushes++;
        int facing = tFacing[t];
        if (tState[t] >>> 4 == 165 && tExtending[t]) {
            // A slime block pushed out launches: the motion along the axis becomes the facing's offset.
            if (facing <= 1) {
                p.motionY = (double) PistonMove.offsetY(facing);
            } else if (facing <= 3) {
                p.motionZ = (double) PistonMove.offsetZ(facing);
            } else {
                p.motionX = (double) PistonMove.offsetX(facing);
            }
            return;
        }
        p.push(this, (double) (amount * (float) PistonMove.offsetX(facing)),
                (double) (amount * (float) PistonMove.offsetY(facing)),
                (double) (amount * (float) PistonMove.offsetZ(facing)));
    }

    /** Within two blocks of the moving block: an unknown box may hold the player. */
    private boolean near(int t, PlayerPhysics p) {
        return Math.abs(p.x - (tx[t] + 0.5D)) < 2.0D && Math.abs(p.y + 0.9D - (ty[t] + 0.5D)) < 2.5D
                && Math.abs(p.z - (tz[t] + 0.5D)) < 2.0D;
    }

    private final double[] scratch = new double[6];
    private static final int NO_BOX = 0;
    private static final int A_BOX = 1;
    private static final int UNKNOWN_BOX = 2;

    /**
     * {@code BlockPistonMoving.getBoundingBox(world, pos, pistonState, f, facing)}: the moved block's own collision box
     * at the moving cell with the side towards the facing pulled back by {@code f}.
     */
    private int box(int t, float f, double[] out) {
        int state = tState[t];
        int id = state >>> 4;
        if (id == 0 || id == 36) {
            return NO_BOX;
        }
        double bMinX = 0.0D;
        double bMinY = 0.0D;
        double bMinZ = 0.0D;
        double bMaxX = 1.0D;
        double bMaxY = 1.0D;
        double bMaxZ = 1.0D;
        if (id == 34) {
            if (headBounds != HEAD_FULL) {
                // BlockPistonExtension.setBlockBoundsBasedOnState: the plate at that facing's side.
                switch (headBounds) {
                    case 0:
                        bMaxY = 0.25D;
                        break;
                    case 1:
                        bMinY = 0.75D;
                        break;
                    case 2:
                        bMaxZ = 0.25D;
                        break;
                    case 3:
                        bMinZ = 0.75D;
                        break;
                    case 4:
                        bMaxX = 0.25D;
                        break;
                    case 5:
                        bMinX = 0.75D;
                        break;
                    default:
                        return UNKNOWN_BOX;
                }
            }
        } else if (id != 29 && id != 33 && !BlockShapes.fullCube(id)) {
            // Piston bases see the moving block at their cell, not an extended piston: the full cube.
            return UNKNOWN_BOX;
        }
        int facing = tFacing[t];
        int ox = PistonMove.offsetX(facing);
        int oy = PistonMove.offsetY(facing);
        int oz = PistonMove.offsetZ(facing);
        double minX = (double) tx[t] + bMinX;
        double minY = (double) ty[t] + bMinY;
        double minZ = (double) tz[t] + bMinZ;
        double maxX = (double) tx[t] + bMaxX;
        double maxY = (double) ty[t] + bMaxY;
        double maxZ = (double) tz[t] + bMaxZ;
        if (ox < 0) {
            minX -= (double) ((float) ox * f);
        } else {
            maxX -= (double) ((float) ox * f);
        }
        if (oy < 0) {
            minY -= (double) ((float) oy * f);
        } else {
            maxY -= (double) ((float) oy * f);
        }
        if (oz < 0) {
            minZ -= (double) ((float) oz * f);
        } else {
            maxZ -= (double) ((float) oz * f);
        }
        if (world.legacy()) {
            // 1.7.10 pulls the pooled box's fields back in place: a plate pulled past its other side stays inverted
            // (min above max), and every intersection test then reads it as it is.
            out[0] = minX;
            out[1] = minY;
            out[2] = minZ;
            out[3] = maxX;
            out[4] = maxY;
            out[5] = maxZ;
            return A_BOX;
        }
        // new AxisAlignedBB(...) orders each pair: a plate pulled back past its other side turns around.
        out[0] = Math.min(minX, maxX);
        out[1] = Math.min(minY, maxY);
        out[2] = Math.min(minZ, maxZ);
        out[3] = Math.max(minX, maxX);
        out[4] = Math.max(minY, maxY);
        out[5] = Math.max(minZ, maxZ);
        return A_BOX;
    }

    @Override
    public boolean movingBoxes(int x, int y, int z, double qMinX, double qMinY, double qMinZ, double qMaxX,
                               double qMaxY, double qMaxZ, BoxList out) {
        int t = find(x, y, z);
        if (t < 0) {
            if (owns(x, y, z)) {
                return true; // a moving block without a tile entity has no box
            }
            return world.movingBoxes(x, y, z, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, out);
        }
        // BlockPistonMoving.getCollisionBoundingBox: the progress of the last update, pulled back while extending.
        float f = tLast[t];
        if (tExtending[t]) {
            f = 1.0F - f;
        }
        double[] b = scratch;
        int box = box(t, f, b);
        if (box == UNKNOWN_BOX) {
            return false;
        }
        boolean hit = box == A_BOX && b[3] > qMinX && b[0] < qMaxX && b[4] > qMinY && b[1] < qMaxY
                && b[5] > qMinZ && b[2] < qMaxZ;
        if (hit) {
            out.add(b[0], b[1], b[2], b[3], b[4], b[5]);
        }
        if (tState[t] >>> 4 == 34 && !headSensitive
                && headDiffers(t, f, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, false, hit)) {
            headSensitive = true;
        }
        return true;
    }

    private final double[] other = new double[6];

    /**
     * True if another of the head's bounds ({@link #headBounds}) would give another answer: for a push whether the box
     * holds the player's ({@code push}), for a collision query whether a box reaches into the query and which one.
     */
    private boolean headDiffers(int t, float f, double minX, double minY, double minZ, double maxX, double maxY,
                                double maxZ, boolean push, boolean hit) {
        int keep = headBounds;
        double[] b = scratch;
        double b0 = b[0];
        double b1 = b[1];
        double b2 = b[2];
        double b3 = b[3];
        double b4 = b[4];
        double b5 = b[5];
        double[] o = other;
        boolean differs = false;
        for (int v = HEAD_FULL; v <= 5 && !differs; v++) {
            if (v == keep) {
                continue;
            }
            headBounds = v;
            box(t, f, o);
            boolean h = maxX > o[0] && minX < o[3] && maxY > o[1] && minY < o[4] && maxZ > o[2] && minZ < o[5];
            if (h != hit) {
                differs = true;
            } else if (!push && h && (o[0] != b0 || o[1] != b1 || o[2] != b2 || o[3] != b3 || o[4] != b4
                    || o[5] != b5)) {
                differs = true;
            }
        }
        headBounds = keep;
        return differs;
    }

    @Override
    public int state(int x, int y, int z) {
        if (cells > 0 && x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ) {
            for (int i = cells - 1; i >= 0; i--) {
                if (cx[i] == x && cy[i] == y && cz[i] == z) {
                    return cs[i];
                }
            }
        }
        return world.state(x, y, z);
    }

    @Override
    public boolean legacy() {
        return world.legacy();
    }

    @Override
    public int protocol() {
        return world.protocol();
    }

    @Override
    public boolean viaJoins() {
        return world.viaJoins();
    }

    @Override
    public int sharedBounds(int id) {
        return world.sharedBounds(id);
    }

    @Override
    public boolean columnLoaded(int x, int z) {
        return world.columnLoaded(x, z);
    }

    @Override
    public boolean ultraWarm() {
        return world.ultraWarm();
    }

    @Override
    public int borderWall(int x, int z) {
        return world.borderWall(x, z);
    }

    /**
     * The client handles a block change ({@code S23}) for a cell: it becomes {@code state}, and a moving block's tile
     * entity there is removed when the block is no longer a moving block ({@code Chunk.setBlockState}). The server
     * sends one for the head of a sticky piston that retracted without pulling: the client's own retract leaves it.
     */
    public void blockChange(int x, int y, int z, int state) {
        if (state >>> 4 != 36) {
            int t = find(x, y, z);
            if (t >= 0) {
                tAlive[t] = false;
            }
        }
        set(x, y, z, state);
    }

    /**
     * The client handles the server's echo of the move ({@code S23} with the moving block it set at each of the move's
     * cells): a cell whose own tile entity is still moving is unchanged; one the tile entity already placed becomes a
     * moving block without a tile entity, which has no box until the server's end of the move arrives.
     */
    public void echo(PistonMove m) {
        if (!m.extending && m.sticky && m.blocks() == 0) {
            // A sticky retract that pulled nothing leaves the head on the client (it runs no neighbour updates);
            // the server's own update removed it there, and its block change comes with the echo.
            blockChange(m.x + PistonMove.offsetX(m.facing), m.y + PistonMove.offsetY(m.facing),
                    m.z + PistonMove.offsetZ(m.facing), 0);
        }
        for (int i = 0; i < m.cells(); i++) {
            int x = m.cellX(i);
            int y = m.cellY(i);
            int z = m.cellZ(i);
            if (find(x, y, z) < 0 && state(x, y, z) >>> 4 != 36) {
                set(x, y, z, m.movingState(i));
            }
        }
    }

    /**
     * The client handles the server's end of the move ({@code S23} with the placed block at each of the move's cells):
     * a tile entity still moving there is removed without its last push ({@code Chunk.setBlockState} on the client),
     * and the cell holds the placed block.
     */
    public void placed(PistonMove m) {
        for (int i = 0; i < m.cells(); i++) {
            blockChange(m.cellX(i), m.cellY(i), m.cellZ(i), client(m.finalState(i)));
        }
    }

    /** True if a move changed this cell. */
    public boolean owns(int x, int y, int z) {
        for (int i = 0; i < cells; i++) {
            if (cx[i] == x && cy[i] == y && cz[i] == z) {
                return true;
            }
        }
        return false;
    }

    private int find(int x, int y, int z) {
        for (int i = moving - 1; i >= 0; i--) {
            if (tAlive[i] && tx[i] == x && ty[i] == y && tz[i] == z) {
                return i;
            }
        }
        return -1;
    }

    private void add(int x, int y, int z, int state, int facing, boolean extending) {
        // World.setTileEntity replaces the one at the cell.
        int old = find(x, y, z);
        if (old >= 0) {
            tAlive[old] = false;
        }
        if (moving == MAX_MOVING) {
            compact();
            if (moving == MAX_MOVING) {
                uncertain = true;
                return;
            }
        }
        int i = moving++;
        tx[i] = x;
        ty[i] = y;
        tz[i] = z;
        tState[i] = state;
        tFacing[i] = facing;
        tExtending[i] = extending;
        tProgress[i] = 0.0F;
        tLast[i] = 0.0F;
        tAlive[i] = true;
    }

    /** Drops the tile entities that placed their block, keeping the order of the others. */
    private void compact() {
        int k = 0;
        for (int i = 0; i < moving; i++) {
            if (!tAlive[i]) {
                continue;
            }
            tx[k] = tx[i];
            ty[k] = ty[i];
            tz[k] = tz[i];
            tState[k] = tState[i];
            tFacing[k] = tFacing[i];
            tExtending[k] = tExtending[i];
            tProgress[k] = tProgress[i];
            tLast[k] = tLast[i];
            tAlive[k] = true;
            k++;
        }
        moving = k;
    }

    private void set(int x, int y, int z, int state) {
        for (int i = 0; i < cells; i++) {
            if (cx[i] == x && cy[i] == y && cz[i] == z) {
                cs[i] = state;
                return;
            }
        }
        if (cells == MAX_CELLS) {
            uncertain = true;
            return;
        }
        if (cells == 0) {
            minX = maxX = x;
            minY = maxY = y;
            minZ = maxZ = z;
        } else {
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
        }
        cx[cells] = x;
        cy[cells] = y;
        cz[cells] = z;
        cs[cells] = state;
        cells++;
    }

    /** Tests: the moving blocks. */
    String describe() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < moving; i++) {
            if (tAlive[i]) {
                b.append(' ').append(tx[i]).append(',').append(ty[i]).append(',').append(tz[i]).append(':')
                        .append(tState[i] >>> 4).append(tExtending[i] ? " ext " : " ret ").append(tProgress[i]);
            }
        }
        return b.toString();
    }
}
