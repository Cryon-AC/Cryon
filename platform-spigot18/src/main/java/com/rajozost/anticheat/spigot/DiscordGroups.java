package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.Violation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Flags waiting for Discord, gathered per player and kind of flag, and the message they become: one embed per player.
 * One thread only.
 */
final class DiscordGroups {

    /** Players waiting at once (Discord is down); the flags of others are only counted. */
    static final int MAX_PLAYERS = 500;
    /** Kinds of flags one embed lists; Discord allows 4096 characters. */
    static final int MAX_KINDS = 8;
    /** Discord's limits: 10 embeds and 6000 characters of text in one message. */
    private static final int MAX_EMBEDS = 10;
    private static final int MAX_TEXT = 6000;
    private static final int MAX_NAME = 64;
    private static final int RED = 0xE74C3C;
    private static final int GOLD = 0xF1A33C;

    /** One kind of flag of one player: how many, and the clearest of them. */
    private static final class Kind {
        Violation clearest;
        double speed;
        String caution;
        int flags;

        void add(Violation v, Alerts.Flag f) {
            flags++;
            if (clearest == null || (v.confirmed != clearest.confirmed ? v.confirmed
                    : v.magnitude > clearest.magnitude)) {
                clearest = v;
                speed = f.speed;
                caution = AlertText.caution(f);
            }
        }
    }

    private static final class Group {
        final long sinceNanos;
        final long sinceMillis;
        final Map<FlagTexts.Text, Kind> kinds = new LinkedHashMap<>();
        final Set<String> rules = new LinkedHashSet<>();

        Group(long sinceNanos, long sinceMillis) {
            this.sinceNanos = sinceNanos;
            this.sinceMillis = sinceMillis;
        }
    }

    /** One message: its JSON, and what leaves the groups once Discord has it. */
    static final class Message {
        final String json;
        private final List<UUID> players;
        private final long omitted;

        Message(String json, List<UUID> players, long omitted) {
            this.json = json;
            this.players = players;
            this.omitted = omitted;
        }
    }

    /** Oldest first. */
    private final Map<UUID, Group> groups = new LinkedHashMap<>();
    private long omitted;

    void add(Violation v, Alerts.Flag f, FlagTexts.Text text, long nanos, long millis) {
        Group g = groups.get(v.player);
        if (g == null) {
            if (groups.size() >= MAX_PLAYERS) {
                omitted++;
                return;
            }
            groups.put(v.player, g = new Group(nanos, millis));
        }
        g.kinds.computeIfAbsent(text, k -> new Kind()).add(v, f);
        g.rules.add(Check.label(v.check));
    }

    /** Flags that never got here. */
    void omit(long flags) {
        omitted += flags;
    }

    void clear() {
        groups.clear();
        omitted = 0L;
    }

    /** The players whose first flag is at least {@code age} old, as many as one message takes; null if there are none. */
    Message next(long nanos, long age) {
        List<UUID> players = new ArrayList<>();
        StringBuilder embeds = new StringBuilder(1024);
        int text = 0;
        for (Map.Entry<UUID, Group> e : groups.entrySet()) {
            Group g = e.getValue();
            if (nanos - g.sinceNanos < age || players.size() == MAX_EMBEDS) {
                break;
            }
            String name = name(g.kinds.values().iterator().next().clearest.playerName);
            String description = description(g);
            String rules = rules(g);
            text += name.length() + description.length() + rules.length();
            if (!players.isEmpty()) {
                if (text > MAX_TEXT - 100) { // room for the line about omitted flags
                    break;
                }
                embeds.append(',');
            }
            players.add(e.getKey());
            // The name is a player's own choice: the author field shows it as it is, without markdown, links or mentions.
            embeds.append("{\"author\":{\"name\":\"").append(ReportUpload.json(name)).append("\"},\"description\":\"")
                    .append(ReportUpload.json(description)).append("\",\"color\":").append(color(g))
                    .append(",\"footer\":{\"text\":\"").append(ReportUpload.json(rules)).append("\"},\"timestamp\":\"")
                    .append(Instant.ofEpochMilli(g.sinceMillis)).append("\"}");
        }
        if (players.isEmpty()) {
            return null;
        }
        String content = omitted == 0L ? "" : "\"content\":\"" + omitted
                + " more flags were too many to show. They are in violations.log.\",";
        return new Message("{" + content + "\"allowed_mentions\":{\"parse\":[]},\"embeds\":[" + embeds + "]}", players,
                omitted);
    }

    void sent(Message m) {
        groups.keySet().removeAll(m.players);
        omitted -= m.omitted;
    }

    private static int color(Group g) {
        for (Kind k : g.kinds.values()) {
            if (k.clearest.confirmed) {
                return RED;
            }
        }
        return GOLD;
    }

    /** As in chat: {@code Reach 3.13 blocks (max 3.0) x4} and the sentence below it. */
    private static String description(Group g) {
        StringBuilder m = new StringBuilder(256);
        int shown = 0;
        for (Map.Entry<FlagTexts.Text, Kind> e : g.kinds.entrySet()) {
            if (shown++ == MAX_KINDS) {
                m.append("\nand ").append(g.kinds.size() - MAX_KINDS).append(" other kinds of flags");
                break;
            }
            Kind k = e.getValue();
            String number = FlagNumber.of(k.clearest.check, k.clearest.detail, k.speed);
            m.append(m.length() == 0 ? "**" : "\n**").append(e.getKey().title).append("**");
            if (number != null) {
                m.append(' ').append(number);
            }
            if (k.flags > 1) {
                m.append(" x").append(k.flags);
            }
            m.append('\n').append(e.getKey().sentence).append(k.caution);
        }
        return m.toString();
    }

    private static String rules(Group g) {
        List<String> all = new ArrayList<>(g.rules);
        return String.join(", ", all.subList(0, Math.min(MAX_KINDS, all.size())))
                + (all.size() > MAX_KINDS ? ", ..." : "");
    }

    /** Without colour codes and characters that cannot be seen; never empty, which Discord refuses. */
    static String name(String raw) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; raw != null && i < raw.length() && b.length() < MAX_NAME; i++) {
            char c = raw.charAt(i);
            int type = Character.getType(c);
            if (c == '\u00a7') {
                i++;
            } else if (type != Character.CONTROL && type != Character.FORMAT && type != Character.SURROGATE
                    && type != Character.LINE_SEPARATOR && type != Character.PARAGRAPH_SEPARATOR) {
                b.append(c);
            }
        }
        String name = b.toString().trim();
        return name.isEmpty() ? "?" : name;
    }
}
