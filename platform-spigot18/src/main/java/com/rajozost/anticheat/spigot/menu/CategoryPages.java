package com.rajozost.anticheat.spigot.menu;

import static com.rajozost.anticheat.spigot.menu.MenuItems.bullet;
import static com.rajozost.anticheat.spigot.menu.MenuItems.button;
import static com.rajozost.anticheat.spigot.menu.MenuItems.columns;
import static com.rajozost.anticheat.spigot.menu.MenuItems.glow;
import static com.rajozost.anticheat.spigot.menu.MenuItems.nav;
import static com.rajozost.anticheat.spigot.menu.MenuItems.num;
import static com.rajozost.anticheat.spigot.menu.MenuItems.onOff;
import static com.rajozost.anticheat.spigot.menu.MenuItems.prefix;
import static com.rajozost.anticheat.spigot.menu.MenuItems.stat;
import static com.rajozost.anticheat.spigot.menu.MenuItems.strictness;
import static com.rajozost.anticheat.spigot.menu.MenuItems.toggle;

import com.rajozost.anticheat.core.check.Mitigation;
import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.check.RuleGroups;
import com.rajozost.anticheat.core.shield.BehindWalls;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.spigot.CheckService;
import com.rajozost.anticheat.spigot.RuleSettings;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The detections page with the categories, and one category with its checks. */
final class CategoryPages {

    /** Rules shown by name on a check's tile: those that flagged most since the start. */
    private static final int TOP_RULES = 3;
    /** The detections page's switch for the rules nobody on this server can fail, in the bottom row. */
    private static final int HIDE_UNUSED = 40;

    private final CheckMenu menu;
    private final CheckService checks;
    private final ShownRules shown;

    CategoryPages(CheckMenu menu, CheckService checks, ShownRules shown) {
        this.menu = menu;
        this.checks = checks;
        this.shown = shown;
    }

    void renderDetections(Inventory inv) {
        inv.setItem(inv.getSize() - 1, button(Icon.BOOK, "Detections", "All detections split into"
                + " categories. Green status"
                + " is fully on, yellow partly, red off.", null));
        int unused = shown.unused();
        if (unused > 0) {
            boolean hiding = shown.hiding();
            inv.setItem(HIDE_UNUSED, glow(button(Icon.toggle(hiding), "Hide unused checks", "Some checks are for"
                    + " other Minecraft versions. Nobody who can join this server can fail them, so the menu leaves"
                    + " them out. This only changes the menu.", "Click to " + (hiding ? "show" : "hide") + " them",
                    stat("Status", onOff(hiding)), stat(hiding ? "Hidden" : "Unused here", unused + " rules")), hiding));
        }
        for (Category category : Category.CATEGORIES) {
            int on = 0;
            int total = 0;
            List<String> extra = new ArrayList<>();
            for (Category.Tile tile : category.tiles(shown).values()) {
                if (tile.check == null) {
                    extra.add(ChatColor.GRAY + Category.SHIELD_TILE);
                    continue;
                }
                on += checks.rules().enabled(tile.check) ? 1 : 0;
                total++;
                extra.add(statusColor(tile.check) + tile.check.label());
            }
            ChatColor color = on == total ? ChatColor.GREEN : on == 0 ? ChatColor.RED : ChatColor.YELLOW;
            extra.add(0, ChatColor.GRAY + "Status: " + color + on + "/" + total + " on");
            extra.add("");
            extra.add(bullet("Click to open"));
            extra.add(bullet("Right-click: turn the whole category " + (on > 0 ? "off" : "on")));
            inv.setItem(category.slot, glow(button(category.icon, category.name, category.text, null,
                    extra.toArray(new String[0])), on > 0));
        }
    }

    void clickDetections(Player player, int slot, ClickType click) {
        if (slot == HIDE_UNUSED && shown.unused() > 0) {
            checks.setHideUnused(!shown.hiding(), player.getName());
            return;
        }
        for (Category category : Category.CATEGORIES) {
            if (category.slot != slot) {
                continue;
            }
            if (!click.isRightClick()) {
                menu.later(() -> menu.show(player, new Page(Page.Kind.CATEGORY, null, category)));
                return;
            }
            List<Check> all = new ArrayList<>();
            boolean anyOn = false;
            for (Category.Tile tile : category.tiles(shown).values()) {
                if (tile.check != null) {
                    all.add(tile.check);
                    anyOn |= checks.rules().enabled(tile.check);
                }
            }
            checks.rules().setChecks(all, "enabled", !anyOn, player.getName());
            player.sendMessage(prefix() + category.name + " is now " + onOff(!anyOn));
            return;
        }
    }

    void renderCategory(Inventory inv, Category category) {
        inv.setItem(inv.getSize() - 1, button(category.icon, category.name, category.text
                + unusedHere(category.hidden(shown)), null));
        for (Map.Entry<Integer, Category.Tile> e : category.tiles(shown).entrySet()) {
            Category.Tile tile = e.getValue();
            if (tile.check == null) {
                int on = 0;
                for (ShieldOption option : ShieldOption.values()) {
                    on += checks.settings().shield().get(option) ? 1 : 0;
                }
                on += checks.settings().shield().behindWalls() == BehindWalls.OFF ? 0 : 1;
                inv.setItem(e.getKey(), glow(button(tile.icon, Category.SHIELD_TILE, "Hides other"
                        + " players' health,"
                        + " effects, equipment and names from cheats.", "Click to open",
                        stat("Status", on + "/" + (ShieldOption.values().length + 1) + " on")), on > 0));
                continue;
            }
            List<String> extra = status(tile.check);
            extra.add("");
            extra.add(bullet("Click to open"));
            extra.add(bullet("Right-click: turn it " + (checks.rules().enabled(tile.check) ? "off" : "on")));
            inv.setItem(e.getKey(), glow(button(tile.icon, tile.check.label(), tile.check.text(), null,
                    extra.toArray(new String[0])), checks.rules().enabled(tile.check)));
        }
    }

    /** Says what a page leaves out and why; empty if nothing. */
    static String unusedHere(String hidden) {
        return hidden.isEmpty() ? "" : " Hidden, as nobody who can join this server can fail them: " + hidden
                + ". Detections has a switch to show them.";
    }

    void clickCategory(Player player, Category category, int slot, ClickType click) {
        Category.Tile tile = category.tiles(shown).get(slot);
        if (tile == null) {
            return;
        }
        if (tile.check == null) {
            menu.later(() -> menu.show(player, new Page(Page.Kind.SHIELD, null)));
        } else if (click.isRightClick()) {
            CheckPages.toggleCheck(checks, player, tile.check);
        } else {
            menu.later(() -> menu.show(player, new Page(Page.Kind.CHECK, tile.check)));
        }
    }

    private String statusColor(Check check) {
        int on = shown.on(check);
        return (on == shown.of(check).size() ? ChatColor.GREEN : on == 0 ? ChatColor.RED : ChatColor.YELLOW).toString();
    }

    private List<String> status(Check check) {
        long failed = 0;
        long confirmed = 0;
        List<CheckType> flagged = new ArrayList<>();
        for (CheckType rule : shown.of(check)) {
            failed += checks.failedCount(rule);
            confirmed += checks.confirmedCount(rule);
            if (checks.failedCount(rule) > 0) {
                flagged.add(rule);
            }
        }
        flagged.sort((a, b) -> Long.compare(checks.failedCount(b), checks.failedCount(a)));
        List<String> out = new ArrayList<>();
        out.add(ChatColor.GRAY + "Rules on: " + statusColor(check) + shown.on(check) + "/" + shown.of(check).size());
        out.add(ChatColor.GRAY + "Since start: " + ChatColor.GOLD + failed + ChatColor.GRAY + " failed, "
                + ChatColor.RED
                + confirmed + ChatColor.GRAY + " confirmed");
        for (int i = 0; i < flagged.size() && i < TOP_RULES; i++) {
            out.add(ChatColor.WHITE + "  " + Check.rule(flagged.get(i)) + ChatColor.GRAY + "  "
                    + CheckPages.counts(checks, flagged.get(i)));
        }
        return out;
    }
}
