package com.rajozost.anticheat.live.client;

import java.util.List;
import java.util.function.Function;

/** The block entities of a scene's geysers (26.2+), which push the client's own player after it ticked. */
final class Geysers {

    private final RealClient client;
    private Object ticker;

    Geysers(RealClient client) {
        this.client = client;
    }

    /** {@code Level.tickBlockEntities}, for {@code pushed} alone: the player, or what it rides. */
    void tick(Object pushed) throws ReflectiveOperationException {
        if (client.blocks.geysers.isEmpty()) {
            return;
        }
        if (ticker == null) {
            ticker = client.reach.constant("world.level.block.entity.PotentSulfurBlockEntity", "LAUNCH_ENTITY_TICKER");
        }
        Function<double[], List<Object>> others = client.entities;
        client.entities = box -> meets(pushed, box) ? List.of(pushed) : List.of();
        try {
            for (int[] at : client.blocks.geysers.values()) {
                Object position = client.reach.type("core.BlockPos").getConstructor(int.class, int.class, int.class)
                        .newInstance(at[0], at[1], at[2]);
                client.reach.call(ticker, "tick", client.level, position, client.blocks.state(position), null);
            }
        } finally {
            client.entities = others;
        }
    }

    /** {@code AABB.intersects}. */
    private boolean meets(Object pushed, double[] box) {
        try {
            double[] own = RealClient.box(client.reach.call(pushed, "getBoundingBox"));
            return own[0] < box[3] && own[3] > box[0] && own[1] < box[4] && own[4] > box[1] && own[2] < box[5]
                    && own[5] > box[2];
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
