package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.spigot.WatchOnly.Act;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * What Cryon would have done since watch-only was turned on: per kind, and per player for the first
 * {@value #MAX_PLAYERS} players. Counted on any thread without locks; kept over restarts in {@code watch-only.txt}
 * ({@link #save}, {@link #load}).
 */
final class WatchReport {

    static final int MAX_PLAYERS = 2000;
    /**
     * Nothing stops the player, so the check that asks for a setback goes on failing every tick; a real setback would have
     * ended that. Those within this time are one.
     */
    static final long ONE_SETBACK_MS = 1000L;
    private static final String HEADER = "# What Cryon would have done in watch-only mode (/cryon watch).";

    /** One trial; a new one replaces it as a whole. */
    private static final class Trial {
        final long since;
        /** Watch-only was turned off: the next time it is on is another trial. */
        volatile boolean over;
        final AtomicLongArray totals = new AtomicLongArray(Act.values().length);
        final Map<UUID, Row> rows = new ConcurrentHashMap<>();

        Trial(long since) {
            this.since = since;
        }
    }

    /** One player's counts. */
    static final class Row {
        final UUID player;
        volatile String name;
        private final AtomicIntegerArray counts = new AtomicIntegerArray(Act.values().length);
        private final AtomicLong lastSetback = new AtomicLong(Long.MIN_VALUE);

        private Row(UUID player, String name) {
            this.player = player;
            this.name = name;
        }

        int count(Act act) {
            return counts.get(act.ordinal());
        }

        /** {@code 1 ban, 12 setbacks}. */
        @Override
        public String toString() {
            StringBuilder b = new StringBuilder();
            for (Act act : Act.values()) {
                append(b, act, count(act));
            }
            return b.toString();
        }
    }

    private volatile Trial trial = new Trial(0L);
    private volatile boolean changed;

    /** Forgets everything; what is counted from now on belongs to a trial that began at {@code millis}. */
    void restart(long millis) {
        trial = new Trial(millis);
        changed = true;
    }

    /** Watch-only is off: the counts stay to be read. */
    void end() {
        if (trial.since != 0L && !trial.over) {
            trial.over = true;
            changed = true;
        }
    }

    /** Whether a trial goes on. */
    boolean running() {
        return trial.since != 0L && !trial.over;
    }

    /** Any thread. A player is banned once: the points that would have done it go on coming. */
    void count(Act act, UUID player, String name, long millis) {
        Trial t = trial;
        if (player != null) {
            Row row = t.rows.get(player);
            if (row == null && t.rows.size() < MAX_PLAYERS) {
                row = t.rows.computeIfAbsent(player, id -> new Row(id, name));
            }
            if (row != null) {
                if (act == Act.BAN && row.count(act) > 0 || act == Act.SETBACK && !newSetback(row, millis)) {
                    return;
                }
                if (name != null) {
                    row.name = name;
                }
                row.counts.incrementAndGet(act.ordinal());
            }
        }
        t.totals.incrementAndGet(act.ordinal());
        changed = true;
    }

    private static boolean newSetback(Row row, long millis) {
        long last = row.lastSetback.get();
        return (last == Long.MIN_VALUE || millis - last >= ONE_SETBACK_MS || millis < last)
                && row.lastSetback.compareAndSet(last, millis);
    }

    /** When the trial began (epoch milliseconds); 0 if there was none. */
    long since() {
        return trial.since;
    }

    /** Whether {@code player} would have been banned already. */
    boolean banned(UUID player) {
        Row row = trial.rows.get(player);
        return row != null && row.count(Act.BAN) > 0;
    }

    long total(Act act) {
        return trial.totals.get(act.ordinal());
    }

    /** {@code 3 setbacks, 1 refused hit}; empty if Cryon would have done nothing. */
    String totals() {
        StringBuilder b = new StringBuilder();
        for (Act act : Act.values()) {
            append(b, act, total(act));
        }
        return b.toString();
    }

    int players() {
        return trial.rows.size();
    }

    /** The players it would have done the most to: bans and kicks first, then by everything together. */
    List<Row> top(int max) {
        List<Row> rows = new ArrayList<>(trial.rows.values());
        rows.sort(Comparator.comparingInt((Row r) -> r.count(Act.BAN)).thenComparingInt(r -> r.count(Act.KICK))
                .thenComparingLong(WatchReport::sum).reversed());
        return rows.size() > max ? new ArrayList<>(rows.subList(0, max)) : rows;
    }

    private static long sum(Row row) {
        long n = 0;
        for (Act act : Act.values()) {
            n += row.count(act);
        }
        return n;
    }

    private static void append(StringBuilder b, Act act, long n) {
        if (n > 0) {
            b.append(b.length() == 0 ? "" : ", ").append(n).append(' ').append(n == 1 ? act.one : act.many);
        }
    }

    // ---- on disk ----------------------------------------------------------------------------------------------------

    /** Whether anything was counted since the last {@link #save}. */
    boolean changed() {
        return changed;
    }

    List<String> save() {
        changed = false;
        Trial t = trial;
        List<String> lines = new ArrayList<>();
        lines.add(HEADER);
        lines.add("since\t" + t.since);
        if (t.over) {
            lines.add("over");
        }
        StringBuilder total = new StringBuilder("total");
        for (Act act : Act.values()) {
            total.append('\t').append(act).append('=').append(t.totals.get(act.ordinal()));
        }
        lines.add(total.toString());
        for (Row row : t.rows.values()) {
            StringBuilder line = new StringBuilder(row.player.toString()).append('\t').append(row.name);
            for (Act act : Act.values()) {
                if (row.count(act) > 0) {
                    line.append('\t').append(act).append('=').append(row.count(act));
                }
            }
            lines.add(line.toString());
        }
        return lines;
    }

    /** Before anything is counted: the trial that was saved. A line that cannot be read is left out. */
    void load(List<String> lines) {
        Trial loaded = null;
        for (String line : lines) {
            String[] parts = line.split("\t");
            try {
                if (parts[0].equals("since")) {
                    loaded = new Trial(Long.parseLong(parts[1]));
                } else if (loaded != null && parts[0].equals("over")) {
                    loaded.over = true;
                } else if (loaded != null && parts[0].equals("total")) {
                    for (int i = 1; i < parts.length; i++) {
                        loaded.totals.set(act(parts[i]).ordinal(), number(parts[i]));
                    }
                } else if (loaded != null && !line.startsWith("#")) {
                    Row row = new Row(UUID.fromString(parts[0]), parts[1]);
                    for (int i = 2; i < parts.length; i++) {
                        row.counts.set(act(parts[i]).ordinal(), (int) number(parts[i]));
                    }
                    loaded.rows.put(row.player, row);
                }
            } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
                // Edited by hand, or written by a newer version.
            }
        }
        if (loaded != null) {
            trial = loaded;
        }
    }

    private static Act act(String count) {
        return Act.valueOf(count.substring(0, Math.max(0, count.indexOf('='))));
    }

    private static long number(String count) {
        return Math.max(0L, Long.parseLong(count.substring(count.indexOf('=') + 1)));
    }
}
