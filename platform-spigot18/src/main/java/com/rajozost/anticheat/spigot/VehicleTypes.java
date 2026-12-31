package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.attribute.Attribute;
import com.github.retrooper.packetevents.protocol.attribute.Attributes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.HashMap;
import java.util.Map;

/** What a player may sit on, by its type: who moves it, how large it is and how fast it goes. */
final class VehicleTypes {

    /** The first metadata field of a mob that can be an adult's age, which every mount has up to 1.21.4. */
    private static final int MOUNT_FIELDS = 17;
    /** The least a mount steps with a player in the saddle. */
    static final double RIDDEN_STEP = 1.0D;
    /** {@code AbstractHorse}: the {@code jump_strength} it is made with. */
    private static final double PLAIN_JUMP = 0.7D;

    /** Made here, and not changed after that. */
    static final class Type {
        /** One of {@code ConnectionEvents.VEHICLE_}. */
        final int kind;
        final float width;
        final float height;
        /** The attribute that says how fast it is, and what it is made with. */
        Attribute speedAttribute = Attributes.MOVEMENT_SPEED;
        double plainSpeed;
        /** What it makes of its speed. */
        double times = 1.0D;
        /** {@code LivingEntity.maxUpStep} with a player in the saddle, and {@code jump_strength}, as it is made. */
        double plainStep = RIDDEN_STEP;
        double plainJump = PLAIN_JUMP;
        /** Where it wears what it is steered by. */
        EquipmentSlot reins = EquipmentSlot.SADDLE;
        /** The metadata field of its saddle, or -1: from 1.21.5 on it wears it. */
        int saddleIndex = -1;
        /** The metadata field of how long its rider's stick makes it faster, or -1. */
        int boostIndex = -1;
        /** The metadata field that says it stays where it is, or -1. */
        int stillIndex = -1;

        private Type(int kind, double[] size) {
            this.kind = kind;
            this.width = (float) size[0];
            this.height = (float) size[1];
        }

        private Type speed(double plain, double times) {
            this.plainSpeed = plain;
            this.times = times;
            return this;
        }

        boolean mount() {
            return kind != ConnectionEvents.VEHICLE_NONE && kind != ConnectionEvents.VEHICLE_BOAT;
        }
    }

    private static final Type STILL = new Type(ConnectionEvents.VEHICLE_NONE, new double[2]);

    private final Map<EntityType, Type> types = new HashMap<>();
    /** Mounts wear their saddle. */
    private final boolean worn;

    /** {@code sizes}: {@link com.rajozost.anticheat.spigot.engine.ServerEngine#entitySizes}. */
    VehicleTypes(int serverProtocol, Map<String, double[]> sizes) {
        worn = serverProtocol >= Protocols.V1_21_5;
        // From 26.1 on every animal says whether its age is locked, before what is its own.
        int own = serverProtocol >= Protocols.V26_1 ? MOUNT_FIELDS + 1 : MOUNT_FIELDS;
        for (EntityType type : EntityTypes.values()) {
            if (type.isInstanceOf(EntityTypes.MINECART_ABSTRACT) || type == EntityTypes.ARMOR_STAND) {
                types.put(type, STILL);
            } else if (type.isInstanceOf(EntityTypes.BOAT)) {
                put(type, sizes, ConnectionEvents.VEHICLE_BOAT);
            }
        }
        for (EntityType horse : new EntityType[]{EntityTypes.HORSE, EntityTypes.DONKEY, EntityTypes.MULE,
                EntityTypes.SKELETON_HORSE, EntityTypes.ZOMBIE_HORSE}) {
            put(horse, sizes, ConnectionEvents.VEHICLE_HORSE).speed(0.225D, 1.0D).saddleIndex = saddle(MOUNT_FIELDS);
        }
        for (EntityType camel : new EntityType[]{EntityTypes.CAMEL, EntityTypes.CAMEL_HUSK}) {
            Type type = put(camel, sizes, ConnectionEvents.VEHICLE_CAMEL).speed(0.09F, 1.0D);
            type.saddleIndex = saddle(MOUNT_FIELDS);
            type.plainStep = 1.5D;
            type.plainJump = 0.42F;
        }
        Type pig = put(EntityTypes.PIG, sizes, ConnectionEvents.VEHICLE_PIG).speed(0.25D, 0.225D);
        pig.saddleIndex = saddle(MOUNT_FIELDS);
        pig.boostIndex = worn ? own : MOUNT_FIELDS + 1; // after its saddle
        Type strider = put(EntityTypes.STRIDER, sizes, ConnectionEvents.VEHICLE_STRIDER).speed(0.175D, 0.55D);
        strider.saddleIndex = saddle(MOUNT_FIELDS + 2);
        strider.boostIndex = own;
        Type ghast = put(EntityTypes.HAPPY_GHAST, sizes, ConnectionEvents.VEHICLE_GHAST).speed(0.05D, 1.0D);
        ghast.speedAttribute = Attributes.FLYING_SPEED;
        ghast.reins = EquipmentSlot.BODY;
        ghast.stillIndex = own + 1;
        put(EntityTypes.NAUTILUS, sizes, ConnectionEvents.VEHICLE_NAUTILUS).speed(1.0D, 1.0D);
        put(EntityTypes.ZOMBIE_NAUTILUS, sizes, ConnectionEvents.VEHICLE_NAUTILUS).speed(1.1D, 1.0D);
    }

    private int saddle(int index) {
        return worn ? -1 : index;
    }

    /** One whose size the server does not tell is not followed: an older server does not have it. */
    private Type put(EntityType type, Map<String, double[]> sizes, int kind) {
        double[] size = sizes.get(type.getName().toString());
        if (size == null) {
            return new Type(kind, new double[2]);
        }
        Type made = new Type(kind, size);
        types.put(type, made);
        return made;
    }

    /** Null for one that is not followed: whether its rider steers it is not known. */
    Type of(EntityType type) {
        return types.get(type);
    }
}
