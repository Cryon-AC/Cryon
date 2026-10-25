package com.rajozost.anticheat.spigot.menu;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.spigot.CheckService;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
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
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@code /ac menu}: chest GUI over {@link CheckService} (design §5.J). Main page lists check families, a family page
 * has enabled/alerts toggles and sensitivity presets per sub-check, the global page holds auto-ban (stored, not
 * active yet), the ban command template and the alert cooldown, the anti-ESP page one toggle per shield option. Runs on the main thread only and never touches check
 * state: every change goes through {@link CheckService}, which saves {@code config.yml} and swaps the config.
 */
public final class CheckMenu implements Listener {

    public static final String PERMISSION = "anticheat.admin";

    private static final long[] COOLDOWNS_MS = {0L, 250L, 500L, 1000L, 2000L, 5000L};
    private static final int BAN_COMMAND_MAX_LENGTH = 200;

    private final Plugin plugin;
    private final CheckService checks;
    /** Families in {@link CheckType} order, each with its sub-checks. */
    private final Map<String, List<CheckType>> families = new LinkedHashMap<>();
    /** Players whose next chat message is the new ban command. Written from the async chat thread. */
    private final Set<UUID> awaitingBanCommand = ConcurrentHashMap.newKeySet();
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
    }

    public void open(Player player) {
        show(player, new Page(Kind.MAIN, null));
    }

    // ---- pages ----------------------------------------------------------------------------------------------------

    private enum Kind { MAIN, FAMILY, GLOBAL, SHIELD }

    private static final class Page implements InventoryHolder {
        final Kind kind;
        final String family;
        Inventory inventory;

        Page(Kind kind, String family) {
            this.kind = kind;
            this.family = family;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private void show(Player player, Page page) {
        int size = page.kind == Kind.FAMILY ? 36 : 27;
        String title = page.kind == Kind.MAIN ? "AntiCheat"
                : page.kind == Kind.GLOBAL ? "AntiCheat: Global"
                : page.kind == Kind.SHIELD ? "AntiCheat: Anti-ESP" : "AntiCheat: " + page.family;
        page.inventory = Bukkit.createInventory(page, size, title);
        render(page);
        player.openInventory(page.inventory);
    }

    private void render(Page page) {
        page.inventory.clear();
        switch (page.kind) {
            case MAIN:
                renderMain(page.inventory);
                break;
            case FAMILY:
                renderFamily(page.inventory, page.family);
                break;
            case SHIELD:
                renderShield(page.inventory);
                break;
            default:
                renderGlobal(page.inventory);
                break;
        }
    }

    // Main: families in row 2, global settings and close in row 3.
    private static final int MAIN_FIRST_FAMILY = 10;
    private static final int MAIN_GLOBAL = 22;
    private static final int MAIN_SHIELD = 24;
    private static final int CLOSE_27 = 26;

    private void renderMain(Inventory inv) {
        CheckConfig cfg = checks.config();
        int slot = MAIN_FIRST_FAMILY;
        for (Map.Entry<String, List<CheckType>> e : families.entrySet()) {
            int on = 0;
            List<String> lore = new ArrayList<>();
            for (CheckType type : e.getValue()) {
                boolean enabled = cfg.get(type).enabled;
                on += enabled ? 1 : 0;
                lore.add((enabled ? ChatColor.GREEN + "ON  " : ChatColor.RED + "OFF ") + ChatColor.WHITE + type.id()
                        + ChatColor.GRAY + "  " + counts(type));
            }
            int total = e.getValue().size();
            ChatColor color = on == total ? ChatColor.GREEN : on == 0 ? ChatColor.RED : ChatColor.YELLOW;
            lore.add("");
            lore.add(ChatColor.YELLOW + "Left-click: " + ChatColor.GRAY + "open checks");
            lore.add(ChatColor.YELLOW + "Right-click: " + ChatColor.GRAY + "turn whole family " + (on > 0 ? "off" : "on"));
            inv.setItem(slot++, item(familyIcon(e.getKey()), 0, color + e.getKey() + ChatColor.GRAY + " (" + on + "/"
                    + total + " on)", lore));
        }
        inv.setItem(MAIN_GLOBAL, item(Material.REDSTONE_COMPARATOR, 0, ChatColor.AQUA + "Global settings",
                Arrays.asList(ChatColor.GRAY + "Auto-ban: " + onOff(checks.autoBan()) + ChatColor.DARK_GRAY
                                + " (not active yet)",
                        ChatColor.GRAY + "Alert cooldown: " + ChatColor.WHITE + checks.alertCooldownMillis() + " ms",
                        "", ChatColor.YELLOW + "Click: " + ChatColor.GRAY + "open")));
        List<String> shieldLore = new ArrayList<>();
        shieldLore.add(ChatColor.GRAY + "Hide other players' health, effects,");
        shieldLore.add(ChatColor.GRAY + "gear details and names from cheats.");
        shieldLore.add("");
        for (ShieldOption option : ShieldOption.values()) {
            shieldLore.add((checks.shield().get(option) ? ChatColor.GREEN + "ON  " : ChatColor.RED + "OFF ")
                    + ChatColor.WHITE + option.key());
        }
        shieldLore.add("");
        shieldLore.add(ChatColor.YELLOW + "Click: " + ChatColor.GRAY + "open");
        inv.setItem(MAIN_SHIELD, item(Material.EYE_OF_ENDER, 0, ChatColor.AQUA + "Anti-ESP", shieldLore));
        inv.setItem(CLOSE_27, close());
    }

    // Family: one column per sub-check (info, enabled, alerts), navigation in the last row.
    private static final int FAMILY_BACK = 27;
    private static final int FAMILY_CLOSE = 35;

    private void renderFamily(Inventory inv, String family) {
        List<CheckType> types = families.get(family);
        CheckConfig cfg = checks.config();
        int offset = firstColumn(types.size());
        for (int i = 0; i < types.size() && i < 9; i++) {
            CheckType type = types.get(i);
            CheckSettings s = cfg.get(type);
            Preset preset = Preset.of(type, s);
            Preset next = Preset.next(type, s);
            List<String> lore = new ArrayList<>();
            lore.add(ChatColor.GRAY + type.description());
            lore.add("");
            lore.add(ChatColor.GRAY + "Sensitivity: " + ChatColor.WHITE + (preset == null ? "Custom" : preset.label));
            lore.add(ChatColor.GRAY + "Threshold: " + ChatColor.WHITE + num(s.threshold) + ChatColor.GRAY
                    + "  Decay: " + ChatColor.WHITE + num(s.decay) + ChatColor.GRAY + "  Margin: "
                    + ChatColor.WHITE + num(s.margin));
            lore.add(ChatColor.GRAY + "Since start: " + counts(type));
            lore.add("");
            lore.add(ChatColor.YELLOW + "Shift-click: " + ChatColor.GRAY + "sensitivity " + next.label + " ("
                    + num(next.threshold) + " / " + num(next.decay(type)) + ")");
            inv.setItem(offset + i, item(familyIcon(family), 0, (s.enabled ? ChatColor.GREEN : ChatColor.RED)
                    + type.id(), lore));
            inv.setItem(9 + offset + i, toggle("Enabled", s.enabled, type.id()));
            inv.setItem(18 + offset + i, toggle("Alerts", s.alerts, type.id()));
        }
        inv.setItem(FAMILY_BACK, back());
        inv.setItem(FAMILY_CLOSE, close());
    }

    // Global: hit cancelling, auto-ban, ban command, alert cooldown in row 2; navigation in row 3.
    private static final int GLOBAL_CANCEL_HITS = 10;
    private static final int GLOBAL_AUTOBAN = 12;
    private static final int GLOBAL_BAN_COMMAND = 14;
    private static final int GLOBAL_COOLDOWN = 16;
    private static final int GLOBAL_BACK = 18;

    private void renderGlobal(Inventory inv) {
        boolean cancelHits = checks.cancelImpossibleHits();
        inv.setItem(GLOBAL_CANCEL_HITS, item(Material.INK_SACK, cancelHits ? 10 : 8, ChatColor.WHITE
                + "Annull\u00e9r umulige slag: " + onOff(cancelHits), Arrays.asList(
                ChatColor.GRAY + "Drops a hit when even the nearest", ChatColor.GRAY + "point of the target was out of",
                ChatColor.GRAY + "reach (needs ReachB enabled).", "",
                ChatColor.YELLOW + "Click: " + ChatColor.GRAY + "turn " + (cancelHits ? "off" : "on"))));
        boolean autoBan = checks.autoBan();
        inv.setItem(GLOBAL_AUTOBAN, item(Material.INK_SACK, autoBan ? 10 : 8, ChatColor.WHITE + "Auto-ban: "
                + onOff(autoBan), Arrays.asList(ChatColor.RED + "Not active yet: nothing is punished,",
                ChatColor.RED + "even when this is on.", "",
                ChatColor.YELLOW + "Click: " + ChatColor.GRAY + "turn " + (autoBan ? "off" : "on"))));

        List<String> lore = new ArrayList<>();
        lore.add(ChatColor.GRAY + "Run from the console on auto-ban.");
        for (String line : wrap(checks.banCommand(), 36)) {
            lore.add(ChatColor.WHITE + line);
        }
        lore.add(ChatColor.DARK_GRAY + "{player} = name, {check} = check IDs");
        lore.add("");
        lore.add(ChatColor.YELLOW + "Click: " + ChatColor.GRAY + "type a new command in chat");
        lore.add(ChatColor.YELLOW + "Right-click: " + ChatColor.GRAY + "reset to default");
        inv.setItem(GLOBAL_BAN_COMMAND, item(Material.BOOK_AND_QUILL, 0, ChatColor.WHITE + "Ban command", lore));

        long cooldown = checks.alertCooldownMillis();
        inv.setItem(GLOBAL_COOLDOWN, item(Material.WATCH, 0, ChatColor.WHITE + "Alert cooldown: " + cooldown + " ms",
                Arrays.asList(ChatColor.GRAY + "Minimum time between two chat alerts",
                        ChatColor.GRAY + "for the same player and check.",
                        ChatColor.GRAY + "Every failed attack is still logged.", "",
                        ChatColor.YELLOW + "Click: " + ChatColor.GRAY + nextCooldown(cooldown) + " ms")));
        inv.setItem(GLOBAL_BACK, back());
        inv.setItem(CLOSE_27, close());
    }

    // Anti-ESP: one toggle per option in row 2; navigation in row 3.
    private static final int SHIELD_FIRST = 9 + 1;
    private static final int SHIELD_BACK = 18;

    private void renderShield(Inventory inv) {
        ShieldOption[] options = ShieldOption.values();
        for (int i = 0; i < options.length && i < 7; i++) {
            ShieldOption option = options[i];
            boolean on = checks.shield().get(option);
            List<String> lore = new ArrayList<>();
            lore.add(ChatColor.GRAY + option.description() + ".");
            lore.add(ChatColor.DARK_GRAY + "anti-esp." + option.key() + " (default "
                    + (option.defaultValue() ? "on" : "off") + ")");
            if (option == ShieldOption.NAMES) {
                lore.add(ChatColor.RED + "Applies to players who join afterwards.");
                lore.add(ChatColor.RED + "Legit players see pseudonyms too.");
            } else if (option == ShieldOption.SHOW_REAL_NAME_IN_TAB) {
                lore.add(ChatColor.RED + "Makes the name spoof bypassable.");
            }
            lore.add("");
            lore.add(ChatColor.YELLOW + "Click: " + ChatColor.GRAY + "turn " + (on ? "off" : "on"));
            inv.setItem(SHIELD_FIRST + i, item(Material.INK_SACK, on ? 10 : 8, ChatColor.WHITE + option.key() + ": "
                    + onOff(on), lore));
        }
        inv.setItem(SHIELD_BACK, back());
        inv.setItem(CLOSE_27, close());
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
        switch (page.kind) {
            case MAIN:
                clickMain(player, slot, event.getClick());
                break;
            case FAMILY:
                clickFamily(player, page, slot, event.getClick());
                break;
            case SHIELD:
                clickShield(player, slot);
                break;
            default:
                clickGlobal(player, slot, event.getClick());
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

    private void clickMain(Player player, int slot, ClickType click) {
        if (slot == CLOSE_27) {
            later(player::closeInventory);
            return;
        }
        if (slot == MAIN_GLOBAL) {
            later(() -> show(player, new Page(Kind.GLOBAL, null)));
            return;
        }
        if (slot == MAIN_SHIELD) {
            later(() -> show(player, new Page(Kind.SHIELD, null)));
            return;
        }
        int index = slot - MAIN_FIRST_FAMILY;
        if (index < 0 || index >= families.size()) {
            return;
        }
        String family = new ArrayList<>(families.keySet()).get(index);
        if (click.isRightClick()) {
            List<CheckType> types = families.get(family);
            boolean anyOn = false;
            for (CheckType type : types) {
                anyOn |= checks.config().get(type).enabled;
            }
            for (CheckType type : types) {
                if (checks.config().get(type).enabled == anyOn) {
                    checks.setEnabled(type, !anyOn, player.getName());
                }
            }
            player.sendMessage(prefix() + family + " is now " + onOff(!anyOn));
        } else {
            later(() -> show(player, new Page(Kind.FAMILY, family)));
        }
    }

    private void clickFamily(Player player, Page page, int slot, ClickType click) {
        if (slot == FAMILY_BACK) {
            later(() -> open(player));
            return;
        }
        if (slot == FAMILY_CLOSE) {
            later(player::closeInventory);
            return;
        }
        List<CheckType> types = families.get(page.family);
        int column = slot % 9 - firstColumn(types.size());
        if (column < 0 || column >= types.size()) {
            return;
        }
        CheckType type = types.get(column);
        CheckSettings s = checks.config().get(type);
        switch (slot / 9) {
            case 0:
                if (click.isShiftClick()) {
                    Preset next = Preset.next(type, s);
                    checks.update(type, next.apply(type, s), player.getName());
                    player.sendMessage(prefix() + type.id() + " sensitivity " + ChatColor.WHITE + next.label
                            + ChatColor.GRAY + " (threshold " + num(next.threshold) + ", decay " + num(next.decay(type)) + ")");
                }
                break;
            case 1:
                checks.setEnabled(type, !s.enabled, player.getName());
                player.sendMessage(prefix() + type.id() + " is now " + onOff(!s.enabled));
                break;
            case 2:
                checks.setAlerts(type, !s.alerts, player.getName());
                player.sendMessage(prefix() + type.id() + " alerts " + onOff(!s.alerts));
                break;
            default:
                break;
        }
    }

    private void clickShield(Player player, int slot) {
        if (slot == SHIELD_BACK) {
            later(() -> open(player));
            return;
        }
        if (slot == CLOSE_27) {
            later(player::closeInventory);
            return;
        }
        int index = slot - SHIELD_FIRST;
        ShieldOption[] options = ShieldOption.values();
        if (index < 0 || index >= options.length || index >= 7) {
            return;
        }
        ShieldOption option = options[index];
        boolean value = !checks.shield().get(option);
        checks.setShield(option, value, player.getName());
        player.sendMessage(prefix() + "Anti-ESP " + option.key() + " " + onOff(value)
                + (option == ShieldOption.NAMES ? ChatColor.GRAY + " (for players who join from now on)" : ""));
    }

    private void clickGlobal(Player player, int slot, ClickType click) {
        switch (slot) {
            case GLOBAL_CANCEL_HITS:
                boolean cancel = !checks.cancelImpossibleHits();
                checks.setCancelImpossibleHits(cancel, player.getName());
                player.sendMessage(prefix() + "Cancel impossible hits " + onOff(cancel));
                break;
            case GLOBAL_AUTOBAN:
                boolean value = !checks.autoBan();
                checks.setAutoBan(value, player.getName());
                player.sendMessage(prefix() + "Auto-ban " + onOff(value) + ChatColor.GRAY
                        + " (not active yet: nothing is punished)");
                break;
            case GLOBAL_BAN_COMMAND:
                if (click.isRightClick()) {
                    checks.setBanCommand(CheckService.DEFAULT_BAN_COMMAND, player.getName());
                    player.sendMessage(prefix() + "Ban command reset to: " + ChatColor.WHITE
                            + CheckService.DEFAULT_BAN_COMMAND);
                    break;
                }
                awaitingBanCommand.add(player.getUniqueId());
                later(player::closeInventory);
                player.sendMessage(prefix() + "Type the new ban command in chat (without /), or "
                        + ChatColor.WHITE + "cancel" + ChatColor.GRAY + ".");
                player.sendMessage(prefix() + "{player} = player name, {check} = check IDs. Current: "
                        + ChatColor.WHITE + checks.banCommand());
                break;
            case GLOBAL_COOLDOWN:
                long next = nextCooldown(checks.alertCooldownMillis());
                checks.setAlertCooldownMillis(next, player.getName());
                player.sendMessage(prefix() + "Alert cooldown " + ChatColor.WHITE + next + " ms");
                break;
            case GLOBAL_BACK:
                later(() -> open(player));
                break;
            case CLOSE_27:
                later(player::closeInventory);
                break;
            default:
                break;
        }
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
                player.sendMessage(prefix() + "Ban command unchanged.");
            } else if (command.isEmpty() || command.length() > BAN_COMMAND_MAX_LENGTH) {
                player.sendMessage(ChatColor.RED + "The command must be 1 to " + BAN_COMMAND_MAX_LENGTH
                        + " characters. Unchanged.");
            } else {
                checks.setBanCommand(command, player.getName());
                player.sendMessage(prefix() + "Ban command set to: " + ChatColor.WHITE + command);
            }
            show(player, new Page(Kind.GLOBAL, null));
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        awaitingBanCommand.remove(event.getPlayer().getUniqueId());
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

    private static int firstColumn(int checks) {
        return Math.max(0, (9 - checks) / 2);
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
        switch (family) {
            case "Reach":
                return Material.DIAMOND_SWORD;
            case "Hitbox":
                return Material.ARROW;
            case "KillAura":
                return Material.BLAZE_ROD;
            case "Wall":
                return Material.BRICK;
            case "Backtrack":
                return Material.COMPASS;
            case "FakeLag":
                return Material.FEATHER;
            case "Blink":
                return Material.ENDER_PEARL;
            case "Timer":
                return Material.WATCH;
            case "InventoryWalk":
                return Material.CHEST;
            case "Velocity":
                return Material.SLIME_BALL;
            case "KeepSprint":
                return Material.SUGAR;
            case "NoSlow":
                return Material.COOKED_BEEF;
            case "KnockbackDelay":
                return Material.STICK;
            case "KnockbackDisplace":
                return Material.FISHING_ROD;
            case "AutoClicker":
                return Material.GOLD_SWORD;
            case "FastBreak":
                return Material.DIAMOND_PICKAXE;
            default:
                return Material.PAPER;
        }
    }

    private static ItemStack toggle(String what, boolean on, String id) {
        return item(Material.INK_SACK, on ? 10 : 8, ChatColor.WHITE + what + ": " + onOff(on),
                Arrays.asList(ChatColor.DARK_GRAY + id, ChatColor.YELLOW + "Click: " + ChatColor.GRAY + "turn "
                        + (on ? "off" : "on")));
    }

    private static ItemStack back() {
        return item(Material.ARROW, 0, ChatColor.YELLOW + "Back", Collections.<String>emptyList());
    }

    private static ItemStack close() {
        return item(Material.BARRIER, 0, ChatColor.RED + "Close", Collections.<String>emptyList());
    }

    private static ItemStack item(Material material, int data, String name, List<String> lore) {
        ItemStack stack = new ItemStack(material, 1, (short) data);
        ItemMeta meta = stack.getItemMeta();
        meta.setDisplayName(name);
        meta.setLore(lore);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        stack.setItemMeta(meta);
        return stack;
    }

    private static String onOff(boolean on) {
        return on ? ChatColor.GREEN + "ON" : ChatColor.RED + "OFF";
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
