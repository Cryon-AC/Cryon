package com.rajozost.anticheat.live.client;

import java.util.List;
import java.util.Objects;

/**
 * What the client itself does with an item in either hand on the blocks where an end crystal can stand: whether it swings, and
 * how many it has left. CrystalAuraB's look-alike has to do there what a crystal does, whatever stands on the block.
 */
final class CrystalClicks {

    private static final double[] NOBODY = null;
    /** A crystal there, somebody in the middle of the block, and somebody a crystal has no room beside. */
    private static final double[] CRYSTAL = {-0.5D, 64D, -0.5D, 1.5D, 66D, 1.5D};
    private static final double[] BODY = {0.2D, 64D, 0.2D, 0.8D, 65.8D, 0.8D};
    private static final int ITEMS = 10;

    private final RealClient client;
    private final Reach reach;
    private final String hand;

    private CrystalClicks(RealClient client, String hand) {
        this.client = client;
        this.hand = hand;
        this.reach = client.reach;
    }

    /** Adds what differs to {@code wrong}. */
    static void compare(RealClient client, Object crystal, Object other, List<String> wrong) throws ReflectiveOperationException {
        new CrystalClicks(client, "MAIN_HAND").compare(crystal, other, wrong);
        new CrystalClicks(client, "OFF_HAND").compare(crystal, other, wrong);
    }

    private void compare(Object crystal, Object other, List<String> wrong) throws ReflectiveOperationException {
        int placed = 0;
        for (String block : new String[] {"obsidian", "bedrock"}) {
            for (double[] body : new double[][] {NOBODY, CRYSTAL, BODY}) {
                for (boolean above : new boolean[] {false, true}) {
                    String real = on(block, body, above, crystal);
                    String now = on(block, body, above, other);
                    placed += real.endsWith(" " + (ITEMS - 1)) ? 1 : 0;
                    if (!Objects.equals(real, now)) {
                        wrong.add(hand + " on " + block + (body == null ? "" : body == CRYSTAL ? " with a crystal" : " with somebody")
                                + (above ? " under a block" : "") + ": " + now + " instead of " + real);
                    }
                }
            }
        }
        if (placed != 2) {
            wrong.add(placed + " crystals placed instead of 2: the comparison proves nothing");
        }
    }

    /** The result of a click on the block's top, and the items left. */
    private String on(String block, double[] body, boolean above, Object item) throws ReflectiveOperationException {
        client.blocks.clear();
        client.blocks.put(0, 63, 0, block);
        if (above) {
            client.blocks.put(0, 64, 0, "stone");
        }
        client.spawn(2.5D, 64D, 0.5D);
        client.entities = box -> body != null && box[0] < body[3] && box[3] > body[0] && box[1] < body[4] && box[4] > body[1]
                && box[2] < body[5] && box[5] > body[2] ? List.of(client.player) : List.of();
        try {
            Object hand = reach.constant("world.InteractionHand", this.hand);
            Object stack = reach.call(item, "copyWithCount", ITEMS);
            client.call("setItemInHand", hand, stack);
            Object at = reach.type("world.phys.Vec3").getConstructor(double.class, double.class, double.class)
                    .newInstance(0.5D, 64D, 0.5D);
            Object pos = reach.type("core.BlockPos").getConstructor(int.class, int.class, int.class).newInstance(0, 63, 0);
            Object hit = reach.type("world.phys.BlockHitResult").getConstructor(at.getClass(), reach.type("core.Direction"),
                    pos.getClass(), boolean.class).newInstance(at, reach.constant("core.Direction", "UP"), pos, false);
            Object context = reach.type("world.item.context.UseOnContext").getConstructor(
                    reach.type("world.entity.player.Player"), reach.type("world.InteractionHand"), hit.getClass())
                    .newInstance(client.player, hand, hit);
            Object result = reach.call(stack, "useOn", context);
            return String.valueOf(result).replaceAll("\\[.*", "") + " " + reach.call(stack, "getCount");
        } finally {
            client.entities = box -> List.of();
        }
    }
}
