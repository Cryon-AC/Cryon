package com.rajozost.anticheat.core.movement;

/**
 * One piston move as the client is told it ({@code S24} for block 29 or 33: extend or retract, the facing) with the
 * blocks it moves, in the order the server's {@code BlockPistonStructureHelper} listed them (the client lists the same
 * blocks from the same world: {@code BlockPistonBase.doMove} on its side). Immutable; made once per {@code S24}.
 */
public final class PistonMove {

    /** Most blocks one move can push (the 1.8 push limit) plus the pulled block of a sticky retract. */
    public static final int MAX_BLOCKS = 13;

    public final int x;
    public final int y;
    public final int z;
    /** {@code EnumFacing} index: 0 down, 1 up, 2 north, 3 south, 4 west, 5 east. */
    public final int facing;
    public final boolean extending;
    public final boolean sticky;
    /** {@code x, y, z, state} of every moved block before the move ({@code id << 4 | meta}), helper order. */
    private final int[] moved;
    /** {@code x, y, z} of every block the move breaks (pushed into a plant, a torch, ...), helper order. */
    private final int[] broken;

    public PistonMove(int x, int y, int z, int facing, boolean extending, boolean sticky, int[] moved) {
        this(x, y, z, facing, extending, sticky, moved, new int[0]);
    }

    public PistonMove(int x, int y, int z, int facing, boolean extending, boolean sticky, int[] moved, int[] broken) {
        if (facing < 0 || facing > 5) {
            throw new IllegalArgumentException("facing " + facing);
        }
        if (moved.length % 4 != 0 || moved.length / 4 > MAX_BLOCKS) {
            throw new IllegalArgumentException("moved blocks " + moved.length / 4.0D);
        }
        if (broken.length % 3 != 0 || broken.length / 3 > MAX_BLOCKS) {
            throw new IllegalArgumentException("broken blocks " + broken.length / 3.0D);
        }
        this.x = x;
        this.y = y;
        this.z = z;
        this.facing = facing;
        this.extending = extending;
        this.sticky = sticky;
        this.moved = moved.clone();
        this.broken = broken.clone();
        this.legacyExact = legacyExact();
    }

    /**
     * True if a 1.7.10 client (ViaRewind) moves the same blocks itself ({@code BlockPistonBase.tryExtend} and the
     * sticky pull of {@code onBlockEventReceived} in its own world): an extend of a straight row in front of the head
     * that breaks at most the one block past its end, a retract that pulls nothing or the one block two in front, and
     * no block 1.7 shows as another (ids 165-197: the slime block, which pulls its neighbours on 1.8 and is stained
     * glass on 1.7, and the 1.8 blocks ViaRewind replaces).
     */
    public final boolean legacyExact;

    private boolean legacyExact() {
        int n = blocks();
        int ox = offsetX(facing);
        int oy = offsetY(facing);
        int oz = offsetZ(facing);
        for (int i = 0; i < n; i++) {
            int id = blockState(i) >>> 4;
            if (id >= 165 && id <= 197) {
                return false;
            }
        }
        if (!extending) {
            if (brokenBlocks() > 0) {
                return false;
            }
            return n == 0 || sticky && n == 1 && blockX(0) == x + 2 * ox && blockY(0) == y + 2 * oy
                    && blockZ(0) == z + 2 * oz;
        }
        long seen = 0L;
        for (int i = 0; i < n; i++) {
            int dx = blockX(i) - x;
            int dy = blockY(i) - y;
            int dz = blockZ(i) - z;
            int k = dx * ox + dy * oy + dz * oz;
            if (k < 1 || k > n || dx != k * ox || dy != k * oy || dz != k * oz || (seen & 1L << k) != 0) {
                return false;
            }
            seen |= 1L << k;
        }
        if (brokenBlocks() > 1) {
            return false;
        }
        return brokenBlocks() == 0 || brokenX(0) == x + (n + 1) * ox && brokenY(0) == y + (n + 1) * oy
                && brokenZ(0) == z + (n + 1) * oz;
    }

    public int brokenBlocks() {
        return broken.length / 3;
    }

    public int brokenX(int i) {
        return broken[i * 3];
    }

    public int brokenY(int i) {
        return broken[i * 3 + 1];
    }

    public int brokenZ(int i) {
        return broken[i * 3 + 2];
    }

    /**
     * Cells that hold a moving block while the move runs, each with its own {@code TileEntityPiston}: every moved
     * block's destination, then the head's cell (extend) or the base (retract). The server's block changes for these
     * cells are its echo of the move (a moving block) and its end (the placed block).
     */
    public int cells() {
        return blocks() + 1;
    }

    public int cellX(int i) {
        return i < blocks() ? blockX(i) + (extending ? 1 : -1) * offsetX(facing) : extending ? x + offsetX(facing) : x;
    }

    public int cellY(int i) {
        return i < blocks() ? blockY(i) + (extending ? 1 : -1) * offsetY(facing) : extending ? y + offsetY(facing) : y;
    }

    public int cellZ(int i) {
        return i < blocks() ? blockZ(i) + (extending ? 1 : -1) * offsetZ(facing) : extending ? z + offsetZ(facing) : z;
    }

    /** The moving block the server sets at cell {@code i} ({@code BlockPistonMoving}: facing, 8 sticky for its own). */
    public int movingState(int i) {
        return 36 << 4 | facing | (i == blocks() && sticky ? 8 : 0);
    }

    /** The block cell {@code i} holds once the move has ended. */
    public int finalState(int i) {
        return i < blocks() ? blockState(i) : extending ? headState() : baseState();
    }

    /** The index of the cell at {@code x, y, z} ({@link #cells}), -1 if none. */
    public int cellAt(int x, int y, int z) {
        for (int i = cells() - 1; i >= 0; i--) {
            if (cellX(i) == x && cellY(i) == y && cellZ(i) == z) {
                return i;
            }
        }
        return -1;
    }

    public int blocks() {
        return moved.length / 4;
    }

    public int blockX(int i) {
        return moved[i * 4];
    }

    public int blockY(int i) {
        return moved[i * 4 + 1];
    }

    public int blockZ(int i) {
        return moved[i * 4 + 2];
    }

    public int blockState(int i) {
        return moved[i * 4 + 3];
    }

    /** The piston base's own state ({@code id << 4 | facing}, not extended). */
    public int baseState() {
        return (sticky ? 29 : 33) << 4 | facing;
    }

    /** The head's state as the extend places it ({@code BlockPistonExtension}: facing, 8 for sticky). */
    public int headState() {
        return 34 << 4 | facing | (sticky ? 8 : 0);
    }

    public static int offsetX(int facing) {
        return facing == 4 ? -1 : facing == 5 ? 1 : 0;
    }

    public static int offsetY(int facing) {
        return facing == 0 ? -1 : facing == 1 ? 1 : 0;
    }

    public static int offsetZ(int facing) {
        return facing == 2 ? -1 : facing == 3 ? 1 : 0;
    }
}
