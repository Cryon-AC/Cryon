package com.rajozost.anticheat.spigot.menu;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.punish.BanRules;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.core.history.HistoryStore;
import com.rajozost.anticheat.core.history.PlayerHistory;
import com.rajozost.anticheat.spigot.CheckService;
import com.rajozost.anticheat.spigot.HistoryText;
import com.rajozost.anticheat.spigot.Punishments;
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
 * {@code /ac menu}: chest GUI over {@link CheckService} (design §5.J). Every page has a red top row with a book (or
 * the family icon) explaining the page and a grey bottom row with the back arrow. Main page: detections, info,
 * settings, players (stored history, also offline; loaded off the main thread by {@code HistoryService}).
 * Detections: one icon per category (Combat, Movement, Lag, Spiller) plus bulk actions for all checks; a category
 * page has one icon per family (planned families greyed out). A family
 * page has a column per sub-check (info with sensitivity and ban-VL, enabled, alerts, mitigation). Settings hold hit
 * cancelling, setbacks, auto-ban, the ban command and the alert cooldown; Anti-ESP has one toggle per shield option. Runs
 * on the main thread only and never touches check state: every change goes through {@link CheckService}, which saves
 * {@code config.yml} and swaps the config.
 */
public final class CheckMenu implements Listener {

    public static final String PERMISSION = "anticheat.admin";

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
        refresher = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                Inventory top = p.getOpenInventory().getTopInventory();
                if (top != null && top.getHolder() instanceof Page) {
                    render((Page) top.getHolder());
                }
            }
        }, 20L, 20L);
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

    private enum Kind { MAIN, DETECTIONS, CATEGORY, BULK, FAMILY, SETTINGS, SHIELD, PLAYERS, PLAYER }

    private static final class Page implements InventoryHolder {
        final Kind kind;
        final String family;
        /** CATEGORY: the category shown. */
        final Category category;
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
            new Category("Combat", Material.IRON_SWORD, 0, "Slag, sigte, klik og knockback.", 19,
                    new Tile("Reach", Material.DIAMOND_SWORD, 0, null),
                    new Tile("Hitbox", Material.ARROW, 0, null),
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
                    new Tile("CombatScore", Material.BEACON, 0, null)),
            new Category("Movement", Material.LEATHER_BOOTS, 0, "Bevægelse mod vanilla-fysikken.", 21,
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
                    new Tile("HorseJump", Material.SADDLE, 0, null)),
            new Category("Lag", Material.REDSTONE_TORCH_ON, 0, "Pakketiming: timer, tilbageholdte pakker og"
                    + " falsk ping.", 23,
                    new Tile("Timer", Material.WATCH, 0, null),
                    new Tile("TickBase", Material.DIODE, 0, null),
                    new Tile("Backtrack", Material.COMPASS, 0, null),
                    new Tile("FakeLag", Material.REDSTONE_LAMP_OFF, 0, null),
                    new Tile("Blink", Material.ENDER_PEARL, 0, null),
                    new Tile("PingSpoof", Material.NAME_TAG, 0, null),
                    new Tile("LagScore", Material.HOPPER, 0, null)),
            new Category("Spiller", Material.ARMOR_STAND, 0, "Blokke, fiskeri, ugyldige pakker og Anti-ESP.", 25,
                    new Tile("FastBreak", Material.GOLD_PICKAXE, 0, null),
                    new Tile("FastPlace", Material.SMOOTH_BRICK, 0, null),
                    new Tile("Scaffold", Material.LADDER, 0, null),
                    new Tile("Tower", Material.SANDSTONE, 0, null),
                    new Tile("Interact", Material.TRAPPED_CHEST, 0, null),
                    new Tile("Nuker", Material.DIAMOND_PICKAXE, 0, null),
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

    // Shared frame: red top row with the page's book at 4, grey bottom row with the back arrow in the last slot.
    private static final int BOOK = 4;

    private static final int MAIN_DETECTIONS = 19;
    private static final int MAIN_INFO = 22;
    private static final int MAIN_SETTINGS = 25;
    private static final int DETECTIONS_BULK = 31;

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

    private static final int MAIN_PLAYERS = 31;
    private static final int PLAYERS_FIRST = 9;
    private static final int PLAYERS_COUNT = 36;
    private static final int PLAYERS_SEARCH = 49;
    private static final int PLAYER_CHECKS = 9;
    private static final int PLAYER_RECENT = 27;
    private static final int PLAYER_SLOTS = 18;

    private void show(Player player, Page page) {
        int size = page.kind == Kind.FAMILY || page.kind == Kind.PLAYERS
                || page.kind == Kind.PLAYER ? 54 : 45;
        String title;
        switch (page.kind) {
            case MAIN:
                title = "AntiCheat";
                break;
            case DETECTIONS:
                title = "AntiCheat: Detections";
                break;
            case CATEGORY:
                title = "AntiCheat: " + page.category.name;
                break;
            case BULK:
                title = "AntiCheat: Alle detections";
                break;
            case SETTINGS:
                title = "AntiCheat: Indstillinger";
                break;
            case SHIELD:
                title = "AntiCheat: Anti-ESP";
                break;
            case PLAYERS:
                title = "AntiCheat: Spillere";
                break;
            case PLAYER:
                title = "AntiCheat: " + page.history.name();
                break;
            default:
                title = "AntiCheat: " + page.family;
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
            inv.setItem(i, pane(14));
            inv.setItem(size - 9 + i, pane(8));
        }
        if (page.kind != Kind.MAIN) {
            inv.setItem(size - 1, button(Material.ARROW, 0, "Tilbage", null, "Klik for at gå tilbage"));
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
            default:
                renderSettings(inv);
                break;
        }
    }

    private void renderMain(Inventory inv) {
        inv.setItem(BOOK, button(Material.BOOK, 0, "AntiCheat", "Server-side anticheat til 1.8.9. Vælg en kategori"
                + " nedenfor. Alle ændringer gemmes straks i config.yml.", null));
        int on = 0;
        long failed = 0;
        long confirmed = 0;
        for (CheckType type : CheckType.values()) {
            on += checks.config().get(type).enabled ? 1 : 0;
            failed += checks.failedCount(type);
            confirmed += checks.confirmedCount(type);
        }
        inv.setItem(MAIN_DETECTIONS, button(Material.FEATHER, 0, "Detections", "Liste over alle detections med"
                + " til/fra, alerts og følsomhed.", "Klik for at åbne",
                stat("Aktive checks", on + "/" + CheckType.values().length)));
        long minutes = (System.currentTimeMillis() - startedAt) / 60000L;
        inv.setItem(MAIN_INFO, button(Material.BOOKSHELF, 0, "Information", "Om denne server og anticheat.", null,
                stat("Version", plugin.getDescription().getVersion()),
                stat("Server", Bukkit.getBukkitVersion()),
                stat("Klient", "1.8.9 (protokol 47)"),
                stat("Online", String.valueOf(Bukkit.getOnlinePlayers().size())),
                stat("Oppetid", minutes / 60 + "t " + minutes % 60 + "m"),
                stat("Aktive checks", on + "/" + CheckType.values().length),
                stat("Fejlede", String.valueOf(failed)),
                stat("Bekræftede", String.valueOf(confirmed))));
        inv.setItem(MAIN_SETTINGS, button(Material.REDSTONE_COMPARATOR, 0, "Indstillinger", "Auto-ban,"
                + " ban-kommando, alert-cooldown og annullering af umulige slag.", "Klik for at åbne",
                stat("Auto-ban", onOff(checks.autoBan()))));
        inv.setItem(MAIN_PLAYERS, button(Material.SKULL_ITEM, 3, "Spillere", "Hvad spillere er blevet flagget for,"
                + " også når de er offline. Gemmes i " + checks.history().retentionDays() + " dage.",
                "Klik for at åbne"));
    }

    private void renderPlayers(Inventory inv, Page page) {
        inv.setItem(BOOK, button(Material.BOOK, 0, "Spillere", "De senest flaggede spillere, nyeste først. Klik"
                + " på en spiller for checks og seneste flag. Samme som /ac lookup <spiller>.", null));
        inv.setItem(PLAYERS_SEARCH, button(Material.COMPASS, 0, "Søg", "Slå en spiller op ved navn.",
                "Klik: skriv navnet i chatten"));
        if (page.players == null) {
            inv.setItem(22, button(Material.WATCH, 0, "Henter...", null, null));
            return;
        }
        if (page.players.isEmpty()) {
            inv.setItem(22, button(Material.EMPTY_MAP, 0, "Ingen flag endnu", "Ingen spillere er blevet flagget.",
                    null));
            return;
        }
        for (int i = 0; i < page.players.size() && i < PLAYERS_COUNT; i++) {
            HistoryStore.Summary p = page.players.get(i);
            boolean online = Bukkit.getPlayer(p.player) != null;
            inv.setItem(PLAYERS_FIRST + i, glow(item(Material.SKULL_ITEM, 3, (p.confirmed > 0 ? ChatColor.RED
                    : ChatColor.GOLD) + p.name, lore(null, "Klik for at åbne",
                    stat("Status", online ? ChatColor.GREEN + "online" : ChatColor.GRAY + "offline"),
                    stat("Seneste flag", HistoryText.ago(p.lastMillis)),
                    stat("Fejlede", String.valueOf(p.failed)),
                    stat("Bekræftede", String.valueOf(p.confirmed)),
                    stat("Bans", String.valueOf(p.bans)))), p.bans > 0));
        }
    }

    private void renderPlayer(Inventory inv, PlayerHistory h) {
        boolean online = Bukkit.getPlayer(h.player) != null;
        inv.setItem(BOOK, item(Material.SKULL_ITEM, 3, ChatColor.RED.toString() + ChatColor.BOLD + h.name(), lore(
                null, null,
                stat("Status", online ? ChatColor.GREEN + "online" : ChatColor.GRAY + "offline"),
                ChatColor.DARK_GRAY + h.player.toString(),
                stat("Første flag", HistoryText.date(h.firstMillis())),
                stat("Seneste flag", HistoryText.date(h.lastMillis())),
                stat("Fejlede", String.valueOf(h.failed())),
                stat("Bekræftede", String.valueOf(h.confirmed())),
                stat("Bans", String.valueOf(h.bans())))));
        List<Map.Entry<String, PlayerHistory.CheckStat>> stats = h.checks();
        for (int i = 0; i < stats.size() && i < PLAYER_SLOTS; i++) {
            String id = stats.get(i).getKey();
            PlayerHistory.CheckStat s = stats.get(i).getValue();
            CheckType type = CheckType.byId(id);
            inv.setItem(PLAYER_CHECKS + i, glow(item(type == null ? Material.PAPER : familyIcon(type.family()), 0,
                    (s.confirmed > 0 ? ChatColor.RED : ChatColor.GOLD).toString() + ChatColor.BOLD + id,
                    lore(type == null ? null : description(type), null,
                            stat("Fejlede", String.valueOf(s.failed)),
                            stat("Bekræftede", String.valueOf(s.confirmed)),
                            stat("Højeste VL", "x" + s.maxCount),
                            stat("Længst over grænsen", String.format("+%.3f", s.maxMagnitude)),
                            stat("Sidst", HistoryText.date(s.lastMillis)))), s.confirmed > 0));
        }
        List<PlayerHistory.Entry> recent = h.recent();
        for (int i = 0; i < recent.size() && i < PLAYER_SLOTS; i++) {
            PlayerHistory.Entry e = recent.get(i);
            List<String> lines = new ArrayList<>();
            lines.add(stat("Tid", HistoryText.date(e.millis)));
            if (!e.ban()) {
                lines.add(stat("VL", "x" + e.count + (e.confirmed ? ChatColor.RED + " bekræftet" : "")));
                lines.add(stat("Over grænsen", String.format("+%.3f", e.magnitude)));
                lines.add(stat("Ping", e.pingMs < 0 ? "-" : e.pingMs + " ms"));
            }
            lines.add(ChatColor.GRAY + (e.ban() ? "Grund:" : "Evidens:"));
            for (String line : wrap(e.detail, WIDTH)) {
                lines.add(ChatColor.WHITE + line);
            }
            inv.setItem(PLAYER_RECENT + i, item(e.ban() ? Material.BARRIER : e.confirmed ? Material.REDSTONE
                    : Material.GLOWSTONE_DUST, 0, (e.ban() ? ChatColor.DARK_RED + "BAN" : (e.confirmed ? ChatColor.RED
                    : ChatColor.GOLD) + e.check) + ChatColor.GRAY + " " + HistoryText.ago(e.millis), lines));
        }
    }

    private void renderDetections(Inventory inv) {
        inv.setItem(BOOK, button(Material.BOOK, 0, "Detections", "Alle detections delt i kategorier. Grøn status"
                + " er helt slået til, gul delvist, rød slået fra.", null));
        CheckConfig cfg = checks.config();
        for (Category category : CATEGORIES) {
            int on = 0;
            int total = 0;
            List<String> extra = new ArrayList<>();
            for (Tile tile : category.tiles.values()) {
                List<CheckType> types = families.get(tile.family);
                if (tile.planned != null || types == null) {
                    extra.add(ChatColor.DARK_GRAY + tile.family);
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
            extra.add(0, ChatColor.GRAY + "Status: " + color + on + "/" + total + " til");
            extra.add("");
            extra.add(bullet("Klik for at åbne"));
            extra.add(bullet("Højreklik: slå hele kategorien " + (on > 0 ? "fra" : "til")));
            inv.setItem(category.slot, glow(button(category.icon, category.data, category.name, category.text, null,
                    extra.toArray(new String[0])), on > 0));
        }
        inv.setItem(DETECTIONS_BULK, button(Material.REDSTONE_COMPARATOR, 0, "Alle detections", "Skift følsomhed"
                + " for alle checks på én gang, slå alle til/fra eller nulstil til standard.", "Klik for at åbne"));
    }

    private void renderCategory(Inventory inv, Category category) {
        inv.setItem(BOOK, button(category.icon, category.data, category.name, category.text, null));
        CheckConfig cfg = checks.config();
        for (Map.Entry<Integer, Tile> e : category.tiles.entrySet()) {
            Tile tile = e.getValue();
            if (tile.planned != null) {
                inv.setItem(e.getKey(), item(tile.icon, tile.data, ChatColor.DARK_GRAY.toString() + ChatColor.BOLD
                        + tile.family.toUpperCase(), lore(tile.planned, null, ChatColor.GRAY + "Ikke lavet endnu")));
                continue;
            }
            if (tile.family.equals(SHIELD_TILE)) {
                int on = 0;
                for (ShieldOption option : ShieldOption.values()) {
                    on += checks.shield().get(option) ? 1 : 0;
                }
                inv.setItem(e.getKey(), glow(button(tile.icon, tile.data, SHIELD_TILE, "Skjuler andre spilleres liv,"
                        + " effekter, udstyr og navne for cheats.", "Klik for at åbne",
                        stat("Status", on + "/" + ShieldOption.values().length + " til")), on > 0));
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
                extra.add((enabled ? ChatColor.GREEN + "TIL " : ChatColor.RED + "FRA ") + ChatColor.WHITE + type.id()
                        + ChatColor.GRAY + "  " + counts(type));
            }
            ChatColor color = on == types.size() ? ChatColor.GREEN : on == 0 ? ChatColor.RED : ChatColor.YELLOW;
            extra.add(0, ChatColor.GRAY + "Status: " + color + on + "/" + types.size() + " til");
            extra.add("");
            extra.add(bullet("Klik for at åbne"));
            extra.add(bullet("Højreklik: slå hele familien " + (on > 0 ? "fra" : "til")));
            inv.setItem(e.getKey(), glow(button(tile.icon, tile.data, tile.family, familyText(tile.family), null,
                    extra.toArray(new String[0])), on > 0));
        }
    }

    private void renderBulk(Inventory inv) {
        inv.setItem(BOOK, button(Material.BOOK, 0, "Alle detections", "Handlinger her rammer alle "
                + CheckType.values().length + " checks. Følsomhed ændrer threshold og decay, ikke margin."
                + " Standard er den strikse værdi fra udgivelsen.", null));
        inv.setItem(BULK_STRICT, presetButton(Preset.STRICT, 14));
        inv.setItem(BULK_NORMAL, presetButton(Preset.DEFAULT, 4));
        inv.setItem(BULK_MILD, presetButton(Preset.RELAXED, 5));
        inv.setItem(BULK_LENIENT, presetButton(Preset.LENIENT, 0));
        inv.setItem(BULK_ALL_ON, button(Material.INK_SACK, 10, "Alle checks til", "Slår alle checks til.",
                "Klik for at slå til"));
        inv.setItem(BULK_ALL_OFF, button(Material.INK_SACK, 8, "Alle checks fra", "Slår alle checks fra.",
                "Klik for at slå fra"));
        inv.setItem(BULK_ALERTS_ON, button(Material.PAPER, 0, "Alle alerts til", "Chat-alerts for alle checks."
                + " Overtrædelser logges altid.", "Klik for at slå til"));
        inv.setItem(BULK_ALERTS_OFF, button(Material.EMPTY_MAP, 0, "Alle alerts fra", "Ingen chat-alerts."
                + " Overtrædelser logges stadig i violations.log.", "Klik for at slå fra"));
        inv.setItem(BULK_RESET, button(Material.LAVA_BUCKET, 0, "Nulstil til standard", "Sætter threshold, decay"
                + " og margin for alle checks tilbage til standard. Til/fra og alerts beholdes.",
                "Shift-klik for at nulstille"));
        inv.setItem(BULK_CLAUDE, button(Material.NETHER_STAR, 0, ClaudeConfig.NAME, "Den strikseste config corpus"
                + " tillader (0 legit-fejl): Reach/Hitbox bekræftes efter 2 slag og huskes ca. 100 slag, andre checks"
                + " threshold 2,1 og 40 % decay. Avanceret auto-ban (point, decay, kombination) med eskalering"
                + " 1 t, 1 dag, 7 dage, permanent. Annullér umulige slag og lag-slag til. Auto-ban til/fra røres ikke.",
                "Shift-klik for at anvende"));
    }

    private ItemStack presetButton(Preset preset, int woolColor) {
        int count = 0;
        for (CheckType type : CheckType.values()) {
            count += Preset.of(type, checks.config().get(type)) == preset ? 1 : 0;
        }
        return button(Material.WOOL, woolColor, "Alle: " + preset.label, "Threshold " + num(preset.threshold)
                        + ", decay " + num(preset.decayFactor) + "x checkets standard.", "Klik for at anvende",
                stat("Bruges af", count + "/" + CheckType.values().length + " checks"));
    }

    /** Sub-checks per family page and the bottom-row slots that turn its pages. */
    private static final int FAMILY_PER_PAGE = 9;
    private static final int FAMILY_PREVIOUS = 45;
    private static final int FAMILY_NEXT = 52;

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
        inv.setItem(BOOK, button(familyIcon(family), 0, family, familyText(family), null));
        int pages = (all.size() + FAMILY_PER_PAGE - 1) / FAMILY_PER_PAGE;
        int current = page.offset / FAMILY_PER_PAGE + 1;
        if (current > 1) {
            inv.setItem(FAMILY_PREVIOUS, button(Material.ARROW, 0, "Forrige side", "Side " + (current - 1) + " af "
                    + pages + ": " + all.get(page.offset - FAMILY_PER_PAGE).id() + " ...", "Klik for at bladre"));
        }
        if (current < pages) {
            inv.setItem(FAMILY_NEXT, glow(button(Material.ARROW, 0, "Næste side", "Side " + (current + 1) + " af "
                    + pages + ": " + all.get(page.offset + FAMILY_PER_PAGE).id() + " ...", "Klik for at bladre"),
                    true));
        }
        int[] columns = columns(types.size());
        for (int i = 0; i < columns.length; i++) {
            CheckType type = types.get(i);
            CheckSettings s = cfg.get(type);
            Preset preset = Preset.of(type, s);
            Preset next = Preset.next(type, s);
            inv.setItem(9 + columns[i], glow(button(Material.PAPER, 0, type.id(), description(type), null,
                    stat("Følsomhed", preset != null ? preset.label
                            : sameSettings(s, ClaudeConfig.settings(type)) ? ClaudeConfig.NAME : "Brugerdefineret"),
                    stat("Threshold", num(s.threshold)),
                    stat("Decay", num(s.decay)),
                    stat("Margin", num(s.margin)),
                    stat("Ban-VL", banVl(checks.banRules().banVl(type))),
                    stat("Ban-point", num(checks.banRules().weight(type))),
                    ChatColor.GRAY + "Siden start: " + counts(type),
                    "",
                    bullet("Shift-klik: følsomhed " + next.label),
                    bullet("Højreklik: ban-VL " + banVl(nextBanVl(checks.banRules().banVl(type))))), s.enabled));
            inv.setItem(18 + columns[i], toggle("Aktiv", s.enabled, type.id()));
            inv.setItem(27 + columns[i], toggle("Alerts", s.alerts, type.id()));
            Punishments.Kind kind = Punishments.kind(type);
            if (kind == Punishments.Kind.NONE) {
                inv.setItem(36 + columns[i], button(Material.INK_SACK, 8, "Mitigation", "Intet at annullere for"
                        + " dette check; kun alerts og auto-ban.", null, ChatColor.DARK_GRAY + type.id()));
            } else {
                boolean on = checks.punishments().mitigate(type);
                inv.setItem(36 + columns[i], glow(button(Material.INK_SACK, on ? 10 : 8,
                        kind == Punishments.Kind.HITS ? "Annullér slag"
                                : kind == Punishments.Kind.FALL_DAMAGE ? "Giv faldskade" : "Setback",
                        kind == Punishments.Kind.HITS ? "Ved bekræftet snyd droppes spillerens slag i "
                                + checks.cancelHitsMillis() + " ms."
                                : kind == Punishments.Kind.FALL_DAMAGE ? "Et fald med NoFall giver den faldskade,"
                                + " 1.8.9 ville give for det rigtige fald, når fysikmotoren ser landingen."
                                : "Ved bekræftet snyd sættes spilleren tilbage til sidste sikre position.",
                        "Klik for at slå " + (on ? "fra" : "til"), stat("Status", onOff(on)),
                        ChatColor.DARK_GRAY + type.id()), on));
            }
        }
    }

    private void renderSettings(Inventory inv) {
        inv.setItem(BOOK, button(Material.BOOK, 0, "Indstillinger", "Med auto-ban til bannes en spiller, når et"
                + " check når sin ban-VL (simpel) eller point-scoren når grænsen (avanceret). Tællerne huskes på tværs"
                + " af rejoins, til spilleren har været uden flag i " + checks.banRules().memoryMinutes + " min."
                + " Mitigation virker kun på bekræftet snyd.", null));
        boolean mitigateHits = checks.cancelHits();
        inv.setItem(SETTINGS_MITIGATE_HITS, glow(button(Material.INK_SACK, mitigateHits ? 10 : 8,
                "Annullér slag ved snyd", "Når et kamp-check (Reach, KillAura, Velocity ...) bekræfter snyd, droppes"
                        + " spillerens slag i " + checks.cancelHitsMillis() + " ms. Slås fra pr. check.",
                "Klik for at slå " + (mitigateHits ? "fra" : "til"), stat("Status", onOff(mitigateHits))),
                mitigateHits));
        boolean setback = checks.setback();
        inv.setItem(SETTINGS_SETBACK, glow(button(Material.INK_SACK, setback ? 10 : 8, "Setback ved snyd",
                "Når PredictionA, Speed, Fly, NoSlow, TimerA, InventoryWalk eller Blink bekræfter snyd, sættes"
                        + " spilleren tilbage (PredictionA: hvor 1.8.9 ville have flyttet den; ellers sidste"
                        + " position på jorden uden fejl). Slås fra pr. check.",
                "Klik for at slå " + (setback ? "fra" : "til"), stat("Status", onOff(setback))), setback));
        boolean first = checks.setbackFirstFail();
        inv.setItem(SETTINGS_SETBACK_FIRST, glow(button(Material.FEATHER, 0, "Setback ved første fejl",
                "PredictionA sætter tilbage ved hver fejl, ikke først når den er bekræftet: spilleren havner der,"
                        + " hvor 1.8.9 ville have flyttet den, og beholder sin fart (fald, knockback). Kræver"
                        + " Setback ved snyd og PredictionA's setback.",
                "Klik for at slå " + (first ? "fra" : "til"), stat("Status", onOff(first))), first));
        boolean blinkBack = checks.blinkSetback();
        inv.setItem(SETTINGS_BLINK_SETBACK, glow(button(Material.ENDER_PEARL, 0, "Teleport tilbage ved Blink",
                "Hver gang BlinkB-F flagger, sættes spilleren tilbage til hvor blinket startede,"
                        + " så blinket ikke flytter dem. Frosne og laggende klienter flagges ikke.",
                "Klik for at slå " + (blinkBack ? "fra" : "til"), stat("Status", onOff(blinkBack))), blinkBack));
        long hitsMs = checks.cancelHitsMillis();
        inv.setItem(SETTINGS_CANCEL_HITS_MS, button(Material.WATCH, 0, "Slag-annullering", "Hvor længe slag"
                        + " droppes efter et bekræftet kamp-check.",
                "Klik: " + nextCancelHits(hitsMs) + " ms", stat("Nu", hitsMs + " ms")));
        boolean cancelHits = checks.cancelImpossibleHits();
        inv.setItem(SETTINGS_CANCEL_HITS, glow(button(Material.INK_SACK, cancelHits ? 10 : 8, "Annullér umulige slag",
                "Dropper et slag, når selv det nærmeste punkt på målet var uden for reach (kræver ReachB), eller når"
                        + " klienten holdt det tilbage under et blink (kræver BlinkB).",
                "Klik for at slå " + (cancelHits ? "fra" : "til"), stat("Status", onOff(cancelHits))), cancelHits));
        boolean validate = checks.validateHits();
        inv.setItem(SETTINGS_VALIDATE_HITS, glow(button(Material.IRON_SWORD, 0, "Serveren afgør slag",
                "Hvert slag holdes til klientens tick er slut og regnes efter på serveren: kun slag, hvor sigtet"
                        + " rammer hitboxen inden for 3,0 blokke, når frem. Reach og Hitboxes giver ingen skade, og slag"
                        + " gennem hele blokke (WallA/WallC) annulleres.",
                "Klik for at slå " + (validate ? "fra" : "til"), stat("Status", onOff(validate))), validate));
        boolean laggedHits = checks.cancelLaggedHits();
        inv.setItem(SETTINGS_CANCEL_LAGGED_HITS, glow(button(Material.INK_SACK, laggedHits ? 10 : 8,
                "Annullér lag-slag", "Dropper et slag fra en spiller med bekræftet Backtrack eller FakeLag, mens"
                        + " klienten holder pakker tilbage lige nu. Rammer aldrig en legit spiller med et lag-spike.",
                "Klik for at slå " + (laggedHits ? "fra" : "til"), stat("Status", onOff(laggedHits))), laggedHits));
        boolean timerDrop = checks.timerDrop();
        inv.setItem(SETTINGS_TIMER_DROP, glow(button(Material.WATCH, 0, "Timer: drop ekstra pakker",
                "Bevægelsespakker ud over 20 i sekundet (TimerA) smides væk, før serveren ser dem, så timer ikke"
                        + " giver mere fart, hurtigere spisning eller bue. Lag-spikes rammes aldrig.",
                "Klik for at slå " + (timerDrop ? "fra" : "til"), stat("Status", onOff(timerDrop))), timerDrop));
        boolean probe = checks.velocityProbe();
        inv.setItem(SETTINGS_VELOCITY_PROBE, glow(button(Material.SLIME_BALL, 0, "Velocity-probe",
                "Hvert ~" + checks.velocityProbeIntervalSeconds() + ". sekund får en spiller uden for kamp et lille"
                        + " skub opad (ca. 0,2 blok). VelocityA dømmer det som knockback, så AntiKB fanges uden kamp."
                        + " Spillere kan mærke et lille hop.",
                "Klik for at slå " + (probe ? "fra" : "til"), stat("Status", onOff(probe))), probe));
        boolean replay = checks.replayEnabled();
        boolean testMode = checks.testMode();
        inv.setItem(SETTINGS_REPLAY, glow(button(Material.PAINTING, 0, "Auto-replay ved flag",
                "Når nogen bekræftet flagger, gemmes tiden før og efter som en trace i replays/. Se dem med"
                        + " /ac replays. Testtilstand: hvert flag fra hver spiller (også ubekræftede) gemmes i"
                        + " replays/test/ (/ac test).",
                null, stat("Status", onOff(replay)), stat("Testtilstand", onOff(testMode)), "",
                bullet("Klik: slå " + (replay ? "fra" : "til")),
                bullet("Højreklik: testtilstand " + (testMode ? "fra" : "til"))), replay || testMode));
        boolean cpsCap = checks.cpsCap();
        int cps = checks.cpsCapLimit();
        inv.setItem(SETTINGS_CPS_CAP, glow(button(Material.FEATHER, 0, "CPS-grænse", "Slag over " + cps
                        + " klik i sekundet tæller ikke, og spilleren får besked i chatten. Kun 1.8-klienter.",
                null, stat("Status", onOff(cpsCap)), stat("Grænse", cps + " CPS"), "",
                bullet("Klik: slå " + (cpsCap ? "fra" : "til")),
                bullet("Højreklik: +1 CPS"),
                bullet("Shift-klik: -1 CPS")), cpsCap));
        boolean autoBan = checks.autoBan();
        BanRules rules = checks.banRules();
        boolean advanced = rules.mode == BanRules.Mode.ADVANCED;
        inv.setItem(SETTINGS_BAN_MODE, glow(button(advanced ? Material.DIAMOND : Material.IRON_INGOT, 0,
                "Auto-ban: " + (advanced ? "Avanceret" : "Simpel"), advanced
                        ? "Hvert bekræftet check giver point (ban-point pr. check), point halveres hver "
                        + num(rules.halfLifeMinutes) + " min, flere forskellige checks giver bonus. Ban ved "
                        + num(rules.banScore) + " point."
                        : "Bannér når ét check når sin ban-VL (sættes pr. check med højreklik), fx 10 Reach.",
                "Klik: " + (advanced ? "Simpel" : "Avanceret"), stat("Nu", advanced ? "Avanceret" : "Simpel")),
                advanced));
        boolean flags = rules.countFlags;
        inv.setItem(SETTINGS_COUNT_FLAGS, glow(button(Material.INK_SACK, flags ? 10 : 8, "Simpel: tæl alle flags",
                "Til: ban-VL tæller hvert flag (hver alert). Fra: kun bekræftede (rød !). Kun i simpel mode.",
                "Klik for at slå " + (flags ? "fra" : "til"), stat("Status", onOff(flags))), flags));
        inv.setItem(SETTINGS_AUTOBAN, glow(button(Material.INK_SACK, autoBan ? 10 : 8, "Auto-ban", "Bannér automatisk"
                        + " (simpel: ban-VL pr. check; avanceret: point). Spillere med anticheat.bypass bannes aldrig.",
                "Klik for at slå " + (autoBan ? "fra" : "til"), stat("Status", onOff(autoBan))), autoBan));
        long banMinutes = checks.banMinutes();
        long[] steps = checks.escalation();
        inv.setItem(SETTINGS_BAN_MINUTES, button(Material.WATCH, 0, "Ban-længde", steps.length > 0
                        ? "Eskalering er sat i config.yml (punishment.escalation): " + escalationText(steps)
                        + ". Denne længde bruges kun uden eskalering."
                        : "Hvor længe et auto-ban varer. Bagefter kan spilleren joine igen. Permanent bruger"
                        + " ban-kommandoen. Eskalering (1 t, 1 dag ...) sættes i config.yml eller med ClaudeConfig.",
                "Klik: " + banLength(nextBanMinutes(banMinutes)), stat("Nu", banLength(banMinutes))));
        List<String> command = new ArrayList<>();
        command.add(ChatColor.GRAY + "Nu:");
        for (String line : wrap(checks.banCommand(), WIDTH)) {
            command.add(ChatColor.WHITE + line);
        }
        command.add(ChatColor.DARK_GRAY + "{player} = navn, {check} = check-ID,");
        command.add(ChatColor.DARK_GRAY + "{vl} = VL, {detail} = bevis (fx reach)");
        command.add("");
        command.add(bullet("Klik: skriv ny kommando i chatten"));
        command.add(bullet("Højreklik: nulstil til standard"));
        inv.setItem(SETTINGS_BAN_COMMAND, button(Material.BOOK_AND_QUILL, 0, "Ban-kommando", "Køres fra konsollen"
                + " ved permanent auto-ban (ban-længde permanent).", null, command.toArray(new String[0])));
        boolean wave = checks.banWaveEnabled();
        int queued = checks.banWave().size();
        inv.setItem(SETTINGS_BAN_WAVE, glow(button(Material.TNT, 0, "Ban-waves", "Auto-bans sættes i kø og"
                        + " udføres samlet ved næste wave (fast interval + tilfældig forsinkelse), så snyderen ikke kan"
                        + " se, hvilket check der fangede dem. Køen gemmes ved genstart. Se /ac banwave.", null,
                stat("Status", onOff(wave)), stat("I kø", String.valueOf(queued)),
                stat("Næste wave", com.rajozost.anticheat.core.punish.BanWave.duration(
                        checks.banWave().nextWave() - System.currentTimeMillis())), "",
                bullet("Klik: slå " + (wave ? "fra" : "til")),
                bullet("Shift-klik: kør wave nu (" + queued + ")")), wave));
        boolean discordOn = checks.discordEnabled();
        boolean discordOk = checks.discordActive();
        inv.setItem(SETTINGS_DISCORD, glow(button(Material.SIGN, 0, "Discord-webhook", "Alerts (samlet i én"
                        + " besked ad gangen) og bans sendes til en Discord-kanal. URL sættes i config.yml"
                        + " (discord.webhook-url). Test med /ac discord test.",
                "Klik for at slå " + (discordOn ? "fra" : "til"), stat("Status", onOff(discordOn)),
                stat("Webhook", discordOk ? "ok" : checks.discordHasUrl() ? "fejl" : "mangler")), discordOn));
        long cooldown = checks.alertCooldownMillis();
        inv.setItem(SETTINGS_COOLDOWN, button(Material.WATCH, 0, "Alert-cooldown", "Mindste tid mellem to"
                        + " chat-alerts for samme spiller og check. Alt logges stadig.",
                "Klik: " + nextCooldown(cooldown) + " ms", stat("Nu", cooldown + " ms")));
    }

    private void renderShield(Inventory inv) {
        inv.setItem(BOOK, button(Material.BOOK, 0, SHIELD_TILE, "Serveren sender falske eller tomme værdier om"
                + " andre spillere, så ESP-cheats ikke kan læse dem.", null));
        ShieldOption[] options = ShieldOption.values();
        for (int i = 0; i < options.length && i < 7; i++) {
            ShieldOption option = options[i];
            boolean on = checks.shield().get(option);
            List<String> extra = new ArrayList<>();
            extra.add(stat("Status", onOff(on)));
            extra.add(ChatColor.DARK_GRAY + "anti-esp." + option.key() + " (standard " + (option.defaultValue()
                    ? "til" : "fra") + ")");
            if (option == ShieldOption.NAMES) {
                extra.add(ChatColor.RED + "Gælder spillere der joiner bagefter.");
                extra.add(ChatColor.RED + "Legit spillere ser også pseudonymer.");
            } else if (option == ShieldOption.SHOW_REAL_NAME_IN_TAB) {
                extra.add(ChatColor.RED + "Gør navne-spoof omgåelig.");
            }
            extra.add("");
            extra.add(bullet("Klik for at slå " + (on ? "fra" : "til")));
            inv.setItem(SHIELD_FIRST + i, glow(button(Material.INK_SACK, on ? 10 : 8, shieldName(option),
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
        if (page.kind != Kind.MAIN && slot == top.getSize() - 1) {
            if (page.kind == Kind.PLAYERS) {
                later(() -> show(player, new Page(Kind.MAIN, null)));
            } else if (page.kind == Kind.PLAYER) {
                later(() -> openPlayers(player));
            } else if (page.kind == Kind.FAMILY || page.kind == Kind.SHIELD) {
                Category category = categoryOf(page.kind == Kind.SHIELD ? SHIELD_TILE : page.family);
                later(() -> show(player, category == null ? new Page(Kind.DETECTIONS, null)
                        : new Page(Kind.CATEGORY, null, category)));
            } else {
                Kind parent = page.kind == Kind.DETECTIONS || page.kind == Kind.SETTINGS ? Kind.MAIN : Kind.DETECTIONS;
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
            default:
                clickSettings(player, slot, event.getClick());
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
                player.sendMessage(prefix() + "Ingen detections gemt for " + ChatColor.WHITE + nameOrUuid
                        + ChatColor.GRAY + ".");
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
            player.sendMessage(prefix() + "Skriv spillerens navn i chatten, eller " + ChatColor.WHITE + "cancel"
                    + ChatColor.GRAY + ".");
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
        if (slot == DETECTIONS_BULK) {
            later(() -> show(player, new Page(Kind.BULK, null)));
            return;
        }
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
            player.sendMessage(prefix() + category.name + " er nu " + onOff(!anyOn));
            return;
        }
    }

    private void clickCategory(Player player, Category category, int slot, ClickType click) {
        Tile tile = category.tiles.get(slot);
        if (tile == null) {
            return;
        }
        if (tile.planned != null) {
            player.sendMessage(prefix() + tile.family + " er ikke lavet endnu.");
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
            player.sendMessage(prefix() + tile.family + " er nu " + onOff(!anyOn));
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
                message = "Alle checks har nu følsomhed " + ChatColor.WHITE + preset.label;
                break;
            case BULK_ALL_ON:
            case BULK_ALL_OFF:
                boolean enabled = slot == BULK_ALL_ON;
                for (CheckType type : CheckType.values()) {
                    changed.put(type, checks.config().get(type).withEnabled(enabled));
                }
                message = "Alle checks er nu " + onOff(enabled);
                break;
            case BULK_ALERTS_ON:
            case BULK_ALERTS_OFF:
                boolean alerts = slot == BULK_ALERTS_ON;
                for (CheckType type : CheckType.values()) {
                    changed.put(type, checks.config().get(type).withAlerts(alerts));
                }
                message = "Alerts for alle checks er nu " + onOff(alerts);
                break;
            case BULK_CLAUDE:
                if (!click.isShiftClick()) {
                    player.sendMessage(prefix() + "Shift-klik for at anvende " + ClaudeConfig.NAME + ".");
                    return;
                }
                checks.applyClaudeConfig(player.getName());
                player.sendMessage(prefix() + ClaudeConfig.NAME + " er anvendt. Auto-ban er "
                        + onOff(checks.autoBan()) + ChatColor.GRAY + ".");
                return;
            case BULK_RESET:
                if (!click.isShiftClick()) {
                    player.sendMessage(prefix() + "Shift-klik for at nulstille alle checks.");
                    return;
                }
                for (CheckType type : CheckType.values()) {
                    CheckSettings s = checks.config().get(type);
                    CheckSettings d = CheckConfig.defaultSettings(type);
                    changed.put(type, new CheckSettings(s.enabled, s.alerts, d.threshold, d.decay, d.margin));
                }
                message = "Alle checks er nulstillet til standard";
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
        if (slot >= 45) {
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
                    player.sendMessage(prefix() + type.id() + " ban-VL " + ChatColor.WHITE + banVl(vl));
                } else if (click.isShiftClick()) {
                    Preset next = Preset.next(type, s);
                    checks.update(type, next.apply(type, s), player.getName());
                    player.sendMessage(prefix() + type.id() + " følsomhed " + ChatColor.WHITE + next.label
                            + ChatColor.GRAY + " (threshold " + num(next.threshold) + ", decay "
                            + num(next.decay(type)) + ")");
                }
                break;
            case 2:
                checks.setEnabled(type, !s.enabled, player.getName());
                player.sendMessage(prefix() + type.id() + " er nu " + onOff(!s.enabled));
                break;
            case 3:
                checks.setAlerts(type, !s.alerts, player.getName());
                player.sendMessage(prefix() + type.id() + " alerts " + onOff(!s.alerts));
                break;
            case 4:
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
                + (option == ShieldOption.NAMES ? ChatColor.GRAY + " (for spillere der joiner fra nu)" : ""));
    }

    private void clickSettings(Player player, int slot, ClickType click) {
        switch (slot) {
            case SETTINGS_CANCEL_HITS:
                boolean cancel = !checks.cancelImpossibleHits();
                checks.setCancelImpossibleHits(cancel, player.getName());
                player.sendMessage(prefix() + "Annullér umulige slag " + onOff(cancel));
                break;
            case SETTINGS_VALIDATE_HITS:
                boolean validate = !checks.validateHits();
                checks.setValidateHits(validate, player.getName());
                player.sendMessage(prefix() + "Serveren afgør slag " + onOff(validate));
                break;
            case SETTINGS_TIMER_DROP:
                boolean drop = !checks.timerDrop();
                checks.setTimerDrop(drop, player.getName());
                player.sendMessage(prefix() + "Timer: drop ekstra pakker " + onOff(drop));
                break;
            case SETTINGS_VELOCITY_PROBE:
                boolean probe = !checks.velocityProbe();
                checks.setVelocityProbe(probe, player.getName());
                player.sendMessage(prefix() + "Velocity-probe " + onOff(probe));
                break;
            case SETTINGS_REPLAY:
                if (click.isRightClick()) {
                    boolean test = !checks.testMode();
                    checks.setTestMode(test, player.getName());
                    player.sendMessage(prefix() + "Testtilstand (replay af hvert flag) " + onOff(test));
                } else {
                    boolean rec = !checks.replayEnabled();
                    checks.setReplayEnabled(rec, player.getName());
                    player.sendMessage(prefix() + "Auto-replay ved flag " + onOff(rec));
                }
                break;
            case SETTINGS_CANCEL_LAGGED_HITS:
                boolean lagged = !checks.cancelLaggedHits();
                checks.setCancelLaggedHits(lagged, player.getName());
                player.sendMessage(prefix() + "Annullér lag-slag " + onOff(lagged));
                break;
            case SETTINGS_CPS_CAP:
                if (click.isShiftClick() || click.isRightClick()) {
                    int cps = checks.cpsCapLimit() + (click.isShiftClick() ? -1 : 1);
                    checks.setCpsCapLimit(cps, player.getName());
                    player.sendMessage(prefix() + "CPS-grænse " + ChatColor.WHITE + checks.cpsCapLimit() + " CPS");
                } else {
                    boolean cap = !checks.cpsCap();
                    checks.setCpsCap(cap, player.getName());
                    player.sendMessage(prefix() + "CPS-grænse " + onOff(cap));
                }
                break;
            case SETTINGS_BAN_MODE:
                BanRules.Mode mode = checks.banRules().mode == BanRules.Mode.ADVANCED ? BanRules.Mode.SIMPLE
                        : BanRules.Mode.ADVANCED;
                checks.setBanMode(mode, player.getName());
                player.sendMessage(prefix() + "Auto-ban mode " + ChatColor.WHITE
                        + (mode == BanRules.Mode.ADVANCED ? "avanceret" : "simpel"));
                break;
            case SETTINGS_COUNT_FLAGS:
                boolean count = !checks.banRules().countFlags;
                checks.setCountFlags(count, player.getName());
                player.sendMessage(prefix() + "Simpel auto-ban tæller alle flags " + onOff(count));
                break;
            case SETTINGS_AUTOBAN:
                boolean value = !checks.autoBan();
                checks.setAutoBan(value, player.getName());
                player.sendMessage(prefix() + "Auto-ban " + onOff(value));
                break;
            case SETTINGS_MITIGATE_HITS:
                boolean hits = !checks.cancelHits();
                checks.setCancelHits(hits, player.getName());
                player.sendMessage(prefix() + "Annullér slag ved snyd " + onOff(hits));
                break;
            case SETTINGS_SETBACK:
                boolean back = !checks.setback();
                checks.setSetback(back, player.getName());
                player.sendMessage(prefix() + "Setback ved snyd " + onOff(back));
                break;
            case SETTINGS_SETBACK_FIRST:
                boolean first = !checks.setbackFirstFail();
                checks.setSetbackFirstFail(first, player.getName());
                player.sendMessage(prefix() + "Setback ved første fejl " + onOff(first));
                break;
            case SETTINGS_BLINK_SETBACK:
                boolean blinkBack = !checks.blinkSetback();
                checks.setBlinkSetback(blinkBack, player.getName());
                player.sendMessage(prefix() + "Teleport tilbage ved Blink " + onOff(blinkBack));
                break;
            case SETTINGS_CANCEL_HITS_MS:
                long ms = nextCancelHits(checks.cancelHitsMillis());
                checks.setCancelHitsMillis(ms, player.getName());
                player.sendMessage(prefix() + "Slag-annullering " + ChatColor.WHITE + ms + " ms");
                break;
            case SETTINGS_BAN_COMMAND:
                if (click.isRightClick()) {
                    checks.setBanCommand(CheckService.DEFAULT_BAN_COMMAND, player.getName());
                    player.sendMessage(prefix() + "Ban-kommando nulstillet til: " + ChatColor.WHITE
                            + CheckService.DEFAULT_BAN_COMMAND);
                    break;
                }
                awaitingBanCommand.add(player.getUniqueId());
                awaitingLookup.remove(player.getUniqueId());
                later(player::closeInventory);
                player.sendMessage(prefix() + "Skriv den nye ban-kommando i chatten (uden /), eller "
                        + ChatColor.WHITE + "cancel" + ChatColor.GRAY + ".");
                player.sendMessage(prefix() + "{player} = spillernavn, {check} = check-ID'er. Nu: "
                        + ChatColor.WHITE + checks.banCommand());
                break;
            case SETTINGS_BAN_MINUTES:
                long minutes = nextBanMinutes(checks.banMinutes());
                checks.setBanMinutes(minutes, player.getName());
                player.sendMessage(prefix() + "Ban-længde " + ChatColor.WHITE + banLength(minutes));
                break;
            case SETTINGS_BAN_WAVE:
                if (click.isShiftClick()) {
                    java.util.List<com.rajozost.anticheat.core.punish.BanWave.Entry> due = checks.banWave().runNow();
                    if (due.isEmpty()) {
                        player.sendMessage(prefix() + "Ban-wave-køen er tom.");
                    } else {
                        checks.runBanWave(due, player.getName());
                    }
                } else {
                    boolean on = !checks.banWaveEnabled();
                    checks.setBanWaveEnabled(on, player.getName());
                    player.sendMessage(prefix() + "Ban-waves " + onOff(on));
                }
                break;
            case SETTINGS_DISCORD:
                boolean d = !checks.discordEnabled();
                checks.setDiscordEnabled(d, player.getName());
                player.sendMessage(prefix() + "Discord-webhook " + onOff(d) + (d && !checks.discordActive()
                        ? ChatColor.RED + " (mangler gyldig discord.webhook-url i config.yml)" : ""));
                break;
            case SETTINGS_COOLDOWN:
                long next = nextCooldown(checks.alertCooldownMillis());
                checks.setAlertCooldownMillis(next, player.getName());
                player.sendMessage(prefix() + "Alert-cooldown " + ChatColor.WHITE + next + " ms");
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
                player.sendMessage(prefix() + "Ban-kommandoen er uændret.");
            } else if (command.isEmpty() || command.length() > BAN_COMMAND_MAX_LENGTH) {
                player.sendMessage(ChatColor.RED + "Kommandoen skal være 1 til " + BAN_COMMAND_MAX_LENGTH
                        + " tegn. Uændret.");
            } else {
                checks.setBanCommand(command, player.getName());
                player.sendMessage(prefix() + "Ban-kommando sat til: " + ChatColor.WHITE + command);
            }
            show(player, new Page(Kind.SETTINGS, null));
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
        FAMILY_TEXT.put("Reach", "Slag længere væk end vanilla-reach på 3 blokke.");
        FAMILY_TEXT.put("Hitbox", "Slag der kun rammer, hvis målets hitbox er gjort større.");
        FAMILY_TEXT.put("Aim", "Sigte-mønstre fra aimbots og AimAssist: glat easing, perfekt tracking, gentagne drej.");
        FAMILY_TEXT.put("KillAura", "Angreb i en rækkefølge eller med rotationer, en rigtig klient ikke laver.");
        FAMILY_TEXT.put("Wall", "Slag gennem solide blokke eller gennem en anden spiller.");
        FAMILY_TEXT.put("Timer", "Klienten tikker hurtigere eller langsommere end 20 gange i sekundet.");
        FAMILY_TEXT.put("Backtrack", "Indgående pakker holdes tilbage for at slå mål på gamle positioner.");
        FAMILY_TEXT.put("FakeLag", "Egne pakker holdes tilbage under kamp.");
        FAMILY_TEXT.put("Blink", "Egne pakker holdes tilbage, mens spillet kører videre.");
        FAMILY_TEXT.put("Velocity", "Tager mindre knockback end serveren sendte.");
        FAMILY_TEXT.put("AutoClicker", "Klik for hurtige eller for regelmæssige til en hånd.");
        FAMILY_TEXT.put("InventoryWalk", "Går rundt eller drejer kameraet med et inventory åbent.");
        FAMILY_TEXT.put("KeepSprint", "Beholder farten efter et sprint-slag.");
        FAMILY_TEXT.put("NoSlow", "Bliver ikke sat ned i fart, mens et item bruges.");
        FAMILY_TEXT.put("KnockbackDelay", "Holder sin egen knockback tilbage.");
        FAMILY_TEXT.put("KnockbackDisplace", "Drejer yaw væk lige omkring slaget for at styre knockback.");
        FAMILY_TEXT.put("Criticals", "Kritiske slag uden et rigtigt fald: falske pakker, langsom timer eller lag.");
        FAMILY_TEXT.put("FastBreak", "Bryder blokke hurtigere end hårdhed og værktøj tillader.");
        FAMILY_TEXT.put("Phase", "Går ind i eller igennem hele blokke (Phase, NoClip, VClip, HClip).");
        FAMILY_TEXT.put("Prediction", "Hvert tick køres gennem 1.8.9-bevægelseskoden med alle mulige input; "
                + "positionen skal være en af dem (wrong movement: Speed, Fly, Strafe, Step, Jesus, Spider m.m.).");
        FAMILY_TEXT.put("GroundSpoof", "Klienten lyver om onGround: fysikmotoren beviser, om spilleren står på jorden "
                + "(NoFall, NoGround, Criticals).");
        FAMILY_TEXT.put("Sprint", "Sprinter, hvor 1.8.9 stopper sprinten: uden fremad-tasten (OmniSprint), efter et "
                + "væg-stød, med Blindness eller med 6 eller mindre i mad.");
        FAMILY_TEXT.put("Jump", "Hopper igen ved hver landing uden 1.8.9's hop-forsinkelse (NoJumpDelay).");
        FAMILY_TEXT.put("Step", "Går op eller ned ad blokke hurtigere end på jorden muligt.");
        FAMILY_TEXT.put("Scaffold", "Klikker på blokke, den ikke kan se, ikke kigger på eller ikke kan nå, eller sigter på dem som en bot.");
        FAMILY_TEXT.put("Client", "Klientens brand, Forge-mods, plugin-kanaler og version. Klienten kan lyve om dem, så det er"
                + " et indicium, ikke et bevis.");
        FAMILY_TEXT.put("Interact", "Åbner kister, bruger eller graver blokke gennem vægge, gennem spillere, uden for"
                + " rækkevidde eller uden at kigge på dem (ChestAura, GhostHand, Nuker, freecam).");
        FAMILY_TEXT.put("FastPlace", "Placerer blokke hurtigere eller flere ad gangen end en 1.8.9-klient kan.");
        FAMILY_TEXT.put("Speed", "Bevæger sig vandret hurtigere eller i andre retninger, end tasterne kan.");
        FAMILY_TEXT.put("Fly", "Flyver, svæver eller hopper i luften mod vanilla-tyngdekraften.");
        FAMILY_TEXT.put("PingSpoof", "Holder keep-alive-svar tilbage eller finder på dem for at vise en falsk ping.");
        FAMILY_TEXT.put("LagScore", "Lag-checkene lagt sammen: svage fejl i flere af dem på én gang.");
        FAMILY_TEXT.put("CombatScore", "Kamp-målingerne lagt sammen: sigte, klik, træfsikkerhed og knockback-timing,"
                + " der hver for sig er under grænsen, men tæt på den på én gang (closet-cheat).");
        FAMILY_TEXT.put("BadPackets", "Sender pakker, en vanilla 1.8.9-klient aldrig sender.");
        FAMILY_TEXT.put("HitSelect", "Klikker kun, når målet kan tage skade: stille i hele skade-pausen efter hvert slag og slår præcis, når den slutter.");
        FAMILY_TEXT.put("BlockHit", "Blokerer gennem slag, mens egne pakker holdes tilbage, og slår så i samme burst.");
        FAMILY_TEXT.put("WTap", "Sprint-reset efter slag, der er for hurtige og ens til en hånd (WTap/SprintReset-moduler) og NoStop.");
        FAMILY_TEXT.put("Nuker", "Graver mange blokke på én gang (Nuker).");
        FAMILY_TEXT.put("AutoBlock", "Blokerer/afblokerer i en rækkefølge en 1.8.9-klient ikke kan sende (AutoBlock i auraer, NoSlow-switch).");
        FAMILY_TEXT.put("PacketOrder", "Pakker et 1.8.9-tick ikke kan indeholde: to forskellige mål for sigtekornet, grav uden armsving.");
        FAMILY_TEXT.put("ChestStealer", "Tømmer kister hurtigere, end en hånd kan (ChestStealer).");
        FAMILY_TEXT.put("AutoPot", "Smider potions eller spiser suppe automatisk midt i en kamp (AutoPot/AutoSoup).");
        FAMILY_TEXT.put("Refill", "Fylder hotbaren fra inventory uden at åbne det eller hurtigere end en hånd kan (Refill).");
        FAMILY_TEXT.put("FastEat", "Spiser hurtigere ved at sende ekstra bevægelsespakker (timer under spisning).");
        FAMILY_TEXT.put("FastBow", "Spænder buen hurtigere ved at sende ekstra bevægelsespakker (timer under buen), eller sigter"
                + " buen usynligt mod et mål (silent aim).");
        FAMILY_TEXT.put("Regen", "Regenererer hurtigere ved at sende ekstra bevægelsespakker (timer mens skadet).");
        FAMILY_TEXT.put("TickBase", "Stopper sine ticks, mens spillet kører, og indhenter dem alle på én gang lige"
                + " før et slag (TickBase).");
        FAMILY_TEXT.put("AutoRespawn", "Genopstod, før dødsskærmens knapper kan trykkes på.");
        FAMILY_TEXT.put("HorseJump", "Hoppede med hesten stærkere, end mellemrumstasten ladede hoppet op.");
        FAMILY_TEXT.put("Tower", "Bygger op under sig selv hurtigere, end et hop kan løfte spilleren (Tower).");
        FAMILY_TEXT.put("AutoFish", "Hiver fiskestangen ind hurtigere, end et menneske kan reagere på et bid.");

        CHECK_TEXT.put(CheckType.REACH_A, "Sigtelinjens afstand til målet er over reach.");
        CHECK_TEXT.put(CheckType.REACH_B, "Selv målets nærmeste punkt er over reach.");
        CHECK_TEXT.put(CheckType.HITBOX_A, "Sigtelinjen rammer ikke hitboxen.");
        CHECK_TEXT.put(CheckType.HITBOX_B, "Sigtelinjen rammer kun inden for reach, hvis hitboxen er større.");
        CHECK_TEXT.put(CheckType.HITBOX_C, "Gentagne kantslag, der kun rammer med en lidt større hitbox.");
        CHECK_TEXT.put(CheckType.KILLAURA_A, "Angrebspakker i en rækkefølge vanilla aldrig sender.");
        CHECK_TEXT.put(CheckType.KILLAURA_B, "To mål angrebet i samme tick.");
        CHECK_TEXT.put(CheckType.KILLAURA_D, "Kamp-rotation, der ikke er lavet af en mus.");
        CHECK_TEXT.put(CheckType.KILLAURA_E, "Slog mens sværdet blokerede (AutoBlock) eller i samme tick som en blokering.");
        CHECK_TEXT.put(CheckType.KILLAURA_F, "Drejede 15+ grader på ét tick præcis ind på en spiller og stoppede (aura-snap).");
        CHECK_TEXT.put(CheckType.WALL_A, "Angreb gennem en solid væg.");
        CHECK_TEXT.put(CheckType.WALL_B, "Angreb gennem en anden spiller.");
        CHECK_TEXT.put(CheckType.WALL_C, "Sigtet gennem en solid væg, selv om en lille del af målet kunne ses.");
        CHECK_TEXT.put(CheckType.TIMER_A, "Klienten tikker hurtigere end 20 pr. sekund.");
        CHECK_TEXT.put(CheckType.TIMER_B, "Klienten tikker langsommere end 20 pr. sekund.");
        CHECK_TEXT.put(CheckType.TIMER_C, "Klientens ticks kommer stadig tidligere end planen over mange sekunder,"
                + " uden at pingen falder (langsom timer på 1-5%).");
        CHECK_TEXT.put(CheckType.BACKTRACK_A, "Indgående pakker holdt tilbage under kamp.");
        CHECK_TEXT.put(CheckType.BACKTRACK_B, "Indgående pakker holdt tilbage en stor del af tiden, også uden kamp.");
        CHECK_TEXT.put(CheckType.BACKTRACK_C, "Indgående pakker holdt kort tilbage fra ét slag til det næste.");
        CHECK_TEXT.put(CheckType.BACKTRACK_D, "Ping stiger kun, når man slås, i to forskellige kampe.");
        CHECK_TEXT.put(CheckType.BACKTRACK_E, "Slag rammer kun dér, hvor modstanderen stod for længere siden, end spillerens "
                + "ping forklarer. Slaget afvises (ingen skade, intet knockback). Kun log.");
        CHECK_TEXT.put(CheckType.FAKELAG_A, "Egne pakker holdt tilbage under kamp.");
        CHECK_TEXT.put(CheckType.FAKELAG_B, "Egne pakker holdt tilbage i korte stød i flere sekunder.");
        CHECK_TEXT.put(CheckType.FAKELAG_C, "Keep-alive sendt forbi egne pakker, der blev holdt tilbage.");
        CHECK_TEXT.put(CheckType.BLINK_A, "Egne pakker holdt tilbage, mens spillet kørte videre.");
        CHECK_TEXT.put(CheckType.BLINK_B, "Ticks holdt tilbage, mens forbindelsen beviseligt virkede.");
        CHECK_TEXT.put(CheckType.BLINK_C, "Ticks holdt tilbage i præcis lige lang tid igen og igen.");
        CHECK_TEXT.put(CheckType.BLINK_D, "Ticks holdt tilbage under et sekund, lige længe mange gange i træk.");
        CHECK_TEXT.put(CheckType.BLINK_E, "Ticks holdt tilbage i 2 s eller mere, mens klienten håndterede serverens"
                + " pakker til tiden (langt blink, fx fra spawn til en safezone).");
        CHECK_TEXT.put(CheckType.BLINK_F, "Ticks holdt tilbage over et halvt sekund to gange på 30 s ved lav ping,"
                + " uanset længde og retning (gentaget blink).");
        CHECK_TEXT.put(CheckType.BLINK_G, "Serverens pakker holdt tilbage, efter klientens maskine har modtaget dem,"
                + " mens spilleren tikker videre (Blink In). Kun Linux og direkte forbindelse (ikke bag proxy).");
        CHECK_TEXT.put(CheckType.VELOCITY_A, "Tog mindre lodret knockback end sendt.");
        CHECK_TEXT.put(CheckType.VELOCITY_B, "Tog mindre vandret knockback end sendt.");
        CHECK_TEXT.put(CheckType.VELOCITY_C, "Knockback stoppet for tidligt i luften.");
        CHECK_TEXT.put(CheckType.VELOCITY_E, "Hopper præcis i knockback-tikket igen og igen, men aldrig for tidligt "
                + "(jump reset-modul, fx Drip Legit).");
        CHECK_TEXT.put(CheckType.VELOCITY_D, "Tog kun en del af knockbacken, målt med fysikmotoren (også ved vægge og "
                + "i vand).");
        CHECK_TEXT.put(CheckType.VELOCITY_F, "Tager lidt mindre knockback igen og igen og gemmer det i et tastetryk, "
                + "ingen tast giver (closet-velocity, også i jump reset).");
        CHECK_TEXT.put(CheckType.VELOCITY_G, "Slår præcis i tikket, knockbacken rammer, langt oftere end spillerens "
                + "egen klikrate tillader (slaget skærer 40 % af knockbacken: attack-reduce velocity).");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_A, "Klikker hurtigere end den tilladte rate.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_B, "Klik fordelt af et program: lange pauser kommer aldrig i par.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_C, "Klikker langt hurtigere end et menneske i et halvt sekund.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_D, "Klikker i næsten hvert tick: for jævnt til en hånd.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_E, "Hurtige klik uden et eneste dobbeltklik eller langt hul: ingen hånd.");
        CHECK_TEXT.put(CheckType.AUTOCLICKER_F, "Hurtige klik for jævne over alle spillerens sessioner (langtidsprofil).");
        CHECK_TEXT.put(CheckType.INVENTORY_WALK_A, "Bevægede sig som gående med et inventory åbent.");
        CHECK_TEXT.put(CheckType.INVENTORY_WALK_B, "Drejede kameraet med et inventory åbent (musen styrer ikke kameraet i en GUI).");
        CHECK_TEXT.put(CheckType.KEEPSPRINT_A, "Beholdt farten efter et sprint-slag.");
        CHECK_TEXT.put(CheckType.KEEPSPRINT_B, "Mistede mere fart end vanilla efter et sprint-slag.");
        CHECK_TEXT.put(CheckType.NOSLOW_A, "Ikke sat ned i fart under brug af et item.");
        CHECK_TEXT.put(CheckType.NOSLOW_B, "Ingen 1.8.9-bevægelse med item-brugens x0.2 forklarer tick'et (prediction; også ved vægge, is, vand og knockback).");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DELAY_A, "Holdt sin egen knockback tilbage.");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DELAY_B, "Holdt sin knockback lidt tilbage, hver gang.");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DISPLACE_A, "Drejede yaw væk kun til slaget.");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DISPLACE_B, "Holdt yaw drejet væk indtil slaget.");
        CHECK_TEXT.put(CheckType.KNOCKBACK_DISPLACE_C, "Yaw drejet væk til slaget med en vinkel ingen mus lavede.");
        CHECK_TEXT.put(CheckType.CRITICALS_A, "Positionspakke, en 1.8.9-klient ikke sender, ved et slag.");
        CHECK_TEXT.put(CheckType.CRITICALS_B, "Tilbage i jordhøjde i luften uden at lande, ved et slag.");
        CHECK_TEXT.put(CheckType.CRITICALS_C, "Klienten tikker langsommere på vej ned efter et hop under kamp.");
        CHECK_TEXT.put(CheckType.CRITICALS_D, "Slag sendt, mens bevægelsen blev holdt tilbage i luften.");
        CHECK_TEXT.put(CheckType.CRITICALS_E, "Kritisk slag efter et mini-hop, ingen 1.8.9-tast giver (MiniJump, LowHop, pakke-hop).");
        CHECK_TEXT.put(CheckType.FASTBREAK_A, "Brød en blok hurtigere end hårdhed og værktøj tillader.");
        CHECK_TEXT.put(CheckType.FASTPLACE_A, "Klikkede hvert tick mange gange i træk (holdt knap: hvert 4.).");
        CHECK_TEXT.put(CheckType.PHASE_A, "Gik ind i en hel blok, den ikke stod i før (vanilla-kollision stopper altid).");
        CHECK_TEXT.put(CheckType.PHASE_B, "Kom igennem en hel blok på ét tick, som ingen 1.8.9-bevægelse kan.");
        CHECK_TEXT.put(CheckType.PREDICTION_A, "Stod et sted, ingen 1.8.9-input kan føre hen (afvigelse fra den "
                + "forudsagte position).");
        CHECK_TEXT.put(CheckType.GROUNDSPOOF_A, "Sagde \"på jorden\" midt i luften, hvor positionen er præcis et fald "
                + "(NoFall: undgår faldskade).");
        CHECK_TEXT.put(CheckType.GROUNDSPOOF_B, "Sagde \"i luften\", hvor positionen er præcis en landing på jorden "
                + "(NoGround/Criticals: gratis kritiske slag).");
        CHECK_TEXT.put(CheckType.SPRINT_A, "Sprintede sidelæns/baglæns (ingen fremad-input forklarer bevægelsen)"
                + " eller med 6 eller mindre i mad.");
        CHECK_TEXT.put(CheckType.SPRINT_B, "Blev ved med at sprinte lige efter at have ramt en væg, eller startede "
                + "et sprint med Blindness.");
        CHECK_TEXT.put(CheckType.JUMP_A, "Hoppede i første tick efter landing mere end 20 gange i træk, inden for "
                + "hop-forsinkelsen (under loft eller i hjørner).");
        CHECK_TEXT.put(CheckType.STEP_A, "Steg mere end 0,6 blok på ét tick uden at forlade jorden.");
        CHECK_TEXT.put(CheckType.STEP_B, "Sank hurtigere end tyngdekraften på ét tick uden at forlade jorden.");
        CHECK_TEXT.put(CheckType.SCAFFOLD_A, "Klikkede på en blokside, øjnene var bag ved.");
        CHECK_TEXT.put(CheckType.SCAFFOLD_B, "Klikkede på et punkt, den ikke kiggede på.");
        CHECK_TEXT.put(CheckType.SCAFFOLD_C, "Klikkede på en blok længere væk end 4,5 blokke.");
        CHECK_TEXT.put(CheckType.SCAFFOLD_D, "Drejede over mod blokken kun til klikket og straks tilbage (silent rotations).");
        CHECK_TEXT.put(CheckType.SCAFFOLD_E, "Ramte samme punkt på hver ny blok, selvom sigtet skulle flyttes (beregnet sigte).");
        CHECK_TEXT.put(CheckType.CLIENT_A, "Brandet (MC|Brand) indeholder et forbudt klientnavn.");
        CHECK_TEXT.put(CheckType.CLIENT_B, "Forge-modlisten har en forbudt mod.");
        CHECK_TEXT.put(CheckType.CLIENT_C, "Registrerede eller brugte en forbudt plugin-kanal.");
        CHECK_TEXT.put(CheckType.AUTOBLOCK_A, "Sendte en ny blokering (C08) mens sværd-blokken fra et tidligere tick stadig kørte, uden at slippe (vanilla højreklikker aldrig under brug). Pakke-/fake-AutoBlock.");
        CHECK_TEXT.put(CheckType.AUTOBLOCK_B, "Slap (C07) og blokerede (C08) i samme tick (vanilla gør kun det ene pr. tick). AutoBlock omkring slaget, NoSlow-switch.");
        CHECK_TEXT.put(CheckType.PACKETORDER_A, "Slog/højreklikkede en entity og en blok, eller to forskellige ting, i samme tick (vanilla: ét sigtekorn-mål pr. tick). Aura + Scaffold/Nuker, multi-aura.");
        CHECK_TEXT.put(CheckType.PACKETORDER_B, "Gravede (START/FINISH) uden armsving i samme tick (vanilla svinger altid). Pakke-Nuker, FastBreak, GhostHand.");
        CHECK_TEXT.put(CheckType.NUKER_A, "Gravede to eller flere forskellige blokke i ét tick (vanilla: én).");
        CHECK_TEXT.put(CheckType.CHESTSTEALER_A, "Klikkede i en kiste højst et tick efter den åbnede, tre gange i træk.");
        CHECK_TEXT.put(CheckType.CHESTSTEALER_B, "Shift-klikkede fire eller flere forskellige felter i ét tick.");
        CHECK_TEXT.put(CheckType.AUTOPOT_A, "Skiftede slot eller smed et item i samme tick som et slag eller en item-brug.");
        CHECK_TEXT.put(CheckType.AUTOPOT_B, "Sigtet sprang væk for en item-brug og præcist tilbage, to gange.");
        CHECK_TEXT.put(CheckType.REFILL_A, "Klikkede i sit inventory uden at have åbnet det.");
        CHECK_TEXT.put(CheckType.REFILL_B, "Klikkede i inventory højst et tick efter det åbnede, tre gange i træk.");
        CHECK_TEXT.put(CheckType.FASTEAT_A, "Spiste med flere ticks, end realtiden tillader (TimerA under spisning).");
        CHECK_TEXT.put(CheckType.FASTBOW_A, "Spændte buen med flere ticks, end realtiden tillader (TimerA under buen).");
        CHECK_TEXT.put(CheckType.FASTBOW_B, "Sigtet sprang væk, da buen blev sluppet, og præcist tilbage (silent bue-aimbot), to gange.");
        CHECK_TEXT.put(CheckType.REGEN_A, "Fik et hjerte tilbage med ticks ud over realtid de sidste 80 ticks.");
        CHECK_TEXT.put(CheckType.TICKBASE_A, "Ingen ticks, mens frames beviseligt kørte (svar på transaktioner), så"
                + " alle ticks på én gang og et slag.");
        CHECK_TEXT.put(CheckType.TOWER_A, "Satte blokke under sig, et lag højere hver gang, på færre ticks end et hop tager.");
        CHECK_TEXT.put(CheckType.CLIENT_D, "Brandet passer ikke til klienten (falsk, sendt to gange, mangler).");
        CHECK_TEXT.put(CheckType.CLIENT_E, "Joinede med en anden version end 1.8 (Via): kun Reach/Hitbox dømmer den.");
        CHECK_TEXT.put(CheckType.CLIENT_F, "Forge-versionen passer ikke til versionen, den joinede med (versionsskifter).");
        CHECK_TEXT.put(CheckType.CLIENT_G, "Indstillingspakken (C15) er ikke skrevet af en 1.8.9-klient eller kom aldrig.");
        CHECK_TEXT.put(CheckType.CLIENT_H, "Brandet siger Lunar, men Lunars egen kanal kom aldrig (lånt brand).");
        CHECK_TEXT.put(CheckType.CLIENT_I, "Flere klient-tegn tilsammen: skjult eller forfalsket klient (samlet score).");
        CHECK_TEXT.put(CheckType.INTERACT_A, "Brugte eller gravede en blok gennem en mur af hele blokke.");
        CHECK_TEXT.put(CheckType.INTERACT_B, "Brugte eller gravede en blok gennem en anden spiller.");
        CHECK_TEXT.put(CheckType.INTERACT_C, "Gravede en blok længere væk end 4,5 blokke.");
        CHECK_TEXT.put(CheckType.INTERACT_D, "Gravede en blok, den ikke kiggede på.");
        CHECK_TEXT.put(CheckType.FASTPLACE_C, "Klikkede i fast takt hvert 2. eller 3. tick mange gange i træk (holdt knap: hvert 4.).");
        CHECK_TEXT.put(CheckType.FASTPLACE_B, "Klikkede på to forskellige blokke i samme tick.");
        CHECK_TEXT.put(CheckType.SPEED_A, "Flyttede sig længere i et tick, end tasterne og farten tillader.");
        CHECK_TEXT.put(CheckType.SPEED_B, "Tasterne skubbede i en retning, ingen tast-kombination giver.");
        CHECK_TEXT.put(CheckType.FLY_A, "Bevægede sig op eller ned i luften mod tyngdekraften.");
        CHECK_TEXT.put(CheckType.FLY_B, "Meldte sig på jorden uden noget at stå på.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_A, "Svarede på en keep-alive efter en transaktion sendt senere.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_B, "Svarede på en keep-alive, serveren aldrig sendte.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_E, "Pingen i spillet ligger langt over pingen fra serverlisten lige før join (konstant FakeLag/Backtrack, også bag TCPShield).");
        CHECK_TEXT.put(CheckType.COMBATSCORE_A, "Mindst to uafhængige kamp-målinger (sigte fra AimI/AimF, jævne klik fra "
                + "AutoClickerD, slag pr. klik, slag i knockback-tikket fra VelocityG) ligger tæt på kanten af legit inden "
                + "for samme minut, uden at nogen af dem fejler alene. Kun alert, ingen ban.");
        CHECK_TEXT.put(CheckType.LAGSCORE_A, "Mindst to lag-checks (Backtrack, FakeLag, Blink, PingSpoof) har fejlet tæt på "
                + "deres grænse inden for samme minut. Ét check alene tæller aldrig. Kun alert, ingen ban.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_G, "Svar på transaktioner holdt tilbage, mens keep-alives går igennem: pingen, lag-checks og slag-vinduet bruger, er pustet op (FakeLag/Backtrack, der kun forsinker C0F).");
        CHECK_TEXT.put(CheckType.PINGSPOOF_F, "Pingen i spillet ligger langt over pingen målt ved login, før klienten havde en verden (konstant FakeLag/Backtrack, også ved Direct Connect og bag TCPShield).");
        CHECK_TEXT.put(CheckType.PINGSPOOF_D, "Svar på transaktioner holdt tilbage længe efter, at klientens maskine havde"
                + " modtaget dem, igen og igen (FakeLag kun i kampe). Kun ved lav ping.");
        CHECK_TEXT.put(CheckType.PINGSPOOF_C, "Spillets ping langt over netværkets egen ping (proxyens TCP-måling): pakker holdt tilbage i klienten (FakeLag/Backtrack). Kræver AntiCheat189-Proxy.");
        CHECK_TEXT.put(CheckType.BADPACKETS_A, "Sprang transaktioner over eller svarede på en, der aldrig blev sendt.");
        CHECK_TEXT.put(CheckType.BADPACKETS_C, "Pitch over 90, hotbar-slot uden for 0-8 eller slag på sig selv.");
        CHECK_TEXT.put(CheckType.BADPACKETS_D, "Sendte samme rotation eller samme hotbar-slot igen uændret.");
        CHECK_TEXT.put(CheckType.HITSELECT_A, "Intet klik i de 9 ticks efter 20 slag i træk (målet inden for rækkevidde), næste slag i tick 10-12 mindst 18 gange.");
        CHECK_TEXT.put(CheckType.HITSELECT_B, "Stod ved en spiller uden at klikke, blev ramt og klikkede inden for 1 tick, 3 af 4 gange (venter på første slag).");
        CHECK_TEXT.put(CheckType.BLOCKHIT_A, "Holdt pakker tilbage mens den blokerede og blev slået, slap og slog i burstet.");
        CHECK_TEXT.put(CheckType.WTAP_B, "NoStop: sendte START_SPRINTING igen uden STOP imellem, så hvert slag får sprint-knockback. 1.8.9 skifter altid mellem START og STOP.");
        CHECK_TEXT.put(CheckType.WTAP_A, "Stoppede sprint højst et tick efter slaget og startede igen næste tick, 6 af 10 gange.");
        CHECK_TEXT.put(CheckType.BADPACKETS_F, "To sprint- eller to sneak-pakker i samme tick (NoStop).");
        CHECK_TEXT.put(CheckType.BADPACKETS_G, "Blev ved med at sprinte, mens den blokerede med sværdet (NoSlow).");
        FAMILY_TEXT.put("Crasher", "Sender pakker, der kun findes for at lagge eller crashe serveren. Pakken droppes.");
        CHECK_TEXT.put(CheckType.KILLAURA_H, "Tasterne drejer imod hver eneste rotation, så gangen følger et skjult "
                + "kamera (silent aura med Movement fix).");
        CHECK_TEXT.put(CheckType.KILLAURA_I, "Klikker kun når sigtet er på en spiller (triggerbot): ingen bom, selvom målet glider ud, "
                + "eller kun bom mens sigtet er på målet.");
        CHECK_TEXT.put(CheckType.KILLAURA_M, "Slog tre forskellige spillere inden for et halvt sekund, hvert slag med eget sving "
                + "(switch-aura).");
        CHECK_TEXT.put(CheckType.KILLAURA_J, "Højreklik på en spiller med pakker, et vanilla-klik ikke kan sende (aura-AutoBlock "
                + "med interact).");
        CHECK_TEXT.put(CheckType.KILLAURA_K, "Slog en falsk spiller, som kun den selv fik vist bag ryggen i kamp, uden at "
                + "dreje om til den (360-graders aura). Standard fra: sender en falsk spiller til klienten.");
        CHECK_TEXT.put(CheckType.KILLAURA_L, "Slog en kopi af en vagt, som kun den selv fik vist, gemt bag den rigtige vagt: en "
                + "vanilla-klient rammer altid vagten foran (Prison-aura med friends og laveste liv). Standard fra.");
        CHECK_TEXT.put(CheckType.KILLAURA_G, "Sigtet sprang ind på målet kun til slaget og præcist tilbage (silent aura).");
        CHECK_TEXT.put(CheckType.AIM_A, "Sigtet drejede med konstant acceleration 4 ticks i træk (lineær easing).");
        CHECK_TEXT.put(CheckType.AIM_B, "Hvert drej var samme brøkdel af det forrige 4 ticks i træk (eksponentiel easing).");
        CHECK_TEXT.put(CheckType.AIM_C, "Yaw fulgte målets vinkel inden for 0,05 grader 4 ticks i træk.");
        CHECK_TEXT.put(CheckType.AIM_D, "6 af de sidste 20 kamp-drej var præcis det samme tal.");
        CHECK_TEXT.put(CheckType.AIM_E, "Pitch sigtede på samme højde på målet ved skiftende afstand, 3 gange på 10 s.");
        CHECK_TEXT.put(CheckType.AIM_F, "Sigtet gled ind på målet og gik næsten aldrig igennem det (højst 1 af 30); mennesker skyder over (AimAssist).");
        CHECK_TEXT.put(CheckType.AIM_H, "5 drej i træk var samme andel af vinklen tilbage til målet (smoothing), også mod et mål i bevægelse.");
        CHECK_TEXT.put(CheckType.AIM_I, "Ramte samme punkt på målet ved 20 slag i træk, mens målet flyttede sig rundt om spilleren.");
        CHECK_TEXT.put(CheckType.AIM_J, "Sigtet fulgte målets bevægelser uden menneskelig reaktionstid (0-1 tick i stedet for 2-6) over 20 sekunders kamp (AimAssist).");
        CHECK_TEXT.put(CheckType.KILLAURA_N, "Drejede glat (fast andel af vinklen) over på et nyt mål og skiftede så til det (smooth switch-aura).");
        CHECK_TEXT.put(CheckType.AIM_G, "Musens sensitivity i kamp var en anden end uden for kamp (AimAssist med egen GCD).");
        CHECK_TEXT.put(CheckType.BADPACKETS_I, "Slap et item (C07), den ikke brugte (falsk unblock, NoSlow-spam).");
        CHECK_TEXT.put(CheckType.AUTORESPAWN_A, "Respawn under 20 ticks efter døden: knapperne på dødsskærmen virker først efter 20 ticks (AutoRespawn).");
        CHECK_TEXT.put(CheckType.HORSEJUMP_A, "Hestehop med mere kraft end de ticks, mellemrum var holdt nede (fuld hop på et tryk).");
        CHECK_TEXT.put(CheckType.BADPACKETS_J, "Svarede på en teleport med sin egen rotation i stedet for serverens (NoRotate).");
        CHECK_TEXT.put(CheckType.BADPACKETS_Q, "Svarede på en lokke-transaktion, som 1.8.9 aldrig svarer på: klienten laver selv sine svar (disabler, ping spoof, backtrack).");
        CHECK_TEXT.put(CheckType.BADPACKETS_T, "Sendte C07/C08/C0B med felter, 1.8.9 altid udfylder ens (fx release ved -1,-1,-1): pakken er bygget i hånden (NoSlow, AutoBlock, AutoPot).");
        CHECK_TEXT.put(CheckType.BADPACKETS_V, "Yaw sprang hele omgange (fx 179 til -179) fra et roligt tick: rotation regnet i ±180 og sendt uden at lægge den på klientens yaw (aura). 1.8.9 runder aldrig yaw.");
        CHECK_TEXT.put(CheckType.BADPACKETS_U, "Slog en spiller, som klienten allerede havde fjernet fra sin verden (aura med gemt mål, backtrack).");
        CHECK_TEXT.put(CheckType.BADPACKETS_S, "Klik i et vindue med et klik-nummer, klientens tæller ikke kan give: klikket er bygget i hånden (InvManager, ChestStealer, AutoArmor).");
        CHECK_TEXT.put(CheckType.BADPACKETS_R, "Sendte ride-pakker (C0C, hestehop, hesteinventory) uden at sidde på noget (disabler).");
        CHECK_TEXT.put(CheckType.BADPACKETS_P, "Styrede hest/båd (C0C) med en værdi, ingen taster kan give (vehicle speed).");
        CHECK_TEXT.put(CheckType.BADPACKETS_O, "Sendte flyve-abilities (C13), selvom serveren ikke tillod flyvning (Fly).");
        CHECK_TEXT.put(CheckType.BADPACKETS_N, "Slog, svingede eller klikkede, mens spilleren var død (dødsskærmen var åben).");
        CHECK_TEXT.put(CheckType.BADPACKETS_M, "Ignorerede en teleport fra serveren (AntiSetback/NoTeleport): svarede aldrig på S08.");
        CHECK_TEXT.put(CheckType.BADPACKETS_L, "Sendte en position uden at have flyttet sig 0,03 blok (NoFall, GroundSpoof, pakke-Criticals).");
        CHECK_TEXT.put(CheckType.BADPACKETS_K, "Sendte sving, klik, slot-skift eller sprint efter tickets bevægelsespakke (post).");
        CHECK_TEXT.put(CheckType.CRASHER_A, "Flere pakker end en klient kan sende (pakke-flood).");
        CHECK_TEXT.put(CheckType.CRASHER_B, "Vindues-klik med mode, knap eller slot, 1.8.9 aldrig sender.");
        CHECK_TEXT.put(CheckType.CRASHER_C, "Spam med bøger, skilte eller plugin-beskeder, eller en bog over grænserne.");
        CHECK_TEXT.put(CheckType.CRASHER_D, "Position eller rotation, der ikke er et tal eller ligger uden for verden.");
        CHECK_TEXT.put(CheckType.BADPACKETS_H, "Slog, svingede, gravede eller klikkede med et vindue åbent (inventory-aura).");
        CHECK_TEXT.put(CheckType.SPEED_C, "Bevægede sig med sprintfart, mens klienten sagde, den ikke sprintede (NoStop).");
        CHECK_TEXT.put(CheckType.AUTOFISH_A, "Hev stangen ind højst et tick efter biddet, tre gange i træk.");
        CHECK_TEXT.put(CheckType.AUTOFISH_B, "Hev stangen ind på et lydløst falsk bid, som kun den selv fik sendt (lokkemad),"
                + " tre gange i træk. Slået fra som standard.");
        CHECK_TEXT.put(CheckType.BADPACKETS_E, "Over 20 bevægelsespakker i træk uden position (Freecam).");
        CHECK_TEXT.put(CheckType.BADPACKETS_B, "Lod en transaktion stå ubesvaret over et sekund, mens den blev ved med at ticke.");
    }

    private static String familyText(String family) {
        String text = FAMILY_TEXT.get(family);
        return text == null ? family : text;
    }

    private static String description(CheckType type) {
        String text = CHECK_TEXT.get(type);
        return text == null ? type.description() : text;
    }

    private static String shieldName(ShieldOption option) {
        switch (option) {
            case HEALTH:
                return "Liv";
            case EFFECTS:
                return "Effekter";
            case EQUIPMENT:
                return "Udstyr";
            case NAMES:
                return "Navne";
            case SHOW_REAL_NAME_IN_TAB:
                return "Rigtige navne i tab";
            default:
                return option.key();
        }
    }

    private static String shieldText(ShieldOption option) {
        switch (option) {
            case HEALTH:
                return "Falsk liv og absorption for andre spillere.";
            case EFFECTS:
                return "Skjul andre spilleres potion-effekter.";
            case EQUIPMENT:
                return "Fjern holdbarhed og enchants fra andres udstyr (glint bliver).";
            case NAMES:
                return "Erstat andre spilleres navne med pseudonymer.";
            case SHOW_REAL_NAME_IN_TAB:
                return "Vis rigtige navne i tab-listen.";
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
        return ChatColor.GOLD.toString() + checks.failedCount(type) + ChatColor.GRAY + " fejlet, " + ChatColor.RED
                + checks.confirmedCount(type) + ChatColor.GRAY + " bekræftet";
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
        return vl == 0 ? "aldrig" : String.valueOf(vl);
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
        return glow(button(Material.INK_SACK, on ? 10 : 8, what, null, "Klik for at slå " + (on ? "fra" : "til"),
                stat("Status", onOff(on)), ChatColor.DARK_GRAY + id), on);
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

    /**
     * Item in the menu style: bold red upper-case name, white description, extra lines, then "• action".
     * {@code text} and {@code action} may be null.
     */
    private static ItemStack button(Material material, int data, String name, String text, String action,
                                    String... extra) {
        return item(material, data, ChatColor.RED.toString() + ChatColor.BOLD + name.toUpperCase(),
                lore(text, action, extra));
    }

    private static List<String> lore(String text, String action, String... extra) {
        List<String> lore = new ArrayList<>();
        if (text != null) {
            lore.add("");
            for (String line : wrap(text, WIDTH)) {
                lore.add(ChatColor.WHITE + line);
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
        return ChatColor.GRAY + "• " + ChatColor.WHITE + action;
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

    private static String onOff(boolean on) {
        return on ? ChatColor.GREEN + "TIL" : ChatColor.RED + "FRA";
    }

    private static String num(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) + ".0" : String.valueOf(v);
    }

    private static String prefix() {
        return ChatColor.DARK_GRAY + "[" + ChatColor.RED + "AC" + ChatColor.DARK_GRAY + "] " + ChatColor.GRAY;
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
