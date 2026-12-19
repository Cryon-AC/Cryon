package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.telemetry.TelemetryDay;
import com.rajozost.anticheat.core.telemetry.TelemetrySession;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.logging.Level;

/**
 * Live telemetry (A3): per check and day the failures, flags, flags per 1,000 player minutes, the share of sessions
 * flagged and the upper tail of the highest values from sessions without a flag; per margin metric the tail of each
 * session's highest legit value. One file per day in {@code plugins/AntiCheat189/telemetry/<yyyy-MM-dd>.tsv} (server
 * time zone), rewritten every 5 minutes and read back after a restart; a finished day is uploaded by
 * {@link UploadService}. Failures cost an atomic increment (and a synchronized update of the session's own record);
 * everything else happens at session end or on one background thread.
 */
final class TelemetryService {

    static final String SUFFIX = ".tsv";
    private static final long SAVE_MINUTES = 5L;

    private final Plugin plugin;
    private final File dir;
    private final ZoneId zone = ZoneId.systemDefault();
    private final String[] ids;
    private final AtomicLongArray failures = new AtomicLongArray(CheckType.values().length);
    private final AtomicLongArray flags = new AtomicLongArray(CheckType.values().length);
    private final Map<Session, TelemetrySession> live = new ConcurrentHashMap<>();
    private final Object lock = new Object();
    private final ScheduledExecutorService thread;
    /** Guarded by {@link #lock}. */
    private TelemetryDay day;
    private volatile boolean stopped;
    private volatile int keepDays = 90;
    /** Background thread: minutes since the last save. */
    private int minutes;
    /** A finished day whose final write failed (retried each minute; not uploaded until written). */
    private volatile TelemetryDay unsaved;

    TelemetryService(Plugin plugin, SessionRegistry sessions, File dir) {
        this.plugin = plugin;
        this.dir = dir;
        CheckType[] types = CheckType.values();
        ids = new String[types.length];
        for (int i = 0; i < types.length; i++) {
            ids[i] = types[i].id();
        }
        day = load(LocalDate.now(zone));
        ScheduledThreadPoolExecutor t = new ScheduledThreadPoolExecutor(1, r -> {
            Thread th = new Thread(r, "AntiCheat189-telemetry");
            th.setDaemon(true);
            return th;
        });
        t.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        thread = t;
        sessions.onCreate(s -> {
            if (!stopped) {
                live.put(s, new TelemetrySession(ids.length, System.currentTimeMillis()));
            }
        });
        sessions.onRemove(this::end);
    }

    void start() {
        thread.scheduleWithFixedDelay(this::tick, 1L, 1L, TimeUnit.MINUTES);
    }

    void configure(int keepDays) {
        this.keepDays = Math.max(1, keepDays);
    }

    /** Folder of the day files. */
    File dir() {
        return dir;
    }

    /** Any thread, per failure: O(1), allocates only at a session's first failure. */
    void onViolation(Session session, Violation v) {
        int i = v.check.ordinal();
        failures.incrementAndGet(i);
        if (v.confirmed) {
            flags.incrementAndGet(i);
        }
        TelemetrySession t = session == null ? null : live.get(session);
        if (t != null) {
            t.failure(i, v.confirmed, v.magnitude);
        }
    }

    /** A session ended (MarginService): its highest legit value of {@code metric}. */
    void sessionMetric(String metric, String check, String unit, double limit, double value) {
        if (stopped || Double.isNaN(value) || Double.isInfinite(value) || value <= 0.0D) {
            return;
        }
        synchronized (lock) {
            day.metric(metric, check, unit, limit).sessions.offer(value);
        }
    }

    private void end(Session s) {
        TelemetrySession t = live.remove(s);
        if (t == null) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (lock) {
            day.minutes += t.takeMinutes(now);
            t.endInto(day, ids);
        }
    }

    /** Background thread, every minute: a new day closes the old one; every 5 minutes the day is saved. */
    private void tick() {
        try {
            LocalDate today = LocalDate.now(zone);
            TelemetryDay retry = unsaved;
            if (retry != null && write(retry.day, retry.write())) {
                unsaved = null;
            }
            boolean closed = false;
            synchronized (lock) {
                if (!today.toString().equals(day.day)) {
                    long midnight = today.atStartOfDay(zone).toInstant().toEpochMilli();
                    fold(midnight);
                    // Written before the new day starts, so the uploader never sees a finished day's stale copy.
                    TelemetryDay old = day;
                    if (!write(old.day, old.write())) {
                        unsaved = old;
                    }
                    day = fresh(today);
                    closed = true;
                }
            }
            if (closed) {
                prune(today);
                minutes = 0;
                return;
            }
            if (++minutes >= SAVE_MINUTES) {
                minutes = 0;
                save();
            }
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Telemetry", e);
        }
    }

    /** Under the lock: failures, flags and live minutes up to {@code untilMillis} into the current day. */
    private void fold(long untilMillis) {
        for (int i = 0; i < ids.length; i++) {
            long f = failures.getAndSet(i, 0L);
            long c = flags.getAndSet(i, 0L);
            if (f != 0L || c != 0L) {
                TelemetryDay.CheckStats s = day.check(ids[i]);
                s.failures += f;
                s.flags += c;
            }
        }
        for (TelemetrySession t : live.values()) {
            day.minutes += t.takeMinutes(untilMillis);
        }
    }

    private void save() {
        String name;
        String text;
        synchronized (lock) {
            fold(System.currentTimeMillis());
            name = day.day;
            text = day.write();
        }
        write(name, text);
    }

    /** Main thread at disable: every session still online ends here (no remove event follows a shutdown). */
    void stop() {
        thread.shutdownNow();
        try {
            // A save in progress finishes first, so it cannot replace the final file with an older copy.
            thread.awaitTermination(5L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        synchronized (lock) {
            stopped = true;
            long now = System.currentTimeMillis();
            fold(now);
            for (TelemetrySession t : live.values()) {
                t.endInto(day, ids);
            }
            live.clear();
            write(day.day, day.write());
        }
    }

    /** A copy of today so far (for {@code /ac telemetry}). */
    TelemetryDay snapshot() {
        synchronized (lock) {
            fold(System.currentTimeMillis());
            TelemetryDay copy = fresh(LocalDate.parse(day.day));
            copy.merge(day);
            return copy;
        }
    }

    int online() {
        return live.size();
    }

    private TelemetryDay fresh(LocalDate date) {
        TelemetryDay d = new TelemetryDay(date.toString());
        d.build = plugin.getDescription().getVersion();
        return d;
    }

    private TelemetryDay load(LocalDate date) {
        File f = new File(dir, date + SUFFIX);
        if (f.isFile()) {
            try {
                TelemetryDay d = TelemetryDay.parse(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                if (date.toString().equals(d.day)) {
                    d.build = plugin.getDescription().getVersion();
                    return d;
                }
            } catch (IOException e) {
                plugin.getLogger().log(Level.WARNING, "Could not read " + f, e);
            }
        }
        return fresh(date);
    }

    private boolean write(String dayName, String text) {
        if (!dir.isDirectory() && !dir.mkdirs()) {
            plugin.getLogger().warning("Cannot create " + dir);
            return false;
        }
        File f = new File(dir, dayName + SUFFIX);
        File tmp = new File(dir, dayName + SUFFIX + ".tmp");
        try {
            Files.write(tmp.toPath(), text.getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Could not write " + f, e);
            return false;
        }
    }

    /** Day files older than {@code telemetry.keep-days} are deleted (after they were uploaded or not). */
    private void prune(LocalDate today) {
        File[] files = dir.listFiles((d, n) -> n.endsWith(SUFFIX));
        if (files == null) {
            return;
        }
        String cutoff = today.minusDays(keepDays).toString();
        for (File f : files) {
            String name = f.getName().substring(0, f.getName().length() - SUFFIX.length());
            if (name.compareTo(cutoff) < 0 && !f.delete()) {
                plugin.getLogger().warning("Could not delete " + f);
            }
        }
    }

    /** True for a day file that will not change any more (an earlier day than today). */
    boolean finished(String fileName) {
        if (!fileName.endsWith(SUFFIX)) {
            return false;
        }
        String name = fileName.substring(0, fileName.length() - SUFFIX.length());
        TelemetryDay pending = unsaved;
        if (pending != null && pending.day.equals(name)) {
            return false;
        }
        synchronized (lock) {
            return name.compareTo(day.day) < 0;
        }
    }
}
