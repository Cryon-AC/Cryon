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

    public PistonMove(int x, int y, int z, int facing, boolean extending, boolean sticky, int[] moved) {
        if (facing < 0 || facing > 5) {
            throw new IllegalArgumentException("facing " + facing);
        }
        if (moved.length % 4 != 0 || moved.length / 4 > MAX_BLOCKS) {
            throw new IllegalArgumentException("moved blocks " + moved.length / 4.0D);
        }
        this.x = x;
        this.y = y;
        this.z = z;
        this.facing = facing;
        this.extending = extending;
        this.sticky = sticky;
        this.moved = moved.clone();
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
