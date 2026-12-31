package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.HashMap;
import java.util.Map;

/** What a player may sit on, by its type: who moves it, how large it is and how fast it goes. */
final class VehicleTypes {

    /** The first metadata field of a mob that can be an adult's age, which every mount has up to 1.21.4. */
    private static final int MOUNT_FIELDS = 17;

    static final class Type {
        /** One of {@code ConnectionEvents.VEHICLE_}. */
        final int kind;
        final float width;
        final float height;
        /** The {@code movement_speed} it is made with. */
        final double plainSpeed;
        /** What it makes of its {@code movement_speed}. */
        final double times;
        /** The metadata field of its saddle, or -1: from 1.21.5 on it wears it. */
        final int saddleIndex;
        /** The metadata field of how long its rider's stick makes it faster, or -1. */
        final int boostIndex;

        private Type(int kind, double[] size, double plainSpeed, double times, int saddleIndex, int boostIndex) {
            this.kind = kind;
            this.width = (float) size[0];
            this.height = (float) size[1];
            this.plainSpeed = plainSpeed;
            this.times = times;
            this.saddleIndex = saddleIndex;
            this.boostIndex = boostIndex;
        }

        boolean mount() {
            return kind == ConnectionEvents.VEHICLE_HORSE || kind == ConnectionEvents.VEHICLE_PIG
                    || kind == ConnectionEvents.VEHICLE_STRIDER;
        }
    }

    private static final Type STILL = new Type(ConnectionEvents.VEHICLE_NONE, new double[2], 0.0D, 0.0D, -1, -1);

    private final Map<EntityType, Type> types = new HashMap<>();
    /** Mounts wear their saddle. */
    final boolean worn;

    /** {@code sizes}: {@link com.rajozost.anticheat.spigot.engine.ServerEngine#entitySizes}. */
    VehicleTypes(int serverProtocol, Map<String, double[]> sizes) {
        worn = serverProtocol >= Protocols.V1_21_5;
        for (EntityType type : EntityTypes.values()) {
            if (type.isInstanceOf(EntityTypes.MINECART_ABSTRACT) || type == EntityTypes.ARMOR_STAND) {
                types.put(type, STILL);
            } else if (type.isInstanceOf(EntityTypes.BOAT)) {
                put(type, sizes, ConnectionEvents.VEHICLE_BOAT, 0.0D, 0.0D, -1, -1);
            }
        }
        for (EntityType horse : new EntityType[]{EntityTypes.HORSE, EntityTypes.DONKEY, EntityTypes.MULE,
                EntityTypes.SKELETON_HORSE, EntityTypes.ZOMBIE_HORSE}) {
            put(horse, sizes, ConnectionEvents.VEHICLE_HORSE, 0.225D, 1.0D, MOUNT_FIELDS, -1);
        }
        // A pig's saddle came before it, and from 26.1 on every animal says whether its age is locked.
        int boost = serverProtocol >= Protocols.V26_1 ? MOUNT_FIELDS + 1 : MOUNT_FIELDS;
        put(EntityTypes.PIG, sizes, ConnectionEvents.VEHICLE_PIG, 0.25D, 0.225D, MOUNT_FIELDS,
                worn ? boost : MOUNT_FIELDS + 1);
        put(EntityTypes.STRIDER, sizes, ConnectionEvents.VEHICLE_STRIDER, 0.175D, 0.55D, MOUNT_FIELDS + 2, boost);
    }

    /** One whose size the server does not tell is not followed. */
    private void put(EntityType type, Map<String, double[]> sizes, int kind, double speed, double times, int saddle,
                     int boost) {
        double[] size = sizes.get(type.getName().toString());
        if (size != null) {
            types.put(type, new Type(kind, size, speed, times, worn ? -1 : saddle, boost));
        }
    }

    /** Null for one that is not followed: whether its rider steers it is not known. */
    Type of(EntityType type) {
        return types.get(type);
    }
}
