package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * The blocks a 1.9+ client (ViaVersion) moves against, as far as {@link PlayerPhysics} plays them for its release:
 * only blocks whose box and effect on movement {@link PlayerPhysics} and {@link BlockShapes} know for that release are
 * passed on, every other block is {@link #UNKNOWN}, so a tick that touches it is uncertain and not judged
 * (PredictionA). Passed on: air, full cubes, blocks without a box, slabs, carpet, ice and packed ice, slime, barrier,
 * ladders, vines, snow layers, soul sand, fences, walls, panes and iron bars, stairs, chests, ender chests, doors,
 * trapdoors and farmland, liquids and cobwebs ({@link #liquids(int)}: not for 1.13). 1.13+ shapes that ViaVersion
 * computes from the neighbours are judged by {@link BlockShapes} only where they are known ({@link #VIA_JOINS}). Moving
 * pistons are unknown too.
 *
 * <p>One per player, reused: {@link #of} only swaps the world it reads. Allocation-free.
 */
public final class ModernBlocks implements PredictionWorld {

    /**
     * Snow layer. One layer has no box from 1.13 (an empty shape; before, a box of height 0), unless ViaVersion's
     * low-snow fix shows it as two layers: not known here, so one layer is {@link #UNKNOWN} for 1.13+.
     */
    static final int SNOW = 78;

    /** Ids passed on for every 1.9+ release. */
    private static final boolean[] KEPT = new boolean[256];
    /** Liquids and cobweb: passed on where {@link #liquids(int)}. */
    private static final boolean[] LIQUID = new boolean[256];

    static {
        for (int id = 0; id < 256; id++) {
            KEPT[id] = BlockShapes.passable(id) || BlockShapes.fullCube(id);
        }
        for (int id : new int[] {8, 9, 10, 11, 30}) {
            LIQUID[id] = true;
            KEPT[id] = false;
        }
        int[] out = {
            51, // fire (1.9+: no box either, but its effects are not modelled)
            119, // end portal
        };
        for (int id : out) {
            KEPT[id] = false;
        }
        // Slabs, carpet; ladders (3/16 deep from 1.9, BlockShapes) and vines, climbed by the release's rules
        // (PlayerPhysics); snow layers ((layers - 1) / 8 high in every release; one layer: see SNOW); soul sand (7/8
        // high; x0.4 per block touched up to 1.14, the speed factor of one block from 1.15, PlayerPhysics).
        for (int id : new int[] {44, 126, 182, 171, 65, 106, SNOW, 88}) {
            KEPT[id] = true;
        }
        // Fences, walls, panes and iron bars, joined by the release's rules (BlockShapes.modernJoin): 1.13+ only where
        // ViaVersion's joins are known (VIA_JOINS).
        for (int id : new int[] {85, 113, 188, 189, 190, 191, 192, 139, 101, 102, 160}) {
            KEPT[id] = true;
        }
        // Stairs, chests, trapped and ender chests, doors, trapdoors, farmland: shaped per release by BlockShapes
        // (1.13+ stairs, chests and doors only where ViaVersion's joins are known or do not matter).
        for (int id : new int[] {53, 67, 108, 109, 114, 128, 134, 135, 136, 156, 163, 164, 180, 54, 146, 130, 64, 71,
            193, 194, 195, 196, 197, 96, 167, 60}) {
            KEPT[id] = true;
        }
    }

    /**
     * {@link #of} flag: ViaVersion on this server joins fences, walls and panes for 1.13+ clients
     * ({@code serverside-blockconnections: true}, {@code blockconnection-method: packet}): {@link #viaJoins}.
     */
    public static final int VIA_JOINS = 1;
    /**
     * {@link #of} flag: ViaVersion on this server never turns a vine into air for 1.13+ clients ({@code vine-climb-fix}
     * off, or no joins at all). Without it a 1.13+ client's vine is {@link #UNKNOWN} unless a plain cube is beside it
     * ({@code VineConnectionHandler} keeps those).
     */
    public static final int VIA_VINES = 2;

    /**
     * Nobody pushes the client: ViaVersion gives every team it is in the collision rule "never", and puts it in one of
     * its own while the server has it in none ({@code prevent-collision} with {@code auto-team}, both on by default).
     */
    public static final int VIA_NO_PUSH = 4;

    private static final int VINE = 106;
    private static final int LADDER = 65;

    /**
     * The flags for a ViaVersion with these settings ({@code serverside-blockconnections},
     * {@code blockconnection-method}, {@code reduce-blockstorage-memory} of older versions, {@code vine-climb-fix}).
     * Joins are known only with the packet method and all blocks stored ({@code reduce-blockstorage-memory} drops the
     * cubes fences join).
     */
    public static int viaFlags(boolean joins, String method, boolean reduceStorage, boolean vineFix) {
        int flags = 0;
        if (joins && "packet".equalsIgnoreCase(method) && !reduceStorage) {
            flags |= VIA_JOINS;
        }
        if (!joins || !vineFix) {
            flags |= VIA_VINES;
        }
        return flags;
    }

    private PredictionWorld world;
    private int protocol = Protocols.V1_9;
    private boolean liquids;
    private int via;

    /** This view over {@code world} for a client of {@code protocol}, nothing known of ViaVersion's settings. */
    public ModernBlocks of(PredictionWorld world, int protocol) {
        return of(world, protocol, 0);
    }

    /**
     * This view over {@code world} for a client of {@code protocol} (same instance every call), with what is known of
     * the ViaVersion that translates for it ({@link #VIA_JOINS}, {@link #VIA_VINES}, {@link #VIA_NO_PUSH}).
     */
    public ModernBlocks of(PredictionWorld world, int protocol, int via) {
        this.world = world;
        this.protocol = protocol;
        this.liquids = liquids(protocol);
        this.via = via;
        return this;
    }

    @Override
    public boolean viaJoins() {
        return (via & VIA_JOINS) != 0;
    }

    /** The state for a client of {@code protocol}: {@code state} if modelled there, else {@link #UNKNOWN}. */
    public static int map(int state, int protocol) {
        if (state == UNKNOWN) {
            return state;
        }
        if ((state & OR_STATE) != 0) {
            int a = map(BlockStates.first(state), protocol);
            int b = map(BlockStates.second(state), protocol);
            return a == UNKNOWN || b == UNKNOWN ? UNKNOWN : state;
        }
        int id = (state & ~OR_AIR) >>> 4;
        return kept(id, liquids(protocol)) && !lowSnow(state, protocol) && !unmapped(state, protocol) ? state : UNKNOWN;
    }

    /**
     * 1.13+: data ViaVersion has no 1.13 state for (its 1.12 to 1.13 block mappings): the client gets another block.
     * Stairs 8-15, chests not facing a side, farmland 8-15, doors 12-15.
     */
    static boolean unmapped(int state, int protocol) {
        if (protocol < Protocols.V1_13) {
            return false;
        }
        int id = (state & ~OR_AIR) >>> 4;
        int meta = state & 15;
        switch (id) {
            case 53: case 67: case 108: case 109: case 114: case 128: case 134: case 135: case 136: case 156:
            case 163: case 164: case 180:
            case 60:
                return meta >= 8;
            case 54: case 146: case 130:
                return meta < 2 || meta > 5;
            case 64: case 71: case 193: case 194: case 195: case 196: case 197:
                return meta >= 12;
            default:
                return false;
        }
    }

    private static boolean lowSnow(int state, int protocol) {
        return protocol >= Protocols.V1_13 && (state & ~OR_AIR) >>> 4 == SNOW && (state & 7) == 0;
    }

    private static boolean kept(int id, boolean liquids) {
        return id >= 0 && id < 256 && (KEPT[id] || liquids && LIQUID[id]);
    }

    /** The releases whose liquids and cobweb {@link PlayerPhysics} plays: all but 1.13, the first with swimming. */
    private static boolean liquids(int protocol) {
        return protocol < Protocols.V1_13 || Protocols.modernCollision(protocol);
    }

    @Override
    public int state(int x, int y, int z) {
        int state = world.state(x, y, z);
        if (state == UNKNOWN) {
            return state;
        }
        if ((state & OR_STATE) != 0) {
            // Each alternative by the same rules as one state, the vine's by its place too.
            int mapped = map(state, protocol);
            int a = BlockStates.first(state);
            int b = BlockStates.second(state);
            boolean vine = a >>> 4 == VINE || b >>> 4 == VINE;
            if (mapped != UNKNOWN && (vine && lostVine(x, y, z) || (openTrapdoor(a) || openTrapdoor(b))
                    && ladderBelow(x, y, z))) {
                return UNKNOWN;
            }
            return mapped;
        }
        int id = (state & ~OR_AIR) >>> 4;
        if (!kept(id, liquids) || lowSnow(state, protocol) || unmapped(state, protocol)) {
            return UNKNOWN;
        }
        if (id == VINE && lostVine(x, y, z) || openTrapdoor(state) && ladderBelow(x, y, z)) {
            return UNKNOWN;
        }
        return state;
    }

    /** An open trapdoor (wooden or iron). */
    private static boolean openTrapdoor(int state) {
        int id = (state & ~OR_AIR) >>> 4;
        return (id == 96 || id == 167) && (state & 4) != 0;
    }

    /**
     * A ladder (or a block not known) under the block: from 1.9 an open trapdoor over a ladder facing its way is
     * climbed as one ({@code isLivingOnLadder}, 1.14+ {@code trapdoorUsableAsLadder}), which {@link PlayerPhysics} does
     * not play.
     */
    private boolean ladderBelow(int x, int y, int z) {
        int s = world.state(x, y - 1, z);
        if (s == UNKNOWN) {
            return true;
        }
        if (BlockStates.twoStates(s)) {
            return BlockStates.first(s) >>> 4 == LADDER || BlockStates.second(s) >>> 4 == LADDER;
        }
        return s >>> 4 == LADDER;
    }

    /** A 1.13+ vine ViaVersion's vine fix may have turned into air: not known to be off, no plain cube beside it. */
    private boolean lostVine(int x, int y, int z) {
        return protocol >= Protocols.V1_13 && (via & VIA_VINES) == 0 && !beside(x, y, z);
    }

    /** A plain cube ({@link BlockShapes#plain}) beside the block: ViaVersion's vine fix keeps a vine there. */
    private boolean beside(int x, int y, int z) {
        return plainAt(x, y, z - 1) || plainAt(x, y, z + 1) || plainAt(x - 1, y, z) || plainAt(x + 1, y, z);
    }

    private boolean plainAt(int x, int y, int z) {
        int s = world.state(x, y, z);
        return s != UNKNOWN && !BlockStates.twoStates(s) && BlockShapes.plain(s);
    }

    @Override
    public int serverState(int x, int y, int z) {
        return map(world.serverState(x, y, z), protocol);
    }

    @Override
    public int protocol() {
        return protocol;
    }

    @Override
    public void at(long ackedSequence) {
        world.at(ackedSequence);
    }

    @Override
    public void at(long ackedSequence, long tickNanos) {
        world.at(ackedSequence, tickNanos);
    }

    @Override
    public boolean flying() {
        return world.flying();
    }

    @Override
    public boolean columnLoaded(int x, int z) {
        return world.columnLoaded(x, z);
    }

    @Override
    public boolean ultraWarm() {
        return world.ultraWarm();
    }

    /** The 1.8 client's wall (as before it was split from {@link #state}); the 1.9+ border is not modelled apart. */
    @Override
    public int borderWall(int x, int z) {
        return world.borderWall(x, z);
    }

    @Override
    public void knownBoats(int[] ids, int n) {
        world.knownBoats(ids, n);
    }

    @Override
    public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return world.alone(minX, minY, minZ, maxX, maxY, maxZ);
    }

    @Override
    public boolean pushFree(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return (via & VIA_NO_PUSH) != 0 || world.pushFree(minX, minY, minZ, maxX, maxY, maxZ);
    }

    @Override
    public void clientHaste(int amplifier) {
        world.clientHaste(amplifier);
    }

    /** 1.9+ reads the boots only. */
    @Override
    public int depthStrider() {
        return world.bootsStrider();
    }

    @Override
    public boolean knockbackItem() {
        return world.knockbackItem();
    }

    /** None: moving blocks are {@link #UNKNOWN} here. */
    @Override
    public int pistonMoves() {
        return 0;
    }

    @Override
    public PistonMove pistonMove(int i) {
        return world.pistonMove(i);
    }

    @Override
    public int pistonEvent(int i, int event) {
        return world.pistonEvent(i, event);
    }
}
