package com.rajozost.anticheat.live.client;

import java.util.List;
import java.util.Objects;

/**
 * What the client itself does with an item in its hand on a respawn anchor and on other blocks, as {@code
 * MultiPlayerGameMode.performUseItemOn} asks them: whether it swings, and how many it has left. AnchorAuraB's look-alike has
 * to do there what glowstone does.
 */
final class GlowstoneClicks {

    private static final int ITEMS = 10;
    private static final String[] BLOCKS = {"respawn_anchor[charges=0]", "obsidian", "stone", "crafting_table"};
    private static final String[] FACES = {"UP", "DOWN", "NORTH", "SOUTH", "WEST", "EAST"};
    /** An anchor takes glowstone on every side, the other two set it beside them, the table opens. */
    private static final int USED = 3 * FACES.length;

    private final Reach reach;
    private final RealClient client;

    private GlowstoneClicks(RealClient client) {
        this.client = client;
        this.reach = client.reach;
    }

    /** Adds what differs to {@code wrong}. */
    static void compare(RealClient client, Object glowstone, Object other, List<String> wrong)
            throws ReflectiveOperationException {
        GlowstoneClicks clicks = new GlowstoneClicks(client);
        int used = 0;
        for (String block : BLOCKS) {
            for (String face : FACES) {
                String real = clicks.on(block, face, glowstone);
                String now = clicks.on(block, face, other);
                used += real.endsWith(" " + (ITEMS - 1)) ? 1 : 0;
                if (!Objects.equals(real, now)) {
                    wrong.add("on " + block + " " + face + ": " + now + " instead of " + real);
                }
            }
        }
        if (used != USED) {
            wrong.add(used + " glowstone used instead of " + USED + ": the comparison proves nothing");
        }
    }

    /** The result of a click on that side, and the items left. */
    private String on(String block, String face, Object item) throws ReflectiveOperationException {
        client.blocks.clear();
        client.blocks.put(0, 64, 0, block);
        client.spawn(2.5D, 64D, 0.5D);
        Object hand = reach.constant("world.InteractionHand", "MAIN_HAND");
        Object stack = reach.call(item, "copyWithCount", ITEMS);
        client.call("setItemInHand", hand, stack);
        Object at = reach.type("world.phys.Vec3").getConstructor(double.class, double.class, double.class)
                .newInstance(0.5D, 64.5D, 0.5D);
        Object pos = reach.type("core.BlockPos").getConstructor(int.class, int.class, int.class).newInstance(0, 64, 0);
        Object hit = reach.type("world.phys.BlockHitResult").getConstructor(at.getClass(), reach.type("core.Direction"),
                pos.getClass(), boolean.class).newInstance(at, reach.constant("core.Direction", face), pos, false);
        Object state = client.blocks.state(pos);
        Object result = reach.call(state, "useItemOn", stack, client.level, client.player, hand, hit);
        if (result == reach.constant("world.InteractionResult", "TRY_WITH_EMPTY_HAND")) {
            result = reach.call(state, "useWithoutItem", client.level, client.player, hit);
        }
        Object left = stack;
        if (!(Boolean) reach.call(result, "consumesAction")) {
            result = reach.call(stack, "useOn", reach.type("world.item.context.UseOnContext").getConstructor(
                    reach.type("world.entity.player.Player"), reach.type("world.InteractionHand"), hit.getClass())
                    .newInstance(client.player, hand, hit));
            Object named = reach.method(result.getClass(), "heldItemTransformedTo", 0) == null ? null
                    : reach.call(result, "heldItemTransformedTo");
            left = named == null ? stack : named;
        }
        // 26.3+: an item's own use, unlike the anchor's, may name what the hand holds after it. The hand takes that.
        return String.valueOf(result).replaceAll(", itemContext=.*", "") + " " + reach.call(left, "getCount");
    }
}
