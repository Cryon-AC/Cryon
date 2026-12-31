package com.rajozost.anticheat.core.check.vehicle;

/** What is around a vehicle in the client's world, for {@link VehicleJudge}. Main thread. */
interface VehicleWorld {

    /** A block that collides, and nothing special about it. */
    int SOLID = 1;
    /** Water, waterlogged blocks too. */
    int WATER = 2;
    /**
     * Something that moves, bounces or holds an entity: slime, beds, honey, cobweb, powder snow, berry bushes,
     * scaffolding, bubble columns, pistons and what they move, the world border.
     */
    int ODD = 4;
    /** The client may see other blocks than the server has (sent, changed, dug or placed lately, chunks not loaded). */
    int UNKNOWN = 8;
    int LAVA = 16;
    /** Ladders and vines, which a pig or strider climbs, and no boat or horse. */
    int CLIMB = 32;
    /** Water that is no source. */
    int FLOWING = 64;
    /** A lily pad: to a boat that lies on one, there is only air under it ({@code Boat.getGroundFriction}). */
    int PAD = 128;

    /**
     * The next {@link #look} is for a move that came at {@code nanos} from a client whose last answer was {@code acked}.
     * False while its blocks are not told yet.
     */
    boolean at(long acked, long nanos);

    /** The bits of everything in the box, 0 when it holds air alone. */
    int look(double minX, double minY, double minZ, double maxX, double maxY, double maxZ);

    /** The highest slipperiness of the solid blocks {@link #look} last found (0.6 for most). */
    double slip();
}
