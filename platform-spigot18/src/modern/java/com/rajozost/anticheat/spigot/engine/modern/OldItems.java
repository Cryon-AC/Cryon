package com.rajozost.anticheat.spigot.engine.modern;

import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetSlot;
import com.rajozost.anticheat.core.ConnectionEvents;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import io.netty.buffer.ByteBuf;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The 1.8 item that a 1.8 client is shown for each item type of this server, by {@link ViaClient}, and what that client
 * does with it: a sword blocks, whatever the server makes of it. Like {@link ModernItems} it reads the inventory on the
 * network thread without a lock.
 */
final class OldItems {

    private static final Enchantment INFINITY = Enchantment.getByKey(NamespacedKey.minecraft("infinity"));
    private static final int HOTBAR = 36;
    private static final int BOW = 261;
    private static final int ARROW = 262;
    private static final int GOLDEN_APPLE = 322;
    private static final int MILK = 335;
    private static final int POTION = 373;
    /** {@code ItemPotion.isSplash}: bit 14 of the damage value. */
    private static final int SPLASH_BIT = 0x4000;
    /** {@code FoodStats.needFood} is true below 20; at 19 the client may not yet know the server's level. */
    private static final int SURELY_HUNGRY = 18;
    private static final int FULL = 20;

    private final ViaClient client;
    /** {@code id << 16 | damage} by {@link Material}, 0 for none. */
    private final int[] shown;
    /** The same for a potion, by its material and what it is made of: that is in its damage. */
    private final Map<List<Object>, Integer> potions = new ConcurrentHashMap<>();

    private OldItems(ViaClient client, int[] shown) {
        this.client = client;
        this.shown = shown;
    }

    static OldItems read(ViaClient client, int server) {
        ClientVersion own = ClientVersion.getById(server);
        Material[] all = Material.values();
        int[] shown = new int[all.length];
        for (Material m : all) {
            ItemType type = m.isLegacy() || !m.isItem() ? null : ItemTypes.getByName(m.getKey().toString());
            if (type != null && type != ItemTypes.AIR && type.getId(own) >= 0) {
                shown[m.ordinal()] = show(client, com.github.retrooper.packetevents.protocol.item.ItemStack.builder()
                        .type(type).amount(1).build());
            }
        }
        return new OldItems(client, shown);
    }

    /** Any thread: tells the client of the item in the first slot of its hotbar. */
    private static int show(ViaClient client, com.github.retrooper.packetevents.protocol.item.ItemStack item) {
        ByteBuf packet = client.write(new WrapperPlayServerSetSlot(0, 0, HOTBAR, item));
        try {
            if (!client.show(packet)) {
                return 0;
            }
            OldBlocks.varInt(packet); // S2F
            packet.skipBytes(3);
            int id = packet.readShort();
            packet.skipBytes(1);
            return id <= 0 ? 0 : id << 16 | packet.readUnsignedShort();
        } finally {
            packet.release();
        }
    }

    /** {@code id << 16 | damage}, 0 for none; the damage of a tool, a weapon or armor is not read. */
    int of(ItemStack item) {
        if (item == null) {
            return 0;
        }
        Material type = item.getType();
        if (type == Material.SPLASH_POTION || type == Material.POTION || type == Material.LINGERING_POTION) {
            return potions.computeIfAbsent(Arrays.asList(type, ModernItems.potion(item.getItemMeta())),
                    k -> show(client, SpigotConversionUtil.fromBukkitItemStack(item)));
        }
        return shown[type.ordinal()];
    }

    /** As {@link ModernItems#held}, but -1 for {@code slot} is the server's selected one. */
    int held(Object bukkitPlayer, int slot) {
        if (!(bukkitPlayer instanceof Player)) {
            return -1;
        }
        try {
            return of(ModernItems.stack(((Player) bukkitPlayer).getInventory(), slot));
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** The held item's id, 0 for an empty hand, -1 if not known. */
    int id(Object bukkitPlayer, int slot) {
        int held = held(bukkitPlayer, slot);
        return held < 0 ? -1 : held >>> 16;
    }

    /** {@code Item.onItemRightClick} of the 1.8 items that call {@code setItemInUse}: {@code ConnectionEvents.USE_*}. */
    int use(Object bukkitPlayer, int slot) {
        int held = held(bukkitPlayer, slot);
        if (held < 0) {
            return ConnectionEvents.USE_UNKNOWN;
        }
        Player player = (Player) bukkitPlayer;
        int id = held >>> 16;
        switch (id) {
            case 267: // the swords
            case 268:
            case 272:
            case 276:
            case 283:
                return ConnectionEvents.USE_BLOCK;
            case BOW:
                return player.getGameMode() == GameMode.CREATIVE || arrows(player.getInventory()) > 0
                        ? ConnectionEvents.USE_BOW : ConnectionEvents.USE_NONE;
            case POTION:
                return (held & SPLASH_BIT) != 0 ? ConnectionEvents.USE_NONE : ConnectionEvents.USE_CONSUME;
            case MILK:
            case GOLDEN_APPLE:
                return ConnectionEvents.USE_CONSUME;
            default:
                break;
        }
        if (!edible(id)) {
            return ConnectionEvents.USE_NONE;
        }
        int food = player.getFoodLevel();
        return food <= SURELY_HUNGRY ? ConnectionEvents.USE_CONSUME
                : food < FULL ? ConnectionEvents.USE_UNCLEAR : ConnectionEvents.USE_NONE;
    }

    /** 1.8's {@code ItemFood}. */
    private static boolean edible(int id) {
        switch (id) {
            case 260: // apple
            case 282: // mushroom stew
            case 297: // bread
            case 319: // porkchops
            case 320:
            case 349: // fish
            case 350:
            case 357: // cookie
            case 360: // melon
            case 363: // beef and chicken
            case 364:
            case 365:
            case 366:
            case 367: // rotten flesh
            case 375: // spider eye
            case 391: // carrot
            case 392: // potatoes
            case 393:
            case 394:
            case 396: // golden carrot
            case 400: // pumpkin pie
            case 411: // rabbit
            case 412:
            case 413:
            case 423: // mutton
            case 424:
                return true;
            default:
                return false;
        }
    }

    /** A shot with the bow in {@code slot} takes the player's last arrow ({@code ItemBow}). */
    boolean lastArrow(Object bukkitPlayer, int slot) {
        if (!(bukkitPlayer instanceof Player)) {
            return false;
        }
        Player player = (Player) bukkitPlayer;
        try {
            ItemStack bow = ModernItems.stack(player.getInventory(), slot);
            return bow != null && bow.getEnchantmentLevel(INFINITY) == 0
                    && player.getGameMode() != GameMode.CREATIVE && arrows(player.getInventory()) <= 1;
        } catch (RuntimeException e) {
            return true;
        }
    }

    private int arrows(PlayerInventory inventory) {
        int arrows = 0;
        for (ItemStack stack : inventory.getStorageContents()) {
            arrows += of(stack) >>> 16 == ARROW ? stack.getAmount() : 0;
        }
        return arrows;
    }
}
