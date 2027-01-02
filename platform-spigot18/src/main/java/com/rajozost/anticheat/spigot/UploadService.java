package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.replay.RecordingStore;

import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilenameFilter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;

/**
 * Upload (A2): finished traces, auto-replays, test-mode replays, finished telemetry days and (if asked for) recordings go to a private GitHub
 * repository ({@code upload.*} in config.yml) through the contents API, so no one has to rename, zip and send them.
 * Files are found by scanning their folders every {@code interval-minutes} on one daemon thread; a file is uploaded
 * once (remembered in {@code upload-index.txt}), traces and replays gzipped. The request body is streamed from disk
 * (constant memory, whatever the file size). Never runs on a game or network thread. A rejected token or repository
 * (401/403/404) stops uploads until the settings change.
 */
final class UploadService {

    static final String INDEX = "upload-index.txt";
    private static final Pattern REPOSITORY = Pattern.compile("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+");
    private static final int CONNECT_TIMEOUT_MS = 15_000;
    private static final int READ_TIMEOUT_MS = 120_000;
    /** GitHub limits content creation per minute: one upload at a time, this far apart. */
    private static final long SPACING_MS = 1500L;
    private static final int MAX_PER_SCAN = 100;

    static final class Settings {
        final boolean enabled;
        final String repository;
        final String token;
        final String branch;
        final String server;
        final boolean traces;
        final boolean replays;
        final boolean testReplays;
        final boolean telemetry;
        final boolean recordings;
        final long maxBytes;
        final long intervalMinutes;

        Settings(boolean enabled, String repository, String token, String branch, String server, boolean traces,
                 boolean replays, boolean testReplays, boolean telemetry, boolean recordings, long maxMb, long intervalMinutes) {
            this.enabled = enabled;
            this.repository = repository == null ? "" : repository.trim();
            this.token = token == null ? "" : token.trim();
            this.branch = branch == null ? "" : branch.trim();
            this.server = folderName(server);
            this.traces = traces;
            this.replays = replays;
            this.testReplays = testReplays;
            this.telemetry = telemetry;
            this.recordings = recordings;
            this.maxBytes = Math.max(1L, maxMb) << 20;
            this.intervalMinutes = Math.max(1L, intervalMinutes);
        }

        static Settings read(FileConfiguration f) {
            String token = f.getString("upload.token", "");
            if (token == null || token.trim().isEmpty()) {
                token = System.getenv("ANTICHEAT189_GITHUB_TOKEN");
            }
            return new Settings(f.getBoolean("upload.enabled", false), f.getString("upload.repository", ""), token,
                    f.getString("upload.branch", ""), f.getString("upload.server-name", "server"),
                    f.getBoolean("upload.traces", true), f.getBoolean("upload.replays", true),
                    f.getBoolean("upload.test-replays", true), f.getBoolean("upload.telemetry", true),
                    f.getBoolean("upload.recordings", false),
                    f.getLong("upload.max-file-mb", 40L), f.getLong("upload.interval-minutes", 5L));
        }

        boolean usable() {
            return enabled && REPOSITORY.matcher(repository).matches() && !token.isEmpty();
        }

        /** What tells two settings apart for the rejection latch (the token itself is not kept in it). */
        String key() {
            return repository + '|' + branch + '|' + token.hashCode() + '|' + token.length();
        }
    }

    /** One folder to upload from. */
    private static final class Source {
        final String category;
        /** Index group: a replay moved between folders (kept, test) is still the same file. */
        final String group;
        final File dir;
        final FilenameFilter filter;
        final boolean gzip;
        final Predicate<File> ready;

        Source(String category, String group, File dir, FilenameFilter filter, boolean gzip,
               Predicate<File> ready) {
            this.category = category;
            this.group = group;
            this.dir = dir;
            this.filter = filter;
            this.gzip = gzip;
            this.ready = ready;
        }
    }

    private final Plugin plugin;
    private final Logger log;
    private final File dataDir;
    private final String apiBase;
    private final TraceCommand traces;
    private final ReplayService replays;
    private final File recordings;
    private final TelemetryService telemetry;
    private final File indexFile;
    /** Uploader thread only. */
    private final Set<String> index = new HashSet<>();
    private boolean indexLoaded;
    private final ScheduledThreadPoolExecutor thread;
    private BukkitTask settingsTask;
    private volatile Settings settings = new Settings(false, "", "", "", "server", true, true, true, true, false,
            40L, 5L);
    private volatile String rejectedKey;
    private volatile long lastUploadMillis;
    private volatile String lastError = "";
    private volatile int uploaded;
    private volatile int pending;
    private volatile long nextScanMillis;

    UploadService(Plugin plugin, File dataDir, TraceCommand traces, ReplayService replays, File recordings,
                  TelemetryService telemetry) {
        this(plugin, plugin.getLogger(), dataDir, "https://api.github.com", traces, replays, recordings,
                telemetry);
    }

    /** {@code apiBase}: the API root (a local server in tests). */
    UploadService(Plugin plugin, Logger log, File dataDir, String apiBase, TraceCommand traces, ReplayService replays,
                  File recordings, TelemetryService telemetry) {
        this.plugin = plugin;
        this.log = log;
        this.dataDir = dataDir;
        this.apiBase = apiBase;
        this.traces = traces;
        this.replays = replays;
        this.recordings = recordings;
        this.telemetry = telemetry;
        this.indexFile = new File(dataDir, INDEX);
        this.thread = new ScheduledThreadPoolExecutor(1, Background.daemon("Cryon-upload"));
        thread.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    /** Main thread: reads the settings now and every minute (so {@code /ac reload} reaches the uploader). */
    void start() {
        configure(Settings.read(plugin.getConfig()));
        settingsTask = Bukkit.getScheduler().runTaskTimer(plugin,
                MainTick.timed(Perf.Part.OTHER, () -> configure(Settings.read(plugin.getConfig()))), 1200L, 1200L);
        thread.scheduleWithFixedDelay(this::tick, 30L, 60L, TimeUnit.SECONDS);
    }

    void stop() {
        if (settingsTask != null) {
            settingsTask.cancel();
            settingsTask = null;
        }
        thread.shutdownNow();
    }

    void configure(Settings s) {
        Settings old = settings;
        settings = s;
        if (s.enabled && !s.usable() && (!old.enabled || old.usable())) {
            log.warning("upload: enabled, but repository (owner/name) or token is missing; nothing is uploaded.");
        }
    }

    /** {@code /ac upload now}: scans at the next chance (within a minute... or now, if idle). */
    void scanNow() {
        nextScanMillis = 0L;
        rejectedKey = null;
        thread.execute(this::tick);
    }

    String status() {
        Settings s = settings;
        if (!s.enabled) {
            return "off (upload.enabled in config.yml)";
        }
        if (!s.usable()) {
            return "on, but upload.repository (owner/name) or upload.token is missing";
        }
        StringBuilder b = new StringBuilder();
        b.append(s.key().equals(rejectedKey) ? "stopped: " + lastError : "on").append(" -> ").append(s.repository)
                .append(", server folder ").append(s.server).append(", ").append(uploaded)
                .append(" uploaded since start, ").append(pending).append(" waiting");
        if (lastUploadMillis > 0L) {
            b.append(", last upload ").append((System.currentTimeMillis() - lastUploadMillis) / 60000L)
                    .append(" min ago");
        }
        if (!lastError.isEmpty() && !s.key().equals(rejectedKey)) {
            b.append(", last error: ").append(lastError);
        }
        return b.toString();
    }

    // ---- uploader thread -------------------------------------------------------------------------------------------

    private void tick() {
        try {
            Settings s = settings;
            long now = System.currentTimeMillis();
            if (!s.usable() || s.key().equals(rejectedKey) || now < nextScanMillis) {
                return;
            }
            nextScanMillis = now + TimeUnit.MINUTES.toMillis(s.intervalMinutes);
            scan(s);
        } catch (RuntimeException e) {
            log.log(Level.WARNING, "upload", e);
        }
    }

    /** Uploads what is ready and not uploaded yet, oldest first; stops at the first failure (retried next scan). */
    void scan(Settings s) {
        loadIndex();
        List<Source> sources = sources(s);
        List<Object[]> todo = new ArrayList<>();
        Set<String> present = new HashSet<>();
        for (Source src : sources) {
            File[] files = src.dir.listFiles(src.filter);
            if (files == null) {
                continue;
            }
            for (File f : files) {
                String key = src.group + '/' + f.getName();
                present.add(key);
                if (!index.contains(key) && f.isFile() && src.ready.test(f)) {
                    todo.add(new Object[]{src, f, key});
                }
            }
        }
        pruneIndex(present, sources);
        todo.sort(Comparator.comparingLong(o -> ((File) o[1]).lastModified()));
        pending = todo.size();
        int done = 0;
        for (Object[] t : todo) {
            if (done >= MAX_PER_SCAN || Thread.currentThread().isInterrupted()) {
                break;
            }
            Source src = (Source) t[0];
            File f = (File) t[1];
            String key = (String) t[2];
            if (f.length() > s.maxBytes * (src.gzip ? 8L : 1L)) {
                // Far beyond the limit even compressed: skipped once, not tried again.
                log.warning("upload: " + key + " is too large (" + (f.length() >> 20) + " MB); skipped.");
                remember(key);
                pending--;
                continue;
            }
            int code = upload(s, src, f);
            if (code == -3) {
                remember(key);
                pending--;
            } else if (code == 201 || code == 200) {
                remember(key);
                uploaded++;
                pending--;
                lastUploadMillis = System.currentTimeMillis();
                done++;
            } else if (code == 429 || code == 403 && lastError.toLowerCase(Locale.ROOT).contains("rate limit")) {
                nextScanMillis = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(15L);
                log.warning("upload: GitHub rate limit (" + lastError + "); retried in 15 minutes.");
                return;
            } else if (code == 401 || code == 403 || code == 404) {
                rejectedKey = s.key();
                log.warning("upload: GitHub refused the upload (" + code + ", " + lastError + "). Check upload.token"
                        + " (Contents: read and write) and upload.repository; uploads stop until the settings change.");
                return;
            } else if (code != -2) {
                log.warning("upload: " + key + " failed (" + (code < 0 ? lastError : "HTTP " + code + ", "
                        + lastError) + "); retried at the next scan.");
                return;
            }
            try {
                Thread.sleep(SPACING_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private List<Source> sources(Settings s) {
        List<Source> out = new ArrayList<>(5);
        FilenameFilter actrace = (d, n) -> n.endsWith(".actrace");
        long quiet = System.currentTimeMillis() - 30_000L;
        if (s.traces && traces != null) {
            out.add(new Source("traces", "traces", traces.dir(), actrace, true,
                    f -> !traces.isOpen(f.getName()) && f.lastModified() < quiet));
        }
        if (replays != null) {
            Predicate<File> written = f -> f.lastModified() < quiet;
            if (s.replays) {
                out.add(new Source("replays", "replays", replays.dir(), actrace, true, written));
                out.add(new Source("replays/kept", "replays", new File(replays.dir(), ReplayService.SAVED), actrace,
                        true, written));
            }
            if (s.testReplays) {
                out.add(new Source("replays/test", "replays", replays.testDir(), actrace, true, written));
            }
        }
        if (s.recordings && recordings != null) {
            out.add(new Source("recordings", "recordings", recordings, (d, n) -> n.endsWith(RecordingStore.SUFFIX),
                    false, f -> true));
        }
        if (s.telemetry && telemetry != null) {
            out.add(new Source("telemetry", "telemetry", telemetry.dir(), (d, n) -> n.endsWith(TelemetryService.SUFFIX), false,
                    f -> telemetry.finished(f.getName())));
        }
        return out;
    }

    /**
     * PUT {@code /repos/{repo}/contents/{server}/{category}/{name}[.gz]}. Returns the HTTP status, -1 on an I/O error
     * (lastError says which), -2 when the file vanished (a replay pruned meanwhile), -3 when it is too large.
     */
    int upload(Settings s, Source src, File f) {
        File body = null;
        try {
            File content = f;
            String name = f.getName();
            if (src.gzip) {
                body = new File(dataDir, "upload.tmp.gz");
                try (InputStream in = new BufferedInputStream(new FileInputStream(f));
                     OutputStream out = new GZIPOutputStream(new BufferedOutputStream(new FileOutputStream(body)),
                             1 << 16)) {
                    copy(in, out);
                }
                content = body;
                name = name + ".gz";
            }
            if (content.length() > s.maxBytes) {
                log.warning("upload: " + src.category + "/" + f.getName() + " is too large ("
                        + (content.length() >> 20) + " MB compressed); skipped.");
                return -3;
            }
            String path = s.server + '/' + src.category + '/' + name;
            String message = "upload " + path;
            byte[] head = ("{\"message\":" + json(message) + (s.branch.isEmpty() ? "" : ",\"branch\":"
                    + json(s.branch)) + ",\"content\":\"").getBytes(StandardCharsets.UTF_8);
            byte[] tail = "\"}".getBytes(StandardCharsets.UTF_8);
            long n = content.length();
            long length = head.length + 4L * ((n + 2L) / 3L) + tail.length;
            URL url = new URL(apiBase + "/repos/" + s.repository + "/contents/" + encodePath(path));
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(CONNECT_TIMEOUT_MS);
            c.setReadTimeout(READ_TIMEOUT_MS);
            c.setRequestMethod("PUT");
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(length);
            c.setRequestProperty("Authorization", "Bearer " + s.token);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            c.setRequestProperty("User-Agent", "Cryon");
            c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream raw = c.getOutputStream()) {
                raw.write(head);
                OutputStream b64 = Base64.getEncoder().wrap(new NonClosing(raw));
                try (InputStream in = new BufferedInputStream(Files.newInputStream(content.toPath(),
                        StandardOpenOption.READ))) {
                    copy(in, b64);
                }
                b64.close();
                raw.write(tail);
            }
            int code = c.getResponseCode();
            String answer = read(code >= 400 ? c.getErrorStream() : c.getInputStream());
            c.disconnect();
            if (code == 422 && answer.contains("sha")) {
                // "sha wasn't supplied": the path exists already (uploaded before the index was written).
                lastError = "";
                return 200;
            }
            if (code >= 300) {
                lastError = "HTTP " + code + ": " + shortMessage(answer);
            } else {
                lastError = "";
            }
            return code;
        } catch (java.io.FileNotFoundException e) {
            return f.exists() ? fail(e) : -2;
        } catch (IOException e) {
            return fail(e);
        } finally {
            if (body != null && body.exists() && !body.delete()) {
                body.deleteOnExit();
            }
        }
    }

    private int fail(IOException e) {
        lastError = e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage());
        return -1;
    }

    // ---- index -----------------------------------------------------------------------------------------------------

    private void loadIndex() {
        if (indexLoaded) {
            return;
        }
        indexLoaded = true;
        if (!indexFile.isFile()) {
            return;
        }
        try {
            for (String line : Files.readAllLines(indexFile.toPath(), StandardCharsets.UTF_8)) {
                if (!line.trim().isEmpty()) {
                    index.add(line.trim());
                }
            }
        } catch (IOException e) {
            log.log(Level.WARNING, "Could not read " + indexFile, e);
        }
    }

    private void remember(String key) {
        index.add(key);
        try {
            Files.write(indexFile.toPath(), Collections.singletonList(key), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            log.log(Level.WARNING, "Could not write " + indexFile, e);
        }
    }

    /** Entries of files that are gone (pruned replays, old telemetry) are dropped, so the index stays small. */
    private void pruneIndex(Set<String> present, List<Source> sources) {
        Set<String> scanned = new HashSet<>();
        for (Source s : sources) {
            scanned.add(s.group);
        }
        boolean changed = index.removeIf(k -> {
            int slash = k.lastIndexOf('/');
            return slash > 0 && scanned.contains(k.substring(0, slash)) && !present.contains(k);
        });
        if (!changed) {
            return;
        }
        try {
            List<String> lines = new ArrayList<>(index);
            Collections.sort(lines);
            File tmp = new File(indexFile.getPath() + ".tmp");
            Files.write(tmp.toPath(), lines, StandardCharsets.UTF_8);
            Files.move(tmp.toPath(), indexFile.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            log.log(Level.WARNING, "Could not write " + indexFile, e);
        }
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    /** A folder name GitHub and every file system accept: letters, digits, '-', '_' and '.'. */
    static String folderName(String s) {
        String v = s == null ? "" : s.trim().replaceAll("[^A-Za-z0-9_.-]", "-").replaceAll("^\\.+", "");
        return v.isEmpty() ? "server" : v;
    }

    static String encodePath(String path) {
        StringBuilder b = new StringBuilder(path.length() + 16);
        for (String part : path.split("/")) {
            if (b.length() > 0) {
                b.append('/');
            }
            try {
                b.append(java.net.URLEncoder.encode(part, "UTF-8").replace("+", "%20"));
            } catch (java.io.UnsupportedEncodingException e) {
                throw new IllegalStateException(e);
            }
        }
        return b.toString();
    }

    static String json(String s) {
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '"' || ch == '\\') {
                b.append('\\').append(ch);
            } else if (ch < 0x20) {
                b.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
            } else {
                b.append(ch);
            }
        }
        return b.append('"').toString();
    }

    private static String shortMessage(String answer) {
        int i = answer.indexOf("\"message\"");
        if (i < 0) {
            return answer.length() > 120 ? answer.substring(0, 120) : answer;
        }
        int start = answer.indexOf('"', answer.indexOf(':', i) + 1);
        int end = start < 0 ? -1 : answer.indexOf('"', start + 1);
        return start < 0 || end < 0 ? answer : answer.substring(start + 1, end);
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream s = in) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = s.read(buf)) > 0 && b.size() < 65536) {
                b.write(buf, 0, n);
            }
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** Lets the Base64 wrapper finish its padding without closing the connection's stream. */
    private static final class NonClosing extends java.io.FilterOutputStream {
        NonClosing(OutputStream out) {
            super(out);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        @Override
        public void close() throws IOException {
            flush();
        }
    }
}
