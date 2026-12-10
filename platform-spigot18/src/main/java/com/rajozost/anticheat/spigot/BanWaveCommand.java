package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.punish.BanWave;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import java.util.List;
import java.util.Locale;

/** {@code /ac banwave} and {@code /ac discord}: the ban wave queue and the Discord webhook. */
final class BanWaveCommand {

    private final Plugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;

    BanWaveCommand(Plugin plugin, SessionRegistry sessions, CheckService checks) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
    }


    /**
     * {@code /ac banwave}: the queue and the next wave; {@code run} bans every queued player now, {@code cancel
     * <player>} takes one out, {@code add <player> [reason]} queues a player by hand, {@code clear} empties the queue,
     * {@code on}/{@code off} sets whether auto-bans are queued.
     */
    void banWave(CommandSender sender, String[] args) {
        BanWave wave = checks.banWave();
        String sub = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "";
        String p = ChatColor.DARK_GRAY + "[" + ChatColor.RED + "AC" + ChatColor.DARK_GRAY + "] " + ChatColor.GRAY;
        switch (sub) {
            case "run": {
                List<BanWave.Entry> due = wave.runNow();
                if (due.isEmpty()) {
                    sender.sendMessage(p + "The ban wave queue is empty.");
                } else {
                    sender.sendMessage(p + "Running the ban wave now: " + due.size() + " player(s).");
                    checks.runBanWave(due, sender.getName());
                }
                return;
            }
            case "cancel":
            case "remove": {
                if (args.length < 3) {
                    sender.sendMessage(p + "/ac banwave cancel <player>");
                    return;
                }
                BanWave.Entry e = wave.remove(args[2]);
                if (e == null) {
                    sender.sendMessage(ChatColor.RED + args[2] + " is not in the ban wave queue.");
                } else {
                    checks.saveBanWave();
                    plugin.getLogger().info(sender.getName() + " removed " + e.name + " from the ban wave");
                    sender.sendMessage(p + ChatColor.WHITE + e.name + ChatColor.GRAY + " was removed from the ban wave"
                            + " (" + e.summary + ").");
                }
                return;
            }
            case "add": {
                if (args.length < 3) {
                    sender.sendMessage(p + "/ac banwave add <player> [reason]");
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    sender.sendMessage(ChatColor.RED + args[2] + " is not online (only online players can be added to the"
                            + " ban wave).");
                    return;
                }
                String reason = args.length > 3 ? String.join(" ", java.util.Arrays.copyOfRange(args, 3,
                        args.length)) : "manual";
                // By hand: ripe at the next wave regardless of min-queue (queued "long ago").
                BanWave.Entry e = new BanWave.Entry(target.getUniqueId(), target.getName(), "Manual", 0,
                        reason, reason, "manually by " + sender.getName(), 0, 0L, sender.getName());
                if (!checks.queueBan(e)) {
                    sender.sendMessage(ChatColor.RED + "The queue is full.");
                }
                return;
            }
            case "clear": {
                int n = wave.clear().size();
                checks.saveBanWave();
                plugin.getLogger().info(sender.getName() + " cleared the ban wave (" + n + ")");
                sender.sendMessage(p + "The ban wave queue was emptied (" + n + " removed).");
                return;
            }
            case "on":
            case "off":
                checks.setBanWaveEnabled(sub.equals("on"), sender.getName());
                sender.sendMessage(p + "Ban wave " + (sub.equals("on") ? ChatColor.GREEN + "on" : ChatColor.RED
                        + "off") + ChatColor.GRAY + (sub.equals("on") ? ": auto-bans are queued." : ": auto-bans"
                        + " run at once (the queue still runs at the next wave)."));
                return;
            default:
                break;
        }
        List<BanWave.Entry> queued = wave.entries();
        long now = System.currentTimeMillis();
        sender.sendMessage(p + "Ban wave " + (checks.banWaveEnabled() ? ChatColor.GREEN + "on" : ChatColor.RED
                + "off") + ChatColor.GRAY + ", auto-ban " + (checks.autoBan() ? ChatColor.GREEN + "on"
                : ChatColor.RED + "off") + ChatColor.GRAY + ". Next wave in " + ChatColor.WHITE
                + BanWave.duration(wave.nextWave() - now) + ChatColor.GRAY + ", " + queued.size() + " queued.");
        int shown = 0;
        for (BanWave.Entry e : queued) {
            if (shown++ >= 20) {
                sender.sendMessage(ChatColor.DARK_GRAY + "  ... and " + (queued.size() - 20) + " more");
                break;
            }
            sender.sendMessage(ChatColor.GRAY + "  " + ChatColor.WHITE + e.name + ChatColor.GRAY + " (" + e.summary
                    + ")" + ChatColor.DARK_GRAY + " queued " + BanWave.duration(now - e.queuedAt) + ", by " + e.by);
        }
        sender.sendMessage(ChatColor.DARK_GRAY + "/ac banwave run|cancel <player>|add <player> [reason]|clear|on|off");
    }


    /** {@code /ac discord}: status; {@code test} posts a test message; {@code on}/{@code off}. */
    void discord(CommandSender sender, String[] args) {
        String sub = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "";
        String p = ChatColor.DARK_GRAY + "[" + ChatColor.RED + "AC" + ChatColor.DARK_GRAY + "] " + ChatColor.GRAY;
        if (sub.equals("on") || sub.equals("off")) {
            checks.setDiscordEnabled(sub.equals("on"), sender.getName());
        } else if (sub.equals("test")) {
            boolean ok = checks.discord().test("Test message from " + sender.getName() + " on "
                    + Bukkit.getServerName() + ".");
            sender.sendMessage(ok ? p + "Test message sent to Discord (arrives within a few seconds)."
                    : ChatColor.RED + "Discord is not active: set discord.enabled: true and discord.webhook-url in"
                    + " config.yml, and run /ac reload.");
            return;
        }
        DiscordWebhook.Settings s = checks.discord().settings();
        sender.sendMessage(p + "Discord " + (s.enabled ? ChatColor.GREEN + "on" : ChatColor.RED + "off")
                + ChatColor.GRAY + ", webhook " + (s.usable() ? (checks.discordActive() ? "ok" : ChatColor.RED
                + "rejected by Discord" + ChatColor.GRAY) : s.url.isEmpty() ? ChatColor.RED + "missing" + ChatColor.GRAY
                : ChatColor.RED + "invalid (must start with https://)" + ChatColor.GRAY) + ". Alerts "
                + (s.alerts ? (s.confirmedOnly ? "confirmed only" : "all") : "off") + ", bans "
                + (s.bans ? "on" : "off") + ".");
    }
}
