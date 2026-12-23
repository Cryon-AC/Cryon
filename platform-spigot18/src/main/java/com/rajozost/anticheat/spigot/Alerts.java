package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.rating.CheatRating;
import com.rajozost.anticheat.core.rating.LinkQuality;
import com.rajozost.anticheat.core.rating.Severity;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Chat alerts to staff: who gets them, how often, and what they say. */
final class Alerts {

    static final String ALERT_PERMISSION = Permissions.ALERTS;

    /** Families whose alerts also show the player's usual ping from earlier sessions. */
    private static final Set<String> LAG_FAMILIES = new java.util.HashSet<>(java.util.Arrays.asList("Backtrack",
            "FakeLag", "Blink", "PingSpoof", "KnockbackDelay"));

    private final JavaPlugin plugin;
    private final RuleSettings rules;
    private final ServerSettings settings;
    /** Per player and check: when the last alert went out (network threads). */
    private final ConcurrentHashMap<UUID, long[]> lastAlert = new ConcurrentHashMap<>();
    private final Set<UUID> alertsMuted = ConcurrentHashMap.newKeySet();

    Alerts(JavaPlugin plugin, RuleSettings rules, ServerSettings settings) {
        this.plugin = plugin;
        this.rules = rules;
        this.settings = settings;
    }

    /** One violation as the alert shows it: its severity, how likely it is real, the connection, the player's rating. */
    static final class Flag {
        Severity severity;
        /** TimerA/B only: how much faster the client's clock runs. */
        boolean timer;
        double speed;
        /** The connection, or null without a session. */
        LatencyTracker latency;
        LinkQuality.State link;
        boolean test;
        /** How likely this flag is real, and the player's combined rating, in percent. */
        int trust;
        int rating;
    }

    /** Any thread: the player's rating rose into a new tier. */
    void rated(Violation v, Flag f, String reasons) {
        if (!settings.ratingAlerts()) {
            return;
        }
        broadcast(ChatTheme.PREFIX + ChatColor.AQUA + v.playerName + ChatColor.WHITE + " is now rated "
                + ratingColor(f.rating) + f.rating + "% " + ChatColor.WHITE + "(" + CheatRating.verdict(f.rating) + "): "
                + reasons + (f.link == null || f.link == LinkQuality.State.STABLE ? "" : ChatColor.YELLOW + " | net "
                + f.link.label));
    }

    /** Network thread: the alert of one violation, unless its check is silent or alerted a moment ago. */
    void violation(Session session, Violation v, Flag f, long now) {
        if (!rules.config().get(v.check).alerts) {
            return;
        }
        long[] last = lastAlert.computeIfAbsent(v.player, k -> new long[2 * Check.values().length]);
        // One cooldown per check, whichever of its rules fired, but a weak flag never hides a confirmed one.
        int i = 2 * Check.of(v.check).ordinal() + (v.confirmed ? 1 : 0);
        if (last[i] != 0L && now - last[i] < settings.alertCooldownNanos()) {
            return;
        }
        last[i] = now;
        StringBuilder m = new StringBuilder(160);
        m.append(ChatTheme.PREFIX).append(ChatColor.AQUA).append(v.playerName).append(ChatColor.WHITE)
                .append(" failed ").append(v.confirmed ? ChatColor.RED : ChatColor.GOLD).append(Check.label(v.check))
                .append(ChatColor.WHITE).append(" x").append(v.count).append(v.confirmed ? ChatColor.RED + " !" : "")
                .append(f.test ? ChatColor.GRAY + " [test]" : "").append(' ')
                .append(severityColor(f.severity)).append(f.severity.label);
        if (f.timer) {
            m.append(String.format(Locale.ROOT, " %.2fx", f.speed));
        }
        if (f.severity == Severity.BORDER) {
            m.append(" (possible measurement error)");
        }
        m.append(ChatColor.GRAY).append(" (").append(ChatColor.WHITE).append(v.detail).append(ChatColor.GRAY)
                .append(") ").append(ChatColor.WHITE).append("ping ")
                .append(v.pingNanos < 0 ? "-" : Math.round(v.pingNanos / 1e6) + "ms");
        LatencyTracker lat = f.latency;
        LinkQuality.State link = f.link;
        if (lat != null && lat.smoothedRttNanos() >= 0) {
            m.append(" \u00b1").append(Math.round(lat.jitterNanos() / 1e6));
        }
        long normal = session == null || !LAG_FAMILIES.contains(v.check.family()) ? -1L : session.normalPingMillis();
        if (normal >= 0) {
            m.append(" (normally ").append(normal).append("ms)");
        }
        if (link != null && link != LinkQuality.State.STABLE) {
            m.append(link == LinkQuality.State.LAGGING ? ChatColor.RED : ChatColor.YELLOW).append(' ')
                    .append(link.label);
            double spikes = lat.recentSpikes(now);
            if (spikes >= 0.5D) {
                m.append(String.format(Locale.ROOT, " (%.0f spikes)", spikes));
            }
        }
        // How likely this flag is real, then the player's combined rating.
        m.append(ChatColor.GRAY).append(" | ").append(ratingColor(f.trust)).append("flag ").append(f.trust)
                .append("% certain").append(ChatColor.WHITE).append(", player ").append(ratingColor(f.rating))
                .append(f.rating).append('%');
        broadcast(m.toString());
    }

    /** Any thread: the message goes to staff with alerts on and the console, on the main thread. */
    void broadcast(String message) {
        // Disabled (reload, shutdown): the scheduler refuses the task and the network thread would throw.
        if (!plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, MainTick.timed(Perf.Part.ALERTS, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.hasPermission(ALERT_PERMISSION) && !alertsMuted.contains(p.getUniqueId())) {
                    p.sendMessage(message);
                }
            }
            Bukkit.getConsoleSender().sendMessage(message);
        }));
    }

    /** Toggles whether a staff member receives alerts. Returns true if alerts are now on. */
    boolean toggleAlerts(UUID staff) {
        if (alertsMuted.remove(staff)) {
            return true;
        }
        alertsMuted.add(staff);
        return false;
    }

    /** Main thread: to everyone with alert permission (also with alerts muted) and the console. */
    void staff(String message) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasPermission(ALERT_PERMISSION)) {
                p.sendMessage(message);
            }
        }
        Bukkit.getConsoleSender().sendMessage(message);
    }

    static ChatColor severityColor(Severity s) {
        switch (s) {
            case HIGH:
                return ChatColor.RED;
            case MEDIUM:
                return ChatColor.GOLD;
            case LOW:
                return ChatColor.YELLOW;
            default:
                return ChatColor.GRAY;
        }
    }

    static ChatColor ratingColor(int percent) {
        return percent >= 80 ? ChatColor.DARK_RED : percent >= 50 ? ChatColor.RED : percent >= 20 ? ChatColor.GOLD
                : ChatColor.GREEN;
    }

    void forget(UUID player) {
        lastAlert.remove(player);
    }
}
