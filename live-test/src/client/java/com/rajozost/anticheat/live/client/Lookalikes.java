package com.rajozost.anticheat.live.client;

import com.rajozost.anticheat.core.sim.LookalikeItems;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * AutoTotemB's, CrystalAuraB's and AnchorAuraB's look-alikes, read out of the plugin's packets by the client itself: the same picture, name,
 * rarity, tooltip and size as the real item's. A totem's does the same nothing when used, being of the same class; what is
 * missing is what saves its holder, and the server does that. The crystals' does the same on the blocks where a crystal
 * can stand ({@link CrystalClicks}), the glowstone's on an anchor and wherever glowstone can be placed ({@link
 * GlowstoneClicks}).
 */
final class Lookalikes {

    /** The off hand in {@code Inventory}. */
    private static final int OFF_HAND = 40;
    private static final String SAVES = "minecraft:death_protection";
    /** 26.4+: what a dispenser does with it. Only the server's dispensers ask, and the server has the real crystals. */
    private static final String DISPENSED = "minecraft:dispense_behavior";

    /** Name, stack size and picture tell the bare item from the real one: a comparison that misses them proves nothing. */
    private static final int BARE = 3;

    /** Name in {@link LookalikeItems}, the item, what takes its place, and how many. */
    private static final String[][] ITEMS = {
        {LookalikeItems.TOTEM, "TOTEM_OF_UNDYING", "RECOVERY_COMPASS", "1"},
        {LookalikeItems.CRYSTALS, "END_CRYSTAL", "ARMOR_STAND", "10"},
        {LookalikeItems.GLOWSTONE, "GLOWSTONE", "ITEM_FRAME", "10"}};

    private final RealClient client;
    /** Of {@link #ITEMS}. */
    private final String[] item;
    private final boolean totem;
    /** {@link LookalikeItems#KIT}, or nothing. */
    private final String kit;
    private final Reach reach;
    private final Object registries;
    private final Iterable<?> components;

    private Lookalikes(RealClient client, String[] item, String kit, Object registries) throws ReflectiveOperationException {
        this.client = client;
        this.item = item;
        this.totem = item == ITEMS[0];
        this.kit = kit;
        this.reach = client.reach;
        this.registries = registries;
        this.components = (Iterable<?>) Reach.field(reach.type("core.registries.BuiltInRegistries"), "DATA_COMPONENT_TYPE")
                .get(null);
    }

    private static Object registries(Reach reach) throws ReflectiveOperationException {
        Class<?> all = reach.type("core.registries.BuiltInRegistries");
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
        return reach.callStatic(reach.type("core.RegistryAccess"), "fromRegistryOfRegistries",
                Reach.field(all, "REGISTRY").get(null));
    }

    static final String SAME = "same";

    /** What a player could tell them apart by, {@link #SAME} if nothing; empty for a release that gets none. */
    static List<String> compare(RealClient client) throws ReflectiveOperationException {
        if (LookalikeItems.packet(LookalikeItems.TOTEM, client.protocol, true, 0) == null) {
            return List.of(); // LookalikesTest: no server of this protocol writes one
        }
        Object registries = registries(client.reach);
        client.answers.put("Level.registryAccess", registries);
        client.answers.put("ClientLevel.registryAccess", registries); // 26.4+: a block's sounds
        List<String> wrong = new ArrayList<>();
        for (String[] item : ITEMS) {
            for (String kit : new String[] {"", LookalikeItems.KIT}) {
                for (String line : new Lookalikes(client, item, kit, registries).compare()) {
                    wrong.add(kit + item[0] + ": " + line);
                }
            }
        }
        return wrong.isEmpty() ? List.of(SAME) : wrong;
    }

    private List<String> compare() throws ReflectiveOperationException {
        int amount = Integer.parseInt(item[3]);
        Object vanilla = stack(item[1], amount);
        List<String> bare = new ArrayList<>();
        compare(vanilla, stack(item[2], amount), 2, bare);
        List<String> wrong = new ArrayList<>();
        if (!kit.isEmpty()) {
            Object plain = vanilla;
            vanilla = read(false, 0, wrong);
            bare.clear();
            compare(plain, vanilla, 0, bare);
        }
        if (bare.size() < BARE) {
            wrong.add("the other item as it comes differs only in " + bare);
        }
        Object[] seen = new Object[4];
        for (int i = 0; i < seen.length; i++) {
            seen[i] = read(i >= 2, i % 2, wrong);
            boolean same = Boolean.TRUE.equals(reach.callStatic(vanilla.getClass(), "isSameItem", vanilla, seen[i]));
            if (same == i >= 2) {
                wrong.add("item " + i + " is " + seen[i]);
            }
            compare(vanilla, seen[i], i, wrong);
            if (item == ITEMS[1]) {
                CrystalClicks.compare(client, vanilla, seen[i], wrong);
            } else if (item == ITEMS[2]) {
                GlowstoneClicks.compare(client, vanilla, seen[i], wrong);
            }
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

    private Object stack(String item, int amount) throws ReflectiveOperationException {
        return reach.type("world.item.ItemStack").getConstructor(reach.type("world.level.ItemLike"), int.class)
                .newInstance(reach.constant("world.item.Items", item), amount);
    }

    private Object read(boolean lookalike, int look, List<String> wrong) throws ReflectiveOperationException {
        ClassLoader loader = reach.type("world.item.ItemStack").getClassLoader();
        byte[] bytes = LookalikeItems.packet(kit + item[0], client.protocol, lookalike, look);
        Class<?> bytebuf = Class.forName("io.netty.buffer.ByteBuf", true, loader);
        Object raw = Class.forName("io.netty.buffer.Unpooled", true, loader).getMethod("wrappedBuffer", byte[].class)
                .invoke(null, (Object) bytes);
        Object buf = reach.type("network.RegistryFriendlyByteBuf").getConstructor(bytebuf, reach.type("core.RegistryAccess"))
                .newInstance(raw, registries);
        Object codec = reach.constant("network.protocol.game.ClientboundSetPlayerInventoryPacket", "STREAM_CODEC");
        Object packet = reach.call(codec, "decode", buf);
        if ((Integer) reach.call(packet, "slot") != (totem ? OFF_HAND : 0)
                || (Integer) bytebuf.getMethod("readableBytes").invoke(raw) != 0) {
            wrong.add("the packet of item " + look + " is not read as it was written");
        }
        return reach.call(packet, "contents");
    }

    private void compare(Object real, Object other, int i, List<String> wrong) throws ReflectiveOperationException {
        for (String look : new String[] {"getHoverName", "getRarity", "getMaxStackSize", "getCount", "hasFoil", "isBarVisible",
            "getUseAnimation"}) {
            same(look, reach.call(real, look), reach.call(other, look), i, wrong);
        }
        if (totem) {
            same("class", reach.call(real, "getItem").getClass(), reach.call(other, "getItem").getClass(), i, wrong);
        }
        Object plain = reach.constant("world.item.TooltipFlag", "NORMAL");
        Object nothing = reach.constant("world.item.Item$TooltipContext", "EMPTY");
        same("tooltip", reach.call(real, "getTooltipLines", nothing, null, plain),
                reach.call(other, "getTooltipLines", nothing, null, plain), i, wrong);
        for (Object type : components) {
            String component = type.toString();
            if (!(totem && i >= 2 && component.equals(SAVES)) && !(i % 2 == 1 && component.equals("minecraft:repair_cost"))
                    && !component.equals(DISPENSED)) {
                same(component, reach.call(real, "get", type), reach.call(other, "get", type), i, wrong);
            }
        }
    }

    private static void same(String what, Object real, Object other, int i, List<String> wrong) {
        if (!Objects.equals(real, other)) {
            wrong.add(what + " of item " + i + ": " + other + " instead of " + real);
        }
    }
}
