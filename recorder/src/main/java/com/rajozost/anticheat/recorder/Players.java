package com.rajozost.anticheat.recorder;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Who is which number. The list ({@code private/players.yml}) stays on the server and is the only thing that leads from a
 * recording back to a player: the numbers and UUIDs in the recordings are made up, not computed from the real ones.
 * {@code recordings/labels.csv} says for each marked number what staff know of it, and goes along with the recordings.
 * Changed on the main thread. The text is made and written on {@code disk}, from the live list and at most once per round of
 * changes, so a join costs the same however long the list is.
 */
final class Players {

    /** What staff know of a player. */
    enum Mark { UNKNOWN, CHEAT, LEGIT }

    /** One player. */
    static final class Entry {
        private final int number;
        private final UUID recordedAs;
        private volatile String lastName;
        private volatile long seenMillis;
        private volatile Mark mark = Mark.UNKNOWN;
        private volatile long markedMillis;

        private Entry(int number, UUID recordedAs) {
            this.number = number;
            this.recordedAs = recordedAs;
        }

        /** {@code player-17}. */
        String name() {
            return "player-" + number;
        }

        /** The made-up UUID in the recordings. */
        UUID recordedAs() {
            return recordedAs;
        }

        Mark mark() {
            return mark;
        }
    }

    private final File file;
    private final File labels;
    private final Executor disk;
    private final Map<UUID, Entry> entries = new ConcurrentHashMap<>();
    /** Never recorded: {@code /recorder forget}. */
    private final Set<UUID> left = ConcurrentHashMap.newKeySet();
    /** Numbers are never used twice, so a deleted player's never points at another. */
    private volatile int next = 1;
    /** A write is waiting on {@link #disk}; it takes what changes until it starts. */
    private final AtomicBoolean waiting = new AtomicBoolean();
    /** Only when somebody was last here has changed, which can wait for the next {@link #tidy}. */
    private boolean seenLater;

    /** Reads the list. An unreadable one throws: starting over would give old numbers to new players. */
    Players(File folder, Executor disk) throws IOException {
        this.file = new File(new File(folder, "private"), "players.yml");
        this.labels = new File(new File(folder, "recordings"), "labels.csv");
        this.disk = disk;
        if (file.isFile()) {
            YamlConfiguration yaml = new YamlConfiguration();
            try {
                yaml.loadFromString(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
                read(yaml);
            } catch (org.bukkit.configuration.InvalidConfigurationException | RuntimeException e) {
                throw new IOException(file + " cannot be read", e);
            }
        }
    }

    private void read(YamlConfiguration yaml) {
        next = Math.max(1, yaml.getInt("next", 1));
        for (String id : yaml.getStringList("never-record")) {
            left.add(UUID.fromString(id));
        }
        ConfigurationSection all = yaml.getConfigurationSection("players");
        if (all == null) {
            return;
        }
        for (String id : all.getKeys(false)) {
            ConfigurationSection s = all.getConfigurationSection(id);
            Entry e = new Entry(s.getInt("number"), UUID.fromString(s.getString("recorded-as")));
            e.lastName = s.getString("name");
            e.seenMillis = s.getLong("seen");
            e.mark = Mark.valueOf(s.getString("mark", "UNKNOWN"));
            e.markedMillis = s.getLong("marked");
            entries.put(UUID.fromString(id), e);
            next = Math.max(next, e.number + 1);
        }
    }

    /** The player's number, given at the first join; null for one who is never recorded. */
    Entry join(UUID player, String name, long now) {
        if (left.contains(player)) {
            return null;
        }
        Entry e = entries.get(player);
        if (e != null && name.equals(e.lastName)) {
            e.seenMillis = now;
            seenLater = true;
            return e;
        }
        boolean isNew = e == null;
        if (isNew) {
            SecureRandom random = new SecureRandom();
            e = new Entry(next, new UUID(random.nextLong() & ~0xF000L | 0x4000L,
                    random.nextLong() & 0x3FFFFFFFFFFFFFFFL | 0x8000000000000000L));
            next = e.number + 1;
        }
        e.lastName = name;
        e.seenMillis = now;
        if (isNew) {
            entries.put(player, e);
        }
        save();
        return e;
    }

    /** Whoever was here under {@code name} last, or has that number ({@code player-17}, {@code 17}); null if nobody. */
    UUID find(String name) {
        String wanted = name.toLowerCase(Locale.ROOT);
        UUID found = null;
        long seen = Long.MIN_VALUE;
        for (Map.Entry<UUID, Entry> p : entries.entrySet()) {
            Entry e = p.getValue();
            if (wanted.equals(e.name())) {
                return p.getKey();
            }
            if (wanted.equalsIgnoreCase(e.lastName) && e.seenMillis > seen) {
                found = p.getKey();
                seen = e.seenMillis;
            }
        }
        return found;
    }

    Entry get(UUID player) {
        return entries.get(player);
    }

    void mark(UUID player, Mark mark, long now) {
        Entry e = entries.get(player);
        e.markedMillis = now;
        e.mark = mark;
        save();
    }

    /** Takes the player out of the list for good; the number (whose files the caller deletes), or null if not in it. */
    Entry forget(UUID player) {
        left.add(player);
        Entry e = entries.remove(player);
        save();
        return e;
    }

    /** False if the player was not on the list of those never recorded. */
    boolean allow(UUID player) {
        boolean was = left.remove(player);
        save();
        return was;
    }

    /** Takes out the players last here before {@code oldest}, whose recordings are all deleted by now. */
    void tidy(long oldest) {
        seenLater |= entries.values().removeIf(e -> e.seenMillis < oldest);
        finish();
    }

    /** Saves what could wait. */
    void finish() {
        if (seenLater) {
            save();
        }
    }

    int count() {
        return entries.size();
    }

    int marked(Mark mark) {
        return (int) entries.values().stream().filter(e -> e.mark == mark).count();
    }

    private void save() {
        seenLater = false;
        if (waiting.compareAndSet(false, true)) {
            disk.execute(() -> {
                waiting.set(false); // before the list is read: a change from here on gets a write of its own
                write(file, list());
                write(labels, marks());
            });
        }
    }

    /** The YAML that {@link #read} reads, by hand: the library takes far longer for a list of thousands. */
    private String list() {
        StringBuilder b = new StringBuilder(64 + 200 * entries.size());
        b.append("# Who is which number in recordings/. Never pass this file on.\n");
        b.append("never-record:").append(left.isEmpty() ? " []\n" : "\n");
        for (UUID id : left) {
            b.append("- ").append(id).append('\n');
        }
        b.append("players:").append(entries.isEmpty() ? " {}\n" : "\n");
        entries.forEach((id, e) -> b.append("  ").append(id).append(":\n    number: ").append(e.number)
                .append("\n    recorded-as: ").append(e.recordedAs)
                .append("\n    name: '").append(e.lastName.replace("'", "''"))
                .append("'\n    seen: ").append(e.seenMillis)
                .append("\n    mark: ").append(e.mark)
                .append("\n    marked: ").append(e.markedMillis).append('\n'));
        // Last: it is above every number in the list, also one given while it was written.
        return b.append("next: ").append(next).append('\n').toString();
    }

    private String marks() {
        StringBuilder b = new StringBuilder("player,mark,marked\n");
        entries.values().stream().filter(e -> e.mark != Mark.UNKNOWN).sorted((x, y) -> x.number - y.number)
                .forEach(e -> b.append(e.name()).append(',').append(e.mark.name().toLowerCase(Locale.ROOT)).append(',')
                        .append(new java.sql.Date(e.markedMillis)).append('\n'));
        return b.toString();
    }

    /** Whole or not at all: a crash in the middle leaves the old file. */
    private static void write(File file, String text) {
        try {
            Files.createDirectories(file.getParentFile().toPath());
            File part = new File(file.getPath() + ".part");
            Files.write(part.toPath(), text.getBytes(StandardCharsets.UTF_8));
            Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
