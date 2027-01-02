package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.RuleGroups;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.rating.LinkQuality;
import com.rajozost.anticheat.core.rating.Severity;
import com.rajozost.anticheat.core.util.RepeatLimit;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Chat alerts to staff: who gets them, how often, and what they say. */
final class Alerts {

    static final String ALERT_PERMISSION = Permissions.ALERTS;

    /** Time before a flag of the same kind is explained again. */
    private static final long EXPLAIN_AGAIN_NANOS = 60_000_000_000L;

    /** The same flag of one player: this many at once, then one per interval. Its {@code xN} counts them all. */
    private static final int BURST = 10;
    private static final long REPEAT_NANOS = 3_000_000_000L;

    private final JavaPlugin plugin;
    private final RuleSettings rules;
    private final ServerSettings settings;
    /** Per player and check: when the last alert went out (network threads). */
    private final ConcurrentHashMap<UUID, long[]> lastAlert = new ConcurrentHashMap<>();
    /** Per player, rule and confirmed or not: a flag every tick (stuck in a block, say) does not fill the chat. */
    private final ConcurrentHashMap<UUID, RepeatLimit> repeats = new ConcurrentHashMap<>();
    /** Per player: when each kind of flag was last explained (network threads). */
    private final ConcurrentHashMap<UUID, Map<FlagTexts.Text, Long>> explained = new ConcurrentHashMap<>();
    private final FlagTexts texts;
    private final DiscordFlags discord;
    private final Set<UUID> alertsMuted = ConcurrentHashMap.newKeySet();

    Alerts(JavaPlugin plugin, RuleSettings rules, ServerSettings settings, FlagTexts texts, DiscordFlags discord) {
        this.plugin = plugin;
        this.rules = rules;
        this.settings = settings;
        this.texts = texts;
        this.discord = discord;
    }

    /** One violation as the alert shows it: its severity and the connection. */
    static final class Flag {
        Severity severity;
        /** TimerA/B only: how much faster the client's clock runs. */
        boolean timer;
        double speed;
        /** The connection, or null without a session. */
        LatencyTracker latency;
        LinkQuality.State link;
        boolean test;
        /** Flags of the rule this session, whichever of its signs ({@link RuleGroups}) judged. */
        int count;
        /** Alone it says little, and the alert says so. */
        boolean unsure;
    }

    /** Network thread: the alert of one violation, unless its check is silent or alerted a moment ago. */
    void violation(Session session, Violation v, Flag f, long now) {
        if (!rules.config().get(v.check).alerts) {
            return;
        }
        discord.flag(v, f);
        long[] last = lastAlert.computeIfAbsent(v.player, k -> new long[2 * Check.values().length]);
        // One cooldown per check, whichever of its rules fired, but a weak flag never hides a confirmed one.
        int i = 2 * Check.of(v.check).ordinal() + (v.confirmed ? 1 : 0);
        if (last[i] != 0L && now - last[i] < settings.alertCooldownNanos()) {
            return;
        }
        int rule = 2 * RuleGroups.lead(v.check).ordinal() + (v.confirmed ? 1 : 0);
        if (repeats.computeIfAbsent(v.player, k -> new RepeatLimit(2 * CheckType.values().length, BURST, REPEAT_NANOS))
                .take(rule, now) < 0) {
            return;
        }
        last[i] = now;
        String technical = AlertText.technical(session, v, f, now);
        if (settings.technicalAlerts()) {
            broadcast(technical);
            return;
        }
        FlagTexts.Text text = texts.of(v);
        broadcast(AlertText.simple(v, f, text, explains(v.player, text, now)), AlertText.hover(v, f, text, technical),
                technical);
    }

    /** Whether the sentence goes along: once in a while per player and kind of flag, so a long fight stays readable. */
    private boolean explains(UUID player, FlagTexts.Text text, long now) {
        Map<FlagTexts.Text, Long> shown = explained.computeIfAbsent(player, k -> new ConcurrentHashMap<>());
        Long last = shown.get(text);
        if (last != null && now - last < EXPLAIN_AGAIN_NANOS) {
            return false;
        }
        shown.put(text, now);
        return true;
    }

    /** Any thread: the message goes to staff with alerts on and the console, on the main thread. */
    void broadcast(String message) {
        broadcast(message, null, message);
    }

    /** As {@link #broadcast(String)}, with a text players see with the mouse over it and another line for the console. */
    private void broadcast(String message, String hover, String console) {
        // Disabled (reload, shutdown): the scheduler refuses the task and the network thread would throw.
        if (!plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, MainTick.timed(Perf.Part.ALERTS, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.hasPermission(ALERT_PERMISSION) && !alertsMuted.contains(p.getUniqueId())) {
                    send(p, message, hover);
                }
            }
            Bukkit.getConsoleSender().sendMessage(console);
        }));
    }

    /** Main thread. Without a connection PacketEvents knows, the message goes out without its hover text. */
    private static void send(Player p, String message, String hover) {
        User user = hover == null ? null : PacketEvents.getAPI().getPlayerManager().getUser(p);
        if (user == null) {
            p.sendMessage(message);
        } else {
            user.sendMessage(AlertText.component(message, hover));
        }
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

    void forget(UUID player) {
        lastAlert.remove(player);
        repeats.remove(player);
        explained.remove(player);
    }
}
