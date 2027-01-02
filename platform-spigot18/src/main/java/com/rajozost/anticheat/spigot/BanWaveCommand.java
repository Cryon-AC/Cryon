package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.punish.BanWave;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import java.util.List;
import java.util.Locale;

/** {@code /ac banwave}: the ban wave queue. */
final class BanWaveCommand {

    /** {@code {check}} of a ban queued by hand. */
    static final String MANUAL = "Manual";

    private final Plugin plugin;
    private final CheckService checks;

    BanWaveCommand(Plugin plugin, CheckService checks) {
        this.plugin = plugin;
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
        String p = ChatTheme.PREFIX + ChatColor.WHITE;
        switch (sub) {
            case "run": {
                if (checks.watch().on()) {
                    sender.sendMessage(p + "Watch-only is on: Cryon bans nobody. The queue waits until /cryon watch off.");
                    return;
                }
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
                    sender.sendMessage(p + "/cryon banwave cancel <player>");
                    return;
                }
                BanWave.Entry e = wave.remove(args[2]);
                if (e == null) {
                    sender.sendMessage(ChatColor.RED + args[2] + " is not in the ban wave queue.");
                } else {
                    checks.saveBanWave();
                    plugin.getLogger().info(sender.getName() + " removed " + e.name + " from the ban wave");
                    sender.sendMessage(p + ChatColor.AQUA + e.name + ChatColor.WHITE + " was removed from the ban wave"
                            + " (" + e.summary + ").");
                }
                return;
            }
            case "add": {
                if (args.length < 3) {
                    sender.sendMessage(p + "/cryon banwave add <player> [reason]");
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
                BanWave.Entry e = new BanWave.Entry(target.getUniqueId(), target.getName(), MANUAL, 0,
                        reason, reason, "manually by " + sender.getName(), 0, 0L, sender.getName(), "");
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
                        + "off") + ChatColor.WHITE + (sub.equals("on") ? ": auto-bans are queued." : ": auto-bans"
                        + " run at once (the queue still runs at the next wave)."));
                return;
            default:
                break;
        }
        List<BanWave.Entry> queued = wave.entries();
        long now = System.currentTimeMillis();
        sender.sendMessage(p + "Ban wave " + (checks.banWaveEnabled() ? ChatColor.GREEN + "on" : ChatColor.RED
                + "off") + ChatColor.WHITE + ", auto-ban " + (checks.settings().autoBan() ? ChatColor.GREEN + "on"
                : ChatColor.RED + "off") + ChatColor.WHITE + ". Next wave in " + ChatColor.AQUA
                + BanWave.duration(wave.nextWave() - now) + ChatColor.WHITE + ", " + queued.size() + " queued.");
        int shown = 0;
        for (BanWave.Entry e : queued) {
            if (shown++ >= 20) {
                sender.sendMessage(ChatColor.GRAY + "  ... and " + (queued.size() - 20) + " more");
                break;
            }
            sender.sendMessage(ChatColor.WHITE + "  " + ChatColor.AQUA + e.name + ChatColor.WHITE + " (" + e.summary
                    + ")" + ChatColor.GRAY + (e.queuedAt > 0L ? " queued " + BanWave.duration(now - e.queuedAt)
                    + " ago" : " added by hand") + ", by " + e.by);
        }
        sender.sendMessage(ChatColor.GRAY + "/cryon banwave run|cancel <player>|add <player> [reason]|clear|on|off");
    }
}
