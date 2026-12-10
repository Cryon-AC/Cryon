package com.rajozost.anticheat.core.notify;

import java.util.List;

/**
 * JSON bodies for a Discord webhook ({@code discord.*}): a batch of alert lines as one message, and one embed per
 * ban or ban wave. Pure string building; the platform posts them off the main thread.
 */
public final class DiscordPayload {

    /** Discord rejects message content over 2000 characters; we stay under it with room for the dropped line. */
    public static final int CONTENT_MAX = 1900;
    /** Embed description limit is 4096; kept short so a wave of many players stays readable. */
    public static final int DESCRIPTION_MAX = 3500;

    public static final int RED = 0xE53935;
    public static final int ORANGE = 0xFB8C00;
    public static final int GREY = 0x757575;

    private DiscordPayload() {
    }

    /**
     * Alert lines as one code-block message, oldest first, as many as fit in {@link #CONTENT_MAX}; {@code dropped}
     * (lines lost to the bounded buffer or not fitting) is stated at the end. No mentions are ever pinged.
     */
    public static String alerts(String username, List<String> lines, int dropped) {
        StringBuilder content = new StringBuilder(CONTENT_MAX + 64);
        content.append("```\n");
        int left = dropped;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (content.length() + line.length() + 8 > CONTENT_MAX) {
                left += lines.size() - i;
                break;
            }
            content.append(line).append('\n');
        }
        content.append("```");
        if (left > 0) {
            content.append(left).append(" more alerts left out (see violations.log)");
        }
        return message(username, content.toString(), null);
    }

    /** One embed (title, description, colour, fields as {name, value} pairs, inline). */
    public static String embed(String username, String title, String description, int color, String... fields) {
        StringBuilder e = new StringBuilder(256);
        e.append("{\"title\":").append(quote(cut(title, 250))).append(",\"color\":").append(color & 0xFFFFFF);
        if (description != null && !description.isEmpty()) {
            e.append(",\"description\":").append(quote(cut(description, DESCRIPTION_MAX)));
        }
        if (fields.length >= 2) {
            e.append(",\"fields\":[");
            for (int i = 0; i + 1 < fields.length && i < 50; i += 2) {
                e.append(i == 0 ? "" : ",").append("{\"name\":").append(quote(cut(fields[i], 250)))
                        .append(",\"value\":").append(quote(cut(fields[i + 1].isEmpty() ? "-" : fields[i + 1], 1000)))
                        .append(",\"inline\":true}");
            }
            e.append(']');
        }
        e.append('}');
        return message(username, null, e.toString());
    }

    private static String message(String username, String content, String embed) {
        StringBuilder b = new StringBuilder(64 + (content == null ? 0 : content.length())
                + (embed == null ? 0 : embed.length()));
        b.append('{');
        if (username != null && !username.isEmpty()) {
            b.append("\"username\":").append(quote(cut(username, 80))).append(',');
        }
        if (content != null) {
            b.append("\"content\":").append(quote(content)).append(',');
        }
        if (embed != null) {
            b.append("\"embeds\":[").append(embed).append("],");
        }
        // Player names and reasons are never allowed to ping @everyone, roles or users.
        b.append("\"allowed_mentions\":{\"parse\":[]}}");
        return b.toString();
    }

    /** Removes Minecraft colour codes ({@code §x}). */
    public static String stripColors(String s) {
        if (s == null || s.indexOf('§') < 0) {
            return s;
        }
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '§') {
                i++;
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    static String cut(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, Math.max(0, max - 1)) + "…";
    }

    /** A JSON string literal. */
    public static String quote(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2);
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    b.append("\\\"");
                    break;
                case '\\':
                    b.append("\\\\");
                    break;
                case '\n':
                    b.append("\\n");
                    break;
                case '\r':
                    b.append("\\r");
                    break;
                case '\t':
                    b.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
            }
        }
        return b.append('"').toString();
    }

    /** Discord's {@code retry_after} (seconds, may be fractional) from a 429 body, in ms; {@code fallback} if absent. */
    public static long retryAfterMillis(String body, long fallback) {
        if (body == null) {
            return fallback;
        }
        int k = body.indexOf("\"retry_after\"");
        if (k < 0) {
            return fallback;
        }
        int i = body.indexOf(':', k);
        if (i < 0) {
            return fallback;
        }
        int j = i + 1;
        while (j < body.length() && (Character.isWhitespace(body.charAt(j)))) {
            j++;
        }
        int start = j;
        while (j < body.length() && (Character.isDigit(body.charAt(j)) || body.charAt(j) == '.')) {
            j++;
        }
        try {
            return (long) Math.ceil(Double.parseDouble(body.substring(start, j)) * 1000.0D);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
