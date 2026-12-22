package com.rajozost.anticheat.spigot.menu;

import com.rajozost.anticheat.spigot.Permissions;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.punish.BanRules;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.core.history.HistoryStore;
import com.rajozost.anticheat.core.history.PlayerHistory;
import com.rajozost.anticheat.spigot.ChatTheme;
import com.rajozost.anticheat.spigot.CheckService;
import com.rajozost.anticheat.spigot.HistoryText;
import com.rajozost.anticheat.spigot.Punishments;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.spigot.MainTick;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.Locale;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code /ac menu}: chest GUI over {@link CheckService} (design §5.J), in Cryon's blue theme: light-blue glass top
 * row, white glass bottom row with the back button (cyan glass) first, page turning (blue glass) and the page's help
 * last; icons spaced out between them, names in Cryon blue. Main page: detections, players (stored history, also
 * offline; loaded off the main thread by {@code HistoryService}), settings, info. Detections: one icon per category
 * (Combat, Movement, Lag, Player); a category page has one icon per family. A family page has a column per sub-check:
 * the check itself (green/red, click on/off, strictness and ban VL), alerts and mitigation. Settings: one icon per
 * group (Combat, Setbacks, Alerts, Punishment) and Strictness for all checks at once; Anti-ESP has one toggle per
 * shield option. Runs on the main thread only and never touches check state: every change goes through
 * {@link CheckService}, which saves {@code config.yml} and swaps the config.
 */
public final class CheckMenu implements Listener {

    public static final String PERMISSION = Permissions.ADMIN;

    private static final long[] COOLDOWNS_MS = {0L, 250L, 500L, 1000L, 2000L, 5000L};
    private static final long[] CANCEL_HITS_MS = {500L, 1000L, 2000L, 3000L, 5000L, 10000L};
    private static final int[] BAN_VLS = {0, 5, 10, 20, 40, 80};
    private static final long[] BAN_MINUTES = {0L, 5L, 15L, 30L, 60L, 1440L};
    private static final int BAN_COMMAND_MAX_LENGTH = 200;
    private static final int WIDTH = 30;

    private final Plugin plugin;
    private final CheckService checks;
    /** Families in {@link CheckType} order, each with its sub-checks. */
    private final Map<String, List<CheckType>> families = new LinkedHashMap<>();
    /** Players whose next chat message is the new ban command. Written from the async chat thread. */
    private final Set<UUID> awaitingBanCommand = ConcurrentHashMap.newKeySet();
    /** Players whose next chat message is a player name to look up. Written from the async chat thread. */
    private final Set<UUID> awaitingLookup = ConcurrentHashMap.newKeySet();
    private final long startedAt = System.currentTimeMillis();
    private BukkitTask refresher;

    public CheckMenu(Plugin plugin, CheckService checks) {
        this.plugin = plugin;
        this.checks = checks;
        for (CheckType type : CheckType.values()) {
            List<CheckType> list = families.get(type.family());
            if (list == null) {
                list = new ArrayList<>();
                families.put(type.family(), list);
            }
            list.add(type);
        }
    }

    public void start() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        // Keeps flag counts and states live while a menu is open.
        refresher = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                Inventory top = p.getOpenInventory().getTopInventory();
                if (top != null && top.getHolder() instanceof Page) {
                    render((Page) top.getHolder());
                }
            }
        }), 20L, 20L);
    }

    /** Closes every open menu so no menu item can be taken once our click handler is gone. */
    public void stop() {
        if (refresher != null) {
            refresher.cancel();
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            Inventory top = p.getOpenInventory().getTopInventory();
            if (top != null && top.getHolder() instanceof Page) {
                p.closeInventory();
            }
        }
        awaitingBanCommand.clear();
        awaitingLookup.clear();
    }

    public void open(Player player) {
        show(player, new Page(Kind.MAIN, null));
    }

    // ---- pages ----------------------------------------------------------------------------------------------------

    private enum Kind { MAIN, DETECTIONS, CATEGORY, BULK, FAMILY, SETTINGS, SECTION, SHIELD, PLAYERS, PLAYER }

    private static final class Page implements InventoryHolder {
        final Kind kind;
        final String family;
        /** CATEGORY: the category shown. */
        final Category category;
        /** SECTION: the settings group shown. */
        Section section;
        Inventory inventory;
        /** PLAYERS: most recently flagged players, null while loading. */
        List<HistoryStore.Summary> players;
        /** PLAYER: the history shown. */
        PlayerHistory history;
        /** FAMILY: index of the first sub-check shown (a family with more than nine checks has several pages). */
        int offset;

        Page(Kind kind, String family) {
            this(kind, family, null);
        }

        Page(Kind kind, String family, Category category) {
            this.kind = kind;
            this.family = family;
            this.category = category;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    /** A tile on a category page: a check family, a planned family, or Anti-ESP. */
    private static final class Tile {
        final String family;
        final Material icon;
        final int data;
        final String planned;

        Tile(String family, Material icon, int data, String planned) {
            this.family = family;
            this.icon = icon;
            this.data = data;
            this.planned = planned;
        }
    }

    /** A group of families on the detections page, like the Combat/Movement/Player split of the big anticheats. */
    private static final class Category {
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
    }

    private static final String SHIELD_TILE = "Anti-ESP";
    private static final List<Category> CATEGORIES = Arrays.asList(
            new Category("Combat", Material.IRON_SWORD, 0, "Hits, aim, clicks and knockback.", 19,
                    new Tile("Reach", Material.DIAMOND_SWORD, 0, null),
                    new Tile("Hitbox", Material.ARROW, 0, null),
                    new Tile("Misplace", Material.ENDER_PEARL, 0, null),
                    new Tile("KillAura", Material.BLAZE_ROD, 0, null),
                    new Tile("Aim", Material.EYE_OF_ENDER, 0, null),
                    new Tile("Wall", Material.BRICK, 0, null),
                    new Tile("Criticals", Material.NETHER_STAR, 0, null),
                    new Tile("AutoClicker", Material.GOLD_SWORD, 0, null),
                    new Tile("Velocity", Material.SLIME_BALL, 0, null),
                    new Tile("KeepSprint", Material.SUGAR, 0, null),
                    new Tile("WTap", Material.LEATHER_BOOTS, 0, null),
                    new Tile("BlockHit", Material.IRON_SWORD, 0, null),
                    new Tile("AutoBlock", Material.WOOD_SWORD, 0, null),
                    new Tile("HitSelect", Material.WATCH, 0, null),
                    new Tile("KnockbackDelay", Material.STICK, 0, null),
                    new Tile("KnockbackDisplace", Material.FISHING_ROD, 0, null),
                    new Tile("Shift", Material.COMPASS, 0, null),
                    new Tile("AntiFireball", Material.GHAST_TEAR, 0, null),
                    new Tile("CrystalAura", Material.BEACON, 0, null),
                    new Tile("AnchorAura", Material.GLOWSTONE, 0, null),
                    new Tile("AutoTotem", Material.GOLDEN_APPLE, 0, null)),
            new Category("Movement", Material.LEATHER_BOOTS, 0, "Movement against vanilla physics.", 21,
                    new Tile("Fly", Material.FEATHER, 0, null),
                    new Tile("Step", Material.WOOD_STAIRS, 0, null),
                    new Tile("Phase", Material.OBSIDIAN, 0, null),
                    new Tile("Prediction", Material.COMPASS, 0, null),
                    new Tile("Jump", Material.RABBIT_FOOT, 0, null),
                    new Tile("Sprint", Material.SUGAR, 0, null),
                    new Tile("GroundSpoof", Material.GRASS, 0, null),
                    new Tile("Speed", Material.DIAMOND_BOOTS, 0, null),
                    new Tile("NoSlow", Material.COOKED_BEEF, 0, null),
                    new Tile("InventoryWalk", Material.CHEST, 0, null),
                    new Tile("HorseJump", Material.SADDLE, 0, null),
                    new Tile("Vehicle", Material.MINECART, 0, null),
                    new Tile("FastLadder", Material.VINE, 0, null)),
            new Category("Lag", Material.REDSTONE_TORCH_ON, 0, "Packet timing: timer, held-back packets and"
                    + " fake ping.", 23,
                    new Tile("Timer", Material.WATCH, 0, null),
                    new Tile("TickBase", Material.DIODE, 0, null),
                    new Tile("Backtrack", Material.COMPASS, 0, null),
                    new Tile("FakeLag", Material.REDSTONE_LAMP_OFF, 0, null),
                    new Tile("Blink", Material.ENDER_PEARL, 0, null),
                    new Tile("PingSpoof", Material.NAME_TAG, 0, null),
                    new Tile("LagScore", Material.HOPPER, 0, null)),
            new Category("Player", Material.ARMOR_STAND, 0, "Blocks, fishing, invalid packets and Anti-ESP.", 25,
                    new Tile("FastBreak", Material.GOLD_PICKAXE, 0, null),
                    new Tile("FastPlace", Material.SMOOTH_BRICK, 0, null),
                    new Tile("Scaffold", Material.LADDER, 0, null),
                    new Tile("Tower", Material.SANDSTONE, 0, null),
                    new Tile("Interact", Material.TRAPPED_CHEST, 0, null),
                    new Tile("Nuker", Material.DIAMOND_PICKAXE, 0, null),
                    new Tile("AutoTool", Material.IRON_PICKAXE, 0, null),
                    new Tile("ChestStealer", Material.CHEST, 0, null),
                    new Tile("AutoPot", Material.POTION, 16421, null),
                    new Tile("Refill", Material.HOPPER, 0, null),
                    new Tile("FastEat", Material.COOKED_BEEF, 0, null),
                    new Tile("FastBow", Material.BOW, 0, null),
                    new Tile("Regen", Material.GOLDEN_APPLE, 0, null),
                    new Tile("BadPackets", Material.PAPER, 0, null),
                    new Tile("PacketOrder", Material.COMPASS, 0, null),
                    new Tile("Crasher", Material.TNT, 0, null),
                    new Tile("AutoFish", Material.RAW_FISH, 0, null),
                    new Tile("Client", Material.BOOK_AND_QUILL, 0, null),
                    new Tile("AutoRespawn", Material.BED, 0, null),
                    new Tile(SHIELD_TILE, Material.EYE_OF_ENDER, 0, null)));

    /** Slots for n tiles on a 45-slot category page: up to 7 per row, rows and columns centred. */
    private static int[] tileSlots(int n) {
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

    // Shared frame: light-blue glass top row, white glass bottom row with the back button (cyan glass) in its first
    // slot, page turning (blue glass) beside the middle and the page's help in its last slot. Icons sit spaced out
    // between them.

    private static final int MAIN_DETECTIONS = 19;
    private static final int MAIN_PLAYERS = 21;
    private static final int MAIN_SETTINGS = 23;
    private static final int MAIN_INFO = 25;

    private static final int BULK_STRICT = 10;
    private static final int BULK_NORMAL = 12;
    private static final int BULK_MILD = 14;
    private static final int BULK_LENIENT = 16;
    private static final int BULK_ALL_ON = 19;
    private static final int BULK_ALL_OFF = 21;
    private static final int BULK_ALERTS_ON = 23;
    private static final int BULK_ALERTS_OFF = 25;
    private static final int BULK_RESET = 31;
    private static final int BULK_CLAUDE = 29;

    private static final int SETTINGS_CANCEL_HITS = 19;
    private static final int SETTINGS_VALIDATE_HITS = 11;
    private static final int SETTINGS_AUTOBAN = 21;
    private static final int SETTINGS_BAN_COMMAND = 23;
    private static final int SETTINGS_COOLDOWN = 25;
    private static final int SETTINGS_CANCEL_LAGGED_HITS = 28;
    private static final int SETTINGS_MITIGATE_HITS = 30;
    private static final int SETTINGS_SETBACK = 32;
    private static final int SETTINGS_BLINK_SETBACK = 33;
    private static final int SETTINGS_CANCEL_HITS_MS = 34;
    private static final int SETTINGS_SETBACK_FIRST = 35;
    private static final int SETTINGS_BAN_MINUTES = 12;
    private static final int SETTINGS_BAN_MODE = 10;
    private static final int SETTINGS_COUNT_FLAGS = 14;
    private static final int SETTINGS_CPS_CAP = 16;
    private static final int SETTINGS_TIMER_DROP = 20;
    private static final int SETTINGS_VELOCITY_PROBE = 24;
    private static final int SETTINGS_REPLAY = 22;
    private static final int SETTINGS_BAN_WAVE = 29;
    private static final int SETTINGS_DISCORD = 31;

    private static final int SHIELD_FIRST = 19;

    private static final int PLAYERS_FIRST = 9;
    private static final int PLAYERS_COUNT = 36;
    private static final int PLAYERS_SEARCH = 49;
    private static final int PLAYER_CHECKS = 9;
    private static final int PLAYER_RECENT = 27;
    private static final int PLAYER_SLOTS = 18;

    private void show(Player player, Page page) {
        int size = page.kind == Kind.PLAYERS || page.kind == Kind.PLAYER ? 54 : 45;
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
            case PLAYERS:
                title = title("Players");
                break;
            case PLAYER:
                title = title(page.history.name());
                break;
            default:
                title = title(page.family);
                break;
        }
        page.inventory = Bukkit.createInventory(page, size, title);
        render(page);
        player.openInventory(page.inventory);
    }

    private void render(Page page) {
        Inventory inv = page.inventory;
        inv.clear();
        int size = inv.getSize();
        for (int i = 0; i < 9; i++) {
            inv.setItem(i, pane(3));
            inv.setItem(size - 9 + i, pane(0));
        }
        if (page.kind != Kind.MAIN) {
            inv.setItem(size - 9, nav(9, "Back", "Click to go back"));
        }
        switch (page.kind) {
            case MAIN:
                renderMain(inv);
                break;
            case DETECTIONS:
                renderDetections(inv);
                break;
            case CATEGORY:
                renderCategory(inv, page.category);
                break;
            case BULK:
                renderBulk(inv);
                break;
            case FAMILY:
                renderFamily(inv, page);
                break;
            case SHIELD:
                renderShield(inv);
                break;
            case PLAYERS:
                renderPlayers(inv, page);
                break;
            case PLAYER:
                renderPlayer(inv, page.history);
                break;
            case SECTION:
                renderSection(inv, page.section);
                break;
            default:
                renderSettingsHub(inv);
                break;
        }
    }

    private void renderMain(Inventory inv) {
        int on = 0;
        long failed = 0;
        long confirmed = 0;
        for (CheckType type : CheckType.values()) {
            on += checks.config().get(type).enabled ? 1 : 0;
            failed += checks.failedCount(type);
            confirmed += checks.confirmedCount(type);
        }
        inv.setItem(MAIN_DETECTIONS, button(Material.FEATHER, 0, "Detections", "List of all detections with"
                + " on/off, alerts and strictness.", "Click to open",
                stat("Active checks", on + "/" + CheckType.values().length)));
        long minutes = (System.currentTimeMillis() - startedAt) / 60000L;
        inv.setItem(MAIN_INFO, button(Material.BOOKSHELF, 0, "Information", "About this server and anticheat.", null,
                stat("Version", plugin.getDescription().getVersion()),
                stat("Server", Bukkit.getBukkitVersion()),
                stat("Client", "1.8.9 (protocol 47)"),
                stat("Online", String.valueOf(Bukkit.getOnlinePlayers().size())),
                stat("Uptime", minutes / 60 + "h " + minutes % 60 + "m"),
                stat("Active checks", on + "/" + CheckType.values().length),
                stat("Failed", String.valueOf(failed)),
                stat("Confirmed", String.valueOf(confirmed))));
        inv.setItem(MAIN_SETTINGS, button(Material.REDSTONE_COMPARATOR, 0, "Settings", "Combat, setbacks, alerts,"
                + " punishment and strictness for all checks. Changes are saved to config.yml at once.",
                "Click to open", stat("Auto-ban", onOff(checks.autoBan()))));
        inv.setItem(MAIN_PLAYERS, button(Material.SKULL_ITEM, 3, "Players", "What players have been flagged for,"
                + " also while offline. Kept for " + checks.history().retentionDays() + " days.",
                "Click to open"));
    }

    private void renderPlayers(Inventory inv, Page page) {
        inv.setItem(inv.getSize() - 1, button(Material.BOOK, 0, "Players", "The most recently flagged players, newest first. Click"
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

    private void renderPlayer(Inventory inv, PlayerHistory h) {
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
            inv.setItem(PLAYER_CHECKS + i, glow(item(type == null ? Material.PAPER : familyIcon(type.family()), 0,
                    (s.confirmed > 0 ? ChatColor.RED : ChatColor.GOLD).toString() + ChatColor.BOLD + id,
                    lore(type == null ? null : description(type), null,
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
            for (String line : wrap(e.detail, WIDTH)) {
                lines.add(ChatColor.WHITE + line);
            }
            inv.setItem(PLAYER_RECENT + i, item(e.ban() ? Material.BARRIER : e.confirmed ? Material.REDSTONE
                    : Material.GLOWSTONE_DUST, 0, (e.ban() ? ChatColor.DARK_RED + "BAN" : (e.confirmed ? ChatColor.RED
                    : ChatColor.GOLD) + e.check) + ChatColor.GRAY + " " + HistoryText.ago(e.millis), lines));
        }
    }

    private void renderDetections(Inventory inv) {
        inv.setItem(inv.getSize() - 1, button(Material.BOOK, 0, "Detections", "All detections split into categories. Green status"
                + " is fully on, yellow partly, red off.", null));
        CheckConfig cfg = checks.config();
        for (Category category : CATEGORIES) {
            int on = 0;
            int total = 0;
            List<String> extra = new ArrayList<>();
            for (Tile tile : category.tiles.values()) {
                List<CheckType> types = families.get(tile.family);
                if (tile.planned != null || types == null) {
                    extra.add(ChatColor.GRAY + tile.family);
                    continue;
                }
                int familyOn = 0;
                for (CheckType type : types) {
                    familyOn += cfg.get(type).enabled ? 1 : 0;
                }
                on += familyOn;
                total += types.size();
                ChatColor color = familyOn == types.size() ? ChatColor.GREEN : familyOn == 0 ? ChatColor.RED
                        : ChatColor.YELLOW;
                extra.add(color + tile.family + ChatColor.GRAY + "  " + familyOn + "/" + types.size());
            }
            ChatColor color = on == total ? ChatColor.GREEN : on == 0 ? ChatColor.RED : ChatColor.YELLOW;
            extra.add(0, ChatColor.GRAY + "Status: " + color + on + "/" + total + " on");
            extra.add("");
            extra.add(bullet("Click to open"));
            extra.add(bullet("Right-click: turn the whole category " + (on > 0 ? "off" : "on")));
            inv.setItem(category.slot, glow(button(category.icon, category.data, category.name, category.text, null,
                    extra.toArray(new String[0])), on > 0));
        }
    }

    private void renderCategory(Inventory inv, Category category) {
        inv.setItem(inv.getSize() - 1, button(category.icon, category.data, category.name, category.text, null));
        CheckConfig cfg = checks.config();
        for (Map.Entry<Integer, Tile> e : category.tiles.entrySet()) {
            Tile tile = e.getValue();
            if (tile.planned != null) {
                inv.setItem(e.getKey(), item(tile.icon, tile.data, ChatColor.GRAY.toString() + ChatColor.BOLD
                        + tile.family.toUpperCase(), lore(tile.planned, null, ChatColor.GRAY + "Not made yet")));
                continue;
            }
            if (tile.family.equals(SHIELD_TILE)) {
                int on = 0;
                for (ShieldOption option : ShieldOption.values()) {
                    on += checks.shield().get(option) ? 1 : 0;
                }
                inv.setItem(e.getKey(), glow(button(tile.icon, tile.data, SHIELD_TILE, "Hides other players' health,"
                        + " effects, equipment and names from cheats.", "Click to open",
                        stat("Status", on + "/" + ShieldOption.values().length + " on")), on > 0));
                continue;
            }
            List<CheckType> types = families.get(tile.family);
            if (types == null) {
                continue;
            }
            int on = 0;
            List<String> extra = new ArrayList<>();
            for (CheckType type : types) {
                boolean enabled = cfg.get(type).enabled;
                on += enabled ? 1 : 0;
                extra.add((enabled ? ChatColor.GREEN + "ON " : ChatColor.RED + "OFF ") + ChatColor.WHITE + type.id()
                        + ChatColor.GRAY + "  " + counts(type));
            }
            ChatColor color = on == types.size() ? ChatColor.GREEN : on == 0 ? ChatColor.RED : ChatColor.YELLOW;
            extra.add(0, ChatColor.GRAY + "Status: " + color + on + "/" + types.size() + " on");
            extra.add("");
            extra.add(bullet("Click to open"));
            extra.add(bullet("Right-click: turn the whole family " + (on > 0 ? "off" : "on")));
            inv.setItem(e.getKey(), glow(button(tile.icon, tile.data, tile.family, familyText(tile.family), null,
                    extra.toArray(new String[0])), on > 0));
        }
    }

    private void renderBulk(Inventory inv) {
        inv.setItem(inv.getSize() - 1, button(Material.BOOK, 0, "All detections", "Actions here affect all "
                + CheckType.values().length + " checks. Strictness changes threshold and decay, not margin."
                + " Default is the strict value from the release.", null));
        inv.setItem(BULK_STRICT, presetButton(Preset.STRICT, 14));
        inv.setItem(BULK_NORMAL, presetButton(Preset.DEFAULT, 4));
        inv.setItem(BULK_MILD, presetButton(Preset.RELAXED, 5));
        inv.setItem(BULK_LENIENT, presetButton(Preset.LENIENT, 0));
        inv.setItem(BULK_ALL_ON, button(Material.INK_SACK, 10, "All checks on", "Turns all checks on.",
                "Click to turn on"));
        inv.setItem(BULK_ALL_OFF, button(Material.INK_SACK, 8, "All checks off", "Turns all checks off.",
                "Click to turn off"));
        inv.setItem(BULK_ALERTS_ON, button(Material.PAPER, 0, "All alerts on", "Chat alerts for all checks."
                + " Violations are always logged.", "Click to turn on"));
        inv.setItem(BULK_ALERTS_OFF, button(Material.EMPTY_MAP, 0, "All alerts off", "No chat alerts."
                + " Violations are still logged in violations.log.", "Click to turn off"));
        inv.setItem(BULK_RESET, button(Material.LAVA_BUCKET, 0, "Reset to default", "Sets threshold, decay"
                + " and margin for all checks back to default. On/off and alerts are kept.",
                "Shift-click to reset"));
        inv.setItem(BULK_CLAUDE, button(Material.NETHER_STAR, 0, ClaudeConfig.NAME, "The strictest config the corpus"
                + " allows (0 legit failures): Reach/Hitbox confirm after 2 hits and remember about 100 hits, other checks"
                + " threshold 2.1 and 40 % decay. Advanced auto-ban (points, decay, combination) with escalation"
                + " 1 h, 1 day, 7 days, permanent. Cancel impossible hits and lag hits on. Auto-ban on/off is not touched.",
                "Shift-click to apply"));
    }

    private ItemStack presetButton(Preset preset, int woolColor) {
        int count = 0;
        for (CheckType type : CheckType.values()) {
            count += Preset.of(type, checks.config().get(type)) == preset ? 1 : 0;
        }
        return button(Material.WOOL, woolColor, "All: " + preset.label, "Threshold " + num(preset.threshold)
                        + ", decay " + num(preset.decayFactor) + "x the check's default.", "Click to apply",
                stat("Used by", count + "/" + CheckType.values().length + " checks"));
    }

    /** Sub-checks per family page and the bottom-row slots that turn its pages. */
    private static final int FAMILY_PER_PAGE = 9;
    private static final int FAMILY_PREVIOUS = 39;
    private static final int FAMILY_NEXT = 41;

    /** The sub-checks on this family page. */
    private List<CheckType> familyPage(Page page) {
        List<CheckType> all = families.get(page.family);
        int from = Math.max(0, Math.min(page.offset, all.size() - 1));
        return all.subList(from, Math.min(all.size(), from + FAMILY_PER_PAGE));
    }

    private void renderFamily(Inventory inv, Page page) {
        String family = page.family;
        List<CheckType> all = families.get(family);
        List<CheckType> types = familyPage(page);
        CheckConfig cfg = checks.config();
        inv.setItem(inv.getSize() - 1, button(familyIcon(family), 0, family, familyText(family), null));
        int pages = (all.size() + FAMILY_PER_PAGE - 1) / FAMILY_PER_PAGE;
        int current = page.offset / FAMILY_PER_PAGE + 1;
        if (current > 1) {
            inv.setItem(FAMILY_PREVIOUS, nav(11, "Previous page", "Page " + (current - 1) + " of " + pages + ": "
                    + all.get(page.offset - FAMILY_PER_PAGE).id() + " ..."));
        }
        if (current < pages) {
            inv.setItem(FAMILY_NEXT, nav(11, "Next page", "Page " + (current + 1) + " of " + pages + ": "
                    + all.get(page.offset + FAMILY_PER_PAGE).id() + " ..."));
        }
        int[] columns = columns(types.size());
        for (int i = 0; i < columns.length; i++) {
            CheckType type = types.get(i);
            CheckSettings s = cfg.get(type);
            Preset preset = Preset.of(type, s);
            Preset next = Preset.next(type, s);
            inv.setItem(9 + columns[i], glow(button(Material.STAINED_CLAY, s.enabled ? 5 : 14, type.id(),
                    description(type), null,
                    stat("Status", onOff(s.enabled)),
                    stat("Strictness", strictness(preset) + ChatColor.WHITE + " " + (preset != null ? preset.label
                            : sameSettings(s, ClaudeConfig.settings(type)) ? ClaudeConfig.NAME : "Custom")),
                    stat("Threshold", num(s.threshold)),
                    stat("Decay", num(s.decay)),
                    stat("Margin", num(s.margin)),
                    stat("Ban-VL", banVl(checks.banRules().banVl(type))),
                    stat("Ban-point", num(checks.banRules().weight(type))),
                    ChatColor.GRAY + "Since start: " + counts(type),
                    "",
                    bullet("Click: turn " + (s.enabled ? "off" : "on")),
                    bullet("Shift-click: strictness " + next.label),
                    bullet("Right-click: ban VL " + banVl(nextBanVl(checks.banRules().banVl(type))))), s.enabled));
            inv.setItem(18 + columns[i], toggle("Alerts", s.alerts, type.id()));
            Punishments.Kind kind = Punishments.kind(type);
            if (kind == Punishments.Kind.NONE) {
                inv.setItem(27 + columns[i], button(Material.INK_SACK, 8, "Mitigation", "Nothing to cancel for"
                        + " this check; only alerts and auto-ban.", null, ChatColor.GRAY + type.id()));
            } else {
                boolean on = checks.punishments().mitigate(type);
                inv.setItem(27 + columns[i], glow(button(Material.INK_SACK, on ? 10 : 1,
                        kind == Punishments.Kind.HITS ? "Cancel hits"
                                : kind == Punishments.Kind.FALL_DAMAGE ? "Give fall damage" : "Setback",
                        kind == Punishments.Kind.HITS ? "On confirmed cheating, the player's hits are dropped for "
                                + checks.cancelHitsMillis() + " ms."
                                : kind == Punishments.Kind.FALL_DAMAGE ? "A fall with NoFall deals the fall damage"
                                + " 1.8.9 would deal for the real fall, once the physics engine sees the landing."
                                : "On confirmed cheating, the player is set back to the last safe position.",
                        "Click to turn " + (on ? "off" : "on"), stat("Status", onOff(on)),
                        ChatColor.GRAY + type.id()), on));
            }
        }
    }

    /** Every setting's item by its SETTINGS_* id; a section page places its own. */
    private void renderSettings(Map<Integer, ItemStack> out) {
        boolean mitigateHits = checks.cancelHits();
        out.put(SETTINGS_MITIGATE_HITS, glow(button(Material.INK_SACK, mitigateHits ? 10 : 1,
                "Cancel hits on cheating", "When a combat check (Reach, KillAura, Velocity ...) confirms cheating, the"
                        + " player's hits are dropped for " + checks.cancelHitsMillis() + " ms. Can be turned off per check.",
                "Click to turn " + (mitigateHits ? "off" : "on"), stat("Status", onOff(mitigateHits))),
                mitigateHits));
        boolean setback = checks.setback();
        out.put(SETTINGS_SETBACK, glow(button(Material.INK_SACK, setback ? 10 : 1, "Setback on cheating",
                "When PredictionA, Speed, Fly, NoSlow, TimerA, InventoryWalk or Blink confirms cheating, the"
                        + " player is set back (PredictionA: where 1.8.9 would have moved them; otherwise the last"
                        + " position on the ground without failures). Can be turned off per check.",
                "Click to turn " + (setback ? "off" : "on"), stat("Status", onOff(setback))), setback));
        boolean first = checks.setbackFirstFail();
        out.put(SETTINGS_SETBACK_FIRST, glow(button(Material.FEATHER, 0, "Setback on first failure",
                "PredictionA sets back on every failure, not only once confirmed: the player ends up where"
                        + " 1.8.9 would have moved them and keeps their velocity (fall, knockback). Requires"
                        + " Setback on cheating and PredictionA's setback.",
                "Click to turn " + (first ? "off" : "on"), stat("Status", onOff(first))), first));
        boolean blinkBack = checks.blinkSetback();
        out.put(SETTINGS_BLINK_SETBACK, glow(button(Material.ENDER_PEARL, 0, "Teleport back on Blink",
                "Every time BlinkB-F flags, the player is set back to where the blink started,"
                        + " so the blink does not move them. Frozen and lagging clients are not flagged.",
                "Click to turn " + (blinkBack ? "off" : "on"), stat("Status", onOff(blinkBack))), blinkBack));
        long hitsMs = checks.cancelHitsMillis();
        out.put(SETTINGS_CANCEL_HITS_MS, button(Material.WATCH, 0, "Hit cancelling", "How long hits"
                        + " are dropped after a confirmed combat check.",
                "Click: " + nextCancelHits(hitsMs) + " ms", stat("Now", hitsMs + " ms")));
        boolean cancelHits = checks.cancelImpossibleHits();
        out.put(SETTINGS_CANCEL_HITS, glow(button(Material.INK_SACK, cancelHits ? 10 : 1, "Cancel impossible hits",
                "Drops a hit when even the closest point on the target was out of reach (requires ReachB), or when"
                        + " the client held it back during a blink (requires BlinkB).",
                "Click to turn " + (cancelHits ? "off" : "on"), stat("Status", onOff(cancelHits))), cancelHits));
        boolean validate = checks.validateHits();
        out.put(SETTINGS_VALIDATE_HITS, glow(button(Material.IRON_SWORD, 0, "Server decides hits",
                "Every hit is held until the client's tick ends and recomputed on the server: only hits where the aim"
                        + " hits the hitbox within 3.0 blocks get through. Reach and Hitboxes deal no damage, and hits"
                        + " through full blocks (WallA/WallC) are cancelled.",
                "Click to turn " + (validate ? "off" : "on"), stat("Status", onOff(validate))), validate));
        boolean laggedHits = checks.cancelLaggedHits();
        out.put(SETTINGS_CANCEL_LAGGED_HITS, glow(button(Material.INK_SACK, laggedHits ? 10 : 1,
                "Cancel lag hits", "Drops a hit from a player with confirmed Backtrack or FakeLag while"
                        + " the client is holding packets back right now. Never hits a legit player with a lag spike.",
                "Click to turn " + (laggedHits ? "off" : "on"), stat("Status", onOff(laggedHits))), laggedHits));
        boolean timerDrop = checks.timerDrop();
        out.put(SETTINGS_TIMER_DROP, glow(button(Material.WATCH, 0, "Timer: drop extra packets",
                "Movement packets beyond 20 per second (TimerA) are thrown away before the server sees them, so timer gives"
                        + " no extra speed, faster eating or bow. Lag spikes are never hit.",
                "Click to turn " + (timerDrop ? "off" : "on"), stat("Status", onOff(timerDrop))), timerDrop));
        boolean probe = checks.velocityProbe();
        out.put(SETTINGS_VELOCITY_PROBE, glow(button(Material.SLIME_BALL, 0, "Velocity probe",
                "Every ~" + checks.velocityProbeIntervalSeconds() + " seconds a player out of combat gets a small"
                        + " push upwards (about 0.2 block). VelocityA judges it as knockback, so AntiKB is caught without combat."
                        + " Players may feel a small hop.",
                "Click to turn " + (probe ? "off" : "on"), stat("Status", onOff(probe))), probe));
        boolean replay = checks.replayEnabled();
        boolean testMode = checks.testMode();
        out.put(SETTINGS_REPLAY, glow(button(Material.PAINTING, 0, "Auto-replay on flag",
                "When someone flags confirmed, the time before and after is saved as a trace in replays/. See them with"
                        + " /ac replays. Test mode: every flag from every player (also unconfirmed) is saved in"
                        + " replays/test/ (/ac test).",
                null, stat("Status", onOff(replay)), stat("Test mode", onOff(testMode)), "",
                bullet("Click: turn " + (replay ? "off" : "on")),
                bullet("Right-click: test mode " + (testMode ? "off" : "on"))), replay || testMode));
        boolean cpsCap = checks.cpsCap();
        int cps = checks.cpsCapLimit();
        out.put(SETTINGS_CPS_CAP, glow(button(Material.FEATHER, 0, "CPS limit", "Hits above " + cps
                        + " clicks per second do not count, and the player is told in chat. 1.8 clients only.",
                null, stat("Status", onOff(cpsCap)), stat("Limit", cps + " CPS"), "",
                bullet("Click: turn " + (cpsCap ? "off" : "on")),
                bullet("Right-click: +1 CPS"),
                bullet("Shift-click: -1 CPS")), cpsCap));
        boolean autoBan = checks.autoBan();
        BanRules rules = checks.banRules();
        boolean advanced = rules.mode == BanRules.Mode.ADVANCED;
        out.put(SETTINGS_BAN_MODE, glow(button(advanced ? Material.DIAMOND : Material.IRON_INGOT, 0,
                "Auto-ban: " + (advanced ? "Advanced" : "Simple"), advanced
                        ? "Every confirmed check gives points (ban points per check), points halve every "
                        + num(rules.halfLifeMinutes) + " min, several different checks give a bonus. Ban at "
                        + num(rules.banScore) + " points."
                        : "Ban when one check reaches its ban VL (set per check with right-click), e.g. 10 Reach.",
                "Click: " + (advanced ? "Simple" : "Advanced"), stat("Now", advanced ? "Advanced" : "Simple")),
                advanced));
        boolean flags = rules.countFlags;
        out.put(SETTINGS_COUNT_FLAGS, glow(button(Material.INK_SACK, flags ? 10 : 1, "Simple: count all flags",
                "On: ban VL counts every flag (every alert). Off: only confirmed (red !). Simple mode only.",
                "Click to turn " + (flags ? "off" : "on"), stat("Status", onOff(flags))), flags));
        out.put(SETTINGS_AUTOBAN, glow(button(Material.INK_SACK, autoBan ? 10 : 1, "Auto-ban", "Ban automatically"
                        + " (simple: ban VL per check; advanced: points). Players with cryon.bypass are never banned.",
                "Click to turn " + (autoBan ? "off" : "on"), stat("Status", onOff(autoBan))), autoBan));
        long banMinutes = checks.banMinutes();
        long[] steps = checks.escalation();
        out.put(SETTINGS_BAN_MINUTES, button(Material.WATCH, 0, "Ban length", steps.length > 0
                        ? "Escalation is set in config.yml (punishment.escalation): " + escalationText(steps)
                        + ". This length is only used without escalation."
                        : "How long an auto-ban lasts. Afterwards the player can join again. Permanent uses"
                        + " the ban command. Escalation (1 h, 1 day ...) is set in config.yml or with ClaudeConfig.",
                "Click: " + banLength(nextBanMinutes(banMinutes)), stat("Now", banLength(banMinutes))));
        List<String> command = new ArrayList<>();
        command.add(ChatColor.GRAY + "Now:");
        for (String line : wrap(checks.banCommand(), WIDTH)) {
            command.add(ChatColor.WHITE + line);
        }
        command.add(ChatColor.GRAY + "{player} = name, {check} = check ID,");
        command.add(ChatColor.GRAY + "{vl} = VL, {detail} = evidence (e.g. reach)");
        command.add("");
        command.add(bullet("Click: type a new command in chat"));
        command.add(bullet("Right-click: reset to default"));
        out.put(SETTINGS_BAN_COMMAND, button(Material.BOOK_AND_QUILL, 0, "Ban command", "Run from the console"
                + " on a permanent auto-ban (ban length permanent).", null, command.toArray(new String[0])));
        boolean wave = checks.banWaveEnabled();
        int queued = checks.banWave().size();
        out.put(SETTINGS_BAN_WAVE, glow(button(Material.TNT, 0, "Ban waves", "Auto-bans are queued and"
                        + " run together at the next wave (fixed interval + random delay), so the cheater cannot"
                        + " see which check caught them. The queue is kept across restarts. See /ac banwave.", null,
                stat("Status", onOff(wave)), stat("Queued", String.valueOf(queued)),
                stat("Next wave", com.rajozost.anticheat.core.punish.BanWave.duration(
                        checks.banWave().nextWave() - System.currentTimeMillis())), "",
                bullet("Click: turn " + (wave ? "off" : "on")),
                bullet("Shift-click: run wave now (" + queued + ")")), wave));
        boolean discordOn = checks.discordEnabled();
        boolean discordOk = checks.discordActive();
        out.put(SETTINGS_DISCORD, glow(button(Material.SIGN, 0, "Discord webhook", "Alerts (batched into one"
                        + " message at a time) and bans are sent to a Discord channel. The URL is set in config.yml"
                        + " (discord.webhook-url). Test with /ac discord test.",
                "Click to turn " + (discordOn ? "off" : "on"), stat("Status", onOff(discordOn)),
                stat("Webhook", discordOk ? "ok" : checks.discordHasUrl() ? "error" : "missing")), discordOn));
        long cooldown = checks.alertCooldownMillis();
        out.put(SETTINGS_COOLDOWN, button(Material.WATCH, 0, "Alert cooldown", "Shortest time between two"
                        + " chat alerts for the same player and check. Everything is still logged.",
                "Click: " + nextCooldown(cooldown) + " ms", stat("Now", cooldown + " ms")));
    }

    /** Settings hub: one icon per section and the strictness page for all checks, spaced over the middle row. */
    private static final int HUB_STRICTNESS = 26;

    /** A group on the settings page, with its settings (SETTINGS_* ids) in the order they are shown. */
    private enum Section {
        COMBAT("Combat", Material.IRON_SWORD, 18, "What happens to hits: the server's own hit check, cancelling"
                + " hits from cheaters, the CPS limit and the knockback probe.", SETTINGS_VALIDATE_HITS,
                SETTINGS_CANCEL_HITS, SETTINGS_CANCEL_LAGGED_HITS, SETTINGS_MITIGATE_HITS, SETTINGS_CANCEL_HITS_MS,
                SETTINGS_CPS_CAP, SETTINGS_VELOCITY_PROBE),
        SETBACKS("Setbacks", Material.FEATHER, 20, "Pulling cheaters back: setbacks for movement cheats, Blink and"
                + " Timer.", SETTINGS_SETBACK, SETTINGS_SETBACK_FIRST, SETTINGS_BLINK_SETBACK, SETTINGS_TIMER_DROP),
        ALERTS("Alerts", Material.PAPER, 22, "Who hears about a flag and when: chat cooldown, Discord and"
                + " replays. Every flag is always written to violations.log.", SETTINGS_COOLDOWN, SETTINGS_DISCORD,
                SETTINGS_REPLAY),
        PUNISHMENT("Punishment", Material.IRON_AXE, 24, "Auto-ban, ban length, ban command and ban waves. With"
                + " auto-ban on, a player is banned when a check reaches its ban VL (simple) or the points reach the"
                + " limit (advanced).", SETTINGS_AUTOBAN, SETTINGS_BAN_MODE, SETTINGS_COUNT_FLAGS,
                SETTINGS_BAN_MINUTES, SETTINGS_BAN_COMMAND, SETTINGS_BAN_WAVE);

        final String name;
        final Material icon;
        final int hubSlot;
        final String text;
        final int[] settings;
        /** Slot of each setting: up to four spaced in the middle row, more split over rows 1 and 3. */
        final int[] slots;

        Section(String name, Material icon, int hubSlot, String text, int... settings) {
            this.name = name;
            this.icon = icon;
            this.hubSlot = hubSlot;
            this.text = text;
            this.settings = settings;
            this.slots = new int[settings.length];
            int n = settings.length;
            if (n <= 4) {
                int[] cols = columns(n);
                for (int i = 0; i < n; i++) {
                    slots[i] = 18 + cols[i];
                }
            } else {
                int top = (n + 1) / 2;
                int[] first = columns(top);
                int[] second = columns(n - top);
                for (int i = 0; i < top; i++) {
                    slots[i] = 9 + first[i];
                }
                for (int i = 0; i < n - top; i++) {
                    slots[top + i] = 27 + second[i];
                }
            }
        }

        /** The SETTINGS_* id at this slot, or -1. */
        int settingAt(int slot) {
            for (int i = 0; i < slots.length; i++) {
                if (slots[i] == slot) {
                    return settings[i];
                }
            }
            return -1;
        }
    }

    private void renderSettingsHub(Inventory inv) {
        inv.setItem(inv.getSize() - 1, button(Material.BOOK, 0, "Settings", "Pick a group. Changes are saved to"
                + " config.yml at once.", null));
        Map<Integer, ItemStack> all = new HashMap<>();
        renderSettings(all);
        for (Section section : Section.values()) {
            List<String> extra = new ArrayList<>();
            int on = 0;
            int toggles = 0;
            for (int id : section.settings) {
                ItemMeta meta = all.get(id).getItemMeta();
                String name = ChatColor.stripColor(meta.getDisplayName());
                String status = null;
                String now = null;
                for (String line : meta.getLore()) {
                    String plain = ChatColor.stripColor(line);
                    if (status == null && plain.startsWith("Status: ")) {
                        status = plain.substring(8);
                    } else if (now == null && plain.startsWith("Now: ")) {
                        now = plain.substring(5);
                    }
                }
                if (status != null) {
                    toggles++;
                    boolean active = status.startsWith("ON");
                    on += active ? 1 : 0;
                    extra.add((active ? ChatColor.GREEN : ChatColor.RED) + "\u25cf " + ChatColor.WHITE + name);
                } else {
                    extra.add(ChatColor.AQUA + "\u25cf " + ChatColor.WHITE + name + (now == null ? ""
                            : ChatColor.GRAY + ": " + ChatColor.WHITE + now));
                }
            }
            inv.setItem(section.hubSlot, glow(button(section.icon, 0, section.name, section.text, "Click to open",
                    extra.toArray(new String[0])), on > 0 && toggles > 0));
        }
        int strict = 0;
        for (CheckType type : CheckType.values()) {
            strict += Preset.of(type, checks.config().get(type)) == Preset.STRICT ? 1 : 0;
        }
        inv.setItem(HUB_STRICTNESS, button(Material.DIAMOND, 0, "Strictness", "Strictness for all checks at once,"
                + " all checks or alerts on/off, " + ClaudeConfig.NAME + " and reset to default. Single checks are"
                + " set under Detections.", "Click to open",
                stat("Strict", strict + "/" + CheckType.values().length + " checks")));
    }

    private void renderSection(Inventory inv, Section section) {
        inv.setItem(inv.getSize() - 1, button(section.icon, 0, section.name, section.text, null));
        Map<Integer, ItemStack> all = new HashMap<>();
        renderSettings(all);
        for (int i = 0; i < section.settings.length; i++) {
            inv.setItem(section.slots[i], all.get(section.settings[i]));
        }
    }

    private void clickSettingsHub(Player player, int slot) {
        if (slot == HUB_STRICTNESS) {
            later(() -> show(player, new Page(Kind.BULK, null)));
            return;
        }
        for (Section section : Section.values()) {
            if (section.hubSlot == slot) {
                Page page = new Page(Kind.SECTION, null);
                page.section = section;
                later(() -> show(player, page));
                return;
            }
        }
    }

    private void renderShield(Inventory inv) {
        inv.setItem(inv.getSize() - 1, button(Material.BOOK, 0, SHIELD_TILE, "The server sends fake or empty values about"
                + " other players, so ESP cheats cannot read them.", null));
        ShieldOption[] options = ShieldOption.values();
        for (int i = 0; i < options.length && i < 7; i++) {
            ShieldOption option = options[i];
            boolean on = checks.shield().get(option);
            List<String> extra = new ArrayList<>();
            extra.add(stat("Status", onOff(on)));
            extra.add(ChatColor.GRAY + "anti-esp." + option.key() + " (default " + (option.defaultValue()
                    ? "on" : "off") + ")");
            if (option == ShieldOption.NAMES) {
                extra.add(ChatColor.RED + "Applies to players who join afterwards.");
                extra.add(ChatColor.GRAY + "Cheats see " + checks.shield().fakeName() + " on everyone;");
                extra.add(ChatColor.GRAY + "legit players see the real name.");
            }
            extra.add("");
            extra.add(bullet("Click to turn " + (on ? "off" : "on")));
            inv.setItem(SHIELD_FIRST + i, glow(button(Material.INK_SACK, on ? 10 : 1, shieldName(option),
                    shieldText(option), null, extra.toArray(new String[0])), on));
        }
    }

    // ---- clicks ---------------------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getView().getTopInventory();
        if (top == null || !(top.getHolder() instanceof Page)) {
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
        Page page = (Page) top.getHolder();
        if (page.kind != Kind.MAIN && slot == top.getSize() - 9) {
            if (page.kind == Kind.PLAYERS) {
                later(() -> show(player, new Page(Kind.MAIN, null)));
            } else if (page.kind == Kind.PLAYER) {
                later(() -> openPlayers(player));
            } else if (page.kind == Kind.FAMILY || page.kind == Kind.SHIELD) {
                Category category = categoryOf(page.kind == Kind.SHIELD ? SHIELD_TILE : page.family);
                later(() -> show(player, category == null ? new Page(Kind.DETECTIONS, null)
                        : new Page(Kind.CATEGORY, null, category)));
            } else {
                Kind parent = page.kind == Kind.DETECTIONS || page.kind == Kind.SETTINGS ? Kind.MAIN
                        : page.kind == Kind.SECTION || page.kind == Kind.BULK ? Kind.SETTINGS : Kind.DETECTIONS;
                later(() -> show(player, new Page(parent, null)));
            }
            return;
        }
        switch (page.kind) {
            case MAIN:
                clickMain(player, slot);
                break;
            case DETECTIONS:
                clickDetections(player, slot, event.getClick());
                break;
            case CATEGORY:
                clickCategory(player, page.category, slot, event.getClick());
                break;
            case BULK:
                clickBulk(player, slot, event.getClick());
                break;
            case FAMILY:
                clickFamily(player, page, slot, event.getClick());
                break;
            case SHIELD:
                clickShield(player, slot);
                break;
            case PLAYERS:
                clickPlayers(player, page, slot);
                break;
            case PLAYER:
                break;
            case SECTION:
                int setting = page.section.settingAt(slot);
                if (setting >= 0) {
                    clickSettings(player, setting, event.getClick());
                }
                break;
            default:
                clickSettingsHub(player, slot);
                break;
        }
        render(page);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Page) {
            event.setCancelled(true);
        }
    }

    private void clickMain(Player player, int slot) {
        if (slot == MAIN_DETECTIONS) {
            later(() -> show(player, new Page(Kind.DETECTIONS, null)));
        } else if (slot == MAIN_SETTINGS) {
            later(() -> show(player, new Page(Kind.SETTINGS, null)));
        } else if (slot == MAIN_PLAYERS) {
            later(() -> openPlayers(player));
        }
    }

    /** Opens the players page at once and fills it when the history thread answers. */
    private void openPlayers(Player player) {
        Page page = new Page(Kind.PLAYERS, null);
        show(player, page);
        checks.history().recent(PLAYERS_COUNT, list -> {
            page.players = list;
            if (player.getOpenInventory().getTopInventory().getHolder() == page) {
                render(page);
            }
        });
    }

    private void openPlayer(Player player, String nameOrUuid) {
        checks.history().find(nameOrUuid, h -> {
            if (!player.isOnline()) {
                return;
            }
            if (h == null) {
                player.sendMessage(prefix() + "No detections saved for " + ChatColor.AQUA + nameOrUuid
                        + ChatColor.WHITE + ".");
                return;
            }
            Page page = new Page(Kind.PLAYER, null);
            page.history = h;
            show(player, page);
        });
    }

    private void clickPlayers(Player player, Page page, int slot) {
        if (slot == PLAYERS_SEARCH) {
            awaitingLookup.add(player.getUniqueId());
            awaitingBanCommand.remove(player.getUniqueId());
            later(player::closeInventory);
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

    private void clickDetections(Player player, int slot, ClickType click) {
        for (Category category : CATEGORIES) {
            if (category.slot != slot) {
                continue;
            }
            if (!click.isRightClick()) {
                later(() -> show(player, new Page(Kind.CATEGORY, null, category)));
                return;
            }
            List<CheckType> types = new ArrayList<>();
            for (Tile tile : category.tiles.values()) {
                List<CheckType> family = families.get(tile.family);
                if (tile.planned == null && family != null) {
                    types.addAll(family);
                }
            }
            boolean anyOn = false;
            for (CheckType type : types) {
                anyOn |= checks.config().get(type).enabled;
            }
            Map<CheckType, CheckSettings> changed = new EnumMap<>(CheckType.class);
            for (CheckType type : types) {
                changed.put(type, checks.config().get(type).withEnabled(!anyOn));
            }
            checks.updateAll(changed, player.getName());
            player.sendMessage(prefix() + category.name + " is now " + onOff(!anyOn));
            return;
        }
    }

    private void clickCategory(Player player, Category category, int slot, ClickType click) {
        Tile tile = category.tiles.get(slot);
        if (tile == null) {
            return;
        }
        if (tile.planned != null) {
            player.sendMessage(prefix() + tile.family + " is not made yet.");
            return;
        }
        if (tile.family.equals(SHIELD_TILE)) {
            later(() -> show(player, new Page(Kind.SHIELD, null)));
            return;
        }
        List<CheckType> types = families.get(tile.family);
        if (types == null) {
            return;
        }
        if (click.isRightClick()) {
            boolean anyOn = false;
            for (CheckType type : types) {
                anyOn |= checks.config().get(type).enabled;
            }
            Map<CheckType, CheckSettings> changed = new EnumMap<>(CheckType.class);
            for (CheckType type : types) {
                changed.put(type, checks.config().get(type).withEnabled(!anyOn));
            }
            checks.updateAll(changed, player.getName());
            player.sendMessage(prefix() + tile.family + " is now " + onOff(!anyOn));
        } else {
            later(() -> show(player, new Page(Kind.FAMILY, tile.family)));
        }
    }

    private void clickBulk(Player player, int slot, ClickType click) {
        Map<CheckType, CheckSettings> changed = new EnumMap<>(CheckType.class);
        String message;
        switch (slot) {
            case BULK_STRICT:
            case BULK_NORMAL:
            case BULK_MILD:
            case BULK_LENIENT:
                Preset preset = slot == BULK_STRICT ? Preset.STRICT : slot == BULK_NORMAL ? Preset.DEFAULT
                        : slot == BULK_MILD ? Preset.RELAXED : Preset.LENIENT;
                for (CheckType type : CheckType.values()) {
                    changed.put(type, preset.apply(type, checks.config().get(type)));
                }
                message = "All checks now have strictness " + ChatColor.AQUA + preset.label;
                break;
            case BULK_ALL_ON:
            case BULK_ALL_OFF:
                boolean enabled = slot == BULK_ALL_ON;
                for (CheckType type : CheckType.values()) {
                    changed.put(type, checks.config().get(type).withEnabled(enabled));
                }
                message = "All checks are now " + onOff(enabled);
                break;
            case BULK_ALERTS_ON:
            case BULK_ALERTS_OFF:
                boolean alerts = slot == BULK_ALERTS_ON;
                for (CheckType type : CheckType.values()) {
                    changed.put(type, checks.config().get(type).withAlerts(alerts));
                }
                message = "Alerts for all checks are now " + onOff(alerts);
                break;
            case BULK_CLAUDE:
                if (!click.isShiftClick()) {
                    player.sendMessage(prefix() + "Shift-click to apply " + ClaudeConfig.NAME + ".");
                    return;
                }
                checks.applyClaudeConfig(player.getName());
                player.sendMessage(prefix() + ClaudeConfig.NAME + " is applied. Auto-ban is "
                        + onOff(checks.autoBan()) + ChatColor.WHITE + ".");
                return;
            case BULK_RESET:
                if (!click.isShiftClick()) {
                    player.sendMessage(prefix() + "Shift-click to reset all checks.");
                    return;
                }
                for (CheckType type : CheckType.values()) {
                    CheckSettings s = checks.config().get(type);
                    CheckSettings d = CheckConfig.defaultSettings(type);
                    changed.put(type, new CheckSettings(s.enabled, s.alerts, d.threshold, d.decay, d.margin));
                }
                message = "All checks are reset to default";
                break;
            default:
                return;
        }
        checks.updateAll(changed, player.getName());
        player.sendMessage(prefix() + message);
    }

    private void clickFamily(Player player, Page page, int slot, ClickType click) {
        int total = families.get(page.family).size();
        if (slot == FAMILY_PREVIOUS && page.offset >= FAMILY_PER_PAGE) {
            page.offset -= FAMILY_PER_PAGE;
            return;
        }
        if (slot == FAMILY_NEXT && page.offset + FAMILY_PER_PAGE < total) {
            page.offset += FAMILY_PER_PAGE;
            return;
        }
        if (slot >= 36) {
            return;
        }
        List<CheckType> types = familyPage(page);
        int[] columns = columns(types.size());
        int index = -1;
        for (int i = 0; i < columns.length; i++) {
            if (columns[i] == slot % 9) {
                index = i;
            }
        }
        if (index < 0) {
            return;
        }
        CheckType type = types.get(index);
        CheckSettings s = checks.config().get(type);
        switch (slot / 9) {
            case 1:
                if (click.isRightClick() && !click.isShiftClick()) {
                    int vl = nextBanVl(checks.banRules().banVl(type));
                    checks.setBanVl(type, vl, player.getName());
                    player.sendMessage(prefix() + type.id() + " ban-VL " + ChatColor.AQUA + banVl(vl));
                } else if (click.isShiftClick()) {
                    Preset next = Preset.next(type, s);
                    checks.update(type, next.apply(type, s), player.getName());
                    player.sendMessage(prefix() + type.id() + " strictness " + ChatColor.AQUA + next.label
                            + ChatColor.WHITE + " (threshold " + num(next.threshold) + ", decay "
                            + num(next.decay(type)) + ")");
                } else {
                    checks.setEnabled(type, !s.enabled, player.getName());
                    player.sendMessage(prefix() + type.id() + " is now " + onOff(!s.enabled));
                }
                break;
            case 2:
                checks.setAlerts(type, !s.alerts, player.getName());
                player.sendMessage(prefix() + type.id() + " alerts " + onOff(!s.alerts));
                break;
            case 3:
                if (Punishments.kind(type) != Punishments.Kind.NONE) {
                    boolean mitigate = !checks.punishments().mitigate(type);
                    checks.setMitigate(type, mitigate, player.getName());
                    player.sendMessage(prefix() + type.id() + " mitigation " + onOff(mitigate));
                }
                break;
            default:
                break;
        }
    }

    private void clickShield(Player player, int slot) {
        int index = slot - SHIELD_FIRST;
        ShieldOption[] options = ShieldOption.values();
        if (index < 0 || index >= options.length || index >= 7) {
            return;
        }
        ShieldOption option = options[index];
        boolean value = !checks.shield().get(option);
        checks.setShield(option, value, player.getName());
        player.sendMessage(prefix() + "Anti-ESP " + shieldName(option) + " " + onOff(value)
                + (option == ShieldOption.NAMES ? ChatColor.WHITE + " (for players who join from now on)" : ""));
    }

    private void clickSettings(Player player, int slot, ClickType click) {
        switch (slot) {
            case SETTINGS_CANCEL_HITS:
                boolean cancel = !checks.cancelImpossibleHits();
                checks.setCancelImpossibleHits(cancel, player.getName());
                player.sendMessage(prefix() + "Cancel impossible hits " + onOff(cancel));
                break;
            case SETTINGS_VALIDATE_HITS:
                boolean validate = !checks.validateHits();
                checks.setValidateHits(validate, player.getName());
                player.sendMessage(prefix() + "Server decides hits " + onOff(validate));
                break;
            case SETTINGS_TIMER_DROP:
                boolean drop = !checks.timerDrop();
                checks.setTimerDrop(drop, player.getName());
                player.sendMessage(prefix() + "Timer: drop extra packets " + onOff(drop));
                break;
            case SETTINGS_VELOCITY_PROBE:
                boolean probe = !checks.velocityProbe();
                checks.setVelocityProbe(probe, player.getName());
                player.sendMessage(prefix() + "Velocity probe " + onOff(probe));
                break;
            case SETTINGS_REPLAY:
                if (click.isRightClick()) {
                    boolean test = !checks.testMode();
                    checks.setTestMode(test, player.getName());
                    player.sendMessage(prefix() + "Test mode (replay of every flag) " + onOff(test));
                } else {
                    boolean rec = !checks.replayEnabled();
                    checks.setReplayEnabled(rec, player.getName());
                    player.sendMessage(prefix() + "Auto-replay on flag " + onOff(rec));
                }
                break;
            case SETTINGS_CANCEL_LAGGED_HITS:
                boolean lagged = !checks.cancelLaggedHits();
                checks.setCancelLaggedHits(lagged, player.getName());
                player.sendMessage(prefix() + "Cancel lag hits " + onOff(lagged));
                break;
            case SETTINGS_CPS_CAP:
                if (click.isShiftClick() || click.isRightClick()) {
                    int cps = checks.cpsCapLimit() + (click.isShiftClick() ? -1 : 1);
                    checks.setCpsCapLimit(cps, player.getName());
                    player.sendMessage(prefix() + "CPS limit " + ChatColor.AQUA + checks.cpsCapLimit() + " CPS");
                } else {
                    boolean cap = !checks.cpsCap();
                    checks.setCpsCap(cap, player.getName());
                    player.sendMessage(prefix() + "CPS limit " + onOff(cap));
                }
                break;
            case SETTINGS_BAN_MODE:
                BanRules.Mode mode = checks.banRules().mode == BanRules.Mode.ADVANCED ? BanRules.Mode.SIMPLE
                        : BanRules.Mode.ADVANCED;
                checks.setBanMode(mode, player.getName());
                player.sendMessage(prefix() + "Auto-ban mode " + ChatColor.AQUA
                        + (mode == BanRules.Mode.ADVANCED ? "advanced" : "simple"));
                break;
            case SETTINGS_COUNT_FLAGS:
                boolean count = !checks.banRules().countFlags;
                checks.setCountFlags(count, player.getName());
                player.sendMessage(prefix() + "Simple auto-ban counts all flags " + onOff(count));
                break;
            case SETTINGS_AUTOBAN:
                boolean value = !checks.autoBan();
                checks.setAutoBan(value, player.getName());
                player.sendMessage(prefix() + "Auto-ban " + onOff(value));
                break;
            case SETTINGS_MITIGATE_HITS:
                boolean hits = !checks.cancelHits();
                checks.setCancelHits(hits, player.getName());
                player.sendMessage(prefix() + "Cancel hits on cheating " + onOff(hits));
                break;
            case SETTINGS_SETBACK:
                boolean back = !checks.setback();
                checks.setSetback(back, player.getName());
                player.sendMessage(prefix() + "Setback on cheating " + onOff(back));
                break;
            case SETTINGS_SETBACK_FIRST:
                boolean first = !checks.setbackFirstFail();
                checks.setSetbackFirstFail(first, player.getName());
                player.sendMessage(prefix() + "Setback on first failure " + onOff(first));
                break;
            case SETTINGS_BLINK_SETBACK:
                boolean blinkBack = !checks.blinkSetback();
                checks.setBlinkSetback(blinkBack, player.getName());
                player.sendMessage(prefix() + "Teleport back on Blink " + onOff(blinkBack));
                break;
            case SETTINGS_CANCEL_HITS_MS:
                long ms = nextCancelHits(checks.cancelHitsMillis());
                checks.setCancelHitsMillis(ms, player.getName());
                player.sendMessage(prefix() + "Hit cancelling " + ChatColor.AQUA + ms + " ms");
                break;
            case SETTINGS_BAN_COMMAND:
                if (click.isRightClick()) {
                    checks.setBanCommand(CheckService.DEFAULT_BAN_COMMAND, player.getName());
                    player.sendMessage(prefix() + "Ban command reset to: " + ChatColor.AQUA
                            + CheckService.DEFAULT_BAN_COMMAND);
                    break;
                }
                awaitingBanCommand.add(player.getUniqueId());
                awaitingLookup.remove(player.getUniqueId());
                later(player::closeInventory);
                player.sendMessage(prefix() + "Type the new ban command in chat (without /), or "
                        + ChatColor.AQUA + "cancel" + ChatColor.WHITE + ".");
                player.sendMessage(prefix() + "{player} = player name, {check} = check IDs. Now: "
                        + ChatColor.AQUA + checks.banCommand());
                break;
            case SETTINGS_BAN_MINUTES:
                long minutes = nextBanMinutes(checks.banMinutes());
                checks.setBanMinutes(minutes, player.getName());
                player.sendMessage(prefix() + "Ban length " + ChatColor.AQUA + banLength(minutes));
                break;
            case SETTINGS_BAN_WAVE:
                if (click.isShiftClick()) {
                    java.util.List<com.rajozost.anticheat.core.punish.BanWave.Entry> due = checks.banWave().runNow();
                    if (due.isEmpty()) {
                        player.sendMessage(prefix() + "The ban wave queue is empty.");
                    } else {
                        checks.runBanWave(due, player.getName());
                    }
                } else {
                    boolean on = !checks.banWaveEnabled();
                    checks.setBanWaveEnabled(on, player.getName());
                    player.sendMessage(prefix() + "Ban waves " + onOff(on));
                }
                break;
            case SETTINGS_DISCORD:
                boolean d = !checks.discordEnabled();
                checks.setDiscordEnabled(d, player.getName());
                player.sendMessage(prefix() + "Discord webhook " + onOff(d) + (d && !checks.discordActive()
                        ? ChatColor.RED + " (missing a valid discord.webhook-url in config.yml)" : ""));
                break;
            case SETTINGS_COOLDOWN:
                long next = nextCooldown(checks.alertCooldownMillis());
                checks.setAlertCooldownMillis(next, player.getName());
                player.sendMessage(prefix() + "Alert cooldown " + ChatColor.AQUA + next + " ms");
                break;
            default:
                break;
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncPlayerChatEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        if (awaitingLookup.remove(id)) {
            event.setCancelled(true);
            String name = event.getMessage().trim();
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player player = Bukkit.getPlayer(id);
                if (player == null || !player.hasPermission(PERMISSION)) {
                    return;
                }
                if (name.isEmpty() || name.equalsIgnoreCase("cancel")) {
                    openPlayers(player);
                    return;
                }
                Player online = Bukkit.getPlayerExact(name);
                openPlayer(player, online != null ? online.getUniqueId().toString() : name);
            });
            return;
        }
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
                checks.setBanCommand(command, player.getName());
                player.sendMessage(prefix() + "Ban command set to: " + ChatColor.AQUA + command);
            }
            Page punishment = new Page(Kind.SECTION, null);
            punishment.section = Section.PUNISHMENT;
            show(player, punishment);
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        awaitingBanCommand.remove(event.getPlayer().getUniqueId());
        awaitingLookup.remove(event.getPlayer().getUniqueId());
    }

    // ---- texts ----------------------------------------------------------------------------------------------------

    private static final Map<String, String> FAMILY_TEXT = new HashMap<>();
    private static final Map<CheckType, String> CHECK_TEXT = new EnumMap<>(CheckType.class);

    static {
        FAMILY_TEXT.put("Reach", "Hits further away than vanilla reach of 3 blocks.");
        FAMILY_TEXT.put("Hitbox", "Hits that only land if the target's hitbox is made bigger.");
        FAMILY_TEXT.put("Misplace", "The client shows other players closer than they are (small reach a ray can't see).");
        FAMILY_TEXT.put("Aim", "Aim patterns from aimbots and AimAssist: smooth easing, perfect tracking, repeated turns.");
        FAMILY_TEXT.put("KillAura", "Attacks in an order or with rotations a real client does not make.");
        FAMILY_TEXT.put("Wall", "Hits through blocks or through another player.");
        FAMILY_TEXT.put("Timer", "The client ticks faster or slower than 20 times per second.");
        FAMILY_TEXT.put("Backtrack", "Incoming packets are held back to hit targets at old positions.");
        FAMILY_TEXT.put("FakeLag", "Own packets are held back during combat.");
        FAMILY_TEXT.put("Blink", "Own packets are held back while the game keeps running.");
        FAMILY_TEXT.put("Velocity", "Takes less knockback than the server sent.");
        FAMILY_TEXT.put("AutoClicker", "Clicks too fast or too regular for a hand.");
        FAMILY_TEXT.put("InventoryWalk", "Walks around or turns the camera with an inventory open.");
        FAMILY_TEXT.put("KeepSprint", "Keeps its speed after a sprint hit.");
        FAMILY_TEXT.put("NoSlow", "Is not slowed down while using an item.");
        FAMILY_TEXT.put("KnockbackDelay", "Holds back its own knockback.");
        FAMILY_TEXT.put("KnockbackDisplace", "Turns yaw away right around the hit to steer knockback.");
        FAMILY_TEXT.put("Criticals", "Critical hits without a real fall: fake packets, slow timer or lag.");
        FAMILY_TEXT.put("FastBreak", "Breaks blocks faster than hardness and tool allow.");
        FAMILY_TEXT.put("Phase", "Walks into or through blocks: full blocks and every collision shape (Phase, NoClip, VClip, HClip, door and fence glitches).");
        FAMILY_TEXT.put("Prediction", "Every tick is run through the 1.8.9 movement code with all possible inputs; "
                + "the position must be one of them (wrong movement: Speed, Fly, Strafe, Step, Jesus, Spider etc.).");
        FAMILY_TEXT.put("GroundSpoof", "The client lies about onGround: the physics engine proves whether the player stands on the ground "
                + "(NoFall, NoGround, Criticals).");
        FAMILY_TEXT.put("Sprint", "Sprints where 1.8.9 stops the sprint: without the forward key (OmniSprint), after a "
                + "wall bump, with Blindness or with 6 or less food.");
        FAMILY_TEXT.put("Jump", "Jumps again on every landing without 1.8.9's jump delay (NoJumpDelay).");
        FAMILY_TEXT.put("Step", "Walks up or down blocks faster than possible on the ground.");
        FAMILY_TEXT.put("Scaffold", "Clicks blocks it cannot see, is not looking at or cannot reach, or aims at them like a bot.");
        FAMILY_TEXT.put("Client", "The client's brand, Forge mods, plugin channels and version. The client can lie about them, so it is"
                + " a hint, not proof.");
        FAMILY_TEXT.put("CrystalAura", "Places and hits end crystals faster than anyone can react (modern servers).");
        FAMILY_TEXT.put("AnchorAura", "Places, charges and sets off respawn anchors like a machine (modern servers).");
        FAMILY_TEXT.put("AutoTotem", "Puts a new totem in the off hand like a machine when one pops (modern servers).");
        FAMILY_TEXT.put("Interact", "Opens chests, uses or digs blocks through walls, through players, out of"
                + " reach or without looking at them (ChestAura, GhostHand, Nuker, freecam).");
        FAMILY_TEXT.put("FastPlace", "Places blocks faster or more at once than a 1.8.9 client can.");
        FAMILY_TEXT.put("Speed", "Moves horizontally faster or in other directions than the keys can.");
        FAMILY_TEXT.put("Fly", "Flies, hovers or jumps in the air against vanilla gravity.");
        FAMILY_TEXT.put("PingSpoof", "Holds back or makes up keep-alive answers to show a fake ping.");
        FAMILY_TEXT.put("LagScore", "The lag checks added up: weak failures in several of them at once.");
        FAMILY_TEXT.put("Shift", "The player compared with itself minutes earlier: reach, aim, accuracy, clicks and ping"
                + " that change towards cheating at the same time (a cheat switched on mid-session).");
        FAMILY_TEXT.put("BadPackets", "Sends packets a vanilla 1.8.9 client never sends.");
        FAMILY_TEXT.put("HitSelect", "Only clicks when the target can take damage: silent through the whole damage pause after each hit and hits exactly when it ends.");
        FAMILY_TEXT.put("BlockHit", "Blocks through hits while its own packets are held back, then hits in the same burst.");
        FAMILY_TEXT.put("WTap", "Sprint resets after hits that are too fast and even for a hand (WTap/SprintReset modules) and NoStop.");
        FAMILY_TEXT.put("Nuker", "Digs many blocks at once, air or blocks it never started (Nuker, packet mine).");
        FAMILY_TEXT.put("AutoTool", "Switches to the right tool in the tick it starts digging, or to another item in the tick of every hit (AutoTool, "
                + "AutoWeapon).");
        FAMILY_TEXT.put("FastLadder", "Climbs ladders and vines faster than 1.8.9 can (FastLadder).");
        FAMILY_TEXT.put("AutoBlock", "Blocks/unblocks in an order a 1.8.9 client cannot send (AutoBlock in auras, NoSlow switch).");
        FAMILY_TEXT.put("PacketOrder", "Packets a 1.8.9 tick cannot contain: two different crosshair targets, digging without an arm swing.");
        FAMILY_TEXT.put("ChestStealer", "Empties chests faster than a hand can (ChestStealer).");
        FAMILY_TEXT.put("AutoPot", "Throws potions or eats soup automatically mid-fight (AutoPot/AutoSoup).");
        FAMILY_TEXT.put("Refill", "Fills the hotbar from the inventory without opening it or faster than a hand can (Refill).");
        FAMILY_TEXT.put("FastEat", "Eats faster by sending extra movement packets (timer while eating).");
        FAMILY_TEXT.put("FastBow", "Draws the bow faster by sending extra movement packets (timer while drawing), or aims"
                + " the bow invisibly at a target (silent aim).");
        FAMILY_TEXT.put("Regen", "Regenerates faster by sending extra movement packets (timer while hurt).");
        FAMILY_TEXT.put("TickBase", "Stops its ticks while the game runs and catches up on them faster than normal right"
                + " before a hit (TickBase).");
        FAMILY_TEXT.put("AutoRespawn", "Respawned before the death screen's buttons can be pressed.");
        FAMILY_TEXT.put("AntiFireball", "Hit fireballs away without having them under the crosshair.");
        FAMILY_TEXT.put("Vehicle", "Moved a boat or mount as vanilla does not: BoatFly, vehicle speed (servers from"
                + " 1.20.5; on 1.8.8 the server moves vehicles itself).");
        FAMILY_TEXT.put("HorseJump", "Jumped with the horse harder than the space bar charged the jump.");
        FAMILY_TEXT.put("Tower", "Builds up under itself faster than a jump can lift the player (Tower).");
        FAMILY_TEXT.put("AutoFish", "Reels the fishing rod in faster than a human can react to a bite.");

        CHECK_TEXT.put(CheckType.REACH_A, "The aim line's distance to the target is over reach.");
        CHECK_TEXT.put(CheckType.REACH_B, "Even the target's closest point is over reach.");
        CHECK_TEXT.put(CheckType.REACH_C, "Right-clicked a player or mob further away than reach (aura AutoBlock range).");
        CHECK_TEXT.put(CheckType.HITBOX_A, "The aim line does not hit the hitbox.");
        CHECK_TEXT.put(CheckType.HITBOX_B, "The aim line only hits within reach if the hitbox is bigger.");
        CHECK_TEXT.put(CheckType.HITBOX_C, "Repeated edge hits that only land with a slightly bigger hitbox.");
        CHECK_TEXT.put(CheckType.HITBOX_D, "A block-hit's hit point lies outside the vanilla hitbox (bigger hitbox).");
        CHECK_TEXT.put(CheckType.REACH_D, "A block-hit's hit point lies on the target's hitbox moved closer to the player"
                + " (reach that moves the box, Drip Lite).");
        CHECK_TEXT.put(CheckType.MISPLACE_A, "A block-hit's hit point is off every aim line to where the target really"
                + " was: the client showed it moved.");
        CHECK_TEXT.put(CheckType.MISPLACE_B, "Now and then a hit a little over reach, remembered over hundreds of hits.");
        CHECK_TEXT.put(CheckType.KILLAURA_A, "Attack packets in an order vanilla never sends.");
        CHECK_TEXT.put(CheckType.KILLAURA_B, "Two targets attacked in the same tick.");
        CHECK_TEXT.put(CheckType.KILLAURA_D, "Combat rotation not made by a mouse.");
        CHECK_TEXT.put(CheckType.KILLAURA_E, "Hit while the sword was blocking (AutoBlock) or in the same tick as a block.");
        CHECK_TEXT.put(CheckType.KILLAURA_F, "Turned 15+ degrees in one tick exactly onto a player and stopped (aura snap).");
        CHECK_TEXT.put(CheckType.WALL_A, "Attack through a solid wall.");
        CHECK_TEXT.put(CheckType.WALL_B, "Attack through another player.");
        CHECK_TEXT.put(CheckType.WALL_C, "Aimed through a solid wall, even though a small part of the target could be seen.");
        CHECK_TEXT.put(CheckType.WALL_D, "Attack through slabs, stairs, fences, panes, doors, plants or cobwebs, which stop a vanilla hit too.");
        CHECK_TEXT.put(CheckType.WALL_E, "Attack aimed through another player: the look ray reaches that player first, so a vanilla hit lands on them.");
        CHECK_TEXT.put(CheckType.TIMER_A, "The client ticks faster than 20 per second.");
        CHECK_TEXT.put(CheckType.TIMER_B, "The client ticks slower than 20 per second.");
        CHECK_TEXT.put(CheckType.TIMER_C, "The client's ticks keep arriving earlier than schedule over many seconds,"
                + " without the ping dropping (slow timer at 1-5%).");
        CHECK_TEXT.put(CheckType.BACKTRACK_A, "Incoming packets held back during combat.");
        CHECK_TEXT.put(CheckType.BACKTRACK_B, "Incoming packets held back a large part of the time, also out of combat.");
        CHECK_TEXT.put(CheckType.BACKTRACK_C, "Incoming packets held back briefly from one hit to the next.");
        CHECK_TEXT.put(CheckType.BACKTRACK_F, "Answers were late when the opponent moved away next and early when it"
                + " came closer, or the answer sent after others moved was held back and the one before it not: the"
                + " client claims to see others later (smart Backtrack), at any ping.");
        CHECK_TEXT.put(CheckType.BACKTRACK_G, "The fastest answer is slower in fight after fight than out of combat: a"
                + " fixed Backtrack, from a few milliseconds in 3 fights to 60 ms+ in 2, at any ping.");
        CHECK_TEXT.put(CheckType.BACKTRACK_E, "Hits only land where the opponent stood longer ago than the player's "
                + "ping explains. The hit is rejected (no damage, no knockback). Log only.");
        CHECK_TEXT.put(CheckType.FAKELAG_A, "Own packets held back during combat.");
        CHECK_TEXT.put(CheckType.FAKELAG_B, "Own packets held back in short bursts for several seconds.");
        CHECK_TEXT.put(CheckType.FAKELAG_C, "Keep-alive sent past own packets that were held back.");
        CHECK_TEXT.put(CheckType.FAKELAG_D, "Own packets held until the player attacks, then sent with the attack,"
                + " stall after stall (FakeLag with flush on attack), at any ping.");
        CHECK_TEXT.put(CheckType.BLINK_A, "Own packets held back while the game kept running.");
        CHECK_TEXT.put(CheckType.BLINK_B, "Ticks held back while the connection provably worked.");
        CHECK_TEXT.put(CheckType.BLINK_C, "Ticks held back for exactly the same time again and again.");
        CHECK_TEXT.put(CheckType.BLINK_D, "Ticks held back under a second, equally long many times in a row.");
        CHECK_TEXT.put(CheckType.BLINK_E, "Ticks held back for 2 s or more while the client handled the server's"
                + " packets on time (long blink, e.g. from spawn to a safe zone).");
        CHECK_TEXT.put(CheckType.BLINK_F, "Ticks held back over half a second twice in 30 s at low ping,"
                + " whatever the length and direction (repeated blink).");
        CHECK_TEXT.put(CheckType.BLINK_G, "The server's packets held back after the client's machine received them,"
                + " while the player keeps ticking (Blink In). Linux and direct connection only (not behind a proxy).");
        CHECK_TEXT.put(CheckType.VELOCITY_A, "Took less vertical knockback than sent.");
        CHECK_TEXT.put(CheckType.VELOCITY_B, "Took less horizontal knockback than sent.");
        CHECK_TEXT.put(CheckType.VELOCITY_C, "Knockback stopped too early in the air.");
        CHECK_TEXT.put(CheckType.VELOCITY_E, "Jumps exactly in the knockback tick again and again, but never too early "
                + "(jump reset module, e.g. Drip Legit).");
        CHECK_TEXT.put(CheckType.VELOCITY_D, "Took only part of the knockback, measured with the physics engine (also at walls and "
                + "in water).");
        CHECK_TEXT.put(CheckType.VELOCITY_F, "Takes slightly less knockback again and again and hides it in a key press "
                + "no key gives (closet velocity, also in jump reset).");
        CHECK_TEXT.put(CheckType.VELOCITY_G, "Hits exactly in the tick the knockback lands, far more often than the player's "
                + "own click rate allows (the hit cuts 40 % of the knockback: attack-reduce velocity).");
        CHECK_TEXT.put(CheckType.VELOCITY_H, "Shaves a little off the knockback in the air ticks after it, again and "
                + "again, in a way no key press explains (smooth/AAC-push anti-knockback).");
        CHECK_TEXT.put(CheckType.VELOCITY_J, "Cuts the knockback a tick later, where VelocityC does not look: lands "
                + "sooner than its gravity allows, or slows down in the first air tick after a hit on the ground.");
        CHECK_TEXT.put(CheckType.VELOCITY_I, "Jumps in the very tick the knockback lands far more often than a tick "
                + "before it (jump reset module, also one that hops at random to hide it).");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_A, "Clicks faster than the allowed rate.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_B, "Clicks spread by a program: long pauses never come in pairs.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_C, "Clicks far faster than a human for half a second.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_D, "Clicks in almost every tick: too even for a hand.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_E, "Fast clicks without a single double click or long gap: no hand.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_F, "Fast clicks too even over all the player's sessions (long-term profile).");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_G, "5-10 clicks/s on a fixed delay: steadier than a hand.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_H, "Click gaps always between the same shortest and longest: a random delay with bounds.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_I, "A click in every tick again and again: a clicker held down for moments.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_J, "Slow click gaps that stop dead at one longest gap: a random delay with a fixed drop.");
        CHECK_TEXT.put(CheckType.INVENTORY_WALK_A, "Moved as if walking with an inventory open.");
        CHECK_TEXT.put(CheckType.INVENTORY_WALK_B, "Turned the camera with an inventory open (the mouse does not steer the camera in a GUI).");
        CHECK_TEXT.put(CheckType.INVENTORY_WALK_C, "Walked or jumped with an inventory open: the movement needs keys, which a GUI releases (InvMove).");
        CHECK_TEXT.put(CheckType.INVENTORY_WALK_D, "Clicked or closed a window while still sprinting: a GUI releases the keys in its first tick (InvMove).");
        CHECK_TEXT.put(CheckType.KEEPSPRINT_A, "Kept its speed after a sprint hit.");
        CHECK_TEXT.put(CheckType.KEEPSPRINT_B, "Lost more speed than vanilla after a sprint hit.");
        CHECK_TEXT.put(CheckType.NOSLOW_A, "Not slowed down while using an item.");
        CHECK_TEXT.put(CheckType.NOSLOW_B, "No 1.8.9 movement with the item use's x0.2 explains the tick (prediction; also at walls, ice, water and knockback).");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DELAY_A, "Held back its own knockback.");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DELAY_B, "Held back its knockback slightly, every time.");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DELAY_C, "Holds back its knockback now and then, far more often than its "
                + "connection lags (rare long holds).");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DELAY_D, "Slows its own ticks right after its knockback and catches up later "
                + "(timer on the hit).");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DELAY_E, "Froze and held back its knockback far more often than its "
                + "connection lags (holds hidden behind stopped ticks).");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DISPLACE_A, "Turned yaw away only for the hit.");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DISPLACE_B, "Kept yaw turned away until the hit.");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DISPLACE_C, "Yaw turned away for the hit at an angle no mouse made.");
        CHECK_TEXT.put(CheckType.CRITICALS_A, "Position packet a 1.8.9 client does not send, at a hit.");
        CHECK_TEXT.put(CheckType.CRITICALS_B, "Back at ground height in the air without landing, at a hit.");
        CHECK_TEXT.put(CheckType.CRITICALS_C, "The client ticks slower on the way down after a jump during combat.");
        CHECK_TEXT.put(CheckType.CRITICALS_D, "Hit sent while movement was held back in the air.");
        CHECK_TEXT.put(CheckType.CRITICALS_E, "Critical hit after a mini hop no 1.8.9 key gives (MiniJump, LowHop, packet hop).");
        CHECK_TEXT.put(CheckType.FASTBREAK_A, "Broke a block faster than hardness and tool allow.");
        CHECK_TEXT.put(CheckType.FASTPLACE_A, "Clicked every tick many times in a row (held button: every 4th).");
        CHECK_TEXT.put(CheckType.PHASE_A, "Went into a full block it was not in before (vanilla collision always stops).");
        CHECK_TEXT.put(CheckType.PHASE_B, "Got through a full block in one tick, which no 1.8.9 movement can.");
        CHECK_TEXT.put(CheckType.PHASE_C, "Went into a door, gate, fence, pane, slab or other block shape it was not in before.");
        CHECK_TEXT.put(CheckType.PHASE_D, "Got through a door, gate, fence, pane or other block shape in one tick.");
        CHECK_TEXT.put(CheckType.PREDICTION_A, "Stood somewhere no 1.8.9 input can lead to (deviation from the "
                + "predicted position).");
        CHECK_TEXT.put(CheckType.GROUNDSPOOF_A, "Said \"on ground\" mid-air where the position is exactly a fall "
                + "(NoFall: avoids fall damage).");
        CHECK_TEXT.put(CheckType.GROUNDSPOOF_B, "Said \"in the air\" where the position is exactly a landing on the ground "
                + "(NoGround/Criticals: free critical hits).");
        CHECK_TEXT.put(CheckType.SPRINT_A, "Sprinted sideways/backwards (no forward input explains the movement)"
                + " or with 6 or less food.");
        CHECK_TEXT.put(CheckType.SPRINT_B, "Kept sprinting right after hitting a wall, or started "
                + "a sprint with Blindness.");
        CHECK_TEXT.put(CheckType.SPRINT_C, "Moved at sprint speed while sneaking (1.8.9 stops the sprint when "
                + "sneaking).");
        CHECK_TEXT.put(CheckType.JUMP_A, "Jumped again within 3 ticks of the last jump (2-block ceiling) more than 16 "
                + "times in a row without ever waiting on the ground; open-ground jumps do not end the run.");
        CHECK_TEXT.put(CheckType.STEP_A, "Rose more than 0.6 block in one tick without leaving the ground.");
        CHECK_TEXT.put(CheckType.STEP_B, "Sank faster than gravity in one tick without leaving the ground.");
        CHECK_TEXT.put(CheckType.SCAFFOLD_A, "Clicked a block face the eyes were behind.");
        CHECK_TEXT.put(CheckType.SCAFFOLD_B, "Clicked a point it was not looking at.");
        CHECK_TEXT.put(CheckType.SCAFFOLD_C, "Clicked a block further away than 4.5 blocks.");
        CHECK_TEXT.put(CheckType.SCAFFOLD_D, "Turned towards the block only for the click and straight back (silent rotations).");
        CHECK_TEXT.put(CheckType.SCAFFOLD_E, "Hit the same point on every new block, even though the aim had to move (computed aim).");
        CHECK_TEXT.put(CheckType.SCAFFOLD_F, "Clicked air, water, lava or fire, which the crosshair can never stop on (AirPlace, LiquidPlace).");
        CHECK_TEXT.put(CheckType.SCAFFOLD_G, "Turned by exactly the same angle for block click after block click (computed rotations).");
        CHECK_TEXT.put(CheckType.SCAFFOLD_H, "Clicked a point that is not on the block face it named (the block goes where the crosshair could not put it).");
        CHECK_TEXT.put(CheckType.SCAFFOLD_I, "Turned away to place a block and came back to exactly the same look as before (silent rotations).");
        CHECK_TEXT.put(CheckType.CLIENT_A, "The brand (MC|Brand) contains a banned client name.");
        CHECK_TEXT.put(CheckType.CLIENT_B, "The Forge mod list has a banned mod.");
        CHECK_TEXT.put(CheckType.CLIENT_C, "Registered or used a banned plugin channel.");
        CHECK_TEXT.put(CheckType.AUTOBLOCK_A, "Sent a new block (C08) while the sword block from an earlier tick was still running, without releasing (vanilla never right-clicks during use). Packet/fake AutoBlock.");
        CHECK_TEXT.put(CheckType.AUTOBLOCK_B, "Released (C07) and blocked (C08) in the same tick (vanilla only does one per tick). AutoBlock around the hit, NoSlow switch.");
        CHECK_TEXT.put(CheckType.PACKETORDER_A, "Hit/right-clicked an entity and a block, or two different things, in the same tick (vanilla: one crosshair target per tick). Aura + Scaffold/Nuker, multi-aura.");
        CHECK_TEXT.put(CheckType.PACKETORDER_C, "Switched hotbar slot where a 1.8.9 client never sends it (only at the tick start or right before an attack, dig or use). NoSlow and AutoBlock switch modes.");
        CHECK_TEXT.put(CheckType.PACKETORDER_D, "Opened the inventory, dropped an item or clicked a window in an order no tick sends, or fought in the tick a window closed (AutoArmor, InventoryCleaner, AutoPot, ChestStealer).");
        CHECK_TEXT.put(CheckType.CRYSTALAURA_A, "Places and hits end crystals the moment the last one is gone or the new one is there, before a hand can react, or aims at their exact middle.");
        CHECK_TEXT.put(CheckType.ANCHORAURA_A, "Places, charges and sets off respawn anchors within 2 ticks, or in exactly the same ticks every time.");
        CHECK_TEXT.put(CheckType.AUTOTOTEM_A, "Has a new totem in hand within 2 ticks of seeing one pop, or exactly as many ticks after every pop.");
        CHECK_TEXT.put(CheckType.PACKETORDER_E, "Picked up and shift-clicked items in the same tick (vanilla: all clicks of a tick see the same shift key). AutoArmor, InventoryCleaner, Refill.");
        CHECK_TEXT.put(CheckType.PACKETORDER_B, "Dug (START/FINISH) without an arm swing in the same tick (vanilla always swings). Packet Nuker, FastBreak, GhostHand.");
        CHECK_TEXT.put(CheckType.AUTOTOOL_A, "Switched to the tool in the tick digging started, twice or more in a row.");
        CHECK_TEXT.put(CheckType.AUTOTOOL_B, "Switched to another slot in the tick of the hit in 14 of the last 16 hits on players.");
        CHECK_TEXT.put(CheckType.FASTLADDER_A, "Climbed a ladder or vine faster than 0.1176 blocks per tick.");
        CHECK_TEXT.put(CheckType.NUKER_A, "Dug two or more different blocks in one tick (vanilla: one).");
        CHECK_TEXT.put(CheckType.NUKER_B, "Started or finished digging air, water, lava or fire, which the crosshair can never stop on.");
        CHECK_TEXT.put(CheckType.NUKER_C, "Finished or aborted a block other than the one it started (vanilla: always the started block).");
        CHECK_TEXT.put(CheckType.CHESTSTEALER_A, "Clicked in a chest at most one tick after it opened, three times in a row.");
        CHECK_TEXT.put(CheckType.CHESTSTEALER_B, "Shift-clicked four or more different slots in one tick.");
        CHECK_TEXT.put(CheckType.CHESTSTEALER_C, "Clicked more than 15 different slots in one second (provisional, log only).");
        CHECK_TEXT.put(CheckType.AUTOPOT_A, "Switched slot or dropped an item in the same tick as a hit or an item use.");
        CHECK_TEXT.put(CheckType.AUTOPOT_B, "The aim jumped away for an item use and exactly back, twice.");
        CHECK_TEXT.put(CheckType.AUTOPOT_C, "Over all sessions, most heals (potion, soup) came within 2 ticks of the hit before them (no human reaction).");
        CHECK_TEXT.put(CheckType.REFILL_A, "Clicked in its inventory without having opened it.");
        CHECK_TEXT.put(CheckType.REFILL_B, "Clicked in the inventory at most one tick after it opened, three times in a row.");
        CHECK_TEXT.put(CheckType.FASTEAT_A, "Ate with more ticks than real time allows (TimerA while eating).");
        CHECK_TEXT.put(CheckType.FASTBOW_A, "Drew the bow with more ticks than real time allows (TimerA while drawing).");
        CHECK_TEXT.put(CheckType.FASTBOW_B, "The aim jumped away when the bow was released and exactly back (silent bow aimbot), twice.");
        CHECK_TEXT.put(CheckType.REGEN_A, "Got a heart back with ticks beyond real time over the last 80 ticks.");
        CHECK_TEXT.put(CheckType.TICKBASE_A, "Skipped ticks while frames provably ran (answers to transactions), then"
                + " made them up and hit.");
        CHECK_TEXT.put(CheckType.TICKBASE_B, "Like TickBaseA with a shorter proof (a pause of 2 ticks, or more at a"
                + " high ping).");
        CHECK_TEXT.put(CheckType.TOWER_A, "Placed blocks under itself, one layer higher each time, in fewer ticks than a jump takes.");
        CHECK_TEXT.put(CheckType.CLIENT_D, "The brand does not match the client (fake, sent twice, missing).");
        CHECK_TEXT.put(CheckType.CLIENT_E, "Joined with a version other than 1.8 (Via): only Reach/Hitbox, Timer, Velocity, KillAura, AutoClicker and PredictionA judge it.");
        CHECK_TEXT.put(CheckType.CLIENT_F, "The Forge version does not match the version it joined with (version switcher).");
        CHECK_TEXT.put(CheckType.CLIENT_G, "The settings packet (C15) is not written by a 1.8.9 client or never came.");
        CHECK_TEXT.put(CheckType.CLIENT_H, "The brand says Lunar, but Lunar's own channel never came (borrowed brand).");
        CHECK_TEXT.put(CheckType.CLIENT_I, "Several client signs together: hidden or forged client (combined score).");
        CHECK_TEXT.put(CheckType.INTERACT_A, "Used or dug a block through a wall of full blocks.");
        CHECK_TEXT.put(CheckType.INTERACT_B, "Used or dug a block through another player.");
        CHECK_TEXT.put(CheckType.INTERACT_C, "Dug a block further away than 4.5 blocks.");
        CHECK_TEXT.put(CheckType.INTERACT_D, "Dug a block it was not looking at.");
        CHECK_TEXT.put(CheckType.INTERACT_F, "Clicked or dug a block as the game never does: past its look, out of reach,"
                + " with the off hand alone or with a made-up packet (modern servers).");
        CHECK_TEXT.put(CheckType.INTERACT_E, "Dug a face of a block that faces away from its eye (Nuker, packet miner).");
        CHECK_TEXT.put(CheckType.FASTPLACE_C, "Clicked at a fixed beat every 2nd or 3rd tick many times in a row (held button: every 4th).");
        CHECK_TEXT.put(CheckType.FASTPLACE_B, "Clicked two different blocks in the same tick.");
        CHECK_TEXT.put(CheckType.SPEED_A, "Moved further in a tick than the keys and speed allow.");
        CHECK_TEXT.put(CheckType.SPEED_B, "The keys pushed in a direction no key combination gives.");
        CHECK_TEXT.put(CheckType.FLY_A, "Moved up or down in the air against gravity.");
        CHECK_TEXT.put(CheckType.FLY_B, "Reported being on the ground with nothing to stand on.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_A, "Answered a keep-alive after a transaction sent later.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_B, "Answered a keep-alive the server never sent.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_E, "The in-game ping is far above the ping from the server list right before join (constant FakeLag/Backtrack, also behind TCPShield).");
        CHECK_TEXT.put(CheckType.SHIFT_A, "At least two of reach, aim error, hits per click, clicks per second and ping floor "
                + "shifted towards cheating within one minute, each measured against the player's own earlier minutes "
                + "(CUSUM). One measurement alone never fails it. Alert only, no ban.");
        CHECK_TEXT.put(CheckType.LAGSCORE_A, "At least two lag checks (Backtrack, FakeLag, Blink, PingSpoof) have failed close to "
                + "their limit within the same minute. One check alone never counts. Alert only, no ban.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_G, "Transaction answers held back while keep-alives get through: the ping that lag checks and the hit window use is inflated (FakeLag/Backtrack that only delays C0F).");
        CHECK_TEXT.put(CheckType.PINGSPOOF_H, "Moved by a knockback in a tick sent before the answer to the transaction written ahead of it: ping spoof that holds keep-alive and transaction answers while the ticks go out (impossible for vanilla at any ping).");
        CHECK_TEXT.put(CheckType.PINGSPOOF_F, "The in-game ping is far above the ping measured at login, before the client had a world (constant FakeLag/Backtrack, also on Direct Connect and behind TCPShield).");
        CHECK_TEXT.put(CheckType.PINGSPOOF_D, "Transaction answers held back long after the client's machine had"
                + " received them, again and again (FakeLag only in fights). Low ping only.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_C, "The game's ping far above the network's own ping (the proxy's TCP measurement): packets held back in the client (FakeLag/Backtrack). Requires Cryon-Proxy.");
        CHECK_TEXT.put(CheckType.BADPACKETS_A, "Skipped transactions or answered one that was never sent.");
        CHECK_TEXT.put(CheckType.BADPACKETS_C, "Pitch over 90, hotbar slot outside 0-8, or a hit or right click on itself.");
        CHECK_TEXT.put(CheckType.BADPACKETS_D, "Sent the same rotation or the same hotbar slot again unchanged.");
        CHECK_TEXT.put(CheckType.HITSELECT_A, "No click in the 9 ticks after 20 hits in a row (target within reach), next hit in tick 10-12 at least 18 times.");
        CHECK_TEXT.put(CheckType.HITSELECT_B, "Stood by a player without clicking, got hit and clicked within 1 tick, 3 of 4 times (waits for the first hit).");
        CHECK_TEXT.put(CheckType.BLOCKHIT_A, "Held packets back while blocking and getting hit, released and hit in the burst.");
        CHECK_TEXT.put(CheckType.WTAP_B, "NoStop: sent START_SPRINTING again without STOP in between, so every hit gets sprint knockback. 1.8.9 always alternates between START and STOP.");
        CHECK_TEXT.put(CheckType.WTAP_A, "Stopped sprinting in the tick of the hit and started again the next tick, 12 of the last 16 resets.");
        CHECK_TEXT.put(CheckType.WTAP_D, "Stopped sprinting in the very tick of its hit on a player and started again without a double tap or the server's echo, 18 of the last 20 resets.");
        CHECK_TEXT.put(CheckType.WTAP_E, "Stopped sprinting the same number of ticks (1+) after its hit on a player in 40 resets in a row.");
        CHECK_TEXT.put(CheckType.WTAP_C, "NoStop sprint reset: stopped sprinting while still running forward, with no hit, wall, sneak, item, hunger or server echo to stop it. 1.8.9 never does.");
        CHECK_TEXT.put(CheckType.BADPACKETS_F, "Two sprint or two sneak packets in the same tick (NoStop).");
        CHECK_TEXT.put(CheckType.BADPACKETS_G, "Kept sprinting while blocking with the sword (NoSlow).");
        FAMILY_TEXT.put("Crasher", "Sends packets that only exist to lag or crash the server. The packet is dropped.");
        CHECK_TEXT.put(CheckType.KILLAURA_H, "The keys turn against every single rotation, so the walking follows a hidden "
                + "camera (silent aura with Movement fix).");
        CHECK_TEXT.put(CheckType.KILLAURA_I, "Only clicks when the aim is on a player (triggerbot): no misses even when the target slides out, "
                + "or only misses while the aim is on the target.");
        CHECK_TEXT.put(CheckType.KILLAURA_M, "Hit three different players within half a second, each hit with its own swing "
                + "(switch aura).");
        CHECK_TEXT.put(CheckType.KILLAURA_J, "Right-click on a player with packets a vanilla click cannot send (aura AutoBlock "
                + "with interact).");
        CHECK_TEXT.put(CheckType.KILLAURA_K, "Hit a fake player that only it was shown behind its back in combat, without "
                + "turning to it (360-degree aura). Off by default: sends a fake player to the client.");
        CHECK_TEXT.put(CheckType.KILLAURA_L, "Hit a copy of a guard that only it was shown, behind the real guard, with the "
                + "look through the guard or not on the copy at all: a vanilla client hits the guard in front (Prison aura "
                + "with friends and lowest health). Hits where the copy peeks out pass. Off by default.");
        CHECK_TEXT.put(CheckType.KILLAURA_G, "The aim jumped onto the target only for the hit and exactly back (silent aura).");
        CHECK_TEXT.put(CheckType.AIM_A, "The aim turned with constant acceleration 4 ticks in a row (linear easing).");
        CHECK_TEXT.put(CheckType.AIM_B, "Every turn was the same fraction of the previous one 4 ticks in a row (exponential easing).");
        CHECK_TEXT.put(CheckType.AIM_C, "Yaw followed the target's angle within 0.05 degrees 4 ticks in a row.");
        CHECK_TEXT.put(CheckType.AIM_D, "6 of the last 20 combat turns were exactly the same number.");
        CHECK_TEXT.put(CheckType.AIM_E, "Pitch aimed at the same height on the target at changing distance, 3 times in 10 s.");
        CHECK_TEXT.put(CheckType.AIM_F, "The aim slid onto the target and almost never went past its middle (at most 4 of 150); humans overshoot (AimAssist).");
        CHECK_TEXT.put(CheckType.AIM_H, "5 turns in a row were the same share of the angle left to the target (smoothing), also against a moving target.");
        CHECK_TEXT.put(CheckType.AIM_I, "Hit the same point on the target in 20 hits in a row while the target moved around the player.");
        CHECK_TEXT.put(CheckType.KILLAURA_N, "Turned smoothly (fixed share of the angle) onto a new target and then switched to it (smooth switch aura).");
        CHECK_TEXT.put(CheckType.AIM_K, "In fights the aim kept landing on the exact float a GCD fix computes (whole mouse steps added "
                + "once per tick), not the one a mouse makes frame by frame. Catches auras that round their turns to the mouse step.");
        CHECK_TEXT.put(CheckType.AIM_L, "In fights a run of 300 turns (each turn off it takes 100 back) landed on the float of one frame of whole mouse steps (one turn per tick), "
                + "while the player's calm turns are spread over several frames. Catches smoothing auras that turn by whole mouse steps without a GCD fix.");
        CHECK_TEXT.put(CheckType.AIM_N, "Combat mouse acceleration is unusually repetitive compared with the player’s calm mouse movement.");
        CHECK_TEXT.put(CheckType.AIM_M, "Over 15 seconds of fighting each turn closed a share of the angle left to the target without "
                + "carrying on from the last turn like a hand does. Catches smoothing aim assists, also when spread over every frame.");
        CHECK_TEXT.put(CheckType.AIM_P, "The aim followed the target like no hand can: over 20+ seconds of fighting it answered the target's sudden "
                + "moves within 100 ms of seeing them (a human needs 150-250 ms), or it tracked the target for 12+ ticks while the pitch did not "
                + "move at all. Catches tracking auras and aim assists, also ones that only help the player's own hand.");
        CHECK_TEXT.put(CheckType.AIM_G, "The mouse sensitivity in combat differed from out of combat (AimAssist with its own GCD).");
        CHECK_TEXT.put(CheckType.BADPACKETS_I, "Released an item (C07) it was not using (fake unblock, NoSlow spam).");
        CHECK_TEXT.put(CheckType.AUTORESPAWN_A, "Respawn under 20 ticks after death: the death screen's buttons only work after 20 ticks (AutoRespawn).");
        CHECK_TEXT.put(CheckType.ANTIFIREBALL_A, "Hit a fireball from beyond reach or without looking at it.");
        CHECK_TEXT.put(CheckType.ANTIFIREBALL_B, "Hit a blaze's small fireball or a wither skull, which no crosshair can hit.");
        CHECK_TEXT.put(CheckType.VEHICLE_A, "Boat or mount hung in the air, rose or fell as vanilla physics does not (BoatFly).");
        CHECK_TEXT.put(CheckType.VEHICLE_B, "Boat or mount went faster than its last move, the ground and its keys allow.");
        CHECK_TEXT.put(CheckType.VEHICLE_C, "Vehicle moves no client sends: two in one tick, without a vehicle, or ignoring the server's correction.");
        CHECK_TEXT.put(CheckType.HORSEJUMP_A, "Horse jump with more power than the ticks the space bar was held (full jump on a tap).");
        CHECK_TEXT.put(CheckType.BADPACKETS_J, "Answered a teleport with its own rotation instead of the server's (NoRotate).");
        CHECK_TEXT.put(CheckType.BADPACKETS_Q, "Answered a decoy transaction that 1.8.9 never answers: the client makes its own answers (disabler, ping spoof, backtrack).");
        CHECK_TEXT.put(CheckType.BADPACKETS_T, "Sent C07/C08/C0B with fields 1.8.9 always fills the same way (e.g. release at -1,-1,-1): the packet is hand-built (NoSlow, AutoBlock, AutoPot).");
        CHECK_TEXT.put(CheckType.BADPACKETS_V, "Yaw jumped whole turns (e.g. 179 to -179) from a calm tick: rotation computed in ±180 and sent without adding it to the client's yaw (aura). 1.8.9 never wraps yaw.");
        CHECK_TEXT.put(CheckType.BADPACKETS_W, "Sent a spectate packet outside spectator mode (only the spectator menu sends it).");
        CHECK_TEXT.put(CheckType.BADPACKETS_X, "Aborted a dig it had not started, or finished two digs with one start (disabler, packet miner). 1.8.9 only aborts a dig it started.");
        CHECK_TEXT.put(CheckType.BADPACKETS_Y, "Kept answering the server but sent no movement packets (Freecam, PotionSaver, Freeze). 1.8.9 sends one every tick, also when standing still.");
        CHECK_TEXT.put(CheckType.BADPACKETS_U, "Hit a player the client had already removed from its world (aura with a stored target, backtrack).");
        CHECK_TEXT.put(CheckType.BADPACKETS_S, "Click in a window with a click number the client's counter cannot give: the click is hand-built (InvManager, ChestStealer, AutoArmor).");
        CHECK_TEXT.put(CheckType.BADPACKETS_R, "Sent riding packets (C0C, horse jump, horse inventory) without sitting on anything (disabler).");
        CHECK_TEXT.put(CheckType.BADPACKETS_P, "Steered a horse/boat (C0C) with a value no keys can give (vehicle speed).");
        CHECK_TEXT.put(CheckType.BADPACKETS_O, "Sent flying abilities (C13) although the server did not allow flight (Fly).");
        CHECK_TEXT.put(CheckType.BADPACKETS_N, "Hit, swung or clicked while the player was dead (the death screen was open).");
        CHECK_TEXT.put(CheckType.BADPACKETS_M, "Ignored a teleport from the server (AntiSetback/NoTeleport): never answered S08.");
        CHECK_TEXT.put(CheckType.BADPACKETS_L, "Sent a position without having moved 0.03 block (NoFall, GroundSpoof, packet Criticals).");
        CHECK_TEXT.put(CheckType.BADPACKETS_K, "Sent swing, click, slot switch or sprint after the tick's movement packet (post).");
        CHECK_TEXT.put(CheckType.CRASHER_A, "More packets than a client can send (packet flood).");
        CHECK_TEXT.put(CheckType.CRASHER_B, "Window click with a mode, button or slot 1.8.9 never sends.");
        CHECK_TEXT.put(CheckType.CRASHER_C, "Spam with books, signs or plugin messages, or a book over the limits.");
        CHECK_TEXT.put(CheckType.CRASHER_D, "Position or rotation that is not a number or lies outside the world.");
        CHECK_TEXT.put(CheckType.CRASHER_E, "More chat messages, commands or tab completions than typing or clicking sends (flood).");
        CHECK_TEXT.put(CheckType.CRASHER_F, "A creative inventory packet outside creative, or a tab completion longer than the chat field holds.");
        CHECK_TEXT.put(CheckType.BADPACKETS_H, "Hit, swung, dug or clicked with a window open (inventory aura).");
        CHECK_TEXT.put(CheckType.SPEED_C, "Moved at sprint speed while the client said it was not sprinting (NoStop).");
        CHECK_TEXT.put(CheckType.AUTOFISH_A, "Reeled the rod in at most one tick after the bite, three times in a row.");
        CHECK_TEXT.put(CheckType.AUTOFISH_B, "Reeled the rod in on a silent fake bite that only it was sent (bait),"
                + " three times in a row. Off by default.");
        CHECK_TEXT.put(CheckType.BADPACKETS_E, "Over 20 movement packets in a row without a position (Freecam).");
        CHECK_TEXT.put(CheckType.BADPACKETS_B, "Left a transaction unanswered for over a second while it kept ticking.");
    }

    private static String familyText(String family) {
        String text = FAMILY_TEXT.get(family);
        String via = viaText(family);
        return (text == null ? family : text) + (via == null ? "" : " " + via);
    }

    /**
     * How a 1.9+ client (ViaVersion) is judged by this family: its version branch (CheckService.attach, the
     * non-fullChecks branch, and CheckService.viaFlagOnly); null when only 1.8.9 and 1.7 clients are.
     */
    static String viaText(String family) {
        if (family.equals("Reach") || family.equals("Hitbox")) {
            return "1.9+ clients: judged with their version's reach and hitboxes.";
        }
        return CheckService.viaFlagOnly(family)
                ? "1.9+ clients: judged with their version's rules (flag only, no setback, hit cancel or ban)." : null;
    }

    private static String description(CheckType type) {
        String text = CHECK_TEXT.get(type);
        return text == null ? type.description() : text;
    }

    private static String shieldName(ShieldOption option) {
        switch (option) {
            case HEALTH:
                return "Health";
            case EFFECTS:
                return "Effects";
            case EQUIPMENT:
                return "Equipment";
            case NAMES:
                return "Names";
            default:
                return option.key();
        }
    }

    private static String shieldText(ShieldOption option) {
        switch (option) {
            case HEALTH:
                return "Fake health and absorption for other players.";
            case EFFECTS:
                return "Hide other players' potion effects.";
            case EQUIPMENT:
                return "Strip durability and enchants from others' equipment (the glint stays).";
            case NAMES:
                return "Nametags and Teams modules see one shared fake name on everyone.";
            default:
                return option.description() + ".";
        }
    }

    // ---- helpers --------------------------------------------------------------------------------------------------

    /** Opening or closing an inventory inside a click event is unsafe on 1.8; do it on the next tick. */
    private void later(Runnable task) {
        Bukkit.getScheduler().runTask(plugin, task);
    }

    private String counts(CheckType type) {
        return ChatColor.GOLD.toString() + checks.failedCount(type) + ChatColor.GRAY + " failed, " + ChatColor.RED
                + checks.confirmedCount(type) + ChatColor.GRAY + " confirmed";
    }

    /** Columns for a family page: spaced by one up to four sub-checks, side by side above that. */
    private static int[] columns(int checks) {
        int n = Math.min(checks, 9);
        int[] result = new int[n];
        int step = n <= 4 ? 2 : 1;
        int first = (9 - ((n - 1) * step + 1)) / 2;
        for (int i = 0; i < n; i++) {
            result[i] = first + i * step;
        }
        return result;
    }

    private static long nextCancelHits(long current) {
        for (long c : CANCEL_HITS_MS) {
            if (c > current) {
                return c;
            }
        }
        return CANCEL_HITS_MS[0];
    }

    private static long nextBanMinutes(long current) {
        for (long m : BAN_MINUTES) {
            if (m > current) {
                return m;
            }
        }
        return BAN_MINUTES[0];
    }

    private static String banLength(long minutes) {
        return minutes == 0 ? "permanent" : minutes + " min";
    }

    private static String escalationText(long[] steps) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < steps.length; i++) {
            b.append(i == 0 ? "" : ", ").append(banLength(steps[i]));
        }
        return b.toString();
    }

    private static boolean sameSettings(CheckSettings a, CheckSettings b) {
        return Math.abs(a.threshold - b.threshold) < 1e-9 && Math.abs(a.decay - b.decay) < 1e-9
                && Math.abs(a.margin - b.margin) < 1e-9;
    }

    private static int nextBanVl(int current) {
        for (int v : BAN_VLS) {
            if (v > current) {
                return v;
            }
        }
        return BAN_VLS[0];
    }

    private static String banVl(int vl) {
        return vl == 0 ? "never" : String.valueOf(vl);
    }

    private static long nextCooldown(long current) {
        for (long c : COOLDOWNS_MS) {
            if (c > current) {
                return c;
            }
        }
        return COOLDOWNS_MS[0];
    }

    private static Material familyIcon(String family) {
        Category category = categoryOf(family);
        if (category != null) {
            for (Tile tile : category.tiles.values()) {
                if (tile.family.equals(family)) {
                    return tile.icon;
                }
            }
        }
        return Material.PAPER;
    }

    private static Category categoryOf(String family) {
        for (Category category : CATEGORIES) {
            for (Tile tile : category.tiles.values()) {
                if (tile.family.equals(family)) {
                    return category;
                }
            }
        }
        return null;
    }

    private static ItemStack toggle(String what, boolean on, String id) {
        return glow(button(Material.INK_SACK, on ? 10 : 1, what, null, "Click to turn " + (on ? "off" : "on"),
                stat("Status", onOff(on)), ChatColor.GRAY + id), on);
    }

    /** Enchantment glint on items that are on; the enchantment itself is hidden by the item flags. */
    private static ItemStack glow(ItemStack stack, boolean on) {
        if (on) {
            stack.addUnsafeEnchantment(Enchantment.DURABILITY, 1);
            ItemMeta meta = stack.getItemMeta();
            meta.addItemFlags(ItemFlag.values());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static ItemStack pane(int color) {
        return item(Material.STAINED_GLASS_PANE, color, " ", new ArrayList<String>());
    }

    /** Navigation in the bottom row: a glass block (cyan back, blue page turning). */
    private static ItemStack nav(int color, String name, String text) {
        return item(Material.STAINED_GLASS, color, ChatColor.DARK_AQUA.toString() + ChatColor.BOLD + name,
                lore(text, null));
    }

    /** Inventory title: Cryon, then the page (at most 32 characters in 1.8). */
    private static String title(String page) {
        String title = ChatColor.DARK_AQUA + "Cryon" + (page == null ? "" : ChatColor.DARK_GRAY + " \u00bb " + page);
        return title.length() > 32 ? title.substring(0, 32) : title;
    }

    /**
     * Item in the menu style: bold Cryon-blue name, grey description, extra lines, then "» action".
     * {@code text} and {@code action} may be null.
     */
    private static ItemStack button(Material material, int data, String name, String text, String action,
                                    String... extra) {
        return item(material, data, ChatColor.AQUA.toString() + ChatColor.BOLD + name, lore(text, action, extra));
    }

    private static List<String> lore(String text, String action, String... extra) {
        List<String> lore = new ArrayList<>();
        if (text != null) {
            lore.add("");
            for (String line : wrap(text, WIDTH)) {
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

    private static String bullet(String action) {
        return ChatColor.DARK_AQUA + "\u00bb " + ChatColor.AQUA + action;
    }

    private static String stat(String label, String value) {
        return ChatColor.GRAY + label + ": " + ChatColor.WHITE + value;
    }

    private static ItemStack item(Material material, int data, String name, List<String> lore) {
        ItemStack stack = new ItemStack(material, 1, (short) data);
        ItemMeta meta = stack.getItemMeta();
        meta.setDisplayName(name);
        meta.setLore(lore);
        meta.addItemFlags(ItemFlag.values());
        stack.setItemMeta(meta);
        return stack;
    }

    /** Strictness as four blocks: all four for Strict, one for Lenient, none for hand-edited values. */
    private static String strictness(Preset preset) {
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

    private static String onOff(boolean on) {
        return on ? ChatColor.GREEN + "ON" : ChatColor.RED + "OFF";
    }

    private static String num(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) + ".0" : String.valueOf(v);
    }

    private static String prefix() {
        return ChatTheme.PREFIX;
    }

    private static List<String> wrap(String text, int width) {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            if (line.length() > 0 && line.length() + 1 + word.length() > width) {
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
}
