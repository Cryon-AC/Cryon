package com.rajozost.anticheat.core.punish;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Ban-wave queue ({@code punishment.ban-wave}): an auto-ban verdict is not executed at once but queued, and every
 * queued ban runs together at the next wave. A cheater then cannot tell which module (or which moment) got them
 * banned, and keeps cheating (and adding evidence) until the wave. Waves come every {@code interval} plus a random
 * {@code 0..jitter}, so the time is not predictable either. A ban queued less than {@code minQueue} before a wave waits
 * for the next one.
 *
 * <p>One entry per player (a second verdict while queued only updates the reason). Thread-safe (synchronized; a
 * handful of entries, touched only at a verdict, a wave or a command). Persisted as text by the platform through
 * {@link #encode()} / {@link #decode}, so a restart keeps the queue and the time of the next wave.
 */
public final class BanWave {

    /** One queued ban: everything the platform needs to execute it later, also after a restart. */
    public static final class Entry {
        public final UUID player;
        public final String name;
        /** The check whose verdict queued the ban ({@code {check}}), or {@code Manual}. */
        public final String trigger;
        public final int vl;
        /** Why ({@code {reason}}), e.g. {@code score 104: ReachA 60, AimP 44}. */
        public final String summary;
        /** Evidence of the last violation ({@code {detail}}). */
        public final String detail;
        /** The last violation for staff, e.g. {@code ReachA: ray 3.41 > 3.0, ping 80ms}. */
        public final String last;
        /** Auto-bans of the player carried out this uptime when this one was decided (a lower bound for escalation). */
        public final int priorBans;
        /** Wall-clock time the ban was queued. */
        public final long queuedAt;
        /** Who queued it: {@code Cryon} or the staff member. */
        public final String by;
        /** ID of the rule whose verdict it was; empty for a ban by hand and one queued before 2026-12-30. */
        public final String rule;

        public Entry(UUID player, String name, String trigger, int vl, String summary, String detail, String last,
                     int priorBans, long queuedAt, String by, String rule) {
            this.player = player;
            this.name = clean(name);
            this.trigger = clean(trigger);
            this.vl = vl;
            this.summary = clean(summary);
            this.detail = clean(detail);
            this.last = clean(last);
            this.priorBans = Math.max(0, priorBans);
            this.queuedAt = queuedAt;
            this.by = clean(by);
            this.rule = clean(rule);
        }
    }

    /** Default {@code punishment.ban-wave.interval-minutes}. */
    public static final long DEFAULT_INTERVAL_MINUTES = 60L;
    /** Default {@code punishment.ban-wave.random-minutes}. */
    public static final long DEFAULT_JITTER_MINUTES = 30L;
    /** Default {@code punishment.ban-wave.min-queue-minutes}. */
    public static final long DEFAULT_MIN_QUEUE_MINUTES = 10L;
    /** Upper bound on queued players; a full queue executes the new ban at once instead of losing it. */
    public static final int MAX_ENTRIES = 1000;

    private static final String HEADER = "actbanwave 1";

    private final Map<UUID, Entry> entries = new LinkedHashMap<>();
    private long nextWave;
    private long intervalMillis = TimeUnit.MINUTES.toMillis(DEFAULT_INTERVAL_MINUTES);
    private long jitterMillis = TimeUnit.MINUTES.toMillis(DEFAULT_JITTER_MINUTES);
    private long minQueueMillis = TimeUnit.MINUTES.toMillis(DEFAULT_MIN_QUEUE_MINUTES);

    /** Sets the schedule; a next wave further away than the new interval allows is moved closer. */
    public synchronized void configure(long intervalMinutes, long jitterMinutes, long minQueueMinutes, long now,
                                       double random) {
        intervalMillis = TimeUnit.MINUTES.toMillis(Math.max(1L, intervalMinutes));
        jitterMillis = TimeUnit.MINUTES.toMillis(Math.max(0L, jitterMinutes));
        minQueueMillis = TimeUnit.MINUTES.toMillis(Math.max(0L, minQueueMinutes));
        if (nextWave <= 0L || nextWave - now > intervalMillis + jitterMillis) {
            schedule(now, random);
        }
    }

    /** Next wave at {@code now + interval + random * jitter} ({@code random} in [0, 1)). */
    public synchronized long schedule(long now, double random) {
        nextWave = now + intervalMillis + (long) (Math.max(0.0D, Math.min(1.0D, random)) * jitterMillis);
        return nextWave;
    }

    public synchronized long nextWave() {
        return nextWave;
    }

    /**
     * Queues a ban. Returns false when the queue is full (the caller bans at once). A player already queued keeps the
     * original queue time (so they are not pushed to a later wave) but gets the newest reason.
     */
    public synchronized boolean add(Entry e) {
        Entry old = entries.get(e.player);
        if (old != null) {
            entries.put(e.player, new Entry(e.player, e.name, e.trigger, e.vl, e.summary, e.detail, e.last,
                    Math.max(old.priorBans, e.priorBans), old.queuedAt, e.by, e.rule));
            return true;
        }
        if (entries.size() >= MAX_ENTRIES) {
            return false;
        }
        entries.put(e.player, e);
        return true;
    }

    public synchronized boolean contains(UUID player) {
        return entries.containsKey(player);
    }

    /** Removes the player by UUID or (case-insensitive) name; returns the entry, or null. */
    public synchronized Entry remove(String nameOrUuid) {
        Iterator<Entry> it = entries.values().iterator();
        while (it.hasNext()) {
            Entry e = it.next();
            if (e.name.equalsIgnoreCase(nameOrUuid) || e.player.toString().equalsIgnoreCase(nameOrUuid)) {
                it.remove();
                return e;
            }
        }
        return null;
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized List<Entry> entries() {
        return new ArrayList<>(entries.values());
    }

    public synchronized List<Entry> clear() {
        List<Entry> all = new ArrayList<>(entries.values());
        entries.clear();
        return all;
    }

    /**
     * Called periodically: once the wave is due, returns the bans to run (queued at least {@code min-queue} before
     * now) and schedules the next wave; null while the wave is not due. A due wave with nothing ripe still moves the
     * schedule on, so a ban queued just after an empty wave waits a full interval.
     */
    public synchronized List<Entry> poll(long now, double random) {
        if (nextWave <= 0L) {
            schedule(now, random);
            return null;
        }
        if (now < nextWave) {
            return null;
        }
        schedule(now, random);
        return takeRipe(now);
    }

    /** {@code /ac banwave run}: every queued ban now, regardless of min-queue; the schedule is kept. */
    public synchronized List<Entry> runNow() {
        return clear();
    }

    private List<Entry> takeRipe(long now) {
        List<Entry> due = new ArrayList<>();
        Iterator<Entry> it = entries.values().iterator();
        while (it.hasNext()) {
            Entry e = it.next();
            if (now - e.queuedAt >= minQueueMillis) {
                due.add(e);
                it.remove();
            }
        }
        return due;
    }

    // ---- persistence ------------------------------------------------------------------------------------------------

    /** One line per value: header, {@code next <millis>}, then one tab-separated line per entry. */
    public synchronized String encode() {
        StringBuilder b = new StringBuilder(64 + entries.size() * 128);
        b.append(HEADER).append('\n').append("next\t").append(nextWave).append('\n');
        for (Entry e : entries.values()) {
            b.append("ban\t").append(e.player).append('\t').append(e.name).append('\t').append(e.trigger)
                    .append('\t').append(e.vl).append('\t').append(e.priorBans).append('\t').append(e.queuedAt)
                    .append('\t').append(e.by).append('\t').append(e.summary).append('\t').append(e.detail)
                    .append('\t').append(e.last).append('\t').append(e.rule).append('\n');
        }
        return b.toString();
    }

    /** Replaces the queue with {@code text} from {@link #encode()}; malformed lines are skipped. Returns the count. */
    public synchronized int decode(String text) {
        entries.clear();
        if (text == null) {
            return 0;
        }
        String[] lines = text.split("\n");
        if (lines.length == 0 || !lines[0].trim().equals(HEADER)) {
            return 0;
        }
        for (int i = 1; i < lines.length; i++) {
            String[] f = lines[i].split("\t", -1);
            try {
                if (f.length == 2 && f[0].equals("next")) {
                    nextWave = Long.parseLong(f[1].trim());
                } else if ((f.length == 11 || f.length == 12) && f[0].equals("ban") && entries.size() < MAX_ENTRIES) {
                    Entry e = new Entry(UUID.fromString(f[1]), f[2], f[3], Integer.parseInt(f[4]), f[8], f[9],
                            f[10], Integer.parseInt(f[5]), Long.parseLong(f[6]), f[7],
                            f.length == 12 ? f[11] : "");
                    entries.put(e.player, e);
                }
            } catch (IllegalArgumentException ignored) {
                // Malformed line (hand-edited file): skipped.
            }
        }
        return entries.size();
    }

    /** Tabs and line breaks would break the file format; never null. */
    static String clean(String s) {
        if (s == null) {
            return "";
        }
        if (s.indexOf('\t') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0) {
            return s;
        }
        return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    /** {@code 1 t 5 min}, {@code 12 min}, {@code < 1 min}. */
    public static String duration(long millis) {
        long minutes = Math.max(0L, TimeUnit.MILLISECONDS.toMinutes(millis + 59_999L));
        if (millis <= 0L) {
            return "now";
        }
        if (minutes < 60L) {
            return minutes + " min";
        }
        long h = minutes / 60L;
        long m = minutes % 60L;
        return h + " h" + (m == 0L ? "" : String.format(Locale.ROOT, " %d min", m));
    }
}
