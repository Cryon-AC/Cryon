package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.perf.ParallelDrain;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.util.Stamps;
import com.rajozost.anticheat.replay.ReplayRecorder;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Auto-replay: every connection records into a bounded {@link ReplayRecorder}; a confirmed violation from a player
 * rated at least {@code replay.min-rating} saves the time before and after it as a normal trace in
 * {@code plugins/Cryon/replays/}. Recording runs on the network threads, block sampling in the main tick (only
 * for players flagged in the last {@link #WARM_NANOS}, at most {@link #MAX_BLOCK_PLAYERS} per tick; the chunks are looked
 * up on the main thread, the cells read on the drain lanes while it waits), file writes and retention on one background
 * thread.
 */
final class ReplayService {

    static final String SAVED = "kept";
    /** The folder kept replays had before the English rename; moved to {@link #SAVED} once. */
    private static final String OLD_SAVED = "gemt";
    /** Test mode replays (every flag, see {@link ReplaySettings#testMode}). */
    static final String TEST = "test";
    /** Blocks are sampled for a player this long after any flag (most confirmed flags follow unconfirmed ones). */
    private static final long WARM_NANOS = TimeUnit.SECONDS.toNanos(30L);
    private static final int MAX_BLOCK_PLAYERS = 16;
    /** Test mode samples blocks for every player (any flag may come without a warning), at most this many. */
    private static final int MAX_TEST_BLOCK_PLAYERS = 32;
    private static final int SEGMENTS = ReplayRecorder.SEGMENTS;

    private final Plugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final File dir;
    /** The staff viewer pages ({@code plugins/Cryon/viewer/}). */
    private final TraceViewer viewer;
    private final ThreadPoolExecutor writer;
    /** Main thread: blocks written so far per sampled player. */
    private final Map<UUID, TraceBlocks> blocks = new HashMap<>();
    private ParallelDrain pool;
    // One tick's sampled players for the lanes; cleared after.
    private final Session[] scanSessions = new Session[MAX_TEST_BLOCK_PLAYERS];
    private final ReplayRecorder[] scanRecorders = new ReplayRecorder[MAX_TEST_BLOCK_PLAYERS];
    private final TraceBlocks[] scanBlocks = new TraceBlocks[MAX_TEST_BLOCK_PLAYERS];
    private final ParallelDrain.Job scanJob = this::scanItem;
    /** Main thread scratch for the players' positions. */
    private final org.bukkit.Location at = new org.bukkit.Location(null, 0, 0, 0);
    private int ticks;
    /** Next replay number; background thread only (-1 until the folder was scanned). */
    private int nextNumber = -1;

    ReplayService(Plugin plugin, SessionRegistry sessions, CheckService checks, File dir) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
        this.dir = dir;
        this.viewer = new TraceViewer(new File(dir.getParentFile(), "viewer"));
        File old = new File(dir, OLD_SAVED);
        if (old.isDirectory() && !new File(dir, SAVED).exists() && !old.renameTo(new File(dir, SAVED))) {
            plugin.getLogger().warning("Could not rename replays/" + OLD_SAVED + " to replays/" + SAVED);
        }
        // One thread, a short queue: a burst of replays beyond it is dropped rather than held in memory.
        this.writer = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(16), r -> {
            Thread t = new Thread(r, "Cryon-replays");
            t.setDaemon(true);
            return t;
        }, (r, e) -> plugin.getLogger().warning("Auto-replay: too many replays at once; one was dropped."));
        writer.allowCoreThreadTimeOut(true);
        sessions.onCreate(this::attach);
        sessions.onRemove(this::detach);
    }

    void start(MainTick main) {
        checks.setReplays(this);
        for (Session s : sessions.all()) {
            attachLater(s);
        }
        pool = main.pool();
        main.add(Perf.Part.REPLAY, this::tick);
        writer.execute(this::prune);
        writer.execute(() -> {
            try {
                viewer.installBlank();
            } catch (IOException e) {
                plugin.getLogger().warning("Trace viewer: " + e.getMessage());
            }
        });
    }

    void stop() {
        checks.setReplays(null);
        // Replays already handed out are written before the plugin goes; captures still running are dropped.
        writer.shutdown();
        try {
            writer.awaitTermination(5L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** {@code replay.*} changed: attach or remove the recorders (new size settings apply to new recorders). */
    void settingsChanged() {
        for (Session s : sessions.all()) {
            attachLater(s);
        }
    }

    private void attachLater(Session session) {
        ChannelHelper.runInEventLoop(session.user().getChannel(), () -> {
            ReplaySettings s = checks.replaySettings();
            boolean on = s.recording();
            ReplayRecorder current = session.replay();
            if (on && current == null) {
                session.setReplay(recorder(session));
            } else if (on) {
                current.setCooldown(TimeUnit.SECONDS.toNanos(s.activeCooldownSeconds()), System.nanoTime());
            } else if (current != null) {
                current.close(System.nanoTime());
                session.setReplay(null);
            }
        });
    }

    /** New session, before its first play packet (same network thread). */
    private void attach(Session session) {
        if (checks.replaySettings().recording()) {
            session.setReplay(recorder(session));
        }
    }

    private void detach(Session session) {
        ReplayRecorder r = session.replay();
        if (r != null) {
            ChannelHelper.runInEventLoop(session.user().getChannel(), () -> r.close(System.nanoTime()));
        }
    }

    private ReplayRecorder recorder(Session session) {
        ReplaySettings s = checks.replaySettings();
        // The window before a trigger is 2-3 segments.
        long segment = TimeUnit.SECONDS.toNanos(s.beforeSeconds) / (SEGMENTS - 1);
        String name = session.context().name();
        ReplayRecorder r = new ReplayRecorder(session.context(), c -> save(name, c), segment,
                TimeUnit.SECONDS.toNanos(s.afterSeconds), TimeUnit.SECONDS.toNanos(s.activeCooldownSeconds()),
                s.maxKbPerPlayer * 1024 / SEGMENTS);
        // The chunk columns as BlockSync follows them, so a clip replays PredictionA's world like the plugin's.
        r.keyframeExtra((w, nanos) -> session.blockSync().traceColumns(w, nanos,
                session.context().latency().ackedSequence()));
        return r;
    }

    /**
     * Any thread, after the violation was rated. Allocates only when it starts or extends a capture. In test mode every
     * flag counts; otherwise only confirmed flags of players rated at least {@code min-rating}.
     */
    void onViolation(Session session, Violation v, int percent, long now) {
        ReplaySettings s = checks.replaySettings();
        ReplayRecorder r = session.replay();
        if (r == null || !s.testMode && (!s.enabled || !v.confirmed || percent < s.minRating)) {
            return;
        }
        String what = v.check.id();
        if (r.capturing() ? what.equals(r.lastTrigger()) : r.busy(now)) {
            return;
        }
        ChannelHelper.runInEventLoop(session.user().getChannel(), () -> r.trigger(now, what));
    }

    /** Main tick: blocks for warm players; every second: ends captures of players who went quiet. */
    private void tick() {
        if (++ticks % 20 == 0) {
            long now = System.nanoTime();
            for (Session s : sessions.all()) {
                ReplayRecorder r = s.replay();
                if (r != null && r.capturing()) {
                    ChannelHelper.runInEventLoop(s.user().getChannel(), () -> r.poll(System.nanoTime()));
                }
            }
        }
        ReplaySettings settings = checks.replaySettings();
        if (!settings.recording()) {
            blocks.clear();
            return;
        }
        boolean test = settings.testMode;
        int maxPlayers = test ? MAX_TEST_BLOCK_PLAYERS : MAX_BLOCK_PLAYERS;
        long now = System.nanoTime();
        int sampled = 0;
        Iterator<Map.Entry<UUID, TraceBlocks>> it = blocks.entrySet().iterator();
        while (it.hasNext()) {
            Session s = sessions.get(it.next().getKey());
            if (s == null || s.replay() == null || !warm(s, now, test)) {
                it.remove();
            }
        }
        int n = 0;
        for (Session s : sessions.all()) {
            ReplayRecorder r = s.replay();
            if (r == null || !warm(s, now, test)) {
                continue;
            }
            if (sampled++ >= maxPlayers) {
                break;
            }
            UUID id = s.context().uuid();
            Player player = id == null ? null : Bukkit.getPlayer(id);
            if (player == null) {
                continue;
            }
            TraceBlocks b = blocks.get(id);
            if (b == null) {
                b = new TraceBlocks();
                blocks.put(id, b);
                r.takeBlocksReset();
            } else if (r.takeBlocksReset()) {
                // A new segment started: its keyframe holds no blocks, so write the surroundings again.
                b.reset();
            }
            player.getLocation(at);
            b.prepare(player.getWorld(), at.getX(), at.getY(), at.getZ());
            scanSessions[n] = s;
            scanRecorders[n] = r;
            scanBlocks[n] = b;
            n++;
        }
        at.setWorld(null);
        // The cells are read while the main thread waits (the world does not change meanwhile).
        pool.run(scanJob, n);
        for (int i = 0; i < n; i++) {
            scanSessions[i] = null;
            scanRecorders[i] = null;
            scanBlocks[i] = null;
        }
    }

    /** One sampled player's new or changed cells, written on its network thread ({@link #pool}, any lane). */
    private void scanItem(int lane, int i) {
        TraceBlocks b = scanBlocks[i];
        int n = b.scan();
        boolean box = b.takeNewBox();
        boolean scanReset = b.boxReset();
        int bx0 = b.boxX0();
        int by0 = b.boxY0();
        int bz0 = b.boxZ0();
        int bx1 = b.boxX1();
        int by1 = b.boxY1();
        int bz1 = b.boxZ1();
        if (n == 0 && !box) {
            return;
        }
        Session s = scanSessions[i];
        ReplayRecorder r = scanRecorders[i];
        int[] cells = Arrays.copyOf(b.result(), n * 4);
        ChannelHelper.runInEventLoop(s.user().getChannel(), () -> {
            if (s.replay() != r) {
                return;
            }
            long t = System.nanoTime();
            if (box) {
                r.traceScan(t, scanReset, bx0, by0, bz0, bx1, by1, bz1);
            }
            for (int k = 0; k < cells.length; k += 4) {
                r.traceBlock(t, cells[k], cells[k + 1], cells[k + 2], cells[k + 3]);
            }
        });
    }

    private static boolean warm(Session s, long now, boolean test) {
        ReplayRecorder r = s.replay();
        return r != null && (test || r.capturing() || Stamps.within(s.lastFlagNanos(), now, WARM_NANOS));
    }

    /** Network thread: a capture is done; the file is written on the background thread. */
    private void save(String player, ReplayRecorder.Capture c) {
        // The mode when the capture ends decides the folder (a flag in test mode never lands among real replays).
        boolean test = checks.replaySettings().testMode;
        writer.execute(() -> write(player, c, test));
    }

    private void write(String player, ReplayRecorder.Capture c, boolean test) {
        File dir = test ? testDir() : this.dir;
        if (!dir.isDirectory() && !dir.mkdirs()) {
            plugin.getLogger().warning("Auto-replay: cannot create " + dir);
            return;
        }
        if (nextNumber < 0) {
            nextNumber = highestNumber() + 1;
        }
        int number = nextNumber++;
        String checksPart = c.label.isEmpty() ? "flag" : c.label.replace(',', '+');
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        File file = new File(dir, String.format(Locale.ROOT, "%04d_%s-%s-%s.actrace", number, player, stamp, checksPart));
        try {
            File tmp = new File(dir, file.getName() + ".tmp");
            Files.write(tmp.toPath(), c.trace);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            plugin.getLogger().warning("Auto-replay: writing " + file.getName() + " failed: " + e);
            return;
        }
        prune();
        String line = ChatTheme.PREFIX + ChatColor.WHITE
                + (test ? ChatColor.AQUA + "Test replay #" : "Replay #") + number + ChatColor.WHITE + " saved: "
                + ChatColor.AQUA + player + ChatColor.WHITE + " (" + c.label + ", "
                + Math.round(c.beforeNanos / 1e9) + " s before + " + Math.round(c.afterNanos / 1e9) + " s after, "
                + (c.trace.length + 1023) / 1024 + " KB) " + ChatColor.GRAY + (test ? "/ac test" : "/ac replays");
        plugin.getLogger().info("Auto-replay saved: " + file.getName());
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (p.hasPermission(CheckService.ALERT_PERMISSION)) {
                        p.sendMessage(line);
                    }
                }
            });
        }
    }

    /** Background thread: deletes replays beyond {@code max-files} (test: {@code test-max-files}) or too old. */
    private void prune() {
        ReplaySettings s = checks.replaySettings();
        prune(dir, s.maxFiles, s.maxAgeDays);
        prune(testDir(), s.testMaxFiles, s.maxAgeDays);
    }

    private void prune(File dir, int maxFiles, int maxAgeDays) {
        File[] files = dir.listFiles((d, n) -> n.endsWith(".actrace"));
        if (files == null) {
            return;
        }
        long cutoff = maxAgeDays <= 0 ? Long.MIN_VALUE
                : System.currentTimeMillis() - TimeUnit.DAYS.toMillis(maxAgeDays);
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        for (int i = 0; i < files.length; i++) {
            if ((i >= maxFiles || files[i].lastModified() < cutoff) && !files[i].delete()) {
                plugin.getLogger().warning("Auto-replay: cannot delete " + files[i].getName());
            }
        }
    }

    private int highestNumber() {
        int max = 0;
        for (File d : new File[]{dir, new File(dir, SAVED), testDir()}) {
            String[] names = d.list();
            if (names == null) {
                continue;
            }
            for (String name : names) {
                max = Math.max(max, number(name));
            }
        }
        return max;
    }

    static int number(String name) {
        int underscore = name.indexOf('_');
        if (underscore <= 0) {
            return -1;
        }
        try {
            return Integer.parseInt(name.substring(0, underscore));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    File dir() {
        return dir;
    }

    File testDir() {
        return new File(dir, TEST);
    }

    /** Saved replays, newest first; {@code player} filters by name (null = all). Command thread (small folder). */
    List<File> list(String player) {
        return list(player, new File[]{dir, new File(dir, SAVED)});
    }

    /** Test mode replays, newest first. */
    List<File> listTests(String player) {
        return list(player, new File[]{testDir()});
    }

    private static List<File> list(String player, File[] dirs) {
        List<File> out = new ArrayList<>();
        for (File d : dirs) {
            File[] files = d.listFiles((x, n) -> n.endsWith(".actrace") && number(n) >= 0);
            if (files == null) {
                continue;
            }
            for (File f : files) {
                String name = f.getName();
                String who = name.substring(name.indexOf('_') + 1);
                if (player == null || who.toLowerCase().startsWith(player.toLowerCase() + "-")) {
                    out.add(f);
                }
            }
        }
        out.sort(Comparator.comparingInt((File f) -> number(f.getName())).reversed());
        return out;
    }

    /**
     * Background thread: writes {@code viewer/<name>.html}, the staff viewer with replay {@code number} inside (with
     * {@code traceDir}: the {@code /ac trace} file with that number). {@code done} gets the page, or null and why, on the
     * main thread.
     */
    void view(int number, File traceDir, java.util.function.BiConsumer<File, String> done) {
        writer.execute(() -> {
            File page = null;
            String error = null;
            File trace = traceDir == null ? replayFile(number) : numbered(traceDir, number);
            if (trace == null) {
                error = (traceDir == null ? "No replay #" : "No trace #") + number;
            } else {
                try {
                    page = viewer.export(trace);
                } catch (IOException | RuntimeException e) {
                    error = "Could not write the viewer page: " + e.getMessage();
                }
            }
            File p = page;
            String err = error;
            if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, () -> done.accept(p, err));
            }
        });
    }

    File viewerDir() {
        return viewer.dir();
    }

    private File replayFile(int number) {
        for (File d : new File[]{dir, new File(dir, SAVED), testDir()}) {
            File f = numbered(d, number);
            if (f != null) {
                return f;
            }
        }
        return null;
    }

    private static File numbered(File d, int number) {
        File[] files = d.listFiles((x, n) -> n.endsWith(".actrace") && number(n) == number);
        return files == null || files.length == 0 ? null : files[0];
    }

    /** Moves replay {@code number} (also a test replay) to {@code replays/kept/}, where retention never deletes it. */
    File keep(int number) throws IOException {
        File[] files = dir.listFiles((x, n) -> n.endsWith(".actrace") && number(n) == number);
        if (files == null || files.length == 0) {
            files = testDir().listFiles((x, n) -> n.endsWith(".actrace") && number(n) == number);
        }
        if (files == null || files.length == 0) {
            return null;
        }
        File target = new File(dir, SAVED);
        if (!target.isDirectory() && !target.mkdirs()) {
            throw new IOException("cannot create " + target);
        }
        File to = new File(target, files[0].getName());
        Files.move(files[0].toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        return to;
    }

    /**
     * Background thread: packs every test replay into {@code replays/test-<time>.zip} (one file to send), then
     * {@code done} gets the zip or null (nothing to pack / failed) on the main thread.
     */
    void zipTests(java.util.function.Consumer<File> done) {
        writer.execute(() -> {
            File[] files = testDir().listFiles((x, n) -> n.endsWith(".actrace"));
            File zip = null;
            if (files != null && files.length > 0) {
                Arrays.sort(files, Comparator.comparingInt((File f) -> number(f.getName())));
                String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
                File out = new File(dir, "test-" + stamp + ".zip");
                File tmp = new File(dir, out.getName() + ".tmp");
                try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(
                        new java.io.BufferedOutputStream(new java.io.FileOutputStream(tmp)))) {
                    for (File f : files) {
                        z.putNextEntry(new java.util.zip.ZipEntry(f.getName()));
                        Files.copy(f.toPath(), z);
                        z.closeEntry();
                    }
                } catch (IOException e) {
                    plugin.getLogger().warning("Test mode: zip failed: " + e);
                    tmp.delete();
                    out = null;
                }
                if (out != null) {
                    try {
                        Files.move(tmp.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING);
                        zip = out;
                    } catch (IOException e) {
                        plugin.getLogger().warning("Test mode: zip failed: " + e);
                    }
                }
            }
            File result = zip;
            if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, () -> done.accept(result));
            }
        });
    }

    /** Background thread: deletes every test replay; {@code done} gets the count on the main thread. */
    void clearTests(java.util.function.IntConsumer done) {
        writer.execute(() -> {
            File[] files = testDir().listFiles((x, n) -> n.endsWith(".actrace"));
            int deleted = 0;
            if (files != null) {
                for (File f : files) {
                    if (f.delete()) {
                        deleted++;
                    }
                }
            }
            int n = deleted;
            if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, () -> done.accept(n));
            }
        });
    }
}
