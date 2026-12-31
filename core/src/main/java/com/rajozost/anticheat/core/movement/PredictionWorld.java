package com.rajozost.anticheat.core.movement;

/** The world one player's movement is predicted in, as the platform knows it. Main thread (or the replay thread). */
public interface PredictionWorld extends BlockStates {

    /**
     * The next {@link #state} calls are for a client tick whose last answered transaction was {@code ackedSequence}:
     * a block the client may not have the server's state of (changed, sent or dug since) is {@link #UNKNOWN}.
     */
    void at(long ackedSequence);

    /**
     * As {@link #at(long)} for a tick whose flying packet arrived at {@code tickNanos}: a block only the client's own
     * digging changed may then be known before the dig, air after it, or {@link #OR_AIR}.
     */
    default void at(long ackedSequence, long tickNanos) {
        at(ackedSequence);
    }

    /**
     * As {@link #at(long, long)} for a reader that is not PredictionA (PhaseC/D): the tick is not counted as a
     * predicted one ({@code BlockSync.clientTick}).
     */
    default void peek(long ackedSequence, long tickNanos) {
        at(ackedSequence, tickNanos);
    }

    /**
     * False while the blocks of a tick that came in after they were taken over are not told yet: the tick can wait for
     * the next drain.
     */
    default boolean noted(long ackedSequence, long tickNanos) {
        return true;
    }

    /**
     * The state the server's own world holds at the block ({@code id << 4 | data}, 0 air, {@link #UNKNOWN} not
     * loaded), whatever the client may hold. For the Phase glitch guard; {@link #UNKNOWN} where the platform cannot
     * read it.
     */
    default int serverState(int x, int y, int z) {
        return UNKNOWN;
    }

    /** Where the server has the player ({@code out}: x, y, z); false if that is not known here. Main thread. */
    default boolean serverAt(double[] out) {
        return false;
    }

    /**
     * Where the client may have put its player back to since a packet of its that had answered transaction {@code since},
     * without a teleport of the server's ({@code ClientBlocks.returns}): three numbers each into {@code out}, as far as
     * they fit; returns how many there are.
     */
    default int returns(long since, double[] out) {
        return 0;
    }

    /**
     * True if the player rides or sleeps: the prediction does not follow then. Flight is not part of it: the client's
     * {@code isFlying} comes from its own packets ({@link ClientFlight}) and PredictionA predicts and judges it.
     */
    default boolean flying() {
        return false;
    }

    /** True if no entity other than a player can push a player in this box (mobs, boats, minecarts). */
    boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ);

    /** The first {@code n} of {@code ids} are boats whose place on the client is known: {@link #alone} skips them. */
    default void knownBoats(int[] ids, int n) {
    }

    /**
     * True if no entity a 1.9+ client pushes its own player away from ({@code LivingEntity.pushEntities}: players and
     * mobs, armor stands not) may be in this box on the client. A 1.8 client never pushes itself (the server does, and
     * sends no velocity for it); 1.9+ clients do, so their ticks there are not judged.
     */
    default boolean pushFree(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return true;
    }

    /**
     * The highest Haste amplifier (-1 none) the client may still have in the next tick: one the server removed or
     * lowered stays on the client until the transaction after the removal is answered, and a dug block breaks at the
     * start by the client's Haste.
     */
    default void clientHaste(int amplifier) {
    }

    /**
     * True if an item on the player's hotbar has Knockback (or it is not known). EntityPlayer.attackTargetEntityWithCurrentItem
     * slows the player (x0.6) for an attack whose knockback {@code i > 0}: the item's Knockback level, +1 while
     * sprinting, and the first such attack stops the sprint. Without Knockback only the first attack of a tick slows.
     * Read once per tick with an attack.
     */
    default boolean knockbackItem() {
        return true;
    }

    /** Depth Strider: the highest level on any armor piece (0-3), or -1 if not known (every level is tried in water). */
    default int depthStrider() {
        return -1;
    }

    /** Depth Strider on the boots alone, which is all a 1.9+ client looks at; -1 if not known. */
    default int bootsStrider() {
        return depthStrider();
    }

    /** On a modern server: it wears something it can glide with. */
    default boolean glider() {
        return false;
    }

    /** On a modern server: the highest Riptide of the tridents where its hands reach; 0 without one. */
    default int riptide() {
        return 0;
    }

    /** On a modern server: rain may fall on a player with its feet there. */
    default boolean rain(double x, double y, double z) {
        return false;
    }

    /** On a modern server: what of {@link Worn} it wears. */
    default int worn() {
        return 0;
    }

    /** {@link #pistonEvent}: the client certainly had not handled it before the tick. */
    int PISTON_NO = 0;
    /** {@link #pistonEvent}: the client may have handled it before the tick. */
    int PISTON_MAYBE = 1;
    /** {@link #pistonEvent}: the client certainly had handled it before the tick. */
    int PISTON_YES = 2;
    /** {@link #pistonEvent}: the move's {@code S24} (the client starts moving the blocks itself). */
    int PISTON_START = 0;
    /** {@link #pistonEvent}: the server's echo of the move (block changes to moving blocks at the move's cells). */
    int PISTON_ECHO = 1;
    /** {@link #pistonEvent}: the server's end of the move (block changes to the placed blocks). */
    int PISTON_END = 2;

    /**
     * Piston moves the client may be in the middle of in the tick set by {@link #at}: while a move is listed,
     * {@link #state} gives every cell it changes as it was before the move, and the prediction plays the move
     * ({@link PistonMotion}) by {@link #pistonEvent}. A cell a piston changed that belongs to no listed move stays
     * {@link #UNKNOWN} until the client certainly holds the world's state.
     */
    default int pistonMoves() {
        return 0;
    }

    /** True if the block in a cell that is {@link #UNKNOWN} may move who is at it: a piston's, an opening shulker box. */
    default boolean mayMove(int x, int y, int z) {
        return false;
    }

    /** Listed move {@code i} ({@link #pistonMoves}); the same instance for as long as it is listed. */
    default PistonMove pistonMove(int i) {
        throw new IndexOutOfBoundsException("no piston moves");
    }

    /**
     * Whether the client had handled the listed move's {@code event} ({@link #PISTON_START}, {@link #PISTON_ECHO},
     * {@link #PISTON_END}, written in that order) before the tick: {@link #PISTON_NO}, {@link #PISTON_MAYBE} or
     * {@link #PISTON_YES}.
     */
    default int pistonEvent(int i, int event) {
        return PISTON_NO;
    }
}
