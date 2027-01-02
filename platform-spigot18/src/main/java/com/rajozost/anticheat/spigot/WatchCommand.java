package com.rajozost.anticheat.spigot;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * {@code /cryon watch [on|off]}: turns {@link WatchOnly} on and off, and shows what Cryon would have done. Staff are told
 * of it when they join, so nobody wonders why a cheater goes on. Main thread.
 */
final class WatchCommand implements Listener {

    /** Why staff cannot probe a player now. */
    static final String NO_PROBES = "watch-only is on, so Cryon sends players nothing (/cryon watch off)";
    private static final int PLAYERS_SHOWN = 10;

    private final CheckService checks;

    WatchCommand(CheckService checks) {
        this.checks = checks;
    }

    void run(CommandSender sender, String[] args) {
        String sub = args.length > 1 ? args[1].toLowerCase(java.util.Locale.ROOT) : "";
        if (sub.isEmpty()) {
            show(sender);
        } else if (!sub.equals("on") && !sub.equals("off")) {
            sender.sendMessage(ChatColor.WHITE + "/cryon watch [on|off]");
        } else if (sub.equals("on") == checks.watch().on()) {
            sender.sendMessage(ChatTheme.PREFIX + "Watch-only is already " + state(checks.watch().on()) + ".");
        } else {
            checks.setWatchOnly(sub.equals("on"), sender.getName());
        }
    }

    private void show(CommandSender sender) {
        boolean on = checks.watch().on();
        sender.sendMessage(ChatTheme.PREFIX + "Watch-only is " + state(on) + (on
                ? ": Cryon stops nobody. Flags, alerts and logs work as always."
                : ": Cryon acts on cheaters as set. /cryon watch on makes it only watch."));
        WatchReport report = checks.watch().report();
        if (report.since() == 0L) {
            return;
        }
        String since = new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(report.since()));
        String totals = report.totals();
        sender.sendMessage(ChatColor.WHITE + (on ? "Since " : "The last trial, from ") + since + ", Cryon would have done: "
                + ChatColor.AQUA + (totals.isEmpty() ? "nothing" : totals));
        List<WatchReport.Row> top = report.top(PLAYERS_SHOWN);
        for (WatchReport.Row row : top) {
            sender.sendMessage(ChatColor.DARK_AQUA + " \u2022 " + ChatColor.AQUA + row.name + ChatColor.WHITE + ": " + row);
        }
        if (report.players() > top.size()) {
            sender.sendMessage(ChatColor.GRAY + "   and " + (report.players() - top.size()) + " more players");
        }
        if (!top.isEmpty()) {
            sender.sendMessage(ChatColor.GRAY + "/cryon lookup <player> shows what a player was flagged for.");
        }
    }

    /** What the settings do to players right now, in one line: the answer to a reload. */
    static String summary(CheckService checks) {
        ServerSettings settings = checks.settings();
        return "Watch-only " + state(checks.watch().on()) + ", setbacks " + state(settings.setback()) + ", hit check "
                + state(settings.validateHits()) + ", cancelled hits " + state(settings.cancelHits()) + ", auto-ban "
                + state(settings.autoBan()) + ".";
    }

    /** Tells staff that {@code actor} turned it on or off, and what that means for the settings they have. */
    static void announce(CheckService checks, String actor) {
        ServerSettings settings = checks.settings();
        boolean on = checks.watch().on();
        checks.alerts().staff(ChatTheme.PREFIX + ChatColor.AQUA + actor + ChatColor.WHITE + " turned watch-only " + state(on)
                + (on ? ": Cryon still flags and alerts, but does nothing to players. /cryon watch shows what it would"
                + " have done." : ": Cryon acts again. Setbacks " + state(settings.setback()) + ", hit check "
                + state(settings.validateHits()) + ", cancelled hits " + state(settings.cancelHits()) + ", auto-ban "
                + state(settings.autoBan()) + "."));
        if (settings.shield().names() && !Bukkit.getOnlinePlayers().isEmpty()) {
            checks.alerts().staff(ChatColor.GRAY + "Players online now " + (on ? "lose" : "get")
                    + " the anti-ESP names when they join again.");
        }
    }

    private static String state(boolean on) {
        return on ? ChatColor.GREEN + "ON" + ChatColor.WHITE : ChatColor.RED + "OFF" + ChatColor.WHITE;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (checks.watch().on() && player.hasPermission(Permissions.ALERTS)) {
            String totals = checks.watch().report().totals();
            player.sendMessage(ChatTheme.PREFIX + "Watch-only is " + state(true) + ": Cryon stops nobody."
                    + (totals.isEmpty() ? "" : " It would have done: " + ChatColor.AQUA + totals + ChatColor.WHITE + ".")
                    + ChatColor.GRAY + " /cryon watch");
        }
    }
}
