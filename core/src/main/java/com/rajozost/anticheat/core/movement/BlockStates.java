package com.rajozost.anticheat.core.movement;

/**
 * The block states a client sees: as 1.8 sends them ({@code id << 4 | data}), or on a modern server those of its
 * {@link BlockTable}; 0 for air on both.
 */
public interface BlockStates {

    /** Not known (chunk not loaded or not sent): the movement engine does not judge a tick that touches it. */
    int UNKNOWN = -1;

    /**
     * Set on a state the client may hold or may have broken (air instead): its own dig, maybe refused by the server.
     * The movement engine tries both. Never set on {@link #UNKNOWN}.
     */
    int OR_AIR = 1 << 30;

    /**
     * Set on a state the client may hold, or hold {@link #second} instead, both not air (a door it may have toggled
     * itself, a block another player changed between two shapes): bits 16-28 carry the other state. The movement
     * engine tries both, as for {@link #OR_AIR}. Never set together with {@link #OR_AIR}, never on {@link #UNKNOWN}.
     * Build it with {@link #either}.
     */
    int OR_STATE = 1 << 29;

    /** {@link #sharedBounds}: the block's own shape, from its state and neighbours. */
    int OWN_BOUNDS = -1;
    /** {@link #sharedBounds}: a box for every shape the client may have, for a rule that must allow them all. */
    int ANY_BOUNDS = -2;

    /** {@code id << 4 | data} at the block, 0 for air, or {@link #UNKNOWN}; maybe with {@link #OR_AIR}. */
    int state(int x, int y, int z);

    /**
     * For a cell with two states: what decides which one the client has (a packet that may have come before or after its
     * tick, one of its own clicks). Cells with the same value change together; with different values the client may have
     * one of them as the first state and the other as the second. 0 if that is not told.
     */
    default long decidedBy(int x, int y, int z) {
        return 0L;
    }

    /** These blocks with the ones the client may have broken itself ({@link #OR_AIR}) still there. */
    default BlockStates there() {
        return this;
    }

    /**
     * True if the client is 1.7 (ViaRewind, {@link LegacyBlocks}): the states are the 1.7 blocks it was sent, and the
     * shapes and the movement are 1.7.10's.
     */
    default boolean legacy() {
        return false;
    }

    /**
     * The client's protocol ({@code Protocols}): the movement code {@link PlayerPhysics} plays. 1.7.6 for a
     * {@link #legacy} view, 1.8 unless a view for a newer client says otherwise ({@link ModernBlocks}).
     */
    default int protocol() {
        return legacy() ? com.rajozost.anticheat.core.version.Protocols.V1_7_6
                : com.rajozost.anticheat.core.version.Protocols.V1_8;
    }

    /**
     * On a modern server the blocks {@link #state} names from {@link BlockTable#FIRST} up, whose boxes are already those
     * of the client's release; null where the states are 1.8's.
     */
    default BlockTable table() {
        return null;
    }

    /**
     * True if the fences, walls and panes a 1.13+ client ({@link ModernBlocks}) sees are joined as ViaVersion joins them
     * from the blocks it sent ({@code serverside-blockconnections}, packet method, on this server): the client does not
     * join them itself from 1.13. False if that is not known (ViaVersion on a proxy, a replay): their shapes are then
     * uncertain for a 1.13+ client.
     */
    default boolean viaJoins() {
        return false;
    }

    /**
     * The bounds chests (54, 146) and anvils (145) collide with on this client: {@link #OWN_BOUNDS}, {@link #ANY_BOUNDS}, or a variant
     * ({@link BlockShapes#CHEST_VARIANTS}, {@link BlockShapes#ANVIL_VARIANTS}). In 1.7 and 1.8 these blocks set their
     * shape on the shared {@code Block} object ({@code setBlockBoundsBasedOnState}) and do not override
     * {@code getCollisionBoundingBox}, so every one of them collides with the shape of the last one the client
     * ray-traced or rendered, not its own.
     */
    default int sharedBounds(int id) {
        return OWN_BOUNDS;
    }

    /**
     * False if the client certainly has no chunk at this block column ({@code x, z} block coordinates): its
     * {@code ChunkProviderClient} gives an empty chunk there, whose blocks are air ({@link #state} returns 0), and
     * {@code EntityLivingBase.moveEntityWithHeading} lets a player whose {@code ((int) posX, (int) posZ)} lies in such
     * a column sink at 0.1 instead of falling. True if it has it, or if that is not certain (the column's blocks are
     * then {@link #UNKNOWN}).
     */
    default boolean columnLoaded(int x, int z) {
        return true;
    }

    /** The boxes of entities the client's player cannot move through (its boats), or null. */
    default BoxList solids() {
        return null;
    }

    /** Whether the client may have the chunk of {@link #columnLoaded} or not: it or its unload is on its way. */
    default boolean columnInFlight(int x, int z) {
        return false;
    }

    /**
     * Not 0 if the client may have the column or none of it, which this decides as {@link #decidedBy} does: its blocks
     * are then as they are or air ({@link #OR_AIR}), both decided by the same.
     */
    default long columnDecidedBy(int x, int z) {
        return 0L;
    }

    /** True in the nether: lava pushes a 1.16+ client three times as hard there ({@code ultraWarm}). */
    default boolean ultraWarm() {
        return false;
    }

    /**
     * The world border in {@code World.getCollidingBoundingBoxes} at the block column {@code x, z}: 1 if the client
     * gives every cell of it a stone box (outside the border while it counts the player inside,
     * {@code World.isInsideBorder}, even where it has no chunk), 0 if its blocks collide as they are, -1 if not known.
     * Only collision sees the wall: every other read ({@link #state}: liquids, ladders, the neighbours a fence joins)
     * gets the block itself.
     */
    default int borderWall(int x, int z) {
        return 0;
    }

    /**
     * The collision boxes of the moving piston block (id 36) at {@code x, y, z} that intersect the query box, added
     * to {@code out} ({@code BlockPistonMoving.getCollisionBoundingBox}: the moved block's box at the progress of its
     * client-side {@code TileEntityPiston}, none without one). False if not known: the tick is then uncertain.
     */
    default boolean movingBoxes(int x, int y, int z, double qMinX, double qMinY, double qMinZ, double qMaxX,
                                double qMaxY, double qMaxZ, BoxList out) {
        return false;
    }

    /**
     * {@code state} or {@code other} ({@code id << 4 | data} each, or {@link #UNKNOWN}): the one state if they are the
     * same, {@link #OR_AIR} if one is air, else {@link #OR_STATE} ({@link #UNKNOWN} for an id that neither 1.8 nor a
     * table has).
     */
    static int either(int state, int other) {
        if (state == UNKNOWN || other == UNKNOWN) {
            return UNKNOWN;
        }
        if (state == other) {
            return state;
        }
        if (other == 0) {
            return state | OR_AIR;
        }
        if (state == 0) {
            return other | OR_AIR;
        }
        if (state > 0x1FFF || other > 0x1FFF) {
            return UNKNOWN;
        }
        return state | OR_STATE | other << 16;
    }

    /** True if {@code s} is two states ({@link #OR_AIR} or {@link #OR_STATE}). */
    static boolean twoStates(int s) {
        return s != UNKNOWN && (s & (OR_AIR | OR_STATE)) != 0;
    }

    /** The state {@code s} holds first (itself if it is one state); not for {@link #UNKNOWN}. */
    static int first(int s) {
        return (s & (OR_AIR | OR_STATE)) == 0 ? s : s & 0xFFFF;
    }

    /** The other state of a {@link #twoStates} {@code s}: air for {@link #OR_AIR}. */
    static int second(int s) {
        return (s & OR_STATE) != 0 ? s >>> 16 & 0x1FFF : 0;
    }
}
