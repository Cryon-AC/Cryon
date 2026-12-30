package com.rajozost.anticheat.core.tracking;

/**
 * Entities that stop a client's own player, for the ticks of its move: the boats a 1.8 client moves itself ({@link
 * Boats}), or those at rest that a modern server's client shows ({@link RestingBoats}). A slot is one of them until the
 * next packet or tick.
 */
public interface SolidBoxes {

    /** Whether there are any at all. */
    boolean any();

    /** The slot of the first one from {@code slot} on that may be within {@code reach} of a place, or -1. */
    int next(int slot, double x, double y, double z, double reach);

    int id(int slot);

    /** The client certainly has it, and in one place: {@link #copyBox} is its collision box. */
    boolean exact(int slot);

    /** It is on its way: its place is only known but for rounding. */
    boolean moves(int slot);

    /** Its place is not known to within a box: {@link #copyBox} is only where the server has it. */
    boolean lost(int slot);

    /** Where its box may be, as min and max x, y and z from {@code at} on. */
    void copyBox(int slot, double[] out, int at);

    /** Every place its box may have been pushed at by a flow, for it to be where {@link #copyBox} has it. */
    void copyPath(int slot, double[] out, int at);
}
