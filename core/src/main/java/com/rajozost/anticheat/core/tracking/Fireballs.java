package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.Translation;

/**
 * The fireballs one viewer's client shows ({@code S0E} object types 63, 64 and 66), as the 1.8.9 client moves them:
 * {@code NetHandlerPlayClient} sets the position from the spawn, every relative move and every teleport (one within
 * 1/32 of the current position, 1/64 in height, is ignored), the motion from {@code S12}, and the acceleration once
 * from the spawn's speed (normalised to 0.1); {@code EntityFireball.onUpdate} then adds the motion to the position
 * each client tick, adds the acceleration to the motion and multiplies it by 0.95F.
 * <p>
 * The client applies a server packet at the start of a frame, before that frame's ticks. A packet written after
 * transaction {@code s} is certainly applied once a later one is answered, possibly once {@code s} is, never before:
 * each fireball keeps one branch per order in which its pending packets may have met the client's ticks (at most
 * {@value Fireball#MAX_BRANCHES}; beyond that, or {@value Fireball#MAX_EVENTS} unapplied packets, it is no longer
 * judged). Bounded: at most {@value #MAX_FIREBALLS} fireballs, each slot allocated at its first use and then reused.
 * Owned by the connection's thread.
 * <p>
 * The client deflects a fireball itself when it hits it ({@code EntityFireball.attackEntityFrom} has no
 * {@code isRemote} test), along a look only it knows exactly: after the tick of the viewer's own hit it is no longer
 * judged. {@code Entity.setPositionAndRotation2} lifts a fireball that overlaps a block onto the highest one it touches
 * after a move or teleport (a block starting below its top, at most 1.5 high: under {@value Fireball#MAX_LIFT}); the
 * blocks are not known here, so the box reaches that much higher from then on, which only favours the player. Not
 * modelled: water (motion factor 0.8, currents). A fireball spawned without a shooter has no speed in its spawn packet
 * and a NaN acceleration on the client; it is not judged (1.16+ clients give it none: only packets move it).
 * <p>
 * Newer releases ({@link #setVersion}, {@code docs/CLIENT-1.9.md}) differ in the flight
 * ({@link Protocols#fireballFlight}) and in what a packet does to the position ({@link Protocols#nearTeleportStays},
 * {@link Protocols#rotationOnly}); none
 * lifts a fireball out of a block. Two things are known only within limits there, so a branch ({@link FireballState})
 * is the box of the positions the fireball may have, with its slowest and its fastest motion:
 * <ul>
 *   <li>a tick the client may have run without a flying packet ({@link SkippedTicks}) may have moved it or not;</li>
 *   <li>a 1.21.2+ client stops its own copy where its path meets a block or an entity
 *       ({@code ProjectileUtil.getHitResultOnMoveVector}); neither is known here, so it may be anywhere on its path
 *       since the last packet that set its position (the server's tracker: every 10 ticks).</li>
 * </ul>
 * A modern server's packets give its places and motions in blocks instead of fixed-point steps, and what a deflection
 * leaves of its power to speed up ({@link #onPower}). Motions come in as this client gets them ({@link Translation}).
 */
public final class Fireballs {

    /** {@code S0E} object types (1.8 {@code EntityTrackerEntry.createSpawnPacket}). */
    public static final int LARGE = 63;
    public static final int SMALL = 64;
    public static final int WITHER_SKULL = 66;
    /** {@code EntityFireball.getCollisionBorderSize}, the pick border of every fireball. */
    public static final double PICK_BORDER = (double) 1.0F;
    static final int MAX_FIREBALLS = 16;

    private final Fireball[] slots = new Fireball[MAX_FIREBALLS];
    /** Slots in use from the front (allocated), and fireballs tracked now. */
    private int allocated;
    private int size;

    // The client's release (setVersion).
    int flight = Protocols.FIREBALL_ACCELERATED;
    boolean lifts = true;
    boolean nearStays = true;
    boolean standsWithoutSpeed;
    private boolean rotationResets = true;
    private boolean hearsPower;

    /**
     * The client's release: how it moves a fireball by itself and by packets. Fireballs it was shown before the release
     * was known (ViaVersion on a proxy) are no longer followed.
     */
    public void setVersion(int protocol, int serverProtocol) {
        clear();
        flight = Protocols.fireballFlight(protocol);
        lifts = !Protocols.newerThan18(protocol);
        nearStays = Protocols.nearTeleportStays(protocol);
        rotationResets = Protocols.rotationOnly(protocol) == Protocols.ROTATION_TO_SERVER;
        standsWithoutSpeed = protocol >= Protocols.V1_16;
        hearsPower = Protocols.hearsFireballPower(protocol, serverProtocol);
    }

    /** One of the 1.8 fireball object types. */
    public static boolean isFireball(int type) {
        return type == LARGE || type == SMALL || type == WITHER_SKULL;
    }

    /** The tracked fireball with this entity id, or null. */
    public Fireball get(int entityId) {
        if (size == 0) {
            return null;
        }
        for (int i = 0; i < allocated; i++) {
            if (slots[i].active && slots[i].entityId == entityId) {
                return slots[i];
            }
        }
        return null;
    }

    /** True while any fireball is tracked. */
    public boolean any() {
        return size > 0;
    }

    // ---- the server's packets, each written after transaction seq ------------------------------------------------

    /**
     * {@code S0E} for a fireball, or a modern server's spawn: {@code speed*} in blocks per tick, all 0 when it carried
     * none. {@code floor}: where the skip clock of a client that skips idle ticks starts ({@link SkippedTicks#floor}),
     * since the ticks it ran before the spawn did not move it; 0 for one that does not.
     */
    public void onSpawn(int entityId, int type, double x, double y, double z, double speedX, double speedY,
                        double speedZ, long seq, double floor) {
        Fireball f = get(entityId);
        if (f == null) {
            f = free();
            if (f == null) {
                return;
            }
            size++;
        }
        f.spawn(entityId, type, x, y, z, speedX, speedY, speedZ, seq, floor);
    }

    private Fireball free() {
        for (int i = 0; i < allocated; i++) {
            if (!slots[i].active) {
                return slots[i];
            }
        }
        return allocated == MAX_FIREBALLS ? null : (slots[allocated++] = new Fireball(this));
    }

    /**
     * {@code S18}: the client sets {@code serverPos} and moves there unless it is already within 1/32 (1/64 high).
     * {@code base} as for {@code ConnectionEvents.serverEntityPosition}, true for {@code S18}.
     */
    public void onTeleport(int entityId, double x, double y, double z, boolean base, long seq) {
        Fireball f = get(entityId);
        if (f != null) {
            f.teleport(x, y, z, base, seq);
        }
    }

    /** {@code S15}/{@code S16}/{@code S17}: {@code serverPos} grows by the delta (blocks), the client moves there. */
    public void onMove(int entityId, double deltaX, double deltaY, double deltaZ, long seq) {
        Fireball f = get(entityId);
        if (f != null) {
            f.move(deltaX, deltaY, deltaZ, seq);
        }
    }

    /** The same from a modern server, in 1/4096 blocks. */
    public void onDelta(int entityId, int deltaX, int deltaY, int deltaZ, long seq) {
        Fireball f = get(entityId);
        if (f != null) {
            f.delta(deltaX, deltaY, deltaZ, seq);
        }
    }

    /**
     * {@code S16}: up to 1.14.4 the client puts it at the server's position ({@code handleEntityMovement} with no
     * delta), as a move of 0 does; later releases only turn it.
     */
    public void onRotation(int entityId, long seq) {
        if (rotationResets) {
            onMove(entityId, 0.0D, 0.0D, 0.0D, seq);
        }
    }

    /** {@code S12}: what the motion becomes, in blocks per tick. */
    public void onVelocity(int entityId, double x, double y, double z, long seq) {
        Fireball f = get(entityId);
        if (f != null) {
            f.velocity(x, y, z, seq);
        }
    }

    /**
     * {@code ClientboundProjectilePowerPacket} (1.20.5+): what a tick adds to its motion from now on. Up to 1.20.6 a
     * vector, from 1.21 on how much along the motion ({@code x} alone); ViaVersion gives a newer client the length of
     * an older server's, ViaBackwards drops the packet.
     */
    public void onPower(int entityId, double x, double y, double z, long seq) {
        Fireball f = hearsPower ? get(entityId) : null;
        if (f != null) {
            f.power(x, y, z, seq);
        }
    }

    /** {@code S13}: removed from the client's world when applied. */
    public void onDestroy(int entityId, long seq) {
        Fireball f = get(entityId);
        if (f != null) {
            f.destroy(seq);
        }
    }

    /** A respawn or join: the client's world may be a new one; every fireball is forgotten. */
    public void clear() {
        for (int i = 0; i < allocated; i++) {
            slots[i].active = false;
        }
        size = 0;
    }

    // ---- the client's ticks ----------------------------------------------------------------------------------------

    /**
     * At the flying packet that ends a client tick, before its attacks are resolved: every branch applies the packets
     * the client has certainly applied since ({@code acked} is beyond their transaction), and splits for those it may
     * have ({@code acked} is their transaction). The client may have run {@code skipped} ticks without a flying packet
     * since its last one, each before or after any of the packets applied since; {@code allowance} bounds them over
     * several flying packets as it does for an entity's branches ({@link SkippedTicks#allowance}).
     */
    public void beforePick(long acked, int skipped, double allowance) {
        if (size == 0) {
            return;
        }
        for (int i = 0; i < allocated; i++) {
            Fireball f = slots[i];
            if (f.active) {
                f.beforePick(acked, skipped, allowance);
                if (!f.active) {
                    size--;
                }
            }
        }
    }

    /**
     * A tick the client may have run just now without a flying packet to come (a use whose rotation packet was all it
     * sent): {@link SkippedTicks#allowance} for a client that skips idle ticks, +infinity for one that does not.
     */
    public void optionalTick(double allowance) {
        for (int i = 0; size > 0 && i < allocated; i++) {
            if (slots[i].active) {
                slots[i].optionalTick(allowance);
            }
        }
    }

    /** The client's tick after the pick: every fireball moves ({@code EntityFireball.onUpdate}). */
    public void advance() {
        for (int i = 0; size > 0 && i < allocated; i++) {
            if (slots[i].active) {
                slots[i].advance();
            }
        }
    }

    /** After {@link #advance} for a client that skips idle ticks: {@link SkippedTicks}' two times. */
    public void settleClock(double now, double floor) {
        for (int i = 0; size > 0 && i < allocated; i++) {
            if (slots[i].active) {
                slots[i].settleClock(now, floor);
            }
        }
    }
}
