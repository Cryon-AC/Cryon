package com.rajozost.anticheat.core.check.vehicle;

/**
 * What the platform knows about the space around a vehicle ({@link VehicleChecks#drain}). Main thread. Every answer is
 * for the client's world in the tick asked about: where the two may differ (blocks sent, changed, dug or placed lately,
 * chunks not loaded) the answer has {@link #UNKNOWN}.
 */
public interface VehicleWorld {

    /** A block that collides, and nothing special about it. */
    int SOLID = 1;
    /** Water, waterlogged blocks too. */
    int WATER = 2;
    /**
     * Something that moves, bounces or holds an entity: slime, beds, shelf mushrooms (26.3+), honey, cobweb, powder snow, berry bush, scaffolding,
     * bubble columns, pistons and what they move, the world border.
     */
    int ODD = 4;
    /** Another entity that may push it or stand in its way (boats, shulkers, mobs, players that are not its riders). */
    int CROWDED = 8;
    /** The client may see other blocks than the server has. */
    int UNKNOWN = 16;
    int LAVA = 32;

    /** The bits of everything in the box, 0 when it holds air alone, for a tick whose last answer was {@code acked}. */
    int look(double minX, double minY, double minZ, double maxX, double maxY, double maxZ, long acked);

    /** The highest slipperiness of the solid blocks in the box {@link #look} was last asked about (0.6 for most). */
    double slip();
}
