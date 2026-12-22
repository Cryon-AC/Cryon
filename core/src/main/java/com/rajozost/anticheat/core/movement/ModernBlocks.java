package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * The blocks a 1.9+ client (ViaVersion) moves against, as far as {@link PlayerPhysics} plays them for its release:
 * only blocks whose box and effect on movement are the same in that release as in 1.8 are passed on, every other
 * block is {@link #UNKNOWN}, so a tick that touches it is uncertain and not judged (PredictionA, VelocityD). Kept:
 * air, full cubes, blocks without a box (plants, torches, rails, redstone wire, signs, banners, buttons, levers,
 * pressure plates, tripwire, portals), slabs, carpet, ice and packed ice (1.20+: see {@link PlayerPhysics}), barrier,
 * and stairs up to 1.12.2 (1.13 joins their shapes from the block states ViaVersion computes). Left out, among
 * others: liquids, cobweb, ladders, vines, slime, soul sand, farmland, snow layers, beds, chests, pistons, doors,
 * trapdoors, fences, gates, walls, panes, cactus, cake, lily pads, hoppers, anvils, skulls, flower pots, cauldrons,
 * brewing stands, enchanting tables, end portal frames, dragon eggs, cocoa, daylight sensors, repeaters and
 * comparators. Moving pistons are unknown too (the piston moves a 1.9+ client plays are not followed).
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
        for (int id : new int[] {53, 67, 108, 109, 114, 128, 134, 135, 136, 156, 163, 164, 180}) {
            STAIRS[id] = true;
        }
    }

    private PredictionWorld world;
    private int protocol = Protocols.V1_9;
    private boolean stairs;

    /** This view over {@code world} for a client of {@code protocol} (same instance every call). */
    public ModernBlocks of(PredictionWorld world, int protocol) {
        this.world = world;
        this.protocol = protocol;
        this.stairs = protocol < Protocols.V1_13;
        return this;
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
            return map(state, protocol);
        }
        return kept((state & ~OR_AIR) >>> 4, stairs) && !lowSnow(state, protocol) ? state : UNKNOWN;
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
