package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import com.rajozost.anticheat.core.history.PlayerHistory;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** {@code /cryon lookup <player> [page]}: the stored flags, also for offline players. */
final class LookupCommand {

    private final CheckService checks;
    private final SessionRegistry sessions;
    private final InfoCommand info;

    LookupCommand(CheckService checks, SessionRegistry sessions, InfoCommand info) {
        this.checks = checks;
        this.sessions = sessions;
        this.info = info;
    }

    void lookup(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.WHITE + "/cryon lookup <player> [page]");
            return;
        }
        if (!checks.history().enabled()) {
            sender.sendMessage(ChatColor.RED + "History is disabled (history.enabled in config.yml).");
            return;
        }
        int page = 1;
        if (args.length >= 3) {
            try {
                page = Integer.parseInt(args[2]);
            } catch (NumberFormatException e) {
                sender.sendMessage(ChatColor.RED + "The page must be a number.");
                return;
            }
        }
        String query = args[1];
        // An online player's current name finds the history even if it was stored under an older name.
        Player online = Bukkit.getPlayerExact(query);
        int wanted = page;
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
            show(to, h, wanted);
        };
        if (online != null) {
            checks.history().find(online.getUniqueId(), done);
        } else {
            checks.history().find(query, done);
        }
    }

    private void show(CommandSender to, PlayerHistory h, int page) {
        boolean online = Bukkit.getPlayer(h.player) != null;
        List<String> live = new ArrayList<>(2);
        if (online) {
            live.add(info.ratingLine(h.player));
            Session session = sessions.get(h.player);
            if (session != null) {
                live.add(InfoCommand.linkLine(session.context().latency()));
            }
        }
        // Without a connection PacketEvents knows (the console), the hover texts are written out.
        User user = to instanceof Player ? PacketEvents.getAPI().getPlayerManager().getUser(to) : null;
        for (HistoryText.Line line : HistoryText.page(h, checks.history().texts(), page, online, live)) {
            if (user == null) {
                to.sendMessage(line.plain.split("\n"));
            } else {
                user.sendMessage(line.component);
            }
        }
    }
}
