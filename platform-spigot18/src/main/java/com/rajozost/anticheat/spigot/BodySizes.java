package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.util.Vector3d;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.util.IntObjectMap;

/**
 * Tells {@link com.rajozost.anticheat.core.tracking.Bodies} of the entities a modern server's client is pushed by: how
 * large each is ({@link EntityBoxes}), also when that changes. One for each session, network thread only.
 */
final class BodySizes {

    /** {@code LivingEntity} status of a ravager's roar, which throws every player near it on that player's client. */
    static final int ROAR = 69;
    private static final double ROAR_REACH = 4.0D;

    private static final class Changing {
        final EntityType type;
        final double[] box;
        /** The metadata field of its size, or -1. */
        final int sizeIndex;

        Changing(EntityType type, double[] box, int sizeIndex) {
            this.type = type;
            this.box = box;
            this.sizeIndex = sizeIndex;
        }
    }

    /** Those here whose size the server may still change. */
    private final IntObjectMap<Changing> changing = new IntObjectMap<>(4);
    /** Scratch: where one is. */
    final double[] at = new double[3];

    /** {@code protocol}: the client's. */
    void spawned(ConnectionEvents sink, long now, int id, EntityType type, Vector3d where, EntityBoxes boxes,
                 int protocol) {
        double[] box = boxes.of(type, protocol);
        if (box == null) {
            return;
        }
        body(sink, now, id, type, where.getX(), where.getY(), where.getZ(), box[0], box[1]);
        int sizeIndex = boxes.sizeIndex(type);
        if (sizeIndex != -1 || type == EntityTypes.RAVAGER) {
            changing.put(id, new Changing(type, box, sizeIndex));
        } else {
            changing.remove(id);
        }
    }

    /** Whether {@link #resized} or {@link #status} wants to hear of it. */
    boolean changes(int id) {
        return changing.size() > 0 && changing.get(id) != null;
    }

    /** The server wrote {@code size} into the metadata field {@code index} of an entity. */
    void resized(PlayerContext player, ConnectionEvents sink, long now, int id, int index, int size) {
        Changing one = changing.get(id);
        if (one == null || index != one.sizeIndex || !player.bodies().place(id, at)) {
            return;
        }
        double times = one.type == EntityTypes.PHANTOM ? 1.0D + 0.15D * size : size;
        body(sink, now, id, one.type, at[0], at[1], at[2], one.box[0] * times, one.box[1] * times);
    }

    private static void body(ConnectionEvents sink, long now, int id, EntityType type, double x, double y, double z,
                             double halfWidth, double height) {
        sink.serverEntityBody(now, id, x, y, z, halfWidth, height);
        if (EntityBoxes.onlyPushes(type)) {
            sink.serverEntityPushes(now, id);
        } else if (type.isInstanceOf(EntityTypes.BOAT)) {
            sink.serverEntityBoat(now, id, (float) (halfWidth - EntityBoxes.BOAT_REACH));
        }
    }

    void status(PlayerContext player, ConnectionEvents sink, long now, int id, int status) {
        Changing one = status == ROAR ? changing.get(id) : null;
        if (one == null || one.type != EntityTypes.RAVAGER || !player.bodies().place(id, at)) {
            return;
        }
        // As large as its roar reaches for as long as the client may be at it, then itself again.
        double[] box = one.box;
        sink.serverEntityBody(now, id, at[0], at[1] - ROAR_REACH, at[2], box[0] + ROAR_REACH, box[1] + 2.0D * ROAR_REACH);
        sink.serverEntityBody(now, id, at[0], at[1], at[2], box[0], box[1]);
    }

    void removed(int[] ids) {
        if (changing.size() > 0) {
            for (int id : ids) {
                changing.remove(id);
            }
        }
    }

    void clear() {
        changing.clear();
    }
}
