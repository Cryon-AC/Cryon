package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.HashMap;
import java.util.Map;

/**
 * Around what place a client is pushed or stopped by each type of entity, as large as the server says that one is
 * ({@link com.rajozost.anticheat.spigot.engine.ServerEngine#entitySizes}), grown-up.
 */
final class EntityBoxes {

    /** A boat pushes what comes within 0.2 of it ({@code AbstractBoat.tick}); this much more on each side. */
    private static final double BOAT_REACH = 0.21D;
    /** Opened, a shulker is two blocks long, to any side. */
    private static final double SHULKER_REACH = 1.0D;
    /** Half the width and the height of one the server does not tell of: as large as most. */
    private static final double[] UNKNOWN = {1.0D, 3.0D};

    /** The metadata fields every mob has. */
    private static final int MOB_FIELDS = 16;

    /** What ViaBackwards shows a client that does not know it instead, of those that are larger. */
    private static final class Shown {
        /** The first release that knows it. */
        final int since;
        final EntityType as;

        Shown(int since, EntityType as) {
            this.since = since;
            this.as = as;
        }
    }

    private static final Map<EntityType, Shown> SHOWN = new HashMap<>();

    static {
        SHOWN.put(EntityTypes.WARDEN, new Shown(Protocols.V1_19, EntityTypes.IRON_GOLEM));
        SHOWN.put(EntityTypes.TADPOLE, new Shown(Protocols.V1_19, EntityTypes.PUFFERFISH));
        SHOWN.put(EntityTypes.SNIFFER, new Shown(Protocols.V1_19_4, EntityTypes.RAVAGER));
        SHOWN.put(EntityTypes.BREEZE, new Shown(Protocols.V1_20_3, EntityTypes.BLAZE));
        SHOWN.put(EntityTypes.ARMADILLO, new Shown(Protocols.V1_20_5, EntityTypes.COW));
        SHOWN.put(EntityTypes.CREAKING, new Shown(Protocols.V1_21_2, EntityTypes.WARDEN));
    }

    private final Map<EntityType, double[]> boxes = new HashMap<>();
    /** The metadata field of a slime's size: from 26.2 on it is a mob with an age. */
    private final int cubeSize;

    EntityBoxes(int serverProtocol, Map<String, double[]> sizes) {
        cubeSize = serverProtocol >= Protocols.V26_2 ? MOB_FIELDS + 2 : MOB_FIELDS;
        for (EntityType type : EntityTypes.values()) {
            double reach = reach(type);
            if (reach >= 0.0D) {
                double[] size = sizes.get(type.getName().toString());
                boxes.put(type, size == null ? UNKNOWN : new double[]{size[0] / 2.0D + reach,
                        size[1] + (type == EntityTypes.SHULKER ? SHULKER_REACH : 0.0D)});
            }
        }
    }

    /** How far to its sides it reaches beyond its box, or -1 for one that neither meets a client nor carries one who does. */
    private static double reach(EntityType type) {
        if (type == EntityTypes.SHULKER) {
            return SHULKER_REACH;
        }
        if (type.isInstanceOf(EntityTypes.BOAT)) {
            return BOAT_REACH;
        }
        // A minecart pushes nobody on the client, but what rides it does.
        return type.isInstanceOf(EntityTypes.MINECART_ABSTRACT)
                || type != EntityTypes.ARMOR_STAND && type.isInstanceOf(EntityTypes.LIVINGENTITY) ? 0.0D : -1.0D;
    }

    /** Half the width and the height, or null for one that meets no client. {@code protocol}: the client's. */
    double[] of(EntityType type, int protocol) {
        double[] box = boxes.get(type);
        Shown shown = box == null ? null : SHOWN.get(type);
        if (shown == null || protocol >= shown.since) {
            return box;
        }
        double[] other = of(shown.as, protocol);
        return new double[]{Math.max(box[0], other[0]), Math.max(box[1], other[1])};
    }

    /**
     * Whether it does no more to a client than push it as another player does ({@code LivingEntity.pushEntities}). A
     * shulker and a happy ghast stand in its way, a ravager throws it, and a dragon and a cube are more than one box.
     */
    static boolean onlyPushes(EntityType type) {
        return type.isInstanceOf(EntityTypes.LIVINGENTITY) && type != EntityTypes.SHULKER
                && type != EntityTypes.HAPPY_GHAST && type != EntityTypes.RAVAGER && type != EntityTypes.ENDER_DRAGON
                && type != EntityTypes.SULFUR_CUBE;
    }

    /** The metadata field that says how large one is, or -1 for a type that is always as large. */
    int sizeIndex(EntityType type) {
        return type == EntityTypes.SLIME || type == EntityTypes.MAGMA_CUBE || type == EntityTypes.SULFUR_CUBE ? cubeSize
                : type == EntityTypes.PHANTOM ? MOB_FIELDS : -1;
    }
}
