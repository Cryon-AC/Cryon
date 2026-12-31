package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.sim.ClientEntityView;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.live.net.Buf;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Another player as a 1.21.11 client shows it ({@code RemotePlayer}): its interpolated position, and the box of its pose
 * and scale. A pose is in the box as soon as its packet is handled, a scale from the player's next tick on.
 */
final class ModernPlayer {

    /** {@code EntityDataSerializers} ids of the fields before the pose. */
    private static final int BYTE = 0;
    private static final int INT = 1;
    private static final int OPTIONAL_COMPONENT = 6;
    private static final int BOOLEAN = 8;
    private static final int POSE = 20;
    /** {@code Pose} ids. A sleeper keeps the standing box here: no fighter sleeps. */
    static final int CROUCHING = 5;
    static final int FALL_FLYING = 1;
    static final int SPIN_ATTACK = 4;
    static final int SWIMMING = 3;

    /** The upper half of the UUID of every boat the tests summon. */
    static final long BOAT = 0xB0A7L;

    final UUID uuid;
    final ClientEntityView view;
    private int pose;
    private float scale = 1.0F;
    private float nextScale = 1.0F;
    /** {@code EntityType}'s, of a mob; 0: a player. */
    private float width;
    private float height;
    /** A boat: it stands in the way as well. */
    private boolean boat;
    /** Who sits in it, in this order. */
    private final List<ModernPlayer> riders = new ArrayList<>();
    private boolean rides;

    ModernPlayer(UUID uuid, double x, double y, double z) {
        this(uuid, false, x, y, z);
    }

    private ModernPlayer(UUID uuid, boolean mob, double x, double y, double z) {
        this.uuid = uuid;
        view = new ClientEntityView(com.rajozost.anticheat.live.net.Connection.BOTS, mob, 0L);
        view.spawnAt(x, y, z);
    }

    /** The only mob in the tests: a grown cow. */
    static ModernPlayer cow(UUID uuid, double x, double y, double z) {
        ModernPlayer cow = new ModernPlayer(uuid, true, x, y, z);
        cow.width = 0.9F;
        cow.height = 1.4F;
        return cow;
    }

    /** What else is spawned: a cow, or by its {@link #BOAT} a boat. */
    static ModernPlayer other(UUID uuid, double x, double y, double z) {
        ModernPlayer other = cow(uuid, x, y, z);
        if (uuid.getMostSignificantBits() == BOAT) {
            other.width = 1.375F;
            other.height = 0.5625F;
            other.boat = true;
        }
        return other;
    }

    boolean boat() {
        return boat;
    }

    /**
     * The box that a player it meets is pushed out of: a boat's is wider, and it pushes nobody whose feet are above its
     * own ({@code AbstractBoat.tick} and {@code push}).
     */
    Aabb pushing() {
        Aabb b = box();
        return boat ? b.set(b.minX - 0.2D, b.minY + 0.01D, b.minZ - 0.2D, b.maxX + 0.2D, Math.nextUp(b.minY), b.maxZ + 0.2D)
                : b;
    }

    void scale(double value) {
        nextScale = (float) value;
    }

    void data(Buf in) {
        int told = pose(in);
        pose = told == -1 ? pose : told;
    }

    /** {@code ClientboundSetEntityDataPacket} after the id: the pose, field 6 of every entity, or -1 without one. */
    static int pose(Buf in) {
        for (int field = in.readUnsignedByte(); field <= 6; field = in.readUnsignedByte()) {
            int serializer = in.readVarInt();
            if (serializer == POSE) {
                return in.readVarInt();
            } else if (serializer == BYTE || serializer == BOOLEAN) {
                in.readByte();
            } else if (serializer == INT) {
                in.readVarInt();
            } else if (serializer != OPTIONAL_COMPONENT || in.readBoolean()) {
                throw new IllegalStateException("entity data field " + field + " with serializer " + serializer);
            }
        }
        return -1;
    }

    void tick() {
        scale = nextScale;
        view.tick();
    }

    /** {@code ClientPacketListener.handleSetEntityPassengersPacket}: these ride it from now on, and nobody else. */
    void carries(List<ModernPlayer> now) {
        riders.forEach(r -> r.rides = false);
        riders.clear();
        riders.addAll(now);
        riders.forEach(r -> r.rides = true);
    }

    boolean rides() {
        return rides;
    }

    List<ModernPlayer> riders() {
        return riders;
    }

    /** A boat's riders, once it and they ticked ({@code AbstractBoat.getPassengerAttachmentPoint}); it faces south. */
    void seats() {
        for (int i = 0; i < riders.size(); i++) {
            double front = riders.size() == 1 ? 0.0D : i == 0 ? 0.4F : -0.4F;
            riders.get(i).view.spawnAt(view.x, view.y + height / 3.0F, view.z + front);
        }
    }

    /** {@code EntityDimensions.makeBoundingBox}. */
    Aabb box() {
        float half = (width == 0.0F ? 0.6F : width) * scale / 2.0F;
        float height = this.height != 0.0F ? this.height * scale : (pose == CROUCHING ? 1.5F : pose == SWIMMING || pose == FALL_FLYING || pose == SPIN_ATTACK ? 0.6F : 1.8F) * scale;
        return new Aabb().set(view.x - half, view.y, view.z - half, view.x + half, view.y + height, view.z + half);
    }
}
