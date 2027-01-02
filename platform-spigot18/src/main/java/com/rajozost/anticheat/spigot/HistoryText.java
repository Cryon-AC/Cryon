package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.util.adventure.AdventureSerializer;
import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.history.PlayerHistory;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.ChatColor;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The pages of {@code /cryon lookup}: one line per flag, everything else in the hover texts. Main thread. */
final class HistoryText {

    static final int PER_PAGE = 10;
    private static final DateTimeFormatter SHORT = format("dd/MM HH:mm");
    private static final DateTimeFormatter LONG = format("dd-MM-yyyy HH:mm:ss");

    /** One chat line: with a mouse, and with everything in words for the console. */
    static final class Line {
        final Component component;
        final String plain;

        private Line(Component component, String plain) {
            this.component = component;
            this.plain = plain;
        }

        private static Line of(String text, String hover, String consoleOnly) {
            return new Line(AlertText.component(text, hover), text + consoleOnly);
        }
    }

    private HistoryText() {
    }

    private static DateTimeFormatter format(String pattern) {
        return DateTimeFormatter.ofPattern(pattern, Locale.ROOT).withZone(ZoneId.systemDefault());
    }

    /**
     * One page, counted from 1 (a number past the end is the last page).
     *
     * @param live what is known about the player right now; empty if offline
     */
    static List<Line> page(PlayerHistory h, FlagTexts texts, int wanted, boolean online, List<String> live) {
        List<FlagList.Item> flags = FlagList.of(h.recent(), texts);
        int pages = Math.max(1, (flags.size() + PER_PAGE - 1) / PER_PAGE);
        int page = Math.max(1, Math.min(pages, wanted));
        List<Line> out = new ArrayList<>(PER_PAGE + 2);
        List<String> summary = summary(h, live);
        StringBuilder hover = new StringBuilder(400);
        for (String line : summary) {
            AlertText.wrap(hover, ChatColor.WHITE, line);
        }
        out.add(Line.of(ChatTheme.PREFIX + "Flags for " + ChatColor.AQUA + h.name()
                + (online ? ChatColor.GREEN + " (online)" : ChatColor.WHITE + " (offline)"),
                hover.substring(0, hover.length() - 1), "\n" + ChatColor.WHITE + String.join("\n" + ChatColor.WHITE, summary)));
        for (FlagList.Item f : flags.subList((page - 1) * PER_PAGE, Math.min(flags.size(), page * PER_PAGE))) {
            out.add(flag(f));
        }
        if (pages > 1) {
            out.add(footer(h, page, pages));
        }
        return out;
    }

    /** {@code 26/12 19:21  Reach 3.13 blocks (max 3.0) x4}. */
    private static Line flag(FlagList.Item f) {
        PlayerHistory.Entry e = f.newest;
        StringBuilder m = new StringBuilder(80).append(ChatColor.GRAY).append(SHORT.format(Instant.ofEpochMilli(e.millis)))
                .append("  ");
        StringBuilder hover = new StringBuilder(400);
        if (e.ban()) {
            m.append(ChatColor.DARK_RED).append("Ban ").append(ChatColor.WHITE).append(e.detail);
            hover.append(ChatColor.GRAY).append(date(e.millis));
            return Line.of(m.toString(), hover.toString(), "");
        }
        m.append(f.confirmed ? ChatColor.RED : ChatColor.GOLD).append(f.text.title).append(ChatColor.WHITE);
        if (f.number != null) {
            m.append(' ').append(f.number);
        }
        if (f.times > 1) {
            m.append(ChatColor.GRAY).append(" x").append(f.times);
        }
        if (!f.text.sentence.isEmpty()) {
            AlertText.wrap(hover, ChatColor.WHITE, f.text.sentence);
        }
        AlertText.wrap(hover, ChatColor.GRAY, f.times == 1 ? date(e.millis)
                : f.times + " flags, first " + date(f.firstMillis) + ", last " + date(e.millis));
        String label = Check.labelAndSign(e.check);
        String evidence = e.detail + ", ping " + (e.pingMs < 0 ? "-" : e.pingMs + "ms");
        hover.append('\n').append(ChatColor.AQUA).append("For developers: ").append(label).append('\n');
        AlertText.wrap(hover, ChatColor.DARK_GRAY, evidence);
        return Line.of(m.toString(), hover.substring(0, hover.length() - 1),
                ChatColor.GRAY + " | " + label + " " + evidence);
    }

    /** {@code « Page 2/3 »}, where the arrows turn the page. The UUID finds the player after a new name too. */
    private static Line footer(PlayerHistory h, int page, int pages) {
        String text = ChatColor.WHITE + "Page " + page + "/" + pages;
        String command = "/cryon lookup " + h.player + " ";
        Component c = AdventureSerializer.fromLegacyFormat(text);
        if (page > 1) {
            c = Component.empty().append(arrow("\u00ab ", "Newer flags", command + (page - 1))).append(c);
        }
        if (page < pages) {
            c = Component.empty().append(c).append(arrow(" \u00bb", "Older flags", command + (page + 1)));
        }
        return new Line(c, text + (page < pages ? ChatColor.GRAY + ", older: /cryon lookup " + h.name() + " "
                + (page + 1) : ""));
    }

    private static Component arrow(String arrow, String hover, String command) {
        return AlertText.component(ChatColor.AQUA + arrow, ChatColor.WHITE + hover)
                .clickEvent(ClickEvent.runCommand(command));
    }

    /** The totals, which also count flags older than the list, one line each. */
    private static List<String> summary(PlayerHistory h, List<String> live) {
        List<String> out = new ArrayList<>();
        out.add("First flag " + date(h.firstMillis()) + ", latest " + date(h.lastMillis()));
        out.add("Total " + h.failed() + " failed, " + h.confirmed() + " confirmed"
                + (h.bans() > 0 ? ", banned " + h.bans() + "x" : ""));
        for (String line : live) {
            out.add(ChatColor.stripColor(line).trim());
        }
        Map<String, Long> perRule = new LinkedHashMap<>();
        for (Map.Entry<String, PlayerHistory.CheckStat> e : h.checks()) {
            perRule.merge(Check.labelOf(e.getKey()), (long) e.getValue().failed, Long::sum);
        }
        StringBuilder checks = new StringBuilder("Checks: ");
        for (Map.Entry<String, Long> e : perRule.entrySet()) {
            checks.append(checks.length() > 8 ? ", " : "").append(e.getKey()).append(" x").append(e.getValue());
        }
        out.add(checks.toString());
        out.add("UUID " + h.player);
        return out;
    }

    private static String date(long millis) {
        return millis <= 0 ? "-" : LONG.format(Instant.ofEpochMilli(millis));
    }
}
