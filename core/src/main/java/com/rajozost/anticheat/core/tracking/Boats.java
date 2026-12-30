package com.rajozost.anticheat.core.tracking;

/**
 * The boats one 1.8 client shows, as it moves them: the only entities that stop its own player ({@code
 * World.getCollidingBoundingBoxes} asks {@code Entity.getCollisionBoundingBox}, null for all but a boat; a minecart is
 * solid only to what moves into it with {@code Entity.getCollisionBox}, and pushes only on the server).
 *
 * <p>{@code EntityBoat} on the client: a move or teleport sets where it goes, and its motion to the last velocity sent;
 * it gets there in 8 ticks, and moves on with its motion after them. With a rider a teleport puts it there at once. One
 * the player itself has ridden the client moves with its own physics from then on ({@code setIsBoatEmpty(false)}, which
 * getting off does not undo): not followed.
 *
 * <p>As {@link Fireballs}, a boat has one branch per order in which its packets may have met the client's ticks. Where
 * all of them agree the boat's place is known ({@link #exact}); at rest they always do, 8 ticks after the last move.
 * Water that flows pushes it on the client too: {@link #copyPath} is where that has to be ruled out. Bounded, without
 * allocation after a slot's first use. Owned by the connection's thread.
 */
public final class Boats {

    /** {@code S0E} object type. */
    public static final int TYPE = 1;
    static final int MAX_BOATS = 32;
    /** A piston moves up to 12 blocks and its head: what stands beside them is no farther from it, along each axis. */
    public static final double PISTON_REACH = 16.0D;

    private final Boat[] slots = new Boat[MAX_BOATS];
    private int allocated;
    private int size;

    /** True while any boat is followed. */
    public boolean any() {
        return size > 0;
    }

    public boolean has(int entityId) {
        return get(entityId) != null;
    }

    private Boat get(int entityId) {
        if (size == 0) {
            return null;
        }
        for (int i = 0; i < allocated; i++) {
            if (slots[i].active && slots[i].id == entityId) {
                return slots[i];
            }
        }
        return null;
    }

    /** {@code S0E}, written after transaction {@code seq}, as every packet below. */
    public void onSpawn(int entityId, int fixedX, int fixedY, int fixedZ, long seq) {
        Boat b = get(entityId);
        if (b == null) {
            b = free();
            if (b == null) {
                return;
            }
            size++;
        }
        b.start(entityId, fixedX, fixedY, fixedZ, seq);
    }

    private Boat free() {
        for (int i = 0; i < allocated; i++) {
            if (!slots[i].active) {
                return slots[i];
            }
        }
        return allocated == MAX_BOATS ? null : (slots[allocated++] = new Boat());
    }

    /** {@code S14}-{@code S17}: also one that only turns it sends it to the server's place. */
    public void onMove(int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround, long seq) {
        Boat b = get(entityId);
        if (b != null) {
            b.serverX += deltaX;
            b.serverY += deltaY;
            b.serverZ += deltaZ;
            b.event(BoatState.MOVE, b.serverX, b.serverY, b.serverZ, onGround, seq);
        }
    }

    /** {@code S18}. */
    public void onTeleport(int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround, long seq) {
        Boat b = get(entityId);
        if (b != null) {
            b.serverX = fixedX;
            b.serverY = fixedY;
            b.serverZ = fixedZ;
            b.event(BoatState.TELEPORT, fixedX, fixedY, fixedZ, onGround, seq);
        }
    }

    /** {@code S12}. */
    public void onVelocity(int entityId, int velX, int velY, int velZ, long seq) {
        Boat b = get(entityId);
        if (b != null) {
            b.event(BoatState.VELOCITY, velX, velY, velZ, false, seq);
        }
    }

    /** {@code S1B}: {@code from} was ridden before, {@code vehicle} is now (-1: none); {@code self}: by the player. */
    public void onAttach(int from, int vehicle, boolean self, long seq) {
        Boat left = from == -1 || from == vehicle ? null : get(from);
        if (left != null) {
            left.event(BoatState.LEFT, 0, 0, 0, false, seq);
        }
        Boat ridden = vehicle == -1 ? null : get(vehicle);
        if (ridden != null) {
            ridden.own |= self;
            ridden.event(BoatState.RIDDEN, 0, 0, 0, false, seq);
        }
    }

    /** {@code S13}. */
    public void onDestroy(int entityId, long seq) {
        Boat b = get(entityId);
        if (b != null) {
            b.event(BoatState.DESTROY, 0, 0, 0, false, seq);
        }
    }

    /** A piston moved near it: the client pushes boats itself. Its place is known again after the next move. */
    public void onPiston(int x, int y, int z, long seq) {
        for (int i = 0; i < allocated && size > 0; i++) {
            Boat b = slots[i];
            if (b.active && Math.abs(b.serverX / 32.0D - x) < PISTON_REACH
                    && Math.abs(b.serverY / 32.0D - y) < PISTON_REACH
                    && Math.abs(b.serverZ / 32.0D - z) < PISTON_REACH) {
                b.event(BoatState.PUSHED, 0, 0, 0, false, seq);
            }
        }
    }

    /** A join or respawn: the client's world is a new one. */
    public void clear() {
        for (int i = 0; i < allocated; i++) {
            slots[i].active = false;
        }
        size = 0;
    }

    /** A tick's packets, before the player's own move: those certainly handled and, as other branches, those maybe. */
    public void packets(long acked) {
        for (int i = 0; i < allocated && size > 0; i++) {
            if (slots[i].active) {
                slots[i].packets(acked);
                size -= slots[i].active ? 0 : 1;
            }
        }
    }

    /** The boats' own tick, after the player's; {@code maybe}: the client may have run none (it answered a teleport). */
    public void tick(boolean maybe) {
        for (int i = 0; i < allocated && size > 0; i++) {
            if (slots[i].active) {
                slots[i].tick(maybe);
            }
        }
    }

    // ---- where they are, between packets() and tick() ----------------------------------------------------------

    /** The slot of the first boat from {@code slot} on that may be within {@code reach} of a place, or -1. */
    public int next(int slot, double x, double y, double z, double reach) {
        for (int i = slot; i < allocated && size > 0; i++) {
            Boat b = slots[i];
            if (b.active && b.near(x, y, z, reach)) {
                return i;
            }
        }
        return -1;
    }

    public int id(int slot) {
        return slots[slot].id;
    }

    /** The client certainly has it, and in one place: {@link #copyBox} is its collision box. */
    public boolean exact(int slot) {
        return slots[slot].exact();
    }

    /** It is on its way: its place is only known but for rounding. */
    public boolean moves(int slot) {
        return slots[slot].moves();
    }

    /** Its place is not known to within a box: {@link #copyBox} is only where the server has it. */
    public boolean lost(int slot) {
        return !slots[slot].kept();
    }

    /** Where its box may be, as min and max x, y and z from {@code at} on. */
    public void copyBox(int slot, double[] out, int at) {
        slots[slot].bounds(out, at, false);
    }

    /** Every place its box may have been pushed at by a flow, for it to be where {@link #copyBox} has it. */
    public void copyPath(int slot, double[] out, int at) {
        slots[slot].bounds(out, at, true);
    }
}
