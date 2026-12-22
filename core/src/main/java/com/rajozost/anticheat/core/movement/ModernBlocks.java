package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * The blocks a 1.9+ client (ViaVersion) moves against, as far as {@link PlayerPhysics} plays them for its release:
 * only blocks whose box and effect on movement {@link PlayerPhysics} and {@link BlockShapes} know for that release are
 * passed on, every other block is {@link #UNKNOWN}, so a tick that touches it is uncertain and not judged (PredictionA,
 * VelocityD). Passed on: air, full cubes, blocks without a box, slabs, carpet, ice and packed ice, barrier, ladders,
 * vines, snow layers, soul sand, fences, walls, panes and iron bars, and stairs up to 1.12.2 (1.13 joins their shapes
 * from the block states ViaVersion computes). Moving pistons are unknown too.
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
    /** Stairs: passed on up to 1.12.2. */
    private static final boolean[] STAIRS = new boolean[256];

    static {
        for (int id = 0; id < 256; id++) {
            KEPT[id] = BlockShapes.passable(id) || BlockShapes.fullCube(id);
        }
        int[] out = {
            8, 9, 10, 11, // liquids
            30, // cobweb
            51, // fire (1.9+: no box either, but its effects are not modelled)
            60, // farmland (1.10+: 15/16 high)
            119, // end portal
            165, // slime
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
        for (int id : new int[] {53, 67, 108, 109, 114, 128, 134, 135, 136, 156, 163, 164, 180}) {
            STAIRS[id] = true;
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

    private static final int VINE = 106;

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
    private boolean stairs;
    private int via;

    /** This view over {@code world} for a client of {@code protocol}, nothing known of ViaVersion's settings. */
    public ModernBlocks of(PredictionWorld world, int protocol) {
        return of(world, protocol, 0);
    }

    /**
     * This view over {@code world} for a client of {@code protocol} (same instance every call), with what is known of
     * the ViaVersion that translates for it ({@link #VIA_JOINS}, {@link #VIA_VINES}).
     */
    public ModernBlocks of(PredictionWorld world, int protocol, int via) {
        this.world = world;
        this.protocol = protocol;
        this.stairs = protocol < Protocols.V1_13;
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
        return kept(id, protocol < Protocols.V1_13) && !lowSnow(state, protocol) ? state : UNKNOWN;
    }

    private static boolean lowSnow(int state, int protocol) {
        return protocol >= Protocols.V1_13 && (state & ~OR_AIR) >>> 4 == SNOW && (state & 7) == 0;
    }

    private static boolean kept(int id, boolean stairs) {
        return id >= 0 && id < 256 && (KEPT[id] || stairs && STAIRS[id]);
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
            boolean vine = BlockStates.first(state) >>> 4 == VINE || BlockStates.second(state) >>> 4 == VINE;
            return mapped != UNKNOWN && vine && lostVine(x, y, z) ? UNKNOWN : mapped;
        }
        int id = (state & ~OR_AIR) >>> 4;
        if (!kept(id, stairs) || lowSnow(state, protocol)) {
            return UNKNOWN;
        }
        return id == VINE && lostVine(x, y, z) ? UNKNOWN : state;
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

    /** The 1.8 client's wall (as before it was split from {@link #state}); the 1.9+ border is not modelled apart. */
    @Override
    public int borderWall(int x, int z) {
        return world.borderWall(x, z);
    }

    @Override
    public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return world.alone(minX, minY, minZ, maxX, maxY, maxZ);
    }

    @Override
    public boolean pushFree(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return world.pushFree(minX, minY, minZ, maxX, maxY, maxZ);
    }

    @Override
    public void clientHaste(int amplifier) {
        world.clientHaste(amplifier);
    }

    /** Not known: a 1.9+ client gets its boots from the translator (water is not modelled for it anyway). */
    @Override
    public int depthStrider() {
        return -1;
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
