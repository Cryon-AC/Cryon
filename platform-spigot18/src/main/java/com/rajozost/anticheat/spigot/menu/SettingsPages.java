package com.rajozost.anticheat.spigot.menu;

import static com.rajozost.anticheat.spigot.menu.MenuItems.bullet;
import static com.rajozost.anticheat.spigot.menu.MenuItems.button;
import static com.rajozost.anticheat.spigot.menu.MenuItems.columns;
import static com.rajozost.anticheat.spigot.menu.MenuItems.glow;
import static com.rajozost.anticheat.spigot.menu.MenuItems.num;
import static com.rajozost.anticheat.spigot.menu.MenuItems.onOff;
import static com.rajozost.anticheat.spigot.menu.MenuItems.prefix;
import static com.rajozost.anticheat.spigot.menu.MenuItems.stat;
import static com.rajozost.anticheat.spigot.menu.MenuItems.wrap;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.punish.BanRules;
import com.rajozost.anticheat.spigot.CheckService;
import com.rajozost.anticheat.spigot.ServerSettings;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The settings: a hub of groups, and each group with its switches. */
final class SettingsPages {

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
    /** Settings hub: one icon per section and the strictness page for all checks, spaced over the middle row. */
    private static final int HUB_STRICTNESS = 26;
    private static final long[] COOLDOWNS_MS = {0L, 250L, 500L, 1000L, 2000L, 5000L};
    private static final long[] CANCEL_HITS_MS = {500L, 1000L, 2000L, 3000L, 5000L, 10000L};
    private static final long[] BAN_MINUTES = {0L, 5L, 15L, 30L, 60L, 1440L};

    /** A group on the settings page, with its settings (SETTINGS_* ids) in the order they are shown. */
    enum Section {
        COMBAT("Combat", Material.IRON_SWORD, 18, "What happens to hits: the server's own hit check, cancelling"
                + " hits from cheaters, the CPS limit and the knockback probe.", SETTINGS_VALIDATE_HITS,
                SETTINGS_CANCEL_HITS, SETTINGS_CANCEL_LAGGED_HITS, SETTINGS_MITIGATE_HITS, SETTINGS_CANCEL_HITS_MS,
                SETTINGS_CPS_CAP, SETTINGS_VELOCITY_PROBE),
        SETBACKS("Setbacks", Material.FEATHER, 20, "Pulling cheaters back: setbacks for movement cheats, Blink and"
                + " Timer.", SETTINGS_SETBACK, SETTINGS_SETBACK_FIRST, SETTINGS_BLINK_SETBACK, SETTINGS_TIMER_DROP),
        ALERTS("Alerts", Material.PAPER, 22, "Who hears about a flag and when: chat cooldown and"
                + " replays. Every flag is always written to violations.log.", SETTINGS_COOLDOWN,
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

    private final CheckMenu menu;
    private final CheckService checks;

    SettingsPages(CheckMenu menu, CheckService checks) {
        this.menu = menu;
        this.checks = checks;
    }

    void renderSettingsHub(Inventory inv) {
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
            strict += Preset.of(type, checks.rules().config().get(type)) == Preset.STRICT ? 1 : 0;
        }
        inv.setItem(HUB_STRICTNESS, button(Material.DIAMOND, 0, "Strictness", "Strictness for all checks at once,"
                + " all checks or alerts on/off, " + ClaudeConfig.NAME + " and reset to default. Single checks are"
                + " set under Detections.", "Click to open",
                stat("Strict", strict + "/" + CheckType.values().length + " checks")));
    }

    void clickSettingsHub(Player player, int slot) {
        if (slot == HUB_STRICTNESS) {
            menu.later(() -> menu.show(player, new Page(Page.Kind.BULK, null)));
            return;
        }
        for (Section section : Section.values()) {
            if (section.hubSlot == slot) {
                Page page = new Page(Page.Kind.SECTION, null);
                page.section = section;
                menu.later(() -> menu.show(player, page));
                return;
            }
        }
    }

    void renderSection(Inventory inv, Section section) {
        inv.setItem(inv.getSize() - 1, button(section.icon, 0, section.name, section.text, null));
        Map<Integer, ItemStack> all = new HashMap<>();
        renderSettings(all);
        for (int i = 0; i < section.settings.length; i++) {
            inv.setItem(section.slots[i], all.get(section.settings[i]));
        }
    }

    /** Every setting's item by its SETTINGS_* id; a section page places its own. */
    private void renderSettings(Map<Integer, ItemStack> out) {
        boolean mitigateHits = checks.settings().cancelHits();
        out.put(SETTINGS_MITIGATE_HITS, glow(button(Material.INK_SACK, mitigateHits ? 10 : 1,
                "Cancel hits on cheating", "When a combat check (Reach, KillAura, Velocity ...) confirms cheating, the"
                        + " player's hits are dropped for " + checks.settings().cancelHitsMillis() + " ms."
                        + " Can be turned off per check.",
                "Click to turn " + (mitigateHits ? "off" : "on"), stat("Status", onOff(mitigateHits))),
                mitigateHits));
        boolean setback = checks.settings().setback();
        out.put(SETTINGS_SETBACK, glow(button(Material.INK_SACK, setback ? 10 : 1, "Setback on cheating",
                "When PredictionA, Speed, Fly, NoSlow, TimerA, InventoryWalk or Blink confirms cheating, the"
                        + " player is set back (PredictionA: where 1.8.9 would have moved them; otherwise the last"
                        + " position on the ground without failures). Can be turned off per check.",
                "Click to turn " + (setback ? "off" : "on"), stat("Status", onOff(setback))), setback));
        boolean first = checks.settings().setbackFirstFail();
        out.put(SETTINGS_SETBACK_FIRST, glow(button(Material.FEATHER, 0, "Setback on first failure",
                "PredictionA sets back on every failure, not only once confirmed: the player ends up where"
                        + " 1.8.9 would have moved them and keeps their velocity (fall, knockback). Requires"
                        + " Setback on cheating and PredictionA's setback.",
                "Click to turn " + (first ? "off" : "on"), stat("Status", onOff(first))), first));
        boolean blinkBack = checks.settings().blinkSetback();
        out.put(SETTINGS_BLINK_SETBACK, glow(button(Material.ENDER_PEARL, 0, "Teleport back on Blink",
                "Every time BlinkB-F flags, the player is set back to where the blink started,"
                        + " so the blink does not move them. Frozen and lagging clients are not flagged.",
                "Click to turn " + (blinkBack ? "off" : "on"), stat("Status", onOff(blinkBack))), blinkBack));
        long hitsMs = checks.settings().cancelHitsMillis();
        out.put(SETTINGS_CANCEL_HITS_MS, button(Material.WATCH, 0, "Hit cancelling", "How long hits"
                        + " are dropped after a confirmed combat check.",
                "Click: " + nextCancelHits(hitsMs) + " ms", stat("Now", hitsMs + " ms")));
        boolean cancelHits = checks.settings().cancelImpossibleHits();
        out.put(SETTINGS_CANCEL_HITS, glow(button(Material.INK_SACK, cancelHits ? 10 : 1, "Cancel impossible hits",
                "Drops a hit when even the closest point on the target was out of reach (requires ReachB), or when"
                        + " the client held it back during a blink (requires BlinkB).",
                "Click to turn " + (cancelHits ? "off" : "on"), stat("Status", onOff(cancelHits))), cancelHits));
        boolean validate = checks.settings().validateHits();
        out.put(SETTINGS_VALIDATE_HITS, glow(button(Material.IRON_SWORD, 0, "Server decides hits",
                "Hits through full blocks (WallA/WallC) are cancelled. Recomputing reach and aim for every hit on the"
                        + " server is not active yet: it requires more testing.",
                "Click to turn " + (validate ? "off" : "on"), stat("Status", onOff(validate))), validate));
        boolean laggedHits = checks.settings().cancelLaggedHits();
        out.put(SETTINGS_CANCEL_LAGGED_HITS, glow(button(Material.INK_SACK, laggedHits ? 10 : 1,
                "Cancel lag hits", "Drops a hit from a player with confirmed Backtrack or FakeLag while"
                        + " the client is holding packets back right now. Never hits a legit player with a lag spike.",
                "Click to turn " + (laggedHits ? "off" : "on"), stat("Status", onOff(laggedHits))), laggedHits));
        boolean timerDrop = checks.settings().timerDrop();
        out.put(SETTINGS_TIMER_DROP, glow(button(Material.WATCH, 0, "Timer: drop extra packets",
                "Movement packets beyond 20 per second (TimerA) are thrown away before the server sees them,"
                        + " so timer gives"
                        + " no extra speed, faster eating or bow. Lag spikes are never hit.",
                "Click to turn " + (timerDrop ? "off" : "on"), stat("Status", onOff(timerDrop))), timerDrop));
        boolean probe = checks.settings().velocityProbe();
        out.put(SETTINGS_VELOCITY_PROBE, glow(button(Material.SLIME_BALL, 0, "Velocity probe",
                "Every ~" + checks.settings().velocityProbeIntervalSeconds() + " seconds a player out of"
                        + " combat gets a small"
                        + " push upwards (about 0.2 block). PredictionA judges it as knockback, so AntiKB is"
                        + " caught without combat."
                        + " Players may feel a small hop.",
                "Click to turn " + (probe ? "off" : "on"), stat("Status", onOff(probe))), probe));
        boolean replay = checks.settings().replayEnabled();
        boolean testMode = checks.settings().testMode();
        out.put(SETTINGS_REPLAY, glow(button(Material.PAINTING, 0, "Auto-replay on flag",
                "When someone flags confirmed, the time before and after is saved as a trace in replays/. See them with"
                        + " /cryon replays. Test mode: every flag from every player (also unconfirmed) is saved in"
                        + " replays/test/ (/cryon test).",
                null, stat("Status", onOff(replay)), stat("Test mode", onOff(testMode)), "",
                bullet("Click: turn " + (replay ? "off" : "on")),
                bullet("Right-click: test mode " + (testMode ? "off" : "on"))), replay || testMode));
        boolean cpsCap = checks.settings().cpsCap();
        int cps = checks.settings().cpsCapLimit();
        out.put(SETTINGS_CPS_CAP, glow(button(Material.FEATHER, 0, "CPS limit", "Hits above " + cps
                        + " clicks per second do not count, and the player is told in chat. 1.8 clients only.",
                null, stat("Status", onOff(cpsCap)), stat("Limit", cps + " CPS"), "",
                bullet("Click: turn " + (cpsCap ? "off" : "on")),
                bullet("Right-click: +1 CPS"),
                bullet("Shift-click: -1 CPS")), cpsCap));
        boolean autoBan = checks.settings().autoBan();
        BanRules rules = checks.rules().banRules();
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
        long banMinutes = checks.settings().banMinutes();
        long[] steps = checks.settings().escalation();
        out.put(SETTINGS_BAN_MINUTES, button(Material.WATCH, 0, "Ban length", steps.length > 0
                        ? "Escalation is set in config.yml (punishment.escalation): " + escalationText(steps)
                        + ". This length is only used without escalation."
                        : "How long an auto-ban lasts. Afterwards the player can join again. Permanent uses"
                        + " the ban command. Escalation (1 h, 1 day ...) is set in config.yml or with ClaudeConfig.",
                "Click: " + banLength(nextBanMinutes(banMinutes)), stat("Now", banLength(banMinutes))));
        List<String> command = new ArrayList<>();
        command.add(ChatColor.GRAY + "Now:");
        for (String line : wrap(checks.settings().banCommand())) {
            command.add(ChatColor.WHITE + line);
        }
        command.add(ChatColor.GRAY + "{player} = name, {check} = the check,");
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
                        + " see which check caught them. The queue is kept across restarts. See /cryon banwave.", null,
                stat("Status", onOff(wave)), stat("Queued", String.valueOf(queued)),
                stat("Next wave", com.rajozost.anticheat.core.punish.BanWave.duration(
                        checks.banWave().nextWave() - System.currentTimeMillis())), "",
                bullet("Click: turn " + (wave ? "off" : "on")),
                bullet("Shift-click: run wave now (" + queued + ")")), wave));
        long cooldown = checks.settings().alertCooldownMillis();
        out.put(SETTINGS_COOLDOWN, button(Material.WATCH, 0, "Alert cooldown", "Shortest time between two"
                        + " chat alerts for the same player and check. Everything is still logged.",
                "Click: " + nextCooldown(cooldown) + " ms", stat("Now", cooldown + " ms")));
    }

    void clickSettings(Player player, int slot, ClickType click) {
        switch (slot) {
            case SETTINGS_CANCEL_HITS:
                boolean cancel = !checks.settings().cancelImpossibleHits();
                checks.settings().setCancelImpossibleHits(cancel, player.getName());
                player.sendMessage(prefix() + "Cancel impossible hits " + onOff(cancel));
                break;
            case SETTINGS_VALIDATE_HITS:
                boolean validate = !checks.settings().validateHits();
                checks.settings().setValidateHits(validate, player.getName());
                player.sendMessage(prefix() + "Server decides hits " + onOff(validate));
                break;
            case SETTINGS_TIMER_DROP:
                boolean drop = !checks.settings().timerDrop();
                checks.settings().setTimerDrop(drop, player.getName());
                player.sendMessage(prefix() + "Timer: drop extra packets " + onOff(drop));
                break;
            case SETTINGS_VELOCITY_PROBE:
                boolean probe = !checks.settings().velocityProbe();
                checks.settings().setVelocityProbe(probe, player.getName());
                player.sendMessage(prefix() + "Velocity probe " + onOff(probe));
                break;
            case SETTINGS_REPLAY:
                if (click.isRightClick()) {
                    boolean test = !checks.settings().testMode();
                    checks.settings().setTestMode(test, player.getName());
                    player.sendMessage(prefix() + "Test mode (replay of every flag) " + onOff(test));
                } else {
                    boolean rec = !checks.settings().replayEnabled();
                    checks.settings().setReplayEnabled(rec, player.getName());
                    player.sendMessage(prefix() + "Auto-replay on flag " + onOff(rec));
                }
                break;
            case SETTINGS_CANCEL_LAGGED_HITS:
                boolean lagged = !checks.settings().cancelLaggedHits();
                checks.settings().setCancelLaggedHits(lagged, player.getName());
                player.sendMessage(prefix() + "Cancel lag hits " + onOff(lagged));
                break;
            case SETTINGS_CPS_CAP:
                if (click.isShiftClick() || click.isRightClick()) {
                    int cps = checks.settings().cpsCapLimit() + (click.isShiftClick() ? -1 : 1);
                    checks.settings().setCpsCapLimit(cps, player.getName());
                    player.sendMessage(prefix() + "CPS limit " + ChatColor.AQUA + checks.settings().cpsCapLimit()
                            + " CPS");
                } else {
                    boolean cap = !checks.settings().cpsCap();
                    checks.settings().setCpsCap(cap, player.getName());
                    player.sendMessage(prefix() + "CPS limit " + onOff(cap));
                }
                break;
            case SETTINGS_BAN_MODE:
                BanRules.Mode mode = checks.rules().banRules().mode == BanRules.Mode.ADVANCED ? BanRules.Mode.SIMPLE
                        : BanRules.Mode.ADVANCED;
                checks.rules().setBanMode(mode, player.getName());
                player.sendMessage(prefix() + "Auto-ban mode " + ChatColor.AQUA
                        + (mode == BanRules.Mode.ADVANCED ? "advanced" : "simple"));
                break;
            case SETTINGS_COUNT_FLAGS:
                boolean count = !checks.rules().banRules().countFlags;
                checks.rules().setCountFlags(count, player.getName());
                player.sendMessage(prefix() + "Simple auto-ban counts all flags " + onOff(count));
                break;
            case SETTINGS_AUTOBAN:
                boolean value = !checks.settings().autoBan();
                checks.settings().setAutoBan(value, player.getName());
                player.sendMessage(prefix() + "Auto-ban " + onOff(value));
                break;
            case SETTINGS_MITIGATE_HITS:
                boolean hits = !checks.settings().cancelHits();
                checks.settings().setCancelHits(hits, player.getName());
                player.sendMessage(prefix() + "Cancel hits on cheating " + onOff(hits));
                break;
            case SETTINGS_SETBACK:
                boolean back = !checks.settings().setback();
                checks.settings().setSetback(back, player.getName());
                player.sendMessage(prefix() + "Setback on cheating " + onOff(back));
                break;
            case SETTINGS_SETBACK_FIRST:
                boolean first = !checks.settings().setbackFirstFail();
                checks.settings().setSetbackFirstFail(first, player.getName());
                player.sendMessage(prefix() + "Setback on first failure " + onOff(first));
                break;
            case SETTINGS_BLINK_SETBACK:
                boolean blinkBack = !checks.settings().blinkSetback();
                checks.settings().setBlinkSetback(blinkBack, player.getName());
                player.sendMessage(prefix() + "Teleport back on Blink " + onOff(blinkBack));
                break;
            case SETTINGS_CANCEL_HITS_MS:
                long ms = nextCancelHits(checks.settings().cancelHitsMillis());
                checks.settings().setCancelHitsMillis(ms, player.getName());
                player.sendMessage(prefix() + "Hit cancelling " + ChatColor.AQUA + ms + " ms");
                break;
            case SETTINGS_BAN_COMMAND:
                if (click.isRightClick()) {
                    checks.settings().setBanCommand(ServerSettings.DEFAULT_BAN_COMMAND, player.getName());
                    player.sendMessage(prefix() + "Ban command reset to: " + ChatColor.AQUA
                            + ServerSettings.DEFAULT_BAN_COMMAND);
                    break;
                }
                menu.askBanCommand(player);
                menu.later(player::closeInventory);
                player.sendMessage(prefix() + "Type the new ban command in chat (without /), or "
                        + ChatColor.AQUA + "cancel" + ChatColor.WHITE + ".");
                player.sendMessage(prefix() + "{player} = player name, {check} = the check. Now: "
                        + ChatColor.AQUA + checks.settings().banCommand());
                break;
            case SETTINGS_BAN_MINUTES:
                long minutes = nextBanMinutes(checks.settings().banMinutes());
                checks.settings().setBanMinutes(minutes, player.getName());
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
            case SETTINGS_COOLDOWN:
                long next = nextCooldown(checks.settings().alertCooldownMillis());
                checks.settings().setAlertCooldownMillis(next, player.getName());
                player.sendMessage(prefix() + "Alert cooldown " + ChatColor.AQUA + next + " ms");
                break;
            default:
                break;
        }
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

    private static long nextCooldown(long current) {
        for (long c : COOLDOWNS_MS) {
            if (c > current) {
                return c;
            }
        }
        return COOLDOWNS_MS[0];
    }
}
