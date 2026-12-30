package com.rajozost.anticheat.core.history;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Everything one player was flagged for across sessions: totals per check and the most recent {@link #RECENT}
 * entries (flags, those of one kind in a fight together, and bans). Bounded: one stat per check ID and a fixed ring of entries. Not thread-safe; owned by
 * {@link HistoryStore}'s thread, which hands other threads a {@link #copy()}.
 */
public final class PlayerHistory {

    /** Recent entries kept per player. */
    public static final int RECENT = 100;
    /** Flags of one kind share an entry until none came for this long. */
    public static final long SAME_FIGHT_MILLIS = 5 * 60_000L;
    /** Pseudo check ID of a ban entry. */
    public static final String BAN = "BAN";
    static final int MAGIC = 0x41434849; // "ACHI"
    static final int VERSION = 3;
    /** Up to version 2 every flag had its own entry. */
    static final int VERSION_SINGLE = 2;
    /** Version 1 files (no cheat rating) are still read. */
    static final int VERSION_NO_RATING = 1;
    private static final int DETAIL_MAX = 256;
    /** Percentages that notes had until 2026-12-27 ("flag 95% certain, player 77%"); left out when read. */
    private static final Pattern CHANCES = Pattern.compile(", (?:flag \\d+% certain|player \\d+%)");

    /** Totals of one check for this player. */
    public static final class CheckStat {
        public int failed;
        public int confirmed;
        /** Highest per-session count (the {@code xN} of an alert) ever reached. */
        public int maxCount;
        /** Furthest beyond the limit ever (the check's own unit, e.g. blocks of reach). */
        public double maxMagnitude;
        public long lastMillis;

        CheckStat copy() {
            CheckStat c = new CheckStat();
            c.failed = failed;
            c.confirmed = confirmed;
            c.maxCount = maxCount;
            c.maxMagnitude = maxMagnitude;
            c.lastMillis = lastMillis;
            return c;
        }

        void add(CheckStat o) {
            failed += o.failed;
            confirmed += o.confirmed;
            maxCount = Math.max(maxCount, o.maxCount);
            maxMagnitude = Math.max(maxMagnitude, o.maxMagnitude);
            lastMillis = Math.max(lastMillis, o.lastMillis);
        }
    }

    /** Failed attacks of one kind, with the newest one's evidence, or a ban. Immutable. */
    public static final class Entry {
        /** When the newest and the first of its flags came. */
        public final long millis;
        public final long firstMillis;
        /** How many flags it stands for. */
        public final int times;
        public final String check;
        public final int count;
        public final boolean confirmed;
        /** How far beyond the limit (the check's own unit), 0 for a ban. */
        public final double magnitude;
        /** Round trip in ms, or -1 if unknown. */
        public final int pingMs;
        public final String detail;
        /** What staff read it as; null for one read from a file, which takes no more flags. */
        final String kind;

        Entry(long millis, long firstMillis, int times, String kind, String check, int count, boolean confirmed, double magnitude,
              int pingMs, String detail) {
            this.millis = millis;
            this.firstMillis = firstMillis;
            this.times = times;
            this.kind = kind;
            this.check = check;
            this.count = count;
            this.confirmed = confirmed;
            this.magnitude = magnitude;
            this.pingMs = pingMs;
            this.detail = detail;
        }

        public boolean ban() {
            return BAN.equals(check);
        }
    }

    public final UUID player;
    String name;
    long firstMillis;
    long lastMillis;
    long failed;
    long confirmed;
    int bans;
    /** Highest cheat rating (percent) at any flag, and when it was reached. */
    int peakRating;
    long peakRatingMillis;
    /** Format version this was read from (rest of the file follows it); {@link #VERSION} for a new one. */
    private int fileVersion = VERSION;
    private final Map<String, CheckStat> checks = new LinkedHashMap<>();
    private final Entry[] recent = new Entry[RECENT];
    private int head; // next write index
    private int size;

    PlayerHistory(UUID player, String name) {
        this.player = player;
        this.name = name;
    }

    /**
     * @param rating the cheat rating (percent) after this flag, or -1 if unknown
     * @param kind   flags of the same kind in one fight share an entry; null for an entry of its own
     */
    void record(long millis, String name, String check, int count, boolean confirmed, double magnitude, int pingMs,
                String detail, int rating, String kind) {
        touch(millis, name);
        if (rating >= 0 && rating >= peakRating) {
            peakRating = rating;
            peakRatingMillis = millis;
        }
        failed++;
        CheckStat stat = checks.get(check);
        if (stat == null) {
            stat = new CheckStat();
            checks.put(check, stat);
        }
        stat.failed++;
        if (confirmed) {
            stat.confirmed++;
            this.confirmed++;
        }
        stat.maxCount = Math.max(stat.maxCount, count);
        stat.maxMagnitude = Math.max(stat.maxMagnitude, magnitude);
        stat.lastMillis = millis;
        Entry same = kind == null ? null : takeOut(kind, millis);
        add(new Entry(millis, same == null ? millis : same.firstMillis, same == null ? 1 : same.times + 1, kind, check,
                count, confirmed || same != null && same.confirmed, magnitude, pingMs, clip(detail)));
    }

    /** Removes and returns the entry of this kind in the fight going on, or null. Newest first, so the scan is short. */
    private Entry takeOut(String kind, long millis) {
        for (int i = 1; i <= size; i++) {
            Entry e = recent[(head - i + RECENT) % RECENT];
            if (e.ban() || millis - e.millis > SAME_FIGHT_MILLIS) {
                return null;
            }
            if (kind.equals(e.kind)) {
                for (int j = i; j > 1; j--) {
                    recent[(head - j + RECENT) % RECENT] = recent[(head - j + 1 + RECENT) % RECENT];
                }
                head = (head - 1 + RECENT) % RECENT;
                recent[head] = null;
                size--;
                return e;
            }
        }
        return null;
    }

    void recordBan(long millis, String name, String reason) {
        touch(millis, name);
        bans++;
        add(new Entry(millis, millis, 1, null, BAN, 0, true, 0.0D, -1, clip(reason)));
    }

    /** Staff took the bans back: the next one is the first again. The entries stay. False if there were none. */
    boolean forgiveBans() {
        boolean any = bans > 0;
        bans = 0;
        return any;
    }

    /** Puts what the file held, once it can be read, before what was recorded since. */
    void putBefore(PlayerHistory older) {
        firstMillis = older.firstMillis == 0 ? firstMillis : older.firstMillis;
        lastMillis = Math.max(lastMillis, older.lastMillis);
        failed += older.failed;
        confirmed += older.confirmed;
        bans += older.bans;
        if (older.peakRating > peakRating) {
            peakRating = older.peakRating;
            peakRatingMillis = older.peakRatingMillis;
        }
        for (Map.Entry<String, CheckStat> e : older.checks.entrySet()) {
            CheckStat mine = checks.get(e.getKey());
            if (mine == null) {
                checks.put(e.getKey(), e.getValue().copy());
            } else {
                mine.add(e.getValue());
            }
        }
        List<Entry> newer = recent();
        System.arraycopy(older.recent, 0, recent, 0, RECENT);
        head = older.head;
        size = older.size;
        for (int i = newer.size() - 1; i >= 0; i--) {
            add(newer.get(i));
        }
    }

    private void touch(long millis, String name) {
        if (firstMillis == 0) {
            firstMillis = millis;
        }
        lastMillis = Math.max(lastMillis, millis);
        if (name != null) {
            this.name = name;
        }
    }

    private void add(Entry e) {
        recent[head] = e;
        head = (head + 1) % RECENT;
        size = Math.min(size + 1, RECENT);
    }

    private static String clip(String s) {
        if (s == null) {
            return "";
        }
        return s.length() <= DETAIL_MAX ? s : s.substring(0, DETAIL_MAX);
    }

    public String name() {
        return name;
    }

    public long firstMillis() {
        return firstMillis;
    }

    public long lastMillis() {
        return lastMillis;
    }

    public long failed() {
        return failed;
    }

    /** Highest cheat rating in percent ever stored (0 if none). */
    public int peakRating() {
        return peakRating;
    }

    public long peakRatingMillis() {
        return peakRatingMillis;
    }

    public long confirmed() {
        return confirmed;
    }

    public int bans() {
        return bans;
    }

    /** Per check ID, most recently failed first. */
    public List<Map.Entry<String, CheckStat>> checks() {
        List<Map.Entry<String, CheckStat>> list = new ArrayList<>(checks.entrySet());
        list.sort((a, b) -> Long.compare(b.getValue().lastMillis, a.getValue().lastMillis));
        return list;
    }

    /** Recent entries, newest first. */
    public List<Entry> recent() {
        List<Entry> list = new ArrayList<>(size);
        for (int i = 1; i <= size; i++) {
            list.add(recent[(head - i + RECENT) % RECENT]);
        }
        return Collections.unmodifiableList(list);
    }

    /** Deep copy for another thread. */
    public PlayerHistory copy() {
        PlayerHistory c = new PlayerHistory(player, name);
        c.firstMillis = firstMillis;
        c.lastMillis = lastMillis;
        c.failed = failed;
        c.confirmed = confirmed;
        c.bans = bans;
        c.peakRating = peakRating;
        c.peakRatingMillis = peakRatingMillis;
        for (Map.Entry<String, CheckStat> e : checks.entrySet()) {
            c.checks.put(e.getKey(), e.getValue().copy());
        }
        System.arraycopy(recent, 0, c.recent, 0, RECENT);
        c.head = head;
        c.size = size;
        return c;
    }

    // ---- binary format (big-endian): header, checks, recent entries oldest first ----------------------------------

    void write(DataOutputStream out) throws IOException {
        writeHeader(out);
        out.writeShort(checks.size());
        for (Map.Entry<String, CheckStat> e : checks.entrySet()) {
            CheckStat s = e.getValue();
            out.writeUTF(e.getKey());
            out.writeInt(s.failed);
            out.writeInt(s.confirmed);
            out.writeInt(s.maxCount);
            out.writeDouble(s.maxMagnitude);
            out.writeLong(s.lastMillis);
        }
        out.writeShort(size);
        for (int i = size; i >= 1; i--) {
            Entry e = recent[(head - i + RECENT) % RECENT];
            out.writeLong(e.millis);
            out.writeUTF(e.check);
            out.writeInt(e.count);
            out.writeBoolean(e.confirmed);
            out.writeFloat((float) e.magnitude);
            out.writeInt(e.pingMs);
            out.writeUTF(e.detail);
            out.writeLong(e.firstMillis);
            out.writeInt(e.times);
        }
        out.writeByte(peakRating);
        out.writeLong(peakRatingMillis);
        out.writeByte(0); // was the rating at the last flag
    }

    private void writeHeader(DataOutputStream out) throws IOException {
        out.writeInt(MAGIC);
        out.writeByte(VERSION);
        out.writeLong(player.getMostSignificantBits());
        out.writeLong(player.getLeastSignificantBits());
        out.writeUTF(name);
        out.writeLong(firstMillis);
        out.writeLong(lastMillis);
        out.writeLong(failed);
        out.writeLong(confirmed);
        out.writeInt(bans);
    }

    /** Reads the header only (index building); checks and entries stay empty. */
    static PlayerHistory readHeader(DataInputStream in) throws IOException {
        if (in.readInt() != MAGIC) {
            throw new IOException("not a history file");
        }
        int version = in.readUnsignedByte();
        if (version < VERSION_NO_RATING || version > VERSION) {
            throw new IOException("unknown history version " + version);
        }
        PlayerHistory h = new PlayerHistory(new UUID(in.readLong(), in.readLong()), in.readUTF());
        h.fileVersion = version;
        h.firstMillis = in.readLong();
        h.lastMillis = in.readLong();
        h.failed = in.readLong();
        h.confirmed = in.readLong();
        h.bans = in.readInt();
        return h;
    }

    static PlayerHistory read(DataInputStream in) throws IOException {
        PlayerHistory h = readHeader(in);
        int version = h.fileVersion;
        int checks = in.readUnsignedShort();
        for (int i = 0; i < checks; i++) {
            String id = in.readUTF();
            CheckStat s = new CheckStat();
            s.failed = in.readInt();
            s.confirmed = in.readInt();
            s.maxCount = in.readInt();
            s.maxMagnitude = in.readDouble();
            s.lastMillis = in.readLong();
            h.checks.put(id, s);
        }
        int entries = in.readUnsignedShort();
        for (int i = 0; i < entries; i++) {
            h.add(readEntry(in, version));
        }
        if (version > VERSION_NO_RATING) {
            h.peakRating = in.readUnsignedByte();
            h.peakRatingMillis = in.readLong();
            in.readUnsignedByte(); // was the rating at the last flag
        }
        return h;
    }

    private static Entry readEntry(DataInputStream in, int version) throws IOException {
        long millis = in.readLong();
        String check = in.readUTF();
        int count = in.readInt();
        boolean confirmed = in.readBoolean();
        double magnitude = in.readFloat();
        int pingMs = in.readInt();
        String detail = CHANCES.matcher(in.readUTF()).replaceAll("");
        boolean single = version <= VERSION_SINGLE;
        long firstMillis = single ? millis : in.readLong();
        int times = single ? 1 : in.readInt();
        return new Entry(millis, firstMillis, times, null, check, count, confirmed, magnitude, pingMs, detail);
    }
}
