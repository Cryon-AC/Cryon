package com.rajozost.anticheat.spigot.menu;

import static com.rajozost.anticheat.spigot.menu.MenuItems.columns;

import com.rajozost.anticheat.core.check.Check;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A group of checks on the detections page, like the Combat/Movement/Player split of the big anticheats. */
final class Category {

    static final String SHIELD_TILE = "Anti-ESP";

    static final List<Category> CATEGORIES = Arrays.asList(
            new Category("Combat", Icon.DIAMOND_SWORD, "Reach, aim, clicks and hits through walls.", 11,
                    new Tile(Check.REACH, Icon.DIAMOND_SWORD),
                    new Tile(Check.HITBOX, Icon.ARROW),
                    new Tile(Check.WALL, Icon.BRICKS),
                    new Tile(Check.KILLAURA, Icon.BLAZE_ROD),
                    new Tile(Check.TRIGGERBOT, Icon.TRIPWIRE_HOOK),
                    new Tile(Check.AIM, Icon.ENDER_EYE),
                    new Tile(Check.AUTOCLICKER, Icon.GOLDEN_SWORD)),
            new Category("Fight timing", Icon.CLOCK, "Knockback, sprint resets, sword blocks, critical hits and"
                    + " crystals.", 13,
                    new Tile(Check.VELOCITY, Icon.SLIME_BALL),
                    new Tile(Check.HITTIMING, Icon.CLOCK),
                    new Tile(Check.AUTOBLOCK, Icon.IRON_SWORD),
                    new Tile(Check.CRITICALS, Icon.NETHER_STAR),
                    new Tile(Check.CRYSTAL, Icon.BEACON)),
            new Category("Movement", Icon.LEATHER_BOOTS, "Movement against vanilla physics, and its speed.", 15,
                    new Tile(Check.MOVEMENT, Icon.FEATHER),
                    new Tile(Check.PHASE, Icon.OBSIDIAN),
                    new Tile(Check.TIMER, Icon.CLOCK),
                    new Tile(Check.INVENTORY_WALK, Icon.CHEST)),
            new Category("Lag", Icon.REDSTONE_TORCH, "Packets held back and fake ping.", 29,
                    new Tile(Check.BACKTRACK, Icon.COMPASS),
                    new Tile(Check.BLINK, Icon.ENDER_PEARL),
                    new Tile(Check.PINGSPOOF, Icon.NAME_TAG)),
            new Category("Blocks and items", Icon.DIAMOND_PICKAXE, "Building, mining, chests, potions and other"
                    + " items.", 31,
                    new Tile(Check.SCAFFOLD, Icon.LADDER),
                    new Tile(Check.BLOCKBREAK, Icon.DIAMOND_PICKAXE),
                    new Tile(Check.AUTOITEM, Icon.SPLASH_POTION)),
            new Category("Client", Icon.PAPER, "Packets no real game sends, crash attempts, forbidden clients and"
                    + " Anti-ESP.", 33,
                    new Tile(Check.BADPACKETS, Icon.PAPER),
                    new Tile(Check.CRASHER, Icon.TNT),
                    new Tile(Check.CLIENT, Icon.WRITABLE_BOOK),
                    new Tile(null, Icon.ENDER_EYE)));

    /** A tile on a category page: a check, or Anti-ESP ({@code check} is null). */
    static final class Tile {
        final Check check;
        final Icon icon;

        Tile(Check check, Icon icon) {
            this.check = check;
            this.icon = icon;
        }
    }

    final String name;
    final Icon icon;
    final String text;
    final int slot;
    private final List<Tile> tiles;

    Category(String name, Icon icon, String text, int slot, Tile... tiles) {
        this.name = name;
        this.icon = icon;
        this.text = text;
        this.slot = slot;
        this.tiles = Arrays.asList(tiles);
    }

    /** The tiles to show, by slot on the category page. */
    Map<Integer, Tile> tiles(ShownRules rules) {
        List<Tile> shown = new ArrayList<>();
        for (Tile tile : tiles) {
            if (tile.check == null || rules.shows(tile.check)) {
                shown.add(tile);
            }
        }
        Map<Integer, Tile> out = new LinkedHashMap<>();
        int[] slots = tileSlots(shown.size());
        for (int i = 0; i < slots.length; i++) {
            out.put(slots[i], shown.get(i));
        }
        return out;
    }

    /** What the page leaves out: {@code Crystal, TriggerBot (B)}; empty if nothing. */
    String hidden(ShownRules rules) {
        StringBuilder out = new StringBuilder();
        for (Tile tile : tiles) {
            String some = tile.check == null ? "" : rules.hidden(tile.check);
            if (!some.isEmpty()) {
                out.append(out.length() == 0 ? "" : ", ").append(tile.check.label())
                        .append(rules.shows(tile.check) ? " (" + some + ")" : "");
            }
        }
        return out.toString();
    }

    /** The category that lists {@code check} (null: Anti-ESP). */
    static Category of(Check check) {
        for (Category category : CATEGORIES) {
            for (Tile tile : category.tiles) {
                if (tile.check == check) {
                    return category;
                }
            }
        }
        throw new IllegalStateException(check + " has no tile");
    }

    static Icon icon(Check check) {
        for (Tile tile : of(check).tiles) {
            if (tile.check == check) {
                return tile.icon;
            }
        }
        return Icon.PAPER;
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
