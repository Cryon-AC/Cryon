package com.rajozost.anticheat.spigot.menu;

import static com.rajozost.anticheat.spigot.menu.MenuItems.button;
import static com.rajozost.anticheat.spigot.menu.MenuItems.glow;
import static com.rajozost.anticheat.spigot.menu.MenuItems.nav;
import static com.rajozost.anticheat.spigot.menu.MenuItems.onOff;
import static com.rajozost.anticheat.spigot.menu.MenuItems.pane;
import static com.rajozost.anticheat.spigot.menu.MenuItems.prefix;
import static com.rajozost.anticheat.spigot.menu.MenuItems.stat;
import static com.rajozost.anticheat.spigot.menu.MenuItems.title;
import static com.rajozost.anticheat.spigot.menu.MenuItems.wrap;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.RuleGroups;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.spigot.CheckService;
import com.rajozost.anticheat.spigot.MainTick;
import com.rajozost.anticheat.spigot.Permissions;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code /ac menu}: chest GUI over {@link CheckService} (design §5.J), in Cryon's blue theme: light-blue glass top
 * row, white glass bottom row with the back button (cyan glass) first, page turning (blue glass) and the page's help
 * last; icons spaced out between them, names in Cryon blue. Main page: detections, settings, info. A player's stored
 * flags are in {@code /ac lookup}, not here. Detections: one icon per category
 * ({@link Category}); a category page has one icon per check. A check's page has a column per rule: the rule itself (green/red, click on/off, strictness and ban VL), alerts and mitigation. Settings: one icon per
 * group (Combat, Setbacks, Alerts, Punishment) and Strictness for all checks at once; Anti-ESP has one toggle per
 * shield option. Runs on the main thread only and never touches check state: every change goes through
 * {@link CheckService}, which saves {@code config.yml} and swaps the config.
 */
public final class CheckMenu implements Listener {

    public static final String PERMISSION = Permissions.ADMIN;

    private static final int BAN_COMMAND_MAX_LENGTH = 200;

    private final Plugin plugin;
    private final CheckService checks;
    private final ServerEngine engine;
    /** Players whose next chat message is the new ban command. Written from the async chat thread. */
    private final Set<UUID> awaitingBanCommand = ConcurrentHashMap.newKeySet();
    private final long startedAt = System.currentTimeMillis();
    private BukkitTask refresher;
    /** The pages players have open, and those they closed in the last second. */
    private final List<Page> shown = new ArrayList<>();
    private final CategoryPages categoryPages;
    private final CheckPages checkPages;
    private final BulkPage bulkPage;
    private final ShieldPage shieldPage;
    private final SettingsPages settingsPages;

    /** @param otherClients players on other Minecraft versions than the server's can join */
    public CheckMenu(Plugin plugin, CheckService checks, ServerEngine engine, boolean otherClients) {
        this.plugin = plugin;
        this.engine = engine;
        this.checks = checks;
        ShownRules rules = new ShownRules(checks, engine.protocol(), otherClients);
        this.categoryPages = new CategoryPages(this, checks, rules);
        this.checkPages = new CheckPages(checks, rules);
        this.bulkPage = new BulkPage(checks);
        this.shieldPage = new ShieldPage(checks);
        this.settingsPages = new SettingsPages(this, checks);
    }

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        // Keeps flag counts and states live while a menu is open.
        refresher = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, () -> {
            shown.removeIf(page -> page.inventory.getViewers().isEmpty());
            shown.forEach(this::render);
        }), 20L, 20L);
    }

    /** Closes every open menu so no menu item can be taken once our click handler is gone. */
    public void stop() {
        if (refresher != null) {
            refresher.cancel();
        }
        for (Page page : shown) {
            new ArrayList<>(page.inventory.getViewers()).forEach(HumanEntity::closeInventory);
        }
        shown.clear();
        awaitingBanCommand.clear();
    }

    public void open(Player player) {
        show(player, new Page(Page.Kind.MAIN, null));
    }

    // ---- pages ----------------------------------------------------------------------------------------------------

    // Shared frame: light-blue glass top row, white glass bottom row with the back button (cyan glass) in its first
    // slot, page turning (blue glass) beside the middle and the page's help in its last slot. Icons sit spaced out
    // between them.

    private static final int SIZE = 45;
    private static final int MAIN_DETECTIONS = 20;
    private static final int MAIN_SETTINGS = 22;
    private static final int MAIN_INFO = 24;
    private static final int MAIN_WATCH = 31;

    void show(Player player, Page page) {
        String title;
        switch (page.kind) {
            case MAIN:
                title = title(null);
                break;
            case DETECTIONS:
                title = title("Detections");
                break;
            case CATEGORY:
                title = title(page.category.name);
                break;
            case BULK:
                title = title("All detections");
                break;
            case SETTINGS:
                title = title("Settings");
                break;
            case SECTION:
                title = title(page.section.name);
                break;
            case SHIELD:
                title = title("Anti-ESP");
                break;
            default:
                title = title(page.check.label());
                break;
        }
        page.inventory = Bukkit.createInventory(page, SIZE, title);
        render(page);
        player.openInventory(page.inventory);
        shown.add(page);
    }

    void render(Page page) {
        Inventory inv = page.inventory;
        inv.clear();
        int size = inv.getSize();
        for (int i = 0; i < 9; i++) {
            inv.setItem(i, pane(Icon.LIGHT_BLUE_STAINED_GLASS_PANE));
            inv.setItem(size - 9 + i, pane(Icon.WHITE_STAINED_GLASS_PANE));
        }
        if (page.kind != Page.Kind.MAIN) {
            inv.setItem(size - 9, nav(Icon.CYAN_STAINED_GLASS, "Back", "Click to go back"));
        }
        switch (page.kind) {
            case MAIN:
                renderMain(inv);
                break;
            case DETECTIONS:
                categoryPages.renderDetections(inv);
                break;
            case CATEGORY:
                categoryPages.renderCategory(inv, page.category);
                break;
            case BULK:
                bulkPage.render(inv);
                break;
            case CHECK:
                checkPages.renderCheck(inv, page);
                break;
            case SHIELD:
                shieldPage.render(inv);
                break;
            case SECTION:
                settingsPages.renderSection(inv, page.section);
                break;
            default:
                settingsPages.renderSettingsHub(inv);
                break;
        }
    }

    private void renderMain(Inventory inv) {
        int on = 0;
        for (Check check : Check.values()) {
            on += checks.rules().enabled(check) ? 1 : 0;
        }
        long failed = 0;
        long confirmed = 0;
        for (CheckType type : RuleGroups.leads()) {
            failed += checks.failedCount(type);
            confirmed += checks.confirmedCount(type);
        }
        inv.setItem(MAIN_DETECTIONS, button(Icon.FEATHER, "Detections", "List of all detections with"
                + " on/off, alerts and strictness.", "Click to open",
                stat("Active checks", on + "/" + Check.values().length)));
        long minutes = (System.currentTimeMillis() - startedAt) / 60000L;
        inv.setItem(MAIN_INFO, button(Icon.BOOKSHELF, "Information", "About this server and anticheat.", null,
                stat("Version", plugin.getDescription().getVersion()),
                stat("Server", Bukkit.getBukkitVersion()),
                stat("Engine", engine.describe()),
                stat("Online", String.valueOf(Bukkit.getOnlinePlayers().size())),
                stat("Uptime", minutes / 60 + "h " + minutes % 60 + "m"),
                stat("Active checks", on + "/" + Check.values().length),
                stat("Failed", String.valueOf(failed)),
                stat("Confirmed", String.valueOf(confirmed))));
        inv.setItem(MAIN_SETTINGS, button(Icon.COMPARATOR, "Settings", "Combat, setbacks, alerts,"
                + " punishment and strictness for all checks. Changes are saved to config.yml at once.",
                "Click to open", stat("Auto-ban", onOff(checks.settings().autoBan()))));
        boolean watch = checks.watch().on();
        List<String> extra = new ArrayList<>();
        extra.add(stat("Status", onOff(watch)));
        String done = checks.watch().wouldHaveDone();
        if (watch) {
            extra.add(stat("It would have done", done.isEmpty() ? "nothing" : ""));
            for (String line : wrap(done)) {
                extra.add(ChatColor.AQUA + line);
            }
        }
        inv.setItem(MAIN_WATCH, glow(button(Icon.ENDER_PEARL, "Watch only", "Cryon flags, alerts and logs, but"
                + " does nothing to players: no setbacks, refused hits, dropped packets, probes, kicks or bans. For"
                + " trying it on a server.", "Click to turn " + (watch ? "off" : "on"), extra.toArray(new String[0])),
                watch));
    }

    // ---- clicks ---------------------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getInventory();
        Page page = page(top);
        if (page == null) {
            return;
        }
        // Menu items are never movable, also not by shift-clicking from the player's own inventory.
        event.setCancelled(true);
        HumanEntity who = event.getWhoClicked();
        int slot = event.getRawSlot();
        if (!(who instanceof Player) || slot < 0 || slot >= top.getSize()) {
            return;
        }
        Player player = (Player) who;
        if (!player.hasPermission(PERMISSION)) {
            player.closeInventory();
            return;
        }
        if (page.kind != Page.Kind.MAIN && slot == top.getSize() - 9) {
            if (page.kind == Page.Kind.CHECK || page.kind == Page.Kind.SHIELD) {
                Category category = Category.of(page.check);
                later(() -> show(player, category == null ? new Page(Page.Kind.DETECTIONS, null)
                        : new Page(Page.Kind.CATEGORY, null, category)));
            } else {
                Page.Kind parent = page.kind == Page.Kind.DETECTIONS || page.kind == Page.Kind.SETTINGS
                        ? Page.Kind.MAIN
                        : page.kind == Page.Kind.SECTION || page.kind == Page.Kind.BULK
                        ? Page.Kind.SETTINGS : Page.Kind.DETECTIONS;
                later(() -> show(player, new Page(parent, null)));
            }
            return;
        }
        switch (page.kind) {
            case MAIN:
                clickMain(player, slot);
                break;
            case DETECTIONS:
                categoryPages.clickDetections(player, slot, event.getClick());
                break;
            case CATEGORY:
                categoryPages.clickCategory(player, page.category, slot, event.getClick());
                break;
            case BULK:
                bulkPage.click(player, slot, event.getClick());
                break;
            case CHECK:
                checkPages.clickCheck(player, page, slot, event.getClick());
                break;
            case SHIELD:
                shieldPage.click(player, slot);
                break;
            case SECTION:
                int setting = page.section.settingAt(slot);
                if (setting >= 0) {
                    settingsPages.clickSettings(player, setting, event.getClick());
                }
                break;
            default:
                settingsPages.clickSettingsHub(player, slot);
                break;
        }
        render(page);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        if (page(event.getInventory()) != null) {
            event.setCancelled(true);
        }
    }

    /** The page this is, or null. Asked for every click on the server: the holder of a chest is a copy of its block. */
    private Page page(Inventory top) {
        for (Page page : shown) {
            if (page.inventory.equals(top)) {
                return page;
            }
        }
        return null;
    }

    private void clickMain(Player player, int slot) {
        if (slot == MAIN_DETECTIONS) {
            later(() -> show(player, new Page(Page.Kind.DETECTIONS, null)));
        } else if (slot == MAIN_SETTINGS) {
            later(() -> show(player, new Page(Page.Kind.SETTINGS, null)));
        } else if (slot == MAIN_WATCH) {
            checks.setWatchOnly(!checks.watch().on(), player.getName());
        }
    }

    /** The player's next chat message is the new ban command. */
    void askBanCommand(Player player) {
        awaitingBanCommand.add(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        if (!awaitingBanCommand.remove(id)) {
            return;
        }
        event.setCancelled(true);
        String text = event.getMessage().trim();
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player player = Bukkit.getPlayer(id);
            if (player == null || !player.hasPermission(PERMISSION)) {
                return;
            }
            String command = text.startsWith("/") ? text.substring(1).trim() : text;
            if (command.equalsIgnoreCase("cancel")) {
                player.sendMessage(prefix() + "The ban command is unchanged.");
            } else if (command.isEmpty() || command.length() > BAN_COMMAND_MAX_LENGTH) {
                player.sendMessage(ChatColor.RED + "The command must be 1 to " + BAN_COMMAND_MAX_LENGTH
                        + " characters. Unchanged.");
            } else {
                checks.settings().setBanCommand(command, player.getName());
                player.sendMessage(prefix() + "Ban command set to: " + ChatColor.AQUA + command);
            }
            Page punishment = new Page(Page.Kind.SECTION, null);
            punishment.section = SettingsPages.Section.PUNISHMENT;
            show(player, punishment);
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        awaitingBanCommand.remove(event.getPlayer().getUniqueId());
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    /** Opening or closing an inventory inside a click event is unsafe on 1.8; do it on the next tick. */
    void later(Runnable task) {
        Bukkit.getScheduler().runTask(plugin, task);
    }
}
