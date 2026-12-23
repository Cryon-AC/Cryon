package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.history.PlayerHistory;
import org.bukkit.ChatColor;

import java.util.Locale;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

/** Danish text for a stored violation history ({@code /ac lookup} and the menu). Main thread. */
public final class HistoryText {

    private HistoryText() {
    }

    static List<String> lookup(PlayerHistory h, int entries, boolean online) {
        List<String> out = new ArrayList<>();
        out.add(ChatTheme.PREFIX + ChatColor.WHITE
                + "History for " + ChatColor.AQUA + h.name() + (online ? ChatColor.GREEN + " (online)"
                : ChatColor.WHITE + " (offline)") + ChatColor.GRAY + " " + h.player);
        out.add(ChatColor.WHITE + " First flag " + ChatColor.AQUA + date(h.firstMillis()) + ChatColor.WHITE
                + ", latest " + ChatColor.AQUA + date(h.lastMillis()) + ChatColor.WHITE + " (" + ago(h.lastMillis())
                + ")");
        out.add(ChatColor.WHITE + " Total " + ChatColor.AQUA + h.failed() + ChatColor.WHITE + " failed, "
                + ChatColor.RED + h.confirmed() + ChatColor.WHITE + " confirmed"
                + (h.bans() > 0 ? ", " + ChatColor.DARK_RED + h.bans() + " ban" + ChatColor.WHITE : ""));
        if (h.peakRating() > 0) {
            out.add(ChatColor.WHITE + " Cheat rating at last flag " + CheckService.ratingColor(h.lastRating())
                    + h.lastRating() + "%" + ChatColor.WHITE + ", peak " + CheckService.ratingColor(h.peakRating())
                    + h.peakRating() + "%" + ChatColor.WHITE + " (" + date(h.peakRatingMillis()) + ")");
        }
        out.add(ChatColor.WHITE + " Checks:");
        for (Map.Entry<String, PlayerHistory.CheckStat> e : h.checks()) {
            out.add("  " + stat(Check.labelOf(e.getKey()), e.getValue()));
        }
        List<PlayerHistory.Entry> recent = h.recent();
        int n = Math.min(entries, recent.size());
        out.add(ChatColor.WHITE + " Latest " + n + " of " + recent.size() + " saved:");
        for (int i = 0; i < n; i++) {
            out.add("  " + entry(recent.get(i)));
        }
        return out;
    }

    public static String stat(String check, PlayerHistory.CheckStat s) {
        return (s.confirmed > 0 ? ChatColor.RED : ChatColor.GOLD) + check + ChatColor.WHITE + " " + s.failed
                + " failed / " + s.confirmed + " confirmed, peak x" + s.maxCount + ", max "
                + String.format(Locale.ROOT, "+%.3f", s.maxMagnitude) + ", last " + date(s.lastMillis);
    }

    public static String entry(PlayerHistory.Entry e) {
        if (e.ban()) {
            return ChatColor.GRAY + date(e.millis) + " " + ChatColor.DARK_RED + "BAN " + ChatColor.WHITE
                    + e.detail;
        }
        return ChatColor.GRAY + date(e.millis) + " " + (e.confirmed ? ChatColor.RED : ChatColor.GOLD) + Check.labelOf(e.check)
                + ChatColor.WHITE + " x" + e.count + (e.confirmed ? ChatColor.RED + " !" : "") + ChatColor.WHITE
                + String.format(Locale.ROOT, " +%.3f", e.magnitude) + ChatColor.GRAY + " (" + ChatColor.WHITE + e.detail
                + ChatColor.GRAY + ") " + ChatColor.WHITE + "ping " + (e.pingMs < 0 ? "-" : e.pingMs + "ms");
    }

    public static String date(long millis) {
        return millis <= 0 ? "-" : new SimpleDateFormat("dd-MM-yyyy HH:mm:ss").format(new Date(millis));
    }

    public static String ago(long millis) {
        long minutes = Math.max(0L, (System.currentTimeMillis() - millis) / 60000L);
        if (minutes < 60) {
            return minutes + " min ago";
        }
        if (minutes < 48 * 60) {
            return minutes / 60 + " h ago";
        }
        return minutes / (24 * 60) + " days ago";
    }
}
