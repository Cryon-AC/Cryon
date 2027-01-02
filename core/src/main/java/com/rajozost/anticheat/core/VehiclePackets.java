package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.tracking.Boats;
import com.rajozost.anticheat.core.tracking.Bodies;
import com.rajozost.anticheat.core.tracking.EntityTracker;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * What a 1.8 server writes of the vehicles that are not where it has them on every client: a 1.8 client moves each boat
 * itself on its way ({@link Boats}). A newer one shows it on its way to where it was sent ({@link Bodies}), but a boat or
 * mount it steers it moves by itself: when it gets off, that is wherever it steered it, until it is sent a place again.
 */
final class VehiclePackets {

    /** {@code EntityType.BOAT}, 1.9 to 26.x. */
    private static final double HALF_WIDTH = 0.6875D;
    private static final double HEIGHT = 0.5625D;
    /** {@link Bodies#moved} takes 1/4096 of a block, a 1.8 packet has 1/32. */
    private static final int FINER = 128;
    /** {@code EntityType} ids a player steers. */
    private static final int PIG = 90;
    private static final int HORSE = 100;
    /** How far a client may have steered its mount from the server's. */
    private static final double FAR = 1024.0D;

    private final Boats boats = new Boats();
    private final Bodies bodies;
    private final EntityTracker mobs;
    /** A 1.8 client's. */
    private boolean followed = true;
    /** A 1.9+ client's of a 1.8 server. */
    private boolean shown;
    private final double[] anywhere = new double[6];

    VehiclePackets(Bodies bodies, EntityTracker mobs) {
        this.bodies = bodies;
        this.mobs = mobs;
    }

    void setVersion(int protocol, int serverProtocol) {
        followed = protocol == Protocols.V1_8;
        shown = serverProtocol == Protocols.V1_8 && Protocols.newerThan18(protocol);
        if (!followed) {
            boats.clear();
        }
    }

    /** {@code S0E}, written after transaction {@code seq}, as every packet below. */
    void spawn(int entityId, int type, int fixedX, int fixedY, int fixedZ, long seq) {
        if (type != Boats.TYPE) {
            return;
        }
        if (followed) {
            boats.onSpawn(entityId, fixedX, fixedY, fixedZ, seq);
        } else if (shown) {
            bodies.put(entityId, false, fixedX / 32.0D, fixedY / 32.0D, fixedZ / 32.0D, HALF_WIDTH, HEIGHT, seq);
        }
    }

    /** {@code S15} and {@code S17}. */
    void move(int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround, long seq) {
        boats.onMove(entityId, deltaX, deltaY, deltaZ, onGround, seq);
        if (shown) {
            bodies.moved(entityId, deltaX * FINER, deltaY * FINER, deltaZ * FINER, seq);
        }
    }

    /** {@code S18}. */
    void teleport(int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround, long seq) {
        boats.onTeleport(entityId, fixedX, fixedY, fixedZ, onGround, seq);
        if (shown) {
            bodies.placed(entityId, fixedX / 32.0D, fixedY / 32.0D, fixedZ / 32.0D, true, seq);
        }
    }

    /** {@code S1B}: {@code from} was ridden before, {@code vehicle} is now (-1: none); {@code self}: by the player. */
    void attach(int from, int vehicle, boolean self, long seq) {
        boats.onAttach(from, vehicle, self, seq);
        if (!self || !shown || from == -1 || from == vehicle) {
            return;
        }
        // It moved it by itself and heeded none of its places, and ViaVersion drops what it says of that.
        bodies.astray(from);
        TrackedPlayer mount = mobs.get(from);
        if (mount != null && steered(mount)) {
            for (int i = 0; i < 6; i++) {
                double at = i % 3 == 0 ? mount.serverX() : i % 3 == 1 ? mount.serverY() : mount.serverZ();
                anywhere[i] = i < 3 ? at - FAR : at + FAR;
            }
            mount.seatWithin(anywhere, seq);
        }
    }

    private static boolean steered(TrackedPlayer mob) {
        return mob.mobType() == PIG || mob.mobType() == HORSE;
    }

    /** As the client moves them, if it is a 1.8 client. */
    Boats boats() {
        return boats;
    }
}
