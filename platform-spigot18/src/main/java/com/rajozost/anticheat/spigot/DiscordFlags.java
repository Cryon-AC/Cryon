package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Violation;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Flags to the server owner's Discord webhook ({@code alerts.discord-webhook}). Network threads only put a flag in a
 * bounded queue; one thread of its own groups them per player ({@link DiscordGroups}) and posts at most one message
 * every {@link #SPACING_NANOS}, later if Discord says so. The URL is a secret and never logged.
 */
final class DiscordFlags {

    static final int DEFAULT_GROUP_SECONDS = 10;
    /** Flags waiting for the thread, which empties it every second. */
    static final int QUEUE_MAX = 4096;
    /** Discord takes about 30 messages a minute in one channel. */
    private static final long SPACING_NANOS = TimeUnit.SECONDS.toNanos(2L);
    private static final int READ_TIMEOUT_MS = 10_000;
    private static final double FIRST_RETRY_SECONDS = 10.0D;
    private static final double LAST_RETRY_SECONDS = 300.0D;
    /** Messages sent on shutdown, and how long the server waits for them. */
    private static final int LAST_MESSAGES = 3;
    private static final int CLOSE_SECONDS = 3;

    private static final class Target {
        final String url;
        final long groupNanos;
        /** Discord does not know the webhook (any more): nothing is sent until the next reload. */
        volatile boolean refused;

        Target(String url, int groupSeconds) {
            this.url = url;
            this.groupNanos = TimeUnit.SECONDS.toNanos(Math.max(2, Math.min(300, groupSeconds)));
        }
    }

    private static final class Flagged {
        final Violation violation;
        final Alerts.Flag flag;
        final long nanos = System.nanoTime();
        final long millis = System.currentTimeMillis();

        Flagged(Violation violation, Alerts.Flag flag) {
            this.violation = violation;
            this.flag = flag;
        }
    }

    private final Plugin plugin;
    private final FlagTexts texts;
    private final Consumer<String> warn;
    private final ArrayBlockingQueue<Flagged> queue = new ArrayBlockingQueue<>(QUEUE_MAX);
    private final AtomicLong dropped = new AtomicLong();
    /** Null: off. */
    private volatile Target target;
    /** Main thread; started with the first webhook. */
    private Background thread;
    // Its own thread only.
    private final DiscordGroups groups = new DiscordGroups();
    private long lastPost = System.nanoTime() - SPACING_NANOS;
    /** Discord, or a failure, allows no message before {@code waitFrom + waitNanos}. */
    private long waitFrom = System.nanoTime();
    private long waitNanos;
    private int failures;

    DiscordFlags(Plugin plugin, FlagTexts texts, Consumer<String> warn) {
        this.plugin = plugin;
        this.texts = texts;
        this.warn = warn;
    }

    /** Main thread, at start and on every reload. */
    void configure(String webhook, int groupSeconds) {
        String url = webhook == null ? "" : webhook.trim();
        boolean valid = url.startsWith("https://") && ReportUpload.discord(url);
        if (!valid && !url.isEmpty()) {
            warn.accept("alerts.discord-webhook is not a Discord webhook URL (https://discord.com/api/webhooks/...);"
                    + " no flags are sent to Discord.");
        }
        target(valid ? url : null, groupSeconds);
        if (valid && thread == null) {
            thread = new Background(plugin, "Cryon-discord", "Discord");
            thread.scheduleWithFixedDelay(() -> tick(System.nanoTime()), 1L, 1L, TimeUnit.SECONDS);
        }
    }

    void target(String url, int groupSeconds) {
        target = url == null ? null : new Target(url, groupSeconds);
    }

    /** Any thread; never waits. */
    void flag(Violation v, Alerts.Flag f) {
        Target t = target;
        if (t != null && !t.refused && !queue.offer(new Flagged(v, f))) {
            dropped.incrementAndGet();
        }
    }

    /** Main thread, on disable: what is waiting goes out now, if Discord allows it. */
    void close() {
        if (thread != null) {
            thread.close(this::last, CLOSE_SECONDS);
            thread = null;
        }
    }

    /** Own thread, every second. */
    void tick(long now) {
        Target t = collect();
        if (t != null && now - lastPost >= SPACING_NANOS && !waiting(now)) {
            post(t, now, t.groupNanos);
        }
    }

    /** Own thread: everything waiting, however young. */
    void last() {
        Target t = collect();
        for (int i = 0; t != null && i < LAST_MESSAGES && !waiting(System.nanoTime()); i++) {
            if (!post(t, System.nanoTime(), 0L)) {
                return;
            }
        }
    }

    private boolean waiting(long now) {
        return now - waitFrom < waitNanos;
    }

    /** Moves the queue into the groups; null if nothing is to be sent. */
    private Target collect() {
        Target t = target;
        if (t == null || t.refused) {
            queue.clear();
            dropped.set(0L);
            groups.clear();
            return null;
        }
        // At most one queue full: a flood never keeps the thread here.
        Flagged f;
        for (int i = 0; i < QUEUE_MAX && (f = queue.poll()) != null; i++) {
            groups.add(f.violation, f.flag, texts.of(f.violation), f.nanos, f.millis);
        }
        groups.omit(dropped.getAndSet(0L));
        return t;
    }

    /** Sends one message; true if another may follow at once. */
    private boolean post(Target t, long now, long age) {
        DiscordGroups.Message m = groups.next(now, age);
        if (m == null) {
            return false;
        }
        HttpPost.Answer a;
        try {
            a = HttpPost.send(t.url, m.json.getBytes(StandardCharsets.UTF_8), READ_TIMEOUT_MS, "Content-Type",
                    "application/json");
        } catch (IOException e) {
            failed(e.getMessage());
            return false;
        } finally {
            lastPost = System.nanoTime();
        }
        if (a.code == 429 || a.code >= 500) {
            // Kept; flags that come meanwhile join the same groups.
            if (a.code == 429 && a.waitSeconds > 0.0D) {
                pause(a.waitSeconds);
            } else {
                failed("HTTP " + a.code);
            }
            return false;
        }
        failures = 0;
        if (a.code == 401 || a.code == 403 || a.code == 404) {
            t.refused = true;
            warn.accept("Discord does not accept the webhook in alerts.discord-webhook (HTTP " + a.code + "). No flags"
                    + " are sent until you put in a new one and run /cryon reload.");
            return false;
        }
        groups.sent(m);
        pause(a.waitSeconds);
        if (!a.ok()) {
            warn.accept("Discord refused a message with flags (HTTP " + a.code + "); they are in violations.log.");
        }
        return true;
    }

    private void pause(double seconds) {
        waitFrom = System.nanoTime();
        waitNanos = (long) (seconds * 1e9D);
    }

    /** Tries again later and later; says so once until a message gets through. */
    private void failed(String why) {
        if (failures == 0) {
            warn.accept("Discord cannot be reached (" + why + "); the flags are sent when it answers again.");
        }
        pause(Math.min(LAST_RETRY_SECONDS, FIRST_RETRY_SECONDS * (1 << Math.min(failures, 5))));
        failures++;
    }
}
