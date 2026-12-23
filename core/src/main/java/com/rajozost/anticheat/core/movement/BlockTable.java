package com.rajozost.anticheat.core.movement;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * The blocks of a modern server (1.20.5+) as movement and sight know them. The server has some 30,000 block states, but
 * only some 1,500 differ in anything the checks read, so its engine asks each one once at startup and gives equal ones
 * the same state here: {@link #FIRST} and up, above the {@code id << 4 | data} of 1.8, so {@link BlockStates} carries
 * either. Immutable once built; the arrays that are returned are not to be written.
 */
public final class BlockTable {

    /** The first state of a table; below it a state is 1.8's {@code id << 4 | data}. */
    public static final int FIRST = 1 << 12;
    /** States a table can hold: {@link BlockStates#either} has 13 bits for the second one. */
    public static final int MAX = 1 << 12;

    /** The shape or the effect depends on more than the state (a block entity, the position, the player): not known. */
    public static final int UNSURE = 1;
    /** The crosshair stops at it whatever way it comes: the outline is the whole cell. */
    public static final int OUTLINE_CUBE = 1 << 1;
    /** A ladder, vine or scaffolding ({@code BlockTags.CLIMBABLE}). */
    public static final int CLIMBABLE = 1 << 2;
    /** An open trapdoor: a ladder below it that faces the same way ({@link #facing}) makes it one. */
    public static final int TRAPDOOR_OPEN = 1 << 3;
    /** A ladder ({@code LadderBlock}), with a {@link #facing}. */
    public static final int LADDER = 1 << 4;
    /** {@code makeStuckInBlock}: the move inside is multiplied and the motion ends. */
    public static final int COBWEB = 1 << 5;
    public static final int BERRY_BUSH = 1 << 6;
    /** A fall onto it bounces. */
    public static final int SLIME = 1 << 7;
    public static final int BED = 1 << 8;
    /** Its sides slow a fall ({@code HoneyBlock.maybeDoSlideMovement}). */
    public static final int HONEY = 1 << 9;
    /** A bubble column that lifts, or that drags down. */
    public static final int BUBBLES_UP = 1 << 10;
    public static final int BUBBLES_DOWN = 1 << 11;
    /** A fence, wall or fence gate: the block a player stands on is it, not the one above ({@code getOnPos}). */
    public static final int TALL = 1 << 12;
    /** {@code isSuffocating}: a player inside is pushed out ({@code moveTowardsClosestSpace}). */
    public static final int SUFFOCATES = 1 << 13;
    /** The client changes its shape itself when it is clicked (doors, gates, trapdoors, cake, TNT). */
    public static final int USABLE = 1 << 14;
    /** A block may be placed into it (tall grass, snow, water): the click's own cell then changes. */
    public static final int REPLACEABLE = 1 << 15;
    /** The outline lies up to a quarter of a block off, by the position ({@code getOffset}: flowers, tall grass). */
    public static final int OFFSET = 1 << 16;
    /**
     * Its shape follows the blocks beside it, on the client too (fences, panes, walls, stairs, doors, chests, vines). A
     * block that only falls when the one that holds it is gone (a ladder, a carpet) does not count: the client leaves
     * it there until the server says so ({@code Block.updateOrDestroy}).
     */
    public static final int JOINS = 1 << 17;
    private static final int FACING = 18;
    /** {@code blocksMotion}: a flow does not run over it and down. */
    public static final int MOTION = 1 << 21;
    /**
     * {@code isFaceSturdy} of its side to the north, and one bit on each for the east, south and west: a falling liquid
     * beside it pulls down ({@code FlowingFluid.isSolidFace}: never ice).
     */
    public static final int STURDY = 1 << 22;
    /** A whole cube that does nothing to a player but hold them, or nothing at all: found by {@link Builder#add}. */
    public static final int PLAIN = 1 << 26;
    public static final int OPEN = 1 << 27;
    /** A liquid's own block (or a bubble column), not a block that holds one: found by {@link Builder#add}. */
    public static final int LIQUID = 1 << 28;
    /**
     * An extended piston. The arm of its {@link #PISTON_HEAD}, if that is there, reaches a quarter into its cell: the only
     * shape that leaves its own cell sideways, so it is not in the head's boxes ({@code BlockShapes.table}).
     */
    public static final int PISTON = 1 << 29;
    public static final int PISTON_HEAD = 1 << 30;
    /**
     * A click may name another side than the one it meets ({@code getInteractionShape}: a hopper, a cauldron), or the
     * outline is the whole cell while the player holds the block's own item (light, scaffolding: {@link #heldCube}).
     */
    public static final int LOOSE_SIDE = 1 << 31;
    private static final int EFFECTS = CLIMBABLE | TRAPDOOR_OPEN | COBWEB | BERRY_BUSH | SLIME | BED | HONEY
            | BUBBLES_UP | BUBBLES_DOWN | UNSURE;

    /** {@link #fluid}: none; otherwise the amount 1-8 with {@link #FALLING} and {@link #LAVA}. */
    public static final int DRY = 0;
    public static final int AMOUNT = 0xF;
    public static final int FALLING = 1 << 4;
    public static final int LAVA = 1 << 5;

    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};

    private final int size;
    private final double[][] boxes;
    private final double[][] outlines;
    private final float[] friction;
    private final float[] speed;
    private final float[] jump;
    private final byte[] fluid;
    private final int[] traits;

    private BlockTable(Builder b) {
        size = b.size;
        boxes = Arrays.copyOf(b.boxes, size);
        outlines = Arrays.copyOf(b.outlines, size);
        friction = Arrays.copyOf(b.friction, size);
        speed = Arrays.copyOf(b.speed, size);
        jump = Arrays.copyOf(b.jump, size);
        fluid = Arrays.copyOf(b.fluid, size);
        traits = Arrays.copyOf(b.traits, size);
    }

    /** True if {@code state} is a table's: one state, known, not 1.8's. */
    public static boolean holds(int state) {
        return state >= FIRST && state < FIRST + MAX;
    }

    public int size() {
        return size;
    }

    /** The collision boxes in the cell, six numbers each: {@code minX, minY, minZ, maxX, maxY, maxZ}. */
    public double[] boxes(int state) {
        return boxes[state - FIRST];
    }

    /** What the crosshair stops at ({@code getShape}), as {@link #boxes}. */
    public double[] outline(int state) {
        return outlines[state - FIRST];
    }

    /** {@code Block.getFriction}: 0.6 but on ice and slime. */
    public float friction(int state) {
        return friction[state - FIRST];
    }

    /** {@code Block.getSpeedFactor}: 0.4 on soul sand and honey. */
    public float speed(int state) {
        return speed[state - FIRST];
    }

    /** {@code Block.getJumpFactor}: 0.5 on honey. */
    public float jump(int state) {
        return jump[state - FIRST];
    }

    /** The liquid in the cell, also in a waterlogged block: {@link #DRY}, or its amount with flags. */
    public int fluid(int state) {
        return fluid[state - FIRST];
    }

    /** All of the flags above. */
    public int traits(int state) {
        return traits[state - FIRST];
    }

    public boolean is(int state, int trait) {
        return (traits[state - FIRST] & trait) != 0;
    }

    /** The way a {@link #LADDER}, {@link #TRAPDOOR_OPEN} or {@link #PISTON} faces: 0 down, 1 up, 2 north, 3 south, 4 west, 5 east. */
    public int facing(int state) {
        return traits[state - FIRST] >>> FACING & 7;
    }

    /** True if the crosshair stops at the whole cell while the player holds the block's own item. */
    public boolean heldCube(int state) {
        return is(state, LOOSE_SIDE) && (is(state, CLIMBABLE) || outline(state).length == 0);
    }

    /** True if the collision box is the whole cell. */
    public boolean fullCube(int state) {
        return boxes[state - FIRST] == CUBE;
    }

    /** Asked once at startup; not for a tick. */
    public static final class Builder {

        private final Map<Key, Integer> seen = new HashMap<>();
        private int size;
        private final double[][] boxes = new double[MAX][];
        private final double[][] outlines = new double[MAX][];
        private final float[] friction = new float[MAX];
        private final float[] speed = new float[MAX];
        private final float[] jump = new float[MAX];
        private final byte[] fluid = new byte[MAX];
        private final int[] traits = new int[MAX];

        /** The flags for the way it faces ({@link BlockTable#facing}). */
        public static int facing(int direction) {
            return direction << FACING;
        }

        /**
         * The table's state for a block with these properties: that of an equal one, else a new one, or
         * {@link BlockStates#UNKNOWN} if the table is full; 0 for air and whatever else a player passes through and
         * looks through. The shape of an {@link #UNSURE} block is left out.
         */
        public int add(double[] boxes, double[] outline, float friction, float speed, float jump, int fluid,
                       int traits) {
            boolean unsure = (traits & UNSURE) != 0;
            double[] b = unsure ? new double[0] : Arrays.equals(boxes, CUBE) ? CUBE : boxes.clone();
            double[] o = unsure ? b : Arrays.equals(outline, CUBE) ? CUBE : Arrays.equals(outline, b) ? b
                    : outline.clone();
            int t = o == CUBE && !unsure ? traits | OUTLINE_CUBE : traits;
            if (fluid != DRY) {
                t |= o.length == 0 && !unsure ? LIQUID : 0;
            } else if ((t & EFFECTS) == 0 && friction == 0.6F && speed == 1.0F && jump == 1.0F) {
                t |= b == CUBE ? PLAIN : b.length == 0 ? OPEN : 0;
            }
            if (b.length == 0 && o.length == 0 && fluid == DRY && (t & ~(REPLACEABLE | OPEN)) == 0) {
                return 0;
            }
            Key key = new Key(b, o, friction, speed, jump, fluid, t);
            Integer known = seen.get(key);
            if (known != null) {
                return known;
            }
            if (size == MAX) {
                return BlockStates.UNKNOWN;
            }
            int i = size++;
            this.boxes[i] = b;
            this.outlines[i] = o;
            this.friction[i] = friction;
            this.speed[i] = speed;
            this.jump[i] = jump;
            this.fluid[i] = (byte) fluid;
            this.traits[i] = t;
            seen.put(key, FIRST + i);
            return FIRST + i;
        }

        public BlockTable build() {
            return new BlockTable(this);
        }
    }

    private static final class Key {

        private final double[] boxes;
        private final double[] outline;
        private final int[] rest;
        private final int hash;

        Key(double[] boxes, double[] outline, float friction, float speed, float jump, int fluid, int traits) {
            this.boxes = boxes;
            this.outline = outline;
            rest = new int[] {Float.floatToIntBits(friction), Float.floatToIntBits(speed), Float.floatToIntBits(jump),
                fluid, traits};
            hash = (Arrays.hashCode(boxes) * 31 + Arrays.hashCode(outline)) * 31 + Arrays.hashCode(rest);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key && Arrays.equals(boxes, ((Key) other).boxes)
                    && Arrays.equals(outline, ((Key) other).outline) && Arrays.equals(rest, ((Key) other).rest);
        }
    }
}
