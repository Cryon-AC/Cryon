package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.sim.LookalikeTotems;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * AutoTotemB's look-alike totem, read out of the plugin's packet by the client itself: the same picture, name, rarity,
 * tooltip and size as a real one, of the same class, so using it does the same nothing. Only what saves its holder is
 * missing, and the server does that.
 */
final class Lookalikes {

    /** The off hand in {@code Inventory}. */
    private static final int OFF_HAND = 40;
    private static final String SAVES = "minecraft:death_protection";

    /** The name, the stack's size and the picture tell a bare compass from a totem: a comparison that misses them proves nothing. */
    private static final int BARE = 3;

    private final RealClient client;
    private final Reach reach;
    private final Object registries;
    private final Iterable<?> components;

    private Lookalikes(RealClient client) throws ReflectiveOperationException {
        this.client = client;
        this.reach = client.reach;
        Class<?> all = reach.type("core.registries.BuiltInRegistries");
        this.registries = reach.callStatic(reach.type("core.RegistryAccess"), "fromRegistryOfRegistries",
                Reach.field(all, "REGISTRY").get(null));
        this.components = (Iterable<?>) Reach.field(all, "DATA_COMPONENT_TYPE").get(null);
        if (Reach.field(all, "DATA_COMPONENT_INITIALIZERS") != null) {
            // 26.x: an item's own components come with the registries the server sends.
            Class<?> vanilla = reach.type("data.registries.VanillaRegistries");
            Object lookup = reach.callStatic(vanilla,
                    reach.method(vanilla, "createLookup", 0) != null ? "createLookup" : "createWorldLookup");
            for (Object pending : (Iterable<?>) reach.call(Reach.field(all, "DATA_COMPONENT_INITIALIZERS").get(null),
                    "build", lookup)) {
                reach.call(pending, "apply");
            }
        }
    }

    static final String SAME = "same";

    /** What a player could tell them apart by, {@link #SAME} if nothing; empty for a release that gets none. */
    static List<String> compare(RealClient client) throws ReflectiveOperationException {
        if (LookalikeTotems.packet(client.protocol, true, 0) == null) {
            return List.of(); // TotemBaitTest: no server of this protocol writes one
        }
        List<String> wrong = new Lookalikes(client).compare();
        return wrong.isEmpty() ? List.of(SAME) : wrong;
    }

    private List<String> compare() throws ReflectiveOperationException {
        Object vanilla = reach.call(reach.constant("world.item.Items", "TOTEM_OF_UNDYING"), "getDefaultInstance");
        List<String> bare = new ArrayList<>();
        compare(vanilla, reach.call(reach.constant("world.item.Items", "RECOVERY_COMPASS"), "getDefaultInstance"), 2, bare);
        List<String> wrong = new ArrayList<>();
        if (bare.size() < BARE) {
            wrong.add("a compass as it comes differs from a totem only in " + bare);
        }
        Object[] seen = new Object[4];
        for (int i = 0; i < seen.length; i++) {
            seen[i] = item(i >= 2, i % 2, wrong);
            boolean same = Boolean.TRUE.equals(reach.callStatic(vanilla.getClass(), "isSameItem", vanilla, seen[i]));
            if (same == i >= 2) {
                wrong.add("item " + i + " is " + seen[i]);
            }
            compare(vanilla, seen[i], i, wrong);
        }
        for (int i = 0; i < seen.length; i++) {
            for (int k = 0; k < i; k++) {
                // An item dips when it is another: every window has to.
                if (Boolean.TRUE.equals(reach.callStatic(vanilla.getClass(), "matches", seen[i], seen[k]))) {
                    wrong.add("no change from " + k + " to " + i);
                }
            }
        }
        return wrong;
    }

    private Object item(boolean lookalike, int look, List<String> wrong) throws ReflectiveOperationException {
        ClassLoader loader = reach.type("world.item.ItemStack").getClassLoader();
        byte[] bytes = LookalikeTotems.packet(client.protocol, lookalike, look);
        Class<?> bytebuf = Class.forName("io.netty.buffer.ByteBuf", true, loader);
        Object raw = Class.forName("io.netty.buffer.Unpooled", true, loader).getMethod("wrappedBuffer", byte[].class)
                .invoke(null, (Object) bytes);
        Object buf = reach.type("network.RegistryFriendlyByteBuf").getConstructor(bytebuf, reach.type("core.RegistryAccess"))
                .newInstance(raw, registries);
        Object codec = reach.constant("network.protocol.game.ClientboundSetPlayerInventoryPacket", "STREAM_CODEC");
        Object packet = reach.call(codec, "decode", buf);
        if ((Integer) reach.call(packet, "slot") != OFF_HAND
                || (Integer) bytebuf.getMethod("readableBytes").invoke(raw) != 0) {
            wrong.add("the packet of item " + look + " is not read as it was written");
        }
        return reach.call(packet, "contents");
    }

    private void compare(Object totem, Object other, int i, List<String> wrong) throws ReflectiveOperationException {
        for (String look : new String[] {"getHoverName", "getRarity", "getMaxStackSize", "getCount", "hasFoil", "isBarVisible",
            "getUseAnimation"}) {
            same(look, reach.call(totem, look), reach.call(other, look), i, wrong);
        }
        same("class", reach.call(totem, "getItem").getClass(), reach.call(other, "getItem").getClass(), i, wrong);
        Object plain = reach.constant("world.item.TooltipFlag", "NORMAL");
        Object nothing = reach.constant("world.item.Item$TooltipContext", "EMPTY");
        same("tooltip", reach.call(totem, "getTooltipLines", nothing, null, plain),
                reach.call(other, "getTooltipLines", nothing, null, plain), i, wrong);
        for (Object type : components) {
            String name = type.toString();
            if (!(i >= 2 && name.equals(SAVES)) && !(i % 2 == 1 && name.equals("minecraft:repair_cost"))) {
                same(name, reach.call(totem, "get", type), reach.call(other, "get", type), i, wrong);
            }
        }
    }

    private static void same(String what, Object totem, Object other, int i, List<String> wrong) {
        if (!Objects.equals(totem, other)) {
            wrong.add(what + " of item " + i + ": " + other + " instead of " + totem);
        }
    }
}
