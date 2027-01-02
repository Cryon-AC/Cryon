package com.rajozost.anticheat.core.history;

import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.util.BrokenFile;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Violation history on disk: one small file per flagged player ({@code <uuid>.achist}) and an in-memory index (name,
 * last flag, totals) of every file, so lookups work for offline players. Violations go to a cached
 * {@link PlayerHistory} that {@link #flush()} writes later; the cache is bounded and drops clean, idle players.
 * Files whose last flag is older than the retention are deleted by {@link #purge}. Not thread-safe: every method
 * must run on the one thread that owns the store (never the main thread, it does file IO).
 */
public final class HistoryStore {

    static final String SUFFIX = ".achist";
    /** Cached players beyond this are written and dropped, least recently used first. */
    static final int CACHE_MAX = 256;

    /** One indexed player, without checks and entries. */
    private static final class Summary {
        final UUID player;
        final String name;
        final long lastMillis;

        Summary(PlayerHistory h) {
            player = h.player;
            name = h.name;
            lastMillis = h.lastMillis;
        }
    }

    private final File dir;
    private final Map<UUID, Summary> index = new HashMap<>();
    private final Map<String, UUID> byName = new HashMap<>();
    /** Access order: the eldest is the least recently used. */
    private final LinkedHashMap<UUID, PlayerHistory> cache = new LinkedHashMap<>(64, 0.75f, true);
    private final Map<UUID, Long> touched = new HashMap<>();
    private final Set<UUID> dirty = new HashSet<>();
    /** Cached players whose file could not be read: what it holds is put before theirs when it is written. */
    private final Set<UUID> unread = new HashSet<>();
    /** For the next {@link #flush}. */
    private final List<String> problems = new ArrayList<>();

    public HistoryStore(File dir) {
        this.dir = dir;
    }

    /** Builds the index from the files' headers. Returns the number of players, or -1 if the folder is unusable. */
    public int load(List<String> problems) {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            problems.add("cannot create " + dir);
            return -1;
        }
        File[] files = dir.listFiles((d, n) -> n.endsWith(SUFFIX));
        if (files == null) {
            return 0;
        }
        for (File f : files) {
            try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 512))) {
                index(PlayerHistory.readHeader(in));
            } catch (IOException e) {
                problems.add(f.getName() + ": " + e.getMessage());
            }
        }
        return index.size();
    }

    public void record(Violation v, long millis) {
        record(v, millis, null, -1, null);
    }

    /**
     * As above, with a note put before the evidence (severity, connection: what staff need to read it) and the
     * cheat rating in percent after this flag (-1 if unknown). Flags of the same {@code kind} (what staff read them as) in
     * one fight share an entry; null for an entry of its own.
     */
    public void record(Violation v, long millis, String note, int rating, String kind) {
        PlayerHistory h = loadOrCreate(v.player, v.playerName);
        h.record(millis, v.playerName, v.check.id(), v.count, v.confirmed, v.magnitude,
                v.pingNanos < 0 ? -1 : (int) Math.min(Integer.MAX_VALUE, v.pingNanos / 1_000_000L),
                note == null ? v.detail : "[" + note + "] " + v.detail, rating, kind);
        changed(h, millis);
    }

    public void recordBan(UUID player, String name, String reason, long millis) {
        PlayerHistory h = loadOrCreate(player, name);
        h.recordBan(millis, name, reason);
        changed(h, millis);
    }

    /**
     * Staff took a player's bans back ({@link PlayerHistory#forgiveBans}). False if there were none, or the player is not
     * known.
     */
    public boolean forgiveBans(String name, long millis) {
        UUID id = byName.get(name.toLowerCase(Locale.ROOT));
        if (id == null) {
            return false;
        }
        PlayerHistory h = loadOrCreate(id, name);
        if (!h.forgiveBans()) {
            return false;
        }
        changed(h, millis);
        return true;
    }

    private void changed(PlayerHistory h, long millis) {
        dirty.add(h.player);
        touched.put(h.player, millis);
        index(h);
    }

    private void index(PlayerHistory h) {
        Summary old = index.put(h.player, new Summary(h));
        if (old != null && !old.name.equalsIgnoreCase(h.name)) {
            byName.remove(old.name.toLowerCase(Locale.ROOT), h.player);
        }
        byName.put(h.name.toLowerCase(Locale.ROOT), h.player);
    }

    /** Copy of a player's history by name (any case) or UUID, or null if never flagged (or the file is unreadable). */
    public PlayerHistory find(String nameOrUuid) throws IOException {
        UUID id = byName.get(nameOrUuid.toLowerCase(Locale.ROOT));
        if (id == null) {
            try {
                id = UUID.fromString(nameOrUuid);
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return find(id);
    }

    public PlayerHistory find(UUID id) throws IOException {
        PlayerHistory h = cache.get(id);
        if (h == null) {
            if (!index.containsKey(id)) {
                return null;
            }
            h = readFile(id);
        }
        return h.copy();
    }

    /** Names starting with {@code prefix} (any case), for tab completion. */
    public List<String> names(String prefix, int limit) {
        String p = prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (Summary s : index.values()) {
            if (out.size() >= limit) {
                break;
            }
            if (s.name.toLowerCase(Locale.ROOT).startsWith(p)) {
                out.add(s.name);
            }
        }
        return out;
    }

    public int size() {
        return index.size();
    }

    /** Writes every changed player; drops clean players idle for {@code idleMillis}. Returns failures since the last one. */
    public List<String> flush(long now, long idleMillis) {
        for (Iterator<UUID> it = dirty.iterator(); it.hasNext(); ) {
            UUID id = it.next();
            try {
                writeFile(cache.get(id));
                it.remove();
            } catch (IOException e) {
                problems.add("cannot write " + id + ", tried again: " + e);
            }
        }
        for (Iterator<Map.Entry<UUID, PlayerHistory>> it = cache.entrySet().iterator(); it.hasNext(); ) {
            UUID id = it.next().getKey();
            Long t = touched.get(id);
            if (!dirty.contains(id) && (t == null || now - t >= idleMillis)) {
                it.remove();
                touched.remove(id);
            }
        }
        List<String> told = new ArrayList<>(problems);
        problems.clear();
        return told;
    }

    /** Deletes players whose last flag is before {@code cutoffMillis}. Returns how many were removed. */
    public int purge(long cutoffMillis) {
        int removed = 0;
        for (Iterator<Summary> it = index.values().iterator(); it.hasNext(); ) {
            Summary s = it.next();
            if (s.lastMillis >= cutoffMillis) {
                continue;
            }
            it.remove();
            byName.remove(s.name.toLowerCase(Locale.ROOT), s.player);
            cache.remove(s.player);
            dirty.remove(s.player);
            unread.remove(s.player);
            touched.remove(s.player);
            if (file(s.player).delete()) {
                removed++;
            }
        }
        return removed;
    }

    private PlayerHistory loadOrCreate(UUID id, String name) {
        PlayerHistory h = cache.get(id);
        if (h != null) {
            return h;
        }
        // Not the index: a file that could not be read at the start is not in it.
        if (file(id).exists()) {
            try {
                h = stored(id);
            } catch (IOException e) {
                unread.add(id);
                problems.add("cannot read " + id + ", tried again before it is written: " + e);
            }
        }
        if (h == null) {
            h = new PlayerHistory(id, name);
        }
        cache.put(id, h);
        evictOverflow();
        return h;
    }

    /**
     * What the player's file holds. Null if that is no history: the file is then set aside. Throws if it cannot be read,
     * which may pass (too many open files, a lock).
     */
    private PlayerHistory stored(UUID id) throws IOException {
        File file = file(id);
        byte[] bytes = Files.readAllBytes(file.toPath());
        try {
            return PlayerHistory.read(new DataInputStream(new ByteArrayInputStream(bytes)));
        } catch (IOException e) {
            problems.add(id + " is damaged (" + e + "), kept as " + BrokenFile.setAside(file));
            return null;
        }
    }

    private void evictOverflow() {
        for (Iterator<Map.Entry<UUID, PlayerHistory>> it = cache.entrySet().iterator();
             it.hasNext() && cache.size() > CACHE_MAX; ) {
            Map.Entry<UUID, PlayerHistory> e = it.next();
            if (!it.hasNext()) {
                return; // The one just asked for, about to be changed: nothing older could be written.
            }
            if (dirty.contains(e.getKey())) {
                try {
                    writeFile(e.getValue());
                    dirty.remove(e.getKey());
                } catch (IOException ex) {
                    continue; // Kept; the next flush retries.
                }
            }
            it.remove();
            touched.remove(e.getKey());
        }
    }

    private PlayerHistory readFile(UUID id) throws IOException {
        PlayerHistory h;
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(file(id))))) {
            h = PlayerHistory.read(in);
        }
        cache.put(id, h);
        evictOverflow();
        return h;
    }

    private void writeFile(PlayerHistory h) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            // The folder was removed while the server ran (an owner cleaning up, a vanished mount). Recreate it, so
            // writing resumes instead of failing once per player every flush until a restart.
            throw new IOException("cannot create " + dir);
        }
        File target = file(h.player);
        if (unread.contains(h.player)) {
            PlayerHistory older = target.exists() ? stored(h.player) : null;
            if (older != null) {
                h.putBefore(older);
            }
            unread.remove(h.player);
        }
        File tmp = new File(dir, h.player + SUFFIX + ".tmp");
        try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(tmp)))) {
            h.write(out);
        }
        try {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private File file(UUID id) {
        return new File(dir, id + SUFFIX);
    }
}
