package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * The world with every two-state block ({@link BlockStates#OR_AIR}, {@link BlockStates#OR_STATE}) as its first
 * state or as its other one ({@link #air}); counts the distinct such blocks a search touched (up to 2).
 */
final class DigView implements BlockStates {
    /** Shared-bounds block kinds: chest, trapped chest, anvil. */
    static final int KINDS = 3;
    static final int[] VARIANTS = {BlockShapes.CHEST_VARIANTS, BlockShapes.CHEST_VARIANTS,
            BlockShapes.ANVIL_VARIANTS};
    BlockStates world;
    private BlockTable table;
    /** {@link ClientTick#solids}. */
    BoxList solids;
    /** Blocks read since the tick began ({@link InputRun#MAX_READS}). */
    int reads;
    boolean air;
    /**
     * Such a block is {@link #UNKNOWN} instead, for a rule that plays no state: also where only the shape of a block
     * next to it is asked for (a pane joined to it). A 1.8 chest or anvil has every shape it may have.
     */
    boolean either;
    int touched;
    /** The touched ones that change together ({@link BlockStates#decidedBy}) are one group: how many groups (up to 3). */
    int groups;
    /** The first group as {@link #air} says, the rest the other way round: a mix the search does not play. */
    boolean split;
    private long firstGroup;
    private long secondGroup;
    /**
     * The bounds the client's chests, trapped chests and anvils have ({@link BlockStates#sharedBounds}): kept from
     * tick to tick, as the client keeps them until it ray-traces another one.
     */
    final int[] bounds = {OWN_BOUNDS, OWN_BOUNDS, OWN_BOUNDS};
    /** Bit per kind whose shape an input asked for this tick. */
    int shared;

    /** Which state every two-state block has now: another number, other blocks. */
    int mix() {
        return (air ? 1 : 0) | (split ? 2 : 0);
    }

    /** The world the next reads are for. */
    void enter(BlockStates world) {
        this.world = world;
        table = world.table();
    }

    @Override
    public BlockTable table() {
        return table;
    }

    @Override
    public int sharedBounds(int id) {
        int g = id == 54 ? 0 : id == 146 ? 1 : id == 145 ? 2 : -1;
        if (g < 0) {
            return OWN_BOUNDS;
        }
        if (either) {
            return Protocols.newerThan18(protocol()) ? OWN_BOUNDS : ANY_BOUNDS;
        }
        shared |= 1 << g;
        return bounds[g];
    }

    int pack() {
        return (bounds[0] + 1) | (bounds[1] + 1) << 4 | (bounds[2] + 1) << 8;
    }

    void unpack(int p) {
        bounds[0] = (p & 15) - 1;
        bounds[1] = (p >>> 4 & 15) - 1;
        bounds[2] = (p >>> 8 & 15) - 1;
    }
    private int firstX;
    private int firstY;
    private int firstZ;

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
    public boolean columnLoaded(int x, int z) {
        long group = world.columnDecidedBy(x, z);
        return group == 0L || either ? world.columnLoaded(x, z) : !second(x, Integer.MIN_VALUE, z, group);
    }

    @Override
    public long columnDecidedBy(int x, int z) {
        return world.columnDecidedBy(x, z);
    }

    @Override
    public boolean ultraWarm() {
        return world.ultraWarm();
    }

    @Override
    public BoxList solids() {
        return solids;
    }

    @Override
    public int borderWall(int x, int z) {
        return world.borderWall(x, z);
    }

    @Override
    public boolean movingBoxes(int x, int y, int z, double qMinX, double qMinY, double qMinZ, double qMaxX,
                               double qMaxY, double qMaxZ, BoxList out) {
        return world.movingBoxes(x, y, z, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, out);
    }

    @Override
    public int state(int x, int y, int z) {
        reads++;
        int s = world.state(x, y, z);
        if (!BlockStates.twoStates(s)) {
            return s;
        }
        if (either) {
            return UNKNOWN;
        }
        return second(x, y, z, world.decidedBy(x, y, z)) ? BlockStates.second(s) : BlockStates.first(s);
    }

    /** Whether a two-state block, changed by {@code group}, is its second state now. */
    private boolean second(int x, int y, int z, long group) {
        if (touched == 0) {
            firstX = x;
            firstY = y;
            firstZ = z;
            touched = 1;
        } else if (touched == 1 && (x != firstX || y != firstY || z != firstZ)) {
            touched = 2;
        }
        if (groups == 0) {
            firstGroup = group;
            groups = 1;
        } else if (groups == 1 && group != firstGroup) {
            secondGroup = group;
            groups = 2;
        } else if (groups == 2 && group != firstGroup && group != secondGroup) {
            groups = 3;
        }
        return air != (split && group != firstGroup);
    }

    @Override
    public BlockStates there() {
        return there;
    }

    private final BlockStates there = new BlockStates() {
        @Override
        public int state(int x, int y, int z) {
            int s = world.state(x, y, z);
            return BlockStates.twoStates(s) ? BlockStates.first(s) : s;
        }

        @Override
        public BlockTable table() {
            return table;
        }

        @Override
        public boolean legacy() {
            return DigView.this.legacy();
        }

        @Override
        public int protocol() {
            return DigView.this.protocol();
        }

        @Override
        public boolean viaJoins() {
            return DigView.this.viaJoins();
        }

        @Override
        public int sharedBounds(int id) {
            return DigView.this.sharedBounds(id);
        }

        @Override
        public boolean columnLoaded(int x, int z) {
            return world.columnLoaded(x, z);
        }

        @Override
        public boolean ultraWarm() {
            return DigView.this.ultraWarm();
        }

        @Override
        public BoxList solids() {
            return solids;
        }

        @Override
        public int borderWall(int x, int z) {
            return DigView.this.borderWall(x, z);
        }

        @Override
        public boolean movingBoxes(int x, int y, int z, double qMinX, double qMinY, double qMinZ, double qMaxX,
                                   double qMaxY, double qMaxZ, BoxList out) {
            return DigView.this.movingBoxes(x, y, z, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, out);
        }
    };
}
