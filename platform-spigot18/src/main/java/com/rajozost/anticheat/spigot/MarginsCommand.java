package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.profile.MarginBoard;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** {@code /ac margins}: how close legit players come to each limit. */
final class MarginsCommand {

    private final MarginService margins;

    MarginsCommand(MarginService margins) {
        this.margins = margins;
    }

    /** {@code /ac margins [reset]}: the closest any legit player came to each limit, over all sessions. */
    void margins(CommandSender to, String[] args) {
        if (args.length >= 2 && args[1].equalsIgnoreCase("reset")) {
            if (!to.hasPermission(Permissions.ADMIN)) {
                to.sendMessage(ChatColor.RED + "Requires cryon.admin.");
                return;
            }
            margins.reset();
            to.sendMessage(ChatColor.WHITE + "Margins reset.");
            return;
        }
        to.sendMessage(ChatTheme.PREFIX + "Margins" + ChatColor.WHITE
                + ": highest value from a player who never failed the check (updated every 30 s)");
        SimpleDateFormat date = new SimpleDateFormat("dd/MM HH:mm", Locale.ROOT);
        for (MarginBoard.Entry e : margins.entries()) {
            String limit = Double.isNaN(e.limit) ? "" : String.format(Locale.ROOT, " / %s", number(e.limit));
            if (Double.isNaN(e.value)) {
                to.sendMessage(ChatColor.GRAY + String.format(Locale.ROOT, " %-16s %s: no measurements yet%s", e.check,
                        e.metric, limit.isEmpty() ? "" : " (limit" + limit.substring(2) + " " + e.unit + ")"));
                continue;
            }
            double share = e.share();
            ChatColor color = Double.isNaN(share) ? ChatColor.WHITE
                    : share >= 0.95D ? ChatColor.RED : share >= 0.8D ? ChatColor.YELLOW : ChatColor.GREEN;
            to.sendMessage(color + String.format(Locale.ROOT, " %-16s %s: %s%s %s%s, %s %s (%d sessions)", e.check,
                    e.metric, number(e.value), limit, e.unit,
                    Double.isNaN(share) ? "" : String.format(Locale.ROOT, " (%.0f%%)", 100.0D * share),
                    e.player, date.format(new Date(e.millis)), e.players));
        }
    }

    static String number(double v) {
        return Math.abs(v) >= 10.0D ? String.format(Locale.ROOT, "%.1f", v)
                : Math.abs(v) >= 0.1D ? String.format(Locale.ROOT, "%.3f", v) : String.format(Locale.ROOT, "%.5f", v);
    }
}
