package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.history.PlayerHistory;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A player's stored flags in the words of the chat alerts. The history joins flags of one kind in a fight; those from
 * before a restart, and from older files, are joined here if they follow each other.
 */
final class FlagList {

    /** The client's clock in the note of a Timer flag ({@code CheckService.judge}): "HIGH 1.04x, net stable". */
    private static final Pattern SPEED = Pattern.compile(" (\\d+\\.\\d\\d)x");

    /** One or more flags of the same kind in a row; the texts and the number are the newest one's. */
    static final class Item {
        final PlayerHistory.Entry newest;
        final FlagTexts.Text text;
        /** "3.13 blocks (max 3.0)", or null. */
        final String number;
        long firstMillis;
        int times;
        boolean confirmed;

        private Item(PlayerHistory.Entry e, FlagTexts.Text text, String number) {
            this.newest = e;
            this.text = text;
            this.number = number;
            this.firstMillis = e.firstMillis;
            this.times = e.times;
            this.confirmed = e.confirmed;
        }
    }

    private FlagList() {
    }

    /** {@code entries} and the result are newest first. */
    static List<Item> of(List<PlayerHistory.Entry> entries, FlagTexts texts) {
        List<Item> out = new ArrayList<>();
        Item last = null;
        for (PlayerHistory.Entry e : entries) {
            Item item = item(e, texts);
            if (last != null && !e.ban() && !last.newest.ban() && last.text.title.equals(item.text.title)
                    && last.firstMillis - e.millis <= PlayerHistory.SAME_FIGHT_MILLIS) {
                last.times += e.times;
                last.firstMillis = e.firstMillis;
                last.confirmed |= e.confirmed;
            } else {
                out.add(item);
                last = item;
            }
        }
        return out;
    }

    private static Item item(PlayerHistory.Entry e, FlagTexts texts) {
        CheckType type = e.ban() ? null : CheckType.byId(e.check);
        String evidence = evidence(e.detail);
        FlagTexts.Text text = type == null ? null : texts.of(type, evidence);
        if (text == null) {
            // A ban, or a rule that no longer exists.
            return new Item(e, new FlagTexts.Text(e.check, ""), null);
        }
        return new Item(e, text, FlagNumber.of(type, evidence, speed(e.detail)));
    }

    /** What the rule wrote, without the note {@code HistoryStore.record} puts before it: "[note] evidence". */
    private static String evidence(String detail) {
        int end = detail.startsWith("[") ? detail.indexOf("] ") : -1;
        return end < 0 ? detail : detail.substring(end + 2);
    }

    private static double speed(String detail) {
        int end = detail.startsWith("[") ? detail.indexOf(", ") : -1;
        Matcher m = SPEED.matcher(end < 0 ? "" : detail.substring(0, end));
        return m.find() ? Double.parseDouble(m.group(1)) : 1.0D;
    }
}
