package com.rajozost.anticheat.spigot.menu;

import static com.rajozost.anticheat.spigot.menu.MenuItems.button;
import static com.rajozost.anticheat.spigot.menu.MenuItems.glow;
import static com.rajozost.anticheat.spigot.menu.MenuItems.item;
import static com.rajozost.anticheat.spigot.menu.MenuItems.lore;
import static com.rajozost.anticheat.spigot.menu.MenuItems.prefix;
import static com.rajozost.anticheat.spigot.menu.MenuItems.stat;
import static com.rajozost.anticheat.spigot.menu.MenuItems.wrap;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.history.HistoryStore;
import com.rajozost.anticheat.core.history.PlayerHistory;
import com.rajozost.anticheat.spigot.CheckService;
import com.rajozost.anticheat.spigot.HistoryText;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** The players who flagged lately, and one player with their history. */
final class PlayerPages {

    private static final int PLAYERS_FIRST = 9;
    private static final int PLAYERS_COUNT = 36;
    private static final int PLAYERS_SEARCH = 49;
    private static final int PLAYER_CHECKS = 9;
    private static final int PLAYER_RECENT = 27;
    private static final int PLAYER_SLOTS = 18;

    private final CheckMenu menu;
    private final CheckService checks;

    PlayerPages(CheckMenu menu, CheckService checks) {
        this.menu = menu;
        this.checks = checks;
    }

    /** Opens the players page at once and fills it when the history thread answers. */
    void openPlayers(Player player) {
        Page page = new Page(Page.Kind.PLAYERS, null);
        menu.show(player, page);
        checks.history().recent(PLAYERS_COUNT, list -> {
            page.players = list;
            if (player.getOpenInventory().getTopInventory().getHolder() == page) {
                menu.render(page);
            }
        });
    }

    void renderPlayers(Inventory inv, Page page) {
        inv.setItem(inv.getSize() - 1, button(Material.BOOK, 0, "Players", "The most recently flagged"
                + " players, newest first. Click"
                + " a player for checks and latest flags. Same as /ac lookup <player>.", null));
        inv.setItem(PLAYERS_SEARCH, button(Material.COMPASS, 0, "Search", "Look up a player by name.",
                "Click: type the name in chat"));
        if (page.players == null) {
            inv.setItem(22, button(Material.WATCH, 0, "Loading...", null, null));
            return;
        }
        if (page.players.isEmpty()) {
            inv.setItem(22, button(Material.EMPTY_MAP, 0, "No flags yet", "No players have been flagged.",
                    null));
            return;
        }
        for (int i = 0; i < page.players.size() && i < PLAYERS_COUNT; i++) {
            HistoryStore.Summary p = page.players.get(i);
            boolean online = Bukkit.getPlayer(p.player) != null;
            inv.setItem(PLAYERS_FIRST + i, glow(item(Material.SKULL_ITEM, 3, (p.confirmed > 0 ? ChatColor.RED
                    : ChatColor.GOLD) + p.name, lore(null, "Click to open",
                    stat("Status", online ? ChatColor.GREEN + "online" : ChatColor.GRAY + "offline"),
                    stat("Latest flag", HistoryText.ago(p.lastMillis)),
                    stat("Failed", String.valueOf(p.failed)),
                    stat("Confirmed", String.valueOf(p.confirmed)),
                    stat("Bans", String.valueOf(p.bans)))), p.bans > 0));
        }
    }

    void clickPlayers(Player player, Page page, int slot) {
        if (slot == PLAYERS_SEARCH) {
            menu.askPlayer(player);
            menu.later(player::closeInventory);
            player.sendMessage(prefix() + "Type the player's name in chat, or " + ChatColor.AQUA + "cancel"
                    + ChatColor.WHITE + ".");
            return;
        }
        int index = slot - PLAYERS_FIRST;
        if (page.players == null || index < 0 || index >= PLAYERS_COUNT || index >= page.players.size()) {
            return;
        }
        UUID id = page.players.get(index).player;
        openPlayer(player, id.toString());
    }

    void openPlayer(Player player, String nameOrUuid) {
        checks.history().find(nameOrUuid, h -> {
            if (!player.isOnline()) {
                return;
            }
            if (h == null) {
                player.sendMessage(prefix() + "No detections saved for " + ChatColor.AQUA + nameOrUuid
                        + ChatColor.WHITE + ".");
                return;
            }
            Page page = new Page(Page.Kind.PLAYER, null);
            page.history = h;
            menu.show(player, page);
        });
    }

    void renderPlayer(Inventory inv, PlayerHistory h) {
        boolean online = Bukkit.getPlayer(h.player) != null;
        inv.setItem(inv.getSize() - 1, item(Material.SKULL_ITEM, 3, ChatColor.RED.toString() + ChatColor.BOLD + h.name(), lore(
                null, null,
                stat("Status", online ? ChatColor.GREEN + "online" : ChatColor.GRAY + "offline"),
                ChatColor.GRAY + h.player.toString(),
                stat("First flag", HistoryText.date(h.firstMillis())),
                stat("Latest flag", HistoryText.date(h.lastMillis())),
                stat("Failed", String.valueOf(h.failed())),
                stat("Confirmed", String.valueOf(h.confirmed())),
                stat("Bans", String.valueOf(h.bans())))));
        List<Map.Entry<String, PlayerHistory.CheckStat>> stats = h.checks();
        for (int i = 0; i < stats.size() && i < PLAYER_SLOTS; i++) {
            String id = stats.get(i).getKey();
            PlayerHistory.CheckStat s = stats.get(i).getValue();
            CheckType type = CheckType.byId(id);
            inv.setItem(PLAYER_CHECKS + i, glow(item(type == null ? Material.PAPER : Category.icon(Check.of(type)), 0,
                    (s.confirmed > 0 ? ChatColor.RED : ChatColor.GOLD).toString() + ChatColor.BOLD + Check.labelOf(id),
                    lore(type == null ? null : MenuTexts.description(type), null,
                            stat("Failed", String.valueOf(s.failed)),
                            stat("Confirmed", String.valueOf(s.confirmed)),
                            stat("Highest VL", "x" + s.maxCount),
                            stat("Furthest over the limit", String.format(Locale.ROOT, "+%.3f", s.maxMagnitude)),
                            stat("Last", HistoryText.date(s.lastMillis)))), s.confirmed > 0));
        }
        List<PlayerHistory.Entry> recent = h.recent();
        for (int i = 0; i < recent.size() && i < PLAYER_SLOTS; i++) {
            PlayerHistory.Entry e = recent.get(i);
            List<String> lines = new ArrayList<>();
            lines.add(stat("Time", HistoryText.date(e.millis)));
            if (!e.ban()) {
                lines.add(stat("VL", "x" + e.count + (e.confirmed ? ChatColor.RED + " confirmed" : "")));
                lines.add(stat("Over the limit", String.format(Locale.ROOT, "+%.3f", e.magnitude)));
                lines.add(stat("Ping", e.pingMs < 0 ? "-" : e.pingMs + " ms"));
            }
            lines.add(ChatColor.GRAY + (e.ban() ? "Reason:" : "Evidence:"));
            for (String line : wrap(e.detail)) {
                lines.add(ChatColor.WHITE + line);
            }
            inv.setItem(PLAYER_RECENT + i, item(e.ban() ? Material.BARRIER : e.confirmed ? Material.REDSTONE
                    : Material.GLOWSTONE_DUST, 0, (e.ban() ? ChatColor.DARK_RED + "BAN" : (e.confirmed ? ChatColor.RED
                    : ChatColor.GOLD) + Check.labelOf(e.check)) + ChatColor.GRAY + " "
                            + HistoryText.ago(e.millis), lines));
        }
    }
}
