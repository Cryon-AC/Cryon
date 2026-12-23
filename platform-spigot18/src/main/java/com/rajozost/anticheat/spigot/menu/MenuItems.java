package com.rajozost.anticheat.spigot.menu;

import com.rajozost.anticheat.spigot.ChatTheme;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** The menu's look: item stacks, their texts and the slots of a row. */
final class MenuItems {

    private static final int WIDTH = 30;

    /** Columns for a check page: spaced by one up to four rules, side by side above that. */
    static int[] columns(int checks) {
        int n = Math.min(checks, 9);
        int[] result = new int[n];
        int step = n <= 4 ? 2 : 1;
        int first = (9 - ((n - 1) * step + 1)) / 2;
        for (int i = 0; i < n; i++) {
            result[i] = first + i * step;
        }
        return result;
    }

    static ItemStack toggle(String what, boolean on, String id) {
        return glow(button(Material.INK_SACK, on ? 10 : 1, what, null, "Click to turn " + (on ? "off" : "on"),
                stat("Status", onOff(on)), ChatColor.GRAY + id), on);
    }

    /** Enchantment glint on items that are on; the enchantment itself is hidden by the item flags. */
    static ItemStack glow(ItemStack stack, boolean on) {
        if (on) {
            stack.addUnsafeEnchantment(Enchantment.DURABILITY, 1);
            ItemMeta meta = stack.getItemMeta();
            meta.addItemFlags(ItemFlag.values());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    static ItemStack pane(int color) {
        return item(Material.STAINED_GLASS_PANE, color, " ", new ArrayList<String>());
    }

    /** Navigation in the bottom row: a glass block (cyan back, blue page turning). */
    static ItemStack nav(int color, String name, String text) {
        return item(Material.STAINED_GLASS, color, ChatColor.DARK_AQUA.toString() + ChatColor.BOLD + name,
                lore(text, null));
    }

    /** Inventory title: Cryon, then the page (at most 32 characters in 1.8). */
    static String title(String page) {
        String title = ChatColor.DARK_AQUA + "Cryon" + (page == null ? "" : ChatColor.DARK_GRAY + " \u00bb " + page);
        return title.length() > 32 ? title.substring(0, 32) : title;
    }

    /**
     * Item in the menu style: bold Cryon-blue name, grey description, extra lines, then "» action".
     * {@code text} and {@code action} may be null.
     */
    static ItemStack button(Material material, int data, String name, String text, String action,
                                    String... extra) {
        return item(material, data, ChatColor.AQUA.toString() + ChatColor.BOLD + name, lore(text, action, extra));
    }

    static List<String> lore(String text, String action, String... extra) {
        List<String> lore = new ArrayList<>();
        if (text != null) {
            lore.add("");
            for (String line : wrap(text)) {
                lore.add(ChatColor.GRAY + line);
            }
        }
        if (extra.length > 0) {
            lore.add("");
            lore.addAll(Arrays.asList(extra));
        }
        if (action != null) {
            lore.add("");
            lore.add(bullet(action));
        }
        return lore;
    }

    static String bullet(String action) {
        return ChatColor.DARK_AQUA + "\u00bb " + ChatColor.AQUA + action;
    }

    static String stat(String label, String value) {
        return ChatColor.GRAY + label + ": " + ChatColor.WHITE + value;
    }

    static ItemStack item(Material material, int data, String name, List<String> lore) {
        ItemStack stack = new ItemStack(material, 1, (short) data);
        ItemMeta meta = stack.getItemMeta();
        meta.setDisplayName(name);
        meta.setLore(lore);
        meta.addItemFlags(ItemFlag.values());
        stack.setItemMeta(meta);
        return stack;
    }

    /** Strictness as four blocks: all four for Strict, one for Lenient, none for hand-edited values. */
    static String strictness(Preset preset) {
        int level = preset == null ? 0 : Preset.values().length - preset.ordinal();
        ChatColor color = level >= 4 ? ChatColor.RED : level == 3 ? ChatColor.GOLD : level == 2 ? ChatColor.YELLOW
                : ChatColor.GREEN;
        StringBuilder b = new StringBuilder().append(color);
        for (int i = 0; i < 4; i++) {
            if (i == level) {
                b.append(ChatColor.GRAY);
            }
            b.append('\u25a0');
        }
        return b.toString();
    }

    static String onOff(boolean on) {
        return on ? ChatColor.GREEN + "ON" : ChatColor.RED + "OFF";
    }

    static String num(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) + ".0" : String.valueOf(v);
    }

    static String prefix() {
        return ChatTheme.PREFIX;
    }

    static List<String> wrap(String text) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            if (line.length() > 0 && line.length() + 1 + word.length() > WIDTH) {
                lines.add(line.toString());
                line.setLength(0);
            }
            line.append(line.length() == 0 ? "" : " ").append(word);
        }
        if (line.length() > 0) {
            lines.add(line.toString());
        }
        return lines;
    }

    private MenuItems() {
    }
}
