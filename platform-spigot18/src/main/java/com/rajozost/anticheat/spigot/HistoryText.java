package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.history.PlayerHistory;
import org.bukkit.ChatColor;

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
        out.add(ChatColor.DARK_GRAY + "[" + ChatColor.RED + "AC" + ChatColor.DARK_GRAY + "] " + ChatColor.GRAY
                + "Historik for " + ChatColor.WHITE + h.name() + (online ? ChatColor.GREEN + " (online)"
                : ChatColor.GRAY + " (offline)") + ChatColor.DARK_GRAY + " " + h.player);
        out.add(ChatColor.GRAY + " Første flag " + ChatColor.WHITE + date(h.firstMillis()) + ChatColor.GRAY
                + ", seneste " + ChatColor.WHITE + date(h.lastMillis()) + ChatColor.GRAY + " (" + ago(h.lastMillis())
                + ")");
        out.add(ChatColor.GRAY + " I alt " + ChatColor.WHITE + h.failed() + ChatColor.GRAY + " fejlede, "
                + ChatColor.RED + h.confirmed() + ChatColor.GRAY + " bekræftede"
                + (h.bans() > 0 ? ", " + ChatColor.DARK_RED + h.bans() + " ban" + ChatColor.GRAY : ""));
        if (h.peakRating() > 0) {
            out.add(ChatColor.GRAY + " Snyd-vurdering ved sidste flag " + CheckService.ratingColor(h.lastRating())
                    + h.lastRating() + "%" + ChatColor.GRAY + ", højeste " + CheckService.ratingColor(h.peakRating())
                    + h.peakRating() + "%" + ChatColor.GRAY + " (" + date(h.peakRatingMillis()) + ")");
        }
        out.add(ChatColor.GRAY + " Checks:");
        for (Map.Entry<String, PlayerHistory.CheckStat> e : h.checks()) {
            out.add("  " + stat(e.getKey(), e.getValue()));
        }
        List<PlayerHistory.Entry> recent = h.recent();
        int n = Math.min(entries, recent.size());
        out.add(ChatColor.GRAY + " Seneste " + n + " af " + recent.size() + " gemte:");
        for (int i = 0; i < n; i++) {
            out.add("  " + entry(recent.get(i)));
        }
        return out;
    }

    public static String stat(String check, PlayerHistory.CheckStat s) {
        return (s.confirmed > 0 ? ChatColor.RED : ChatColor.GOLD) + check + ChatColor.GRAY + " " + s.failed
                + " fejlede / " + s.confirmed + " bekræftede, højeste x" + s.maxCount + ", maks "
                + String.format("+%.3f", s.maxMagnitude) + ", sidst " + date(s.lastMillis);
    }

    public static String entry(PlayerHistory.Entry e) {
        if (e.ban()) {
            return ChatColor.DARK_GRAY + date(e.millis) + " " + ChatColor.DARK_RED + "BAN " + ChatColor.GRAY
                    + e.detail;
        }
        return ChatColor.DARK_GRAY + date(e.millis) + " " + (e.confirmed ? ChatColor.RED : ChatColor.GOLD) + e.check
                + ChatColor.GRAY + " x" + e.count + (e.confirmed ? ChatColor.RED + " !" : "") + ChatColor.GRAY
                + String.format(" +%.3f", e.magnitude) + ChatColor.DARK_GRAY + " (" + ChatColor.GRAY + e.detail
                + ChatColor.DARK_GRAY + ") " + ChatColor.GRAY + "ping " + (e.pingMs < 0 ? "-" : e.pingMs + "ms");
    }

    public static String date(long millis) {
        return millis <= 0 ? "-" : new SimpleDateFormat("dd-MM-yyyy HH:mm:ss").format(new Date(millis));
    }

    public static String ago(long millis) {
        long minutes = Math.max(0L, (System.currentTimeMillis() - millis) / 60000L);
        if (minutes < 60) {
            return "for " + minutes + " min siden";
        }
        if (minutes < 48 * 60) {
            return "for " + minutes / 60 + " t siden";
        }
        return "for " + minutes / (24 * 60) + " dage siden";
    }
}
