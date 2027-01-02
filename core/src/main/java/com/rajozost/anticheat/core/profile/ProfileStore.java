package com.rajozost.anticheat.core.profile;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Every player's {@link ProfileTotals} in one file ({@code profiles.dat}, about 100 bytes per player), all in memory so a
 * player can be compared with the whole server. Not thread-safe: one thread (the history thread) owns it.
 *
 * <p>Format (big-endian): magic {@code ACPR}, version, count, then per player UUID, name, last millis, sessions, hits,
 * the reach buckets, combat clicks and combat attacks; from version 2 combat ticks, aim buckets and knockbacks; from
 * version 3 the sessions with a ping and their summed median ping in ms; from version 4 the fast and near-tight click
 * windows (no longer counted); from version 5 the timed heals (AutoPotC); from version 6 the outcome counters (F7: fight
 * clicks and attacks by distance, speed and angle); from version 7 AimP's reflex windows and scores;
 * from version 8 what the fights showed over the sessions (BacktrackJ): whether there is any, and its three numbers.
 */
public final class ProfileStore {

    static final int MAGIC = 0x41435052; // "ACPR"
    static final int VERSION = 8;
    /** Fewest hits before a player's shares are compared with others. */
    public static final long MIN_HITS = 300L;
    /** Knockbacks a player needs before its knockback share is compared. */
    public static final long MIN_KNOCKBACKS = 50L;

    /** Reflex windows a player needs before its mean score is compared: about an hour of fights. */
    public static final long MIN_REFLEX_WINDOWS = 50L;

    /**
     * Most players kept, as in {@link com.rajozost.anticheat.core.alt.AltStore}: beyond it the longest-unseen profile
     * is dropped when a new player arrives, so a server that has seen very many names (or a name-spamming bot on
     * offline mode) cannot grow the file and heap without bound. Combat profiles only; bans and history are elsewhere.
     */
    public static final int MAX_RECORDS = 50_000;

    private final File file;
    private final Map<UUID, ProfileTotals> players = new HashMap<>();
    private final Map<String, UUID> byName = new HashMap<>();
    private boolean dirty;

    public ProfileStore(File file) {
        this.file = file;
    }

    /** Reads the file if it exists; returns the number of players. */
    public int load() throws IOException {
        players.clear();
        byName.clear();
        if (!file.isFile()) {
            return 0;
        }
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            if (in.readInt() != MAGIC) {
                throw new IOException("not a profile file");
            }
            int version = in.readUnsignedByte();
            if (version < 1 || version > VERSION) {
                throw new IOException("unknown profile version " + version);
            }
            int count = in.readInt();
            for (int i = 0; i < count; i++) {
                UUID id = new UUID(in.readLong(), in.readLong());
                ProfileTotals t = new ProfileTotals();
                t.name = in.readUTF();
                t.lastMillis = in.readLong();
                t.sessions = in.readLong();
                t.hits = in.readLong();
                int buckets = in.readUnsignedByte();
                for (int b = 0; b < buckets; b++) {
                    long v = in.readLong();
                    if (b < CombatProfile.BUCKETS) {
                        t.reach[b] = v;
                    }
                }
                t.combatClicks = in.readLong();
                t.combatAttacks = in.readLong();
                if (version >= 2) {
                    t.combatTicks = in.readLong();
                    int aims = in.readUnsignedByte();
                    for (int b = 0; b < aims; b++) {
                        long v = in.readLong();
                        if (b < CombatProfile.AIM_BUCKETS) {
                            t.aim[b] = v;
                        }
                    }
                    t.knockbacks = in.readLong();
                    t.knockbackTaken = in.readDouble();
                }
                if (version >= 3) {
                    t.pingSessions = in.readLong();
                    t.pingMillisSum = in.readLong();
                }
                if (version >= 4) {
                    t.fastClickWindows = in.readLong();
                    t.nearTightClickWindows = in.readLong();
                }
                if (version >= 5) {
                    t.heals = in.readLong();
                    t.reflexHeals = in.readLong();
                }
                if (version >= 6) {
                    readBuckets(in, t.distanceClicks, t.distanceHits);
                    readBuckets(in, t.speedClicks, t.speedHits);
                    readBuckets(in, t.angleClicks, t.angleHits);
                }
                if (version >= 7) {
                    t.reflexWindows = in.readLong();
                    t.reflexScores = in.readDouble();
                }
                if (version >= 8 && in.readBoolean()) {
                    t.suspicion = new Suspicion(in.readDouble(), in.readDouble(), in.readLong());
                }
                put(id, t);
            }
        } catch (EOFException e) {
            throw new IOException("profile file cut short after " + players.size() + " players");
        }
        trimToCap();
        return players.size();
    }

    /**
     * Brings the store within {@link #MAX_RECORDS}, keeping the most recently seen profiles. Covers a file written by
     * an older build with no cap, or a lowered cap: the excess is dropped in one pass and the store marked dirty, so
     * the next {@link #save()} also shrinks the file. One sort, so the cost is bounded by the file size.
     */
    private void trimToCap() {
        int excess = players.size() - MAX_RECORDS;
        if (excess <= 0) {
            return;
        }
        List<Map.Entry<UUID, ProfileTotals>> byAge = new ArrayList<>(players.entrySet());
        byAge.sort(Comparator.comparingLong(e -> e.getValue().lastMillis));
        for (int i = 0; i < excess; i++) {
            UUID id = byAge.get(i).getKey();
            ProfileTotals t = players.remove(id);
            byName.remove(t.name.toLowerCase(Locale.ROOT), id);
        }
        dirty = true;
    }

    private static void readBuckets(DataInputStream in, long[] clicks, long[] hits) throws IOException {
        int n = in.readUnsignedByte();
        for (int b = 0; b < n; b++) {
            long c = in.readLong();
            long h = in.readLong();
            if (b < clicks.length) {
                clicks[b] = c;
                hits[b] = h;
            }
        }
    }

    private static void writeBuckets(DataOutputStream out, long[] clicks, long[] hits) throws IOException {
        out.writeByte(clicks.length);
        for (int b = 0; b < clicks.length; b++) {
            out.writeLong(clicks[b]);
            out.writeLong(hits[b]);
        }
    }

    /**
     * The player's outcome score (F7) against every other stored player of a similar ping ({@link OutcomeScore}).
     * O(players).
     */
    public OutcomeScore outcome(UUID self, ProfileTotals player) {
        return OutcomeScore.of(self, player, players);
    }

    /** Adds one session's counters. */
    public void add(UUID id, String name, long millis, ProfileTotals session) {
        ProfileTotals t = players.get(id);
        if (t == null) {
            while (players.size() >= MAX_RECORDS) {
                evictLongestUnseen();
            }
            t = new ProfileTotals();
            players.put(id, t);
        } else if (!t.name.equalsIgnoreCase(name)) {
            byName.remove(t.name.toLowerCase(Locale.ROOT), id);
        }
        t.name = name;
        t.lastMillis = Math.max(t.lastMillis, millis);
        t.add(session);
        byName.put(name.toLowerCase(Locale.ROOT), id);
        dirty = true;
    }

    /** Drops the profile not seen for the longest, to stay within {@link #MAX_RECORDS}. */
    private void evictLongestUnseen() {
        UUID oldest = null;
        long oldestMillis = Long.MAX_VALUE;
        for (Map.Entry<UUID, ProfileTotals> e : players.entrySet()) {
            // Pick the first entry unconditionally, so one is always chosen even if every lastMillis is Long.MAX_VALUE
            // (a corrupt file); otherwise the caller's loop would never make progress.
            if (oldest == null || e.getValue().lastMillis < oldestMillis) {
                oldestMillis = e.getValue().lastMillis;
                oldest = e.getKey();
            }
        }
        if (oldest != null) {
            ProfileTotals t = players.remove(oldest);
            byName.remove(t.name.toLowerCase(Locale.ROOT), oldest);
        }
    }

    private void put(UUID id, ProfileTotals t) {
        players.put(id, t);
        byName.put(t.name.toLowerCase(Locale.ROOT), id);
    }

    /** Copy of a player's totals by name (any case) or UUID, or null. */
    public ProfileTotals find(String nameOrUuid) {
        UUID id = byName.get(nameOrUuid.toLowerCase(Locale.ROOT));
        if (id == null) {
            try {
                id = UUID.fromString(nameOrUuid);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        ProfileTotals t = players.get(id);
        return t == null ? null : t.copy();
    }

    public UUID id(String nameOrUuid) {
        UUID id = byName.get(nameOrUuid.toLowerCase(Locale.ROOT));
        if (id != null) {
            return id;
        }
        try {
            id = UUID.fromString(nameOrUuid);
        } catch (IllegalArgumentException e) {
            return null;
        }
        return players.containsKey(id) ? id : null;
    }

    /** How the server's other players compare with {@code share}: counts of players with at least {@link #MIN_HITS}. */
    public static final class Rank {
        /** Compared players (with enough hits), the player itself excluded. */
        public int players;
        /** Of those, how many have a lower share. */
        public int below;

        /** Percentile 0-100, or -1 with fewer than 10 other players. */
        public int percentile() {
            return players < 10 ? -1 : (int) Math.round(100.0D * below / players);
        }
    }

    /** Rank of a far share (hits at 2.8 blocks or more) among all stored players except {@code self}. */
    public Rank rankFarShare(UUID self, double share) {
        return rank(self, share, Metric.FAR);
    }

    /** Rank of an accuracy (hits per click) among all stored players except {@code self}. */
    public Rank rankAccuracy(UUID self, double accuracy) {
        return rank(self, accuracy, Metric.ACCURACY);
    }

    /** Rank of a share of hits aimed at the centre among players with at least {@link #MIN_HITS} measured hits. */
    public Rank rankCentre(UUID self, double share) {
        return rank(self, share, Metric.CENTRE);
    }

    /** Rank of a combat click rate among players with at least {@link #MIN_HITS} hits. */
    public Rank rankCps(UUID self, double cps) {
        return rank(self, cps, Metric.CPS);
    }

    /** Rank of a knockback share among players with at least {@link #MIN_KNOCKBACKS} knockbacks. */
    public Rank rankKnockback(UUID self, double share) {
        return rank(self, share, Metric.KNOCKBACK);
    }

    /** Rank of a mean reflex score among players with at least {@link #MIN_REFLEX_WINDOWS} windows. */
    public Rank rankReflexes(UUID self, double mean) {
        return rank(self, mean, Metric.REFLEXES);
    }

    private enum Metric { FAR, ACCURACY, CENTRE, CPS, KNOCKBACK, REFLEXES }

    private static double value(ProfileTotals t, Metric m) {
        switch (m) {
            case FAR:
                return t.hits < MIN_HITS ? Double.NaN : t.farShare();
            case ACCURACY:
                return t.hits < MIN_HITS ? Double.NaN : t.accuracy();
            case CENTRE:
                return t.aimed() < MIN_HITS ? Double.NaN : t.centreShare();
            case CPS:
                return t.hits < MIN_HITS ? Double.NaN : t.combatCps();
            case REFLEXES:
                return t.reflexWindows < MIN_REFLEX_WINDOWS ? Double.NaN : t.reflexMean();
            default:
                return t.knockbacks < MIN_KNOCKBACKS ? Double.NaN : t.knockbackShare();
        }
    }

    private Rank rank(UUID self, double value, Metric metric) {
        Rank r = new Rank();
        if (value != value) {
            return r;
        }
        for (Map.Entry<UUID, ProfileTotals> e : players.entrySet()) {
            if (e.getKey().equals(self)) {
                continue;
            }
            double other = value(e.getValue(), metric);
            if (other != other) {
                continue;
            }
            r.players++;
            if (other < value) {
                r.below++;
            }
        }
        return r;
    }

    /** Drops players not seen since {@code cutoffMillis}; returns how many. */
    public int purge(long cutoffMillis) {
        int n = 0;
        for (Iterator<Map.Entry<UUID, ProfileTotals>> it = players.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, ProfileTotals> e = it.next();
            if (e.getValue().lastMillis < cutoffMillis) {
                byName.remove(e.getValue().name.toLowerCase(Locale.ROOT), e.getKey());
                it.remove();
                n++;
            }
        }
        dirty |= n > 0;
        return n;
    }

    /** Writes the file if anything changed (atomic replace). */
    public void save() throws IOException {
        if (!dirty) {
            return;
        }
        File dir = file.getAbsoluteFile().getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("cannot create " + dir);
        }
        File tmp = new File(file.getPath() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
            out.writeInt(MAGIC);
            out.writeByte(VERSION);
            out.writeInt(players.size());
            for (Map.Entry<UUID, ProfileTotals> e : players.entrySet()) {
                ProfileTotals t = e.getValue();
                out.writeLong(e.getKey().getMostSignificantBits());
                out.writeLong(e.getKey().getLeastSignificantBits());
                out.writeUTF(t.name);
                out.writeLong(t.lastMillis);
                out.writeLong(t.sessions);
                out.writeLong(t.hits);
                out.writeByte(CombatProfile.BUCKETS);
                for (long v : t.reach) {
                    out.writeLong(v);
                }
                out.writeLong(t.combatClicks);
                out.writeLong(t.combatAttacks);
                out.writeLong(t.combatTicks);
                out.writeByte(CombatProfile.AIM_BUCKETS);
                for (long v : t.aim) {
                    out.writeLong(v);
                }
                out.writeLong(t.knockbacks);
                out.writeDouble(t.knockbackTaken);
                out.writeLong(t.pingSessions);
                out.writeLong(t.pingMillisSum);
                out.writeLong(t.fastClickWindows);
                out.writeLong(t.nearTightClickWindows);
                out.writeLong(t.heals);
                out.writeLong(t.reflexHeals);
                writeBuckets(out, t.distanceClicks, t.distanceHits);
                writeBuckets(out, t.speedClicks, t.speedHits);
                writeBuckets(out, t.angleClicks, t.angleHits);
                out.writeLong(t.reflexWindows);
                out.writeDouble(t.reflexScores);
                out.writeBoolean(t.suspicion != null);
                if (t.suspicion != null) {
                    out.writeDouble(t.suspicion.earlier);
                    out.writeDouble(t.suspicion.last);
                    out.writeLong(t.suspicion.millis);
                }
            }
        }
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        dirty = false;
    }
}
