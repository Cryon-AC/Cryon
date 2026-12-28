package com.rajozost.anticheat.core.movement;

/**
 * The blocks a 1.7 client sees on this 1.8 server: ViaRewind sends each block 1.7 does not have as a 1.7 block
 * (slime as lime stained glass, barrier as glass, the 1.8 woods' fences, gates and doors as oak). The client moves
 * against those, so slime neither bounces nor slows and has glass's friction, and panes join barriers and slime.
 * Cubes 1.7 shows as another cube (prismarine, granite, sea lantern) are left: same box, same friction.
 * {@link #legacy()} also gives the 1.7.10 cake and carpet boxes ({@link BlockShapes}) and the 1.7.10 step
 * ({@link PlayerPhysics}). No Depth Strider: 1.7 does not know the enchantment.
 *
 * <p>One per player, reused: {@link #of} only swaps the world it reads. Allocation-free.
 */
public final class LegacyBlocks implements PredictionWorld {

    private PredictionWorld world;

    /** This view over {@code world} (same instance every call). */
    public LegacyBlocks of(PredictionWorld world) {
        this.world = world;
        return this;
    }

    /**
     * The state ViaRewind sends a 1.7 client for the 1.8 {@code state} (same flags, both states of an
     * {@link #OR_STATE}; {@link #UNKNOWN} stays).
     */
    public static int map(int state) {
        if (state == UNKNOWN) {
            return state;
        }
        if ((state & OR_STATE) != 0) {
            return BlockStates.either(map(BlockStates.first(state)), map(BlockStates.second(state)));
        }
        int flags = state & OR_AIR;
        int s = state & ~OR_AIR;
        int id = s >>> 4;
        if (id < 165 || id > 197) {
            return state;
        }
        int meta = s & 15;
        switch (id) {
            case 165: // slime -> lime stained glass
                return flags | 95 << 4 | 5;
            case 166: // barrier -> glass
                return flags | 20 << 4;
            case 167: // iron trapdoor -> trapdoor
                return flags | 96 << 4 | meta;
            case 176: // standing banner -> sign
                return flags | 63 << 4 | meta;
            case 177: // wall banner -> wall sign
                return flags | 68 << 4 | meta;
            case 178: // inverted daylight sensor -> daylight sensor
                return flags | 151 << 4 | meta;
            case 180: // red sandstone stairs -> sandstone stairs
                return flags | 128 << 4 | meta;
            case 182: // red sandstone slab -> sandstone slab (top bit kept)
                return flags | 44 << 4 | (meta & 8) | 1;
            case 183: case 184: case 185: case 186: case 187: // 1.8 wood fence gates -> oak
                return flags | 107 << 4 | meta;
            case 188: case 189: case 190: case 191: case 192: // 1.8 wood fences -> oak
                return flags | 85 << 4 | meta;
            case 193: case 194: case 195: case 196: case 197: // 1.8 wood doors -> oak
                return flags | 64 << 4 | meta;
            default:
                return state;
        }
    }

    @Override
    public int state(int x, int y, int z) {
        return map(world.state(x, y, z));
    }

    @Override
    public int serverState(int x, int y, int z) {
        return map(world.serverState(x, y, z));
    }

    @Override
    public boolean legacy() {
        return true;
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
    public boolean columnInFlight(int x, int z) {
        return world.columnInFlight(x, z);
    }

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
        return world.pushFree(minX, minY, minZ, maxX, maxY, maxZ);
    }

    @Override
    public void clientHaste(int amplifier) {
        world.clientHaste(amplifier);
    }

    @Override
    public int depthStrider() {
        return 0;
    }

    @Override
    public boolean knockbackItem() {
        return world.knockbackItem();
    }

    @Override
    public boolean movingBoxes(int x, int y, int z, double qMinX, double qMinY, double qMinZ, double qMaxX,
                               double qMaxY, double qMaxZ, BoxList out) {
        return world.movingBoxes(x, y, z, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, out);
    }

    /** The server's moves; {@link PistonMotion} maps their blocks ({@link #map}) and plays them as 1.7.10 does. */
    @Override
    public int pistonMoves() {
        return world.pistonMoves();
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
