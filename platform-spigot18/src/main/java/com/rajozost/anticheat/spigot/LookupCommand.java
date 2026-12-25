package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.history.PlayerHistory;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** {@code /ac lookup <player>}: the stored violation history. */
final class LookupCommand {

    private static final int DEFAULT_ENTRIES = 10;

    private final CheckService checks;
    private final SessionRegistry sessions;
    private final InfoCommand info;

    LookupCommand(CheckService checks, SessionRegistry sessions, InfoCommand info) {
        this.checks = checks;
        this.sessions = sessions;
        this.info = info;
    }

    /** {@code /ac lookup <player> [entries]}: the stored history, also for offline players. */
    void lookup(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.WHITE + "/cryon lookup <player> [number of latest, 1-" + PlayerHistory.RECENT + "]");
            return;
        }
        if (!checks.history().enabled()) {
            sender.sendMessage(ChatColor.RED + "History is disabled (history.enabled in config.yml).");
            return;
        }
        int entries = DEFAULT_ENTRIES;
        if (args.length >= 3) {
            try {
                entries = Math.max(1, Math.min(PlayerHistory.RECENT, Integer.parseInt(args[2])));
            } catch (NumberFormatException e) {
                sender.sendMessage(ChatColor.RED + "The count must be a number.");
                return;
            }
        }
        String query = args[1];
        // An online player's current name finds the history even if it was stored under an older name.
        Player online = Bukkit.getPlayerExact(query);
        int shown = entries;
        UUID self = sender instanceof Player ? ((Player) sender).getUniqueId() : null;
        Consumer<PlayerHistory> done = h -> {
            CommandSender to = self == null ? sender : Bukkit.getPlayer(self);
            if (to == null) {
                return;
            }
            if (h == null) {
                to.sendMessage(ChatColor.WHITE + "No detections saved for " + ChatColor.AQUA + query
                        + ChatColor.WHITE + ".");
                return;
            }
            Player onlineNow = Bukkit.getPlayer(h.player);
            List<String> lines = HistoryText.lookup(h, shown, onlineNow != null);
            if (onlineNow != null) {
                Session live = sessions.get(onlineNow.getUniqueId());
                lines.add(1, info.ratingLine(h.player));
                if (live != null) {
                    lines.add(2, InfoCommand.linkLine(live.context().latency()));
                }
            }
            for (String line : lines) {
                to.sendMessage(line);
            }
        };
        if (online != null) {
            checks.history().find(online.getUniqueId(), done);
        } else {
            checks.history().find(query, done);
        }
    }
}
