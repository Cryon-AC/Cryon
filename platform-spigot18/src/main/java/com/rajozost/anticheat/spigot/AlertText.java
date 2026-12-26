package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.util.adventure.AdventureSerializer;
import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.rating.LinkQuality;
import com.rajozost.anticheat.core.rating.Severity;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.ChatColor;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** The words of one alert: plain for chat, everything for the hover text, one technical line for the console. */
final class AlertText {

    /** Families whose alerts also show the player's usual ping from earlier sessions. */
    private static final Set<String> LAG_FAMILIES = new HashSet<>(Arrays.asList("Backtrack", "FakeLag", "Blink",
            "PingSpoof", "KnockbackDelay"));
    /** Below this a flag alone says little, and the alert says so. */
    private static final int UNSURE_PERCENT = 30;
    /** A 1.8 client never wraps a hover text by itself. */
    private static final int HOVER_WIDTH = 55;

    private AlertText() {
    }

    /** {@code eejn: Reach 3.13 blocks (max 3.0) x4 - 64% sure}, and below it the sentence if {@code explain}. */
    static String simple(Violation v, Alerts.Flag f, FlagTexts.Text text, boolean explain) {
        String number = FlagNumber.of(v, f.speed);
        StringBuilder m = new StringBuilder(200).append(ChatTheme.PREFIX).append(ChatColor.AQUA).append(v.playerName)
                .append(ChatColor.WHITE).append(": ").append(v.confirmed ? ChatColor.RED : ChatColor.GOLD)
                .append(text.title).append(ChatColor.WHITE);
        if (number != null) {
            m.append(' ').append(number);
        }
        if (v.count > 1) {
            m.append(ChatColor.GRAY).append(" x").append(v.count);
        }
        m.append(ChatColor.GRAY).append(" - ").append(Alerts.ratingColor(f.trust)).append(f.trust).append("% sure");
        if (explain) {
            m.append('\n').append(ChatColor.DARK_AQUA).append("  \u00bb ").append(ChatColor.WHITE).append(text.sentence)
                    .append(caution(f));
        }
        return m.toString();
    }

    private static String caution(Alerts.Flag f) {
        String lag = f.link == null || f.link == LinkQuality.State.STABLE ? ""
                : " Their connection is unstable right now, so this is less sure.";
        return lag + (f.trust < UNSURE_PERCENT || f.severity == Severity.BORDER
                ? " This can be a mistake, so keep an eye on them first." : "");
    }

    /** The sentence, what the numbers mean, and the technical line wrapped below. */
    static String hover(Violation v, Alerts.Flag f, FlagTexts.Text text, String technical) {
        StringBuilder m = new StringBuilder(600);
        wrap(m, ChatColor.WHITE, text.sentence + caution(f));
        m.append('\n');
        wrap(m, ChatColor.GRAY, "How sure Cryon is about this flag: " + f.trust + "%. About the player, all flags"
                + " together: " + f.rating + "%.");
        if (f.test) {
            wrap(m, ChatColor.GRAY, "This check is still being tested.");
        }
        m.append('\n').append(ChatColor.AQUA).append("For developers: ").append(Check.label(v.check)).append('\n');
        wrap(m, ChatColor.DARK_GRAY, ChatColor.stripColor(technical));
        return m.substring(0, m.length() - 1);
    }

    /** Appends the text in lines of at most {@link #HOVER_WIDTH} characters where its spaces allow it. */
    private static void wrap(StringBuilder out, ChatColor color, String text) {
        int width = 0;
        out.append(color);
        for (String word : text.split(" ")) {
            if (width > 0 && width + 1 + word.length() > HOVER_WIDTH) {
                out.append('\n').append(color);
                width = 0;
            } else if (width > 0) {
                out.append(' ');
                width++;
            }
            out.append(word);
            width += word.length();
        }
        out.append('\n');
    }

    static Component component(String message, String hover) {
        return AdventureSerializer.fromLegacyFormat(message)
                .hoverEvent(HoverEvent.showText(AdventureSerializer.fromLegacyFormat(hover)));
    }

    /** Everything about the flag in one line: check and rule, evidence, connection, how sure. */
    static String technical(Session session, Violation v, Alerts.Flag f, long now) {
        StringBuilder m = new StringBuilder(160);
        m.append(ChatTheme.PREFIX).append(ChatColor.AQUA).append(v.playerName).append(ChatColor.WHITE)
                .append(" failed ").append(v.confirmed ? ChatColor.RED : ChatColor.GOLD).append(Check.label(v.check))
                .append(ChatColor.WHITE).append(" x").append(v.count).append(v.confirmed ? ChatColor.RED + " !" : "")
                .append(f.test ? ChatColor.GRAY + " [test]" : "").append(' ')
                .append(Alerts.severityColor(f.severity)).append(f.severity.label);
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
        m.append(ChatColor.GRAY).append(" | ").append(Alerts.ratingColor(f.trust)).append("flag ").append(f.trust)
                .append("% certain").append(ChatColor.WHITE).append(", player ").append(Alerts.ratingColor(f.rating))
                .append(f.rating).append('%');
        return m.toString();
    }
}
