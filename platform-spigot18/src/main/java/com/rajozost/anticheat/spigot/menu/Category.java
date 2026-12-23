package com.rajozost.anticheat.spigot.menu;

import static com.rajozost.anticheat.spigot.menu.MenuItems.columns;

import com.rajozost.anticheat.core.check.Check;
import org.bukkit.Material;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A group of checks on the detections page, like the Combat/Movement/Player split of the big anticheats. */
final class Category {

    static final String SHIELD_TILE = "Anti-ESP";

    static final List<Category> CATEGORIES = Arrays.asList(
            new Category("Combat", Material.IRON_SWORD, 0, "Hits, aim, clicks and knockback.", 19,
                    new Tile(Check.REACH, Material.DIAMOND_SWORD, 0),
                    new Tile(Check.HITBOX, Material.ARROW, 0),
                    new Tile(Check.KILLAURA, Material.BLAZE_ROD, 0),
                    new Tile(Check.AIM, Material.EYE_OF_ENDER, 0),
                    new Tile(Check.WALL, Material.BRICK, 0),
                    new Tile(Check.CRITICALS, Material.NETHER_STAR, 0),
                    new Tile(Check.AUTOCLICKER, Material.GOLD_SWORD, 0),
                    new Tile(Check.VELOCITY, Material.SLIME_BALL, 0),
                    new Tile(Check.HITTIMING, Material.WATCH, 0)),
            new Category("Movement", Material.LEATHER_BOOTS, 0, "Movement against vanilla physics.", 21,
                    new Tile(Check.MOVEMENT, Material.FEATHER, 0),
                    new Tile(Check.PHASE, Material.OBSIDIAN, 0),
                    new Tile(Check.INVENTORY_WALK, Material.CHEST, 0)),
            new Category("Lag", Material.REDSTONE_TORCH_ON, 0, "Packet timing: timer, held-back packets and"
                    + " fake ping.", 23,
                    new Tile(Check.TIMER, Material.WATCH, 0),
                    new Tile(Check.BACKTRACK, Material.COMPASS, 0),
                    new Tile(Check.BLINK, Material.ENDER_PEARL, 0),
                    new Tile(Check.PINGSPOOF, Material.NAME_TAG, 0)),
            new Category("Player", Material.ARMOR_STAND, 0, "Blocks, items, invalid packets and Anti-ESP.", 25,
                    new Tile(Check.SCAFFOLD, Material.LADDER, 0),
                    new Tile(Check.BLOCKBREAK, Material.DIAMOND_PICKAXE, 0),
                    new Tile(Check.AUTOITEM, Material.POTION, 16421),
                    new Tile(Check.BADPACKETS, Material.PAPER, 0),
                    new Tile(Check.CRASHER, Material.TNT, 0),
                    new Tile(Check.CLIENT, Material.BOOK_AND_QUILL, 0),
                    new Tile(null, Material.EYE_OF_ENDER, 0)));

    /** A tile on a category page: a check, or Anti-ESP ({@code check} is null). */
    static final class Tile {
        final Check check;
        final Material icon;
        final int data;

        Tile(Check check, Material icon, int data) {
            this.check = check;
            this.icon = icon;
            this.data = data;
        }
    }

    final String name;
    final Material icon;
    final int data;
    final String text;
    final int slot;
    /** Tiles by slot on the category page. */
    final Map<Integer, Tile> tiles = new LinkedHashMap<>();

    Category(String name, Material icon, int data, String text, int slot, Tile... tiles) {
        this.name = name;
        this.icon = icon;
        this.data = data;
        this.text = text;
        this.slot = slot;
        int[] slots = tileSlots(tiles.length);
        for (int i = 0; i < tiles.length; i++) {
            this.tiles.put(slots[i], tiles[i]);
        }
    }

    /** The category that lists {@code check} (null: Anti-ESP). */
    static Category of(Check check) {
        for (Category category : CATEGORIES) {
            for (Tile tile : category.tiles.values()) {
                if (tile.check == check) {
                    return category;
                }
            }
        }
        throw new IllegalStateException(check + " has no tile");
    }

    static Material icon(Check check) {
        for (Tile tile : of(check).tiles.values()) {
            if (tile.check == check) {
                return tile.icon;
            }
        }
        return Material.PAPER;
    }

    /** Slots for n tiles on a 45-slot category page: up to 7 per row, rows and columns centred. */
    static int[] tileSlots(int n) {
        int[] result = new int[n];
        int rows = (n + 6) / 7;
        int perRow = (n + rows - 1) / rows;
        int[] rowIndex = rows == 1 ? new int[] {2} : rows == 2 ? new int[] {1, 3} : new int[] {1, 2, 3};
        for (int r = 0, i = 0; r < rows; r++) {
            int[] cols = columns(Math.min(perRow, n - i));
            for (int c : cols) {
                result[i++] = rowIndex[r] * 9 + c;
            }
        }
        return result;
    }
}
