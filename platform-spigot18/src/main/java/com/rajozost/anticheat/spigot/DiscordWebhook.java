package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.notify.DiscordPayload;
import org.bukkit.configuration.file.FileConfiguration;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * Discord webhook ({@code discord.*}): alerts and bans posted to a channel. Never blocks a game or network thread:
 * callers only offer a string to a bounded queue (dropped and counted when full). One daemon thread posts once a
 * second at most: queued ban/wave embeds first, then the buffered alerts as one message every
 * {@code batch-seconds}. Discord's limit (about 30 posts a minute per webhook) is kept with a 2 s spacing, and a 429
 * pauses the thread for {@code retry_after}. A rejected webhook (404/401) stops posting until the next reload.
 */
final class DiscordWebhook {

    /** Alert lines buffered between two posts; beyond this they are counted as dropped. */
    static final int ALERT_BUFFER = 40;
    /** Ban and wave embeds waiting to be posted. */
    static final int EMBED_BUFFER = 32;
    private static final long MIN_SPACING_MS = 2000L;
    private static final int TIMEOUT_MS = 5000;

    static final class Settings {
        final boolean enabled;
        final String url;
        final String username;
        final boolean alerts;
        final boolean confirmedOnly;
        final int minPlayerPercent;
        final boolean bans;
        final long batchMillis;

        Settings(boolean enabled, String url, String username, boolean alerts, boolean confirmedOnly,
                 int minPlayerPercent, boolean bans, long batchSeconds) {
            this.enabled = enabled;
            this.url = url == null ? "" : url.trim();
            this.username = username == null ? "" : username.trim();
            this.alerts = alerts;
            this.confirmedOnly = confirmedOnly;
            this.minPlayerPercent = Math.max(0, Math.min(100, minPlayerPercent));
            this.bans = bans;
            this.batchMillis = TimeUnit.SECONDS.toMillis(Math.max(2L, batchSeconds));
        }

        /** A URL is required, and only https (a webhook URL is a secret: never sent in clear text). */
        boolean usable() {
            return enabled && url.startsWith("https://");
        }

        static Settings read(FileConfiguration file) {
            return new Settings(file.getBoolean("discord.enabled", false), file.getString("discord.webhook-url", ""),
                    file.getString("discord.username", "AntiCheat"), file.getBoolean("discord.alerts", true),
                    file.getBoolean("discord.confirmed-only", true), file.getInt("discord.min-player-percent", 0),
                    file.getBoolean("discord.bans", true), file.getLong("discord.batch-seconds", 10L));
        }
    }

    private final Logger log;
    private volatile Settings settings = new Settings(false, "", "AntiCheat", true, true, 0, true, 10L);
    /** Set after a 404/401: the URL is wrong, posting stops until the settings change. */
    private volatile boolean rejected;
    private final ArrayBlockingQueue<String> alertLines = new ArrayBlockingQueue<>(ALERT_BUFFER);
    private final ArrayBlockingQueue<String> embeds = new ArrayBlockingQueue<>(EMBED_BUFFER);
    private final AtomicInteger droppedAlerts = new AtomicInteger();
    private final AtomicInteger droppedEmbeds = new AtomicInteger();
    private ScheduledExecutorService worker;
    // Worker thread only.
    private final ArrayDeque<String> retry = new ArrayDeque<>(2);
    private final List<String> batch = new ArrayList<>(ALERT_BUFFER);
    private long lastPost;
    private long lastAlertPost;
    private long pausedUntil;
    private long lastWarning;

    DiscordWebhook(Logger log) {
        this.log = log;
    }

    void configure(Settings next) {
        Settings old = settings;
        settings = next;
        if (!next.url.equals(old.url) || next.enabled != old.enabled) {
            rejected = false;
        }
        if (next.enabled && !next.url.isEmpty() && !next.usable()) {
            log.warning("discord.webhook-url must start with https://; Discord is off.");
        }
    }

    Settings settings() {
        return settings;
    }

    boolean active() {
        return settings.usable() && !rejected;
    }

    synchronized void start() {
        if (worker != null) {
            return;
        }
        ScheduledThreadPoolExecutor ex = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "AntiCheat189-discord");
            t.setDaemon(true);
            return t;
        });
        ex.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        ex.scheduleWithFixedDelay(this::tick, 1L, 1L, TimeUnit.SECONDS);
        worker = ex;
    }

    synchronized void stop() {
        if (worker != null) {
            worker.shutdownNow();
            worker = null;
        }
    }

    /** Whether a flag with these numbers would be posted; checked before the alert line is built. */
    boolean wantsAlert(boolean confirmed, int playerPercent) {
        Settings s = settings;
        return s.alerts && active() && (confirmed || !s.confirmedOnly) && playerPercent >= s.minPlayerPercent;
    }

    /** Any thread, O(1): one alert line (colour codes are stripped on the worker). */
    void alert(String line) {
        if (!alertLines.offer(line)) {
            droppedAlerts.incrementAndGet();
        }
    }

    boolean wantsBans() {
        return settings.bans && active();
    }

    /** Any thread, O(1): a ban or wave embed built with {@link DiscordPayload#embed}. */
    void embed(String title, String description, int color, String... fields) {
        if (!wantsBans()) {
            return;
        }
        if (!embeds.offer(DiscordPayload.embed(settings.username, title, description, color, fields))) {
            droppedEmbeds.incrementAndGet();
        }
    }

    /** Sends a test message ({@code /ac discord test}), bypassing the alert and ban switches. */
    boolean test(String text) {
        if (!active()) {
            return false;
        }
        return embeds.offer(DiscordPayload.embed(settings.username, "AntiCheat test", text, DiscordPayload.GREY));
    }

    // ---- worker thread ------------------------------------------------------------------------------------------------

    private void tick() {
        try {
            Settings s = settings;
            if (!s.usable() || rejected) {
                alertLines.clear();
                embeds.clear();
                retry.clear();
                return;
            }
            long now = System.currentTimeMillis();
            if (now < pausedUntil || now - lastPost < MIN_SPACING_MS) {
                return;
            }
            String body = retry.poll();
            if (body == null) {
                body = embeds.poll();
            }
            if (body == null && !alertLines.isEmpty() && now - lastAlertPost >= s.batchMillis) {
                batch.clear();
                String line;
                while ((line = alertLines.poll()) != null) {
                    batch.add(DiscordPayload.stripColors(line));
                }
                body = DiscordPayload.alerts(s.username, batch, droppedAlerts.getAndSet(0));
                lastAlertPost = now;
            }
            if (body == null) {
                return;
            }
            lastPost = now;
            post(s.url, body);
        } catch (RuntimeException e) {
            warn("Discord webhook failed: " + e);
        }
    }

    private void post(String url, String body) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(TIMEOUT_MS);
            c.setReadTimeout(TIMEOUT_MS);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("User-Agent", "AntiCheat189-Webhook");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            c.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = c.getOutputStream()) {
                out.write(bytes);
            }
            int code = c.getResponseCode();
            if (code == 429) {
                long wait = DiscordPayload.retryAfterMillis(read(c.getErrorStream()), 5000L);
                pausedUntil = System.currentTimeMillis() + Math.min(TimeUnit.MINUTES.toMillis(5), wait);
                if (retry.isEmpty()) {
                    retry.add(body);
                }
            } else if (code == 401 || code == 403 || code == 404) {
                rejected = true;
                log.warning("Discord rejected the webhook (HTTP " + code + "): check discord.webhook-url, then "
                        + "/ac reload.");
            } else if (code >= 400) {
                warn("Discord webhook answered HTTP " + code + "; message dropped.");
            }
            InputStream in = code < 400 ? c.getInputStream() : null;
            if (in != null) {
                in.close();
            }
        } catch (IOException e) {
            warn("Discord webhook unreachable: " + e.getClass().getSimpleName() + "; message dropped.");
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
        int lost = droppedEmbeds.getAndSet(0);
        if (lost > 0) {
            warn(lost + " Discord ban messages dropped (queue full).");
        }
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) {
            return null;
        }
        try (InputStream s = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream(256);
            byte[] buf = new byte[512];
            int n;
            while ((n = s.read(buf)) > 0 && b.size() < 8192) {
                b.write(buf, 0, n);
            }
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** At most one warning a minute, so an outage does not flood the console. */
    private void warn(String message) {
        long now = System.currentTimeMillis();
        if (now - lastWarning >= 60_000L) {
            lastWarning = now;
            log.warning(message);
        }
    }
}
