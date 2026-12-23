package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.util.IntObjectMap;

import java.util.HashMap;
import java.util.Map;

/**
 * Tells {@link com.rajozost.anticheat.core.tracking.Bodies} of the entities a modern server's client is pushed by: how
 * large each is ({@code EntityType.sized}, grown-up), also when that changes. One for each session, network thread only.
 */
final class BodySizes {

    /** The metadata field of a slime's and a phantom's size. */
    static final int SIZE_INDEX = 16;
    /** {@code LivingEntity} status of a ravager's roar, which throws every player near it on that player's client. */
    static final int ROAR = 69;
    private static final double ROAR_REACH = 4.0D;
    /** A boat pushes what comes within 0.2 of it ({@code AbstractBoat.tick}); this much more on each side. */
    private static final double BOAT_REACH = 0.21D;

    /** Name, width and height. */
    private static final String SIZES = "allay .35 .6 armadillo .7 .65 axolotl .75 .42 bat .5 .9 bee .7 .6 blaze .6 1.8 "
            + "bogged .6 1.99 breeze .6 1.77 camel 1.7 2.375 camel_husk 1.7 2.375 cat .6 .7 cave_spider .7 .5 "
            + "chicken .4 .7 cod .5 .3 copper_golem .49 .98 cow .9 1.4 creaking .9 2.7 creaking_transient .9 2.7 "
            + "creeper .6 1.7 dolphin .9 .6 donkey 1.3965 1.6 drowned .6 1.95 elder_guardian 1.9975 1.9975 "
            + "ender_dragon 16 8 enderman .6 2.9 endermite .4 .3 evoker .6 1.95 fox .6 .7 frog .5 .5 ghast 4 4 "
            + "giant 3.6 12 glow_squid .8 .8 goat .9 1.3 guardian .85 .85 happy_ghast 4 4 hoglin 1.3965 1.4 "
            + "horse 1.3965 1.6 husk .6 1.95 illusioner .6 1.95 iron_golem 1.4 2.7 llama .9 1.87 magma_cube .52 .52 "
            + "mannequin .6 1.8 mooshroom .9 1.4 mule 1.3965 1.6 nautilus .875 .95 ocelot .6 .7 panda 1.3 1.25 "
            + "parched .6 1.99 parrot .5 .9 phantom .9 .5 pig .9 .9 piglin .6 1.95 piglin_brute .6 1.95 pillager .6 1.95 "
            + "polar_bear 1.4 1.4 pufferfish .7 .7 rabbit .4 .5 ravager 1.95 2.2 salmon .7 .4 sheep .9 1.3 "
            + "silverfish .4 .3 skeleton .6 1.99 skeleton_horse 1.3965 1.6 slime .52 .52 sniffer 1.9 1.75 "
            + "snow_golem .7 1.9 spider 1.4 .9 squid .8 .8 stray .6 1.99 strider .9 1.7 tadpole .4 .3 "
            + "trader_llama .9 1.87 tropical_fish .5 .4 turtle 1.2 .4 vex .4 .8 villager .6 1.95 vindicator .6 1.95 "
            + "wandering_trader .6 1.95 warden .9 2.9 witch .6 1.95 wither .9 3.5 wither_skeleton .7 2.4 wolf .6 .85 "
            + "zoglin 1.3965 1.4 zombie .6 1.95 zombie_horse 1.3965 1.6 zombie_nautilus .875 .95 "
            + "zombie_villager .6 1.95 zombified_piglin .6 1.95 "
            // Opened, it is two blocks long, to any side.
            + "shulker 3 2";
    /** Half the width and the height of an entity a client is pushed by; an animal this table does not know is large. */
    private static final Map<EntityType, double[]> KNOWN = new HashMap<>();
    private static final double[] UNKNOWN = {1.0D, 3.0D};
    private static final double[] BOAT = {1.375D / 2.0D + BOAT_REACH, 0.5625D};
    /** It pushes nobody on the client, but what rides it does. */
    private static final double[] MINECART = {0.49D, 0.7D};

    static {
        String[] words = SIZES.split(" ");
        for (int i = 0; i < words.length; i += 3) {
            EntityType type = EntityTypes.getByName("minecraft:" + words[i]);
            if (type != null) {
                KNOWN.put(type, new double[]{Double.parseDouble(words[i + 1]) / 2.0D, Double.parseDouble(words[i + 2])});
            }
        }
        for (EntityType type : EntityTypes.values()) {
            String name = type.getName().getKey();
            if (name.endsWith("boat") || name.endsWith("raft")) {
                KNOWN.put(type, BOAT);
            } else if (name.endsWith("minecart")) {
                KNOWN.put(type, MINECART);
            } else if (type != EntityTypes.ARMOR_STAND && type.isInstanceOf(EntityTypes.LIVINGENTITY)) {
                KNOWN.putIfAbsent(type, UNKNOWN);
            }
        }
    }

    /** Those here whose size the server may still change. */
    private final IntObjectMap<EntityType> changing = new IntObjectMap<>(4);
    /** Scratch: where one is. */
    final double[] at = new double[3];

    /** Half the width and the height, or null for one that pushes no client. */
    static double[] size(EntityType type) {
        return KNOWN.get(type);
    }

    void spawned(ConnectionEvents sink, long now, int id, EntityType type, double x, double y, double z) {
        double[] size = size(type);
        if (size == null) {
            return;
        }
        sink.serverEntityBody(now, id, x, y, z, size[0], size[1]);
        if (type == EntityTypes.SLIME || type == EntityTypes.MAGMA_CUBE || type == EntityTypes.PHANTOM
                || type == EntityTypes.RAVAGER) {
            changing.put(id, type);
        } else {
            changing.remove(id);
        }
    }

    /** Whether {@link #resized} or {@link #status} wants to hear of it. */
    boolean changes(int id) {
        return changing.size() > 0 && changing.get(id) != null;
    }

    void resized(PlayerContext player, ConnectionEvents sink, long now, int id, int size) {
        EntityType type = changing.get(id);
        if (type == null || type == EntityTypes.RAVAGER || !player.bodies().place(id, at)) {
            return;
        }
        double[] one = size(type);
        double times = type == EntityTypes.PHANTOM ? 1.0D + 0.15D * size : size;
        sink.serverEntityBody(now, id, at[0], at[1], at[2], one[0] * times, one[1] * times);
    }

    void status(PlayerContext player, ConnectionEvents sink, long now, int id, int status) {
        if (status != ROAR || changing.get(id) != EntityTypes.RAVAGER || !player.bodies().place(id, at)) {
            return;
        }
        // As large as its roar reaches for as long as the client may be at it, then itself again.
        double[] size = size(EntityTypes.RAVAGER);
        sink.serverEntityBody(now, id, at[0], at[1] - ROAR_REACH, at[2], size[0] + ROAR_REACH, size[1] + 2.0D * ROAR_REACH);
        sink.serverEntityBody(now, id, at[0], at[1], at[2], size[0], size[1]);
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
