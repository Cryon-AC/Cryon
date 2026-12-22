package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.replay.ReplayRecorder;
import com.rajozost.anticheat.replay.TraceAnonymizer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

/**
 * {@code /cryon report [reason]}: players with {@link #PERMISSION} (testers) record into a bounded
 * {@link ReplayRecorder} ring of the last {@code report.minutes}; the command hands out that ring at once as a trace,
 * which is pseudonymized ({@link TraceAnonymizer}: name, UUID, names in flag details; traces hold no addresses),
 * gzipped, saved in {@code reports/} and sent to {@code report.upload-url} (a Discord webhook or any https endpoint)
 * on one background thread. Recording runs on the network threads like auto-replay (no allocation after warm-up);
 * the main thread only checks permissions every 5 s and samples blocks around reporters. The URL is never logged.
 */
final class ReportService implements CommandExecutor, TabCompleter, Listener {

    static final String PERMISSION = Permissions.REPORT;
    private static final String PREFIX = ChatTheme.PREFIX;
    private static final int SEGMENTS = ReplayRecorder.SEGMENTS;
    private static final int MAX_REASON = 120;
    private static final int MAX_BLOCK_PLAYERS = 16;
    private static final int PERMISSION_TICKS = 100;
    static final String SUFFIX = ".actrace.gz";

    /** What the network thread's capture needs to be written; set by the command, taken by the capture. */
    private static final class Pending {
        final UUID player;
        final String realName;
        final String reason;
        final String[] scrub;

        Pending(UUID player, String realName, String reason, String[] scrub) {
            this.player = player;
            this.realName = realName;
            this.reason = reason;
            this.scrub = scrub;
        }
    }

    private final Plugin plugin;
    private final SessionRegistry sessions;
    private final byte[] key;
    private final File dir;
    private final ThreadPoolExecutor worker;
    private volatile ReportSettings settings = ReportSettings.DEFAULTS;
    /** Bumped when the buffer shape changes: recorders of an older generation are replaced. */
    private volatile int generation;
    private final Map<UUID, Integer> recorderGeneration = new ConcurrentHashMap<>();
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    /** Main thread: when each player may report again ({@code System.nanoTime()}); kept across rejoins. */
    private final Map<UUID, Long> cooldownUntil = new HashMap<>();
    /** Main thread: blocks written so far per reporter. */
    private final Map<UUID, TraceBlocks> blocks = new HashMap<>();
    private final org.bukkit.Location at = new org.bukkit.Location(null, 0, 0, 0);
    private volatile int reporters;
    private BukkitTask permissionTask;
    private BukkitTask blockTask;
    /** Background thread only; -1 until the folder was scanned. */
    private int nextNumber = -1;

    ReportService(Plugin plugin, SessionRegistry sessions, byte[] key, File dir) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.key = key;
        this.dir = dir;
        // One thread, a short queue: reports beyond it are refused rather than held in memory.
        this.worker = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(4), r -> {
            Thread t = new Thread(r, "Cryon-reports");
            t.setDaemon(true);
            return t;
        }, (r, e) -> plugin.getLogger().warning("Report: too many reports at once; one was dropped."));
        worker.allowCoreThreadTimeOut(true);
        sessions.onRemove(this::detach);
    }

    /** Main thread, at start and on every reload. */
    void configure(ReportSettings next) {
        ReportSettings old = settings;
        settings = next;
        if (!next.sameBuffer(old)) {
            generation++;
        }
        if (next.badUrl()) {
            plugin.getLogger().warning("report.upload-url is not an https URL; reports are kept on disk only.");
        }
    }

    void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        permissionTask = Bukkit.getScheduler().runTaskTimer(plugin,
                MainTick.timed(Perf.Part.OTHER, this::scanPermissions), 20L, PERMISSION_TICKS);
        blockTask = Bukkit.getScheduler().runTaskTimer(plugin,
                MainTick.timed(Perf.Part.TRACE, this::sampleBlocks), 1L, 1L);
    }

    void stop() {
        if (permissionTask != null) {
            permissionTask.cancel();
        }
        if (blockTask != null) {
            blockTask.cancel();
        }
        worker.shutdown();
        try {
            worker.awaitTermination(5L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        update(event.getPlayer());
    }

    // ---- recorders --------------------------------------------------------------------------------------------

    /** Main thread, every 5 s: recorders follow {@link #PERMISSION} (permission plugins change it at any time). */
    private void scanPermissions() {
        int n = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (update(p)) {
                n++;
            }
        }
        reporters = n;
    }

    /** Main thread: attaches, replaces or removes the player's recorder; true if the player should record. */
    private boolean update(Player player) {
        Session s = sessions.get(player.getUniqueId());
        if (s == null) {
            return false;
        }
        boolean want = settings.enabled && player.hasPermission(PERMISSION);
        ReplayRecorder have = s.report();
        Integer gen = recorderGeneration.get(player.getUniqueId());
        int now = generation;
        if (want == (have != null) && (!want || gen != null && gen == now)) {
            return want;
        }
        if (want) {
            reporters++;
        }
        ChannelHelper.runInEventLoop(s.user().getChannel(), () -> {
            ReplayRecorder old = s.report();
            if (old != null) {
                old.close(System.nanoTime());
            }
            if (want) {
                s.setReport(recorder(s));
                recorderGeneration.put(player.getUniqueId(), now);
            } else {
                s.setReport(null);
                recorderGeneration.remove(player.getUniqueId());
            }
        });
        return want;
    }

    private ReplayRecorder recorder(Session session) {
        ReportSettings s = settings;
        // The window is 2-3 segments: at least report.minutes.
        long segment = TimeUnit.MINUTES.toNanos(s.minutes) / (SEGMENTS - 1);
        UUID id = session.context().uuid();
        ReplayRecorder r = new ReplayRecorder(session.context(), c -> captured(id, c), "report", segment, 0L, 0L,
                s.maxKbPerPlayer * 1024 / SEGMENTS);
        // The chunk columns as BlockSync follows them, so a clip replays PredictionA's world like the plugin's.
        r.keyframeExtra((w, nanos) -> session.blockSync().traceColumns(w, nanos,
                session.context().latency().ackedSequence()));
        return r;
    }

    private void detach(Session session) {
        ReplayRecorder r = session.report();
        UUID id = session.context().uuid();
        if (id != null) {
            recorderGeneration.remove(id);
            pending.remove(id);
        }
        if (r != null) {
            ChannelHelper.runInEventLoop(session.user().getChannel(), () -> r.close(System.nanoTime()));
        }
    }

    /** Main thread, every tick while anyone records: new or changed blocks around reporters (at most 16). */
    private void sampleBlocks() {
        if (reporters == 0 || !settings.blocks) {
            blocks.clear();
            return;
        }
        Iterator<Map.Entry<UUID, TraceBlocks>> it = blocks.entrySet().iterator();
        while (it.hasNext()) {
            Session s = sessions.get(it.next().getKey());
            if (s == null || s.report() == null) {
                it.remove();
            }
        }
        int sampled = 0;
        for (Session s : sessions.all()) {
            ReplayRecorder r = s.report();
            if (r == null) {
                continue;
            }
            if (sampled++ >= MAX_BLOCK_PLAYERS) {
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
                // A new segment (or a snapshot) started over: its keyframe holds no blocks.
                b.reset();
            }
            player.getLocation(at);
            int n = b.scan(player.getWorld(), at.getX(), at.getY(), at.getZ());
            boolean box = b.takeNewBox();
            boolean scanReset = b.boxReset();
            int bx0 = b.boxX0();
            int by0 = b.boxY0();
            int bz0 = b.boxZ0();
            int bx1 = b.boxX1();
            int by1 = b.boxY1();
            int bz1 = b.boxZ1();
            if (n == 0 && !box) {
                continue;
            }
            int[] cells = Arrays.copyOf(b.result(), n * 4);
            ChannelHelper.runInEventLoop(s.user().getChannel(), () -> {
                if (s.report() != r) {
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
        at.setWorld(null);
    }

    // ---- command ----------------------------------------------------------------------------------------------

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || !args[0].equalsIgnoreCase("report")) {
            sender.sendMessage(PREFIX + "Usage: /" + label + " report [reason]");
            return true;
        }
        if (!(sender instanceof Player)) {
            sender.sendMessage(PREFIX + "Only players can report their own trace.");
            return true;
        }
        Player player = (Player) sender;
        if (!player.hasPermission(PERMISSION)) {
            sender.sendMessage(ChatColor.RED + "You do not have permission to send reports.");
            return true;
        }
        String reason = String.join(" ", Arrays.asList(args).subList(1, args.length));
        sender.sendMessage(PREFIX + report(player, reason));
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1 && "report".startsWith(args[0].toLowerCase(java.util.Locale.ROOT))) {
            return Collections.singletonList("report");
        }
        return Collections.emptyList();
    }

    /** Main thread: starts a report; returns the message for the player. */
    String report(Player player, String rawReason) {
        ReportSettings s = settings;
        if (!s.enabled) {
            return "Reports are turned off on this server.";
        }
        UUID id = player.getUniqueId();
        long now = System.nanoTime();
        Long until = cooldownUntil.get(id);
        if (until != null && now - until < 0) {
            return "Wait " + Math.max(1L, TimeUnit.NANOSECONDS.toSeconds(until - now)) + " s before the next report.";
        }
        Session session = sessions.get(id);
        ReplayRecorder r = session == null ? null : session.report();
        if (r == null) {
            // Permission just granted: start now; the next report has something in it.
            update(player);
            return "Recording has just started; report again in a minute.";
        }
        List<String> names = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            names.add(p.getName());
        }
        names.sort(Comparator.comparingInt(String::length).reversed());
        String[] scrub = names.toArray(new String[0]);
        String reason = cleanReason(rawReason, scrub);
        if (pending.putIfAbsent(id, new Pending(id, player.getName(), reason, scrub)) != null) {
            return "Your last report is still being saved.";
        }
        cooldownUntil.put(id, now + TimeUnit.SECONDS.toNanos(s.cooldownSeconds));
        ChannelHelper.runInEventLoop(session.user().getChannel(), () -> {
            if (session.report() != r || !r.snapshot(System.nanoTime(), "report")) {
                pending.remove(id);
                tell(id, "Nothing recorded yet; try again in a moment.");
                clearCooldown(id);
            }
        });
        return "Saving the last " + s.minutes + " minutes of your trace...";
    }

    private void clearCooldown(UUID id) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, () -> cooldownUntil.remove(id));
        }
    }

    /** At most {@value #MAX_REASON} printable characters; colour codes and online players' names removed. */
    static String cleanReason(String raw, String[] names) {
        if (raw == null) {
            return "";
        }
        StringBuilder b = new StringBuilder(Math.min(raw.length(), MAX_REASON));
        for (int i = 0; i < raw.length() && b.length() < MAX_REASON; i++) {
            char c = raw.charAt(i);
            if (c == '\u00a7') {
                i++;
            } else if (c >= 0x20 && c != 0x7f) {
                b.append(c);
            }
        }
        String out = b.toString().trim();
        for (String n : names) {
            if (n != null && n.length() >= 3) {
                out = out.replaceAll("(?i)(?<![A-Za-z0-9_])" + java.util.regex.Pattern.quote(n)
                        + "(?![A-Za-z0-9_])", "player");
            }
        }
        return out;
    }

    // ---- writing and upload -----------------------------------------------------------------------------------

    /** Network thread: the snapshot is done; the rest runs on the report thread. */
    private void captured(UUID id, ReplayRecorder.Capture c) {
        Pending p = id == null ? null : pending.remove(id);
        if (p == null) {
            // A recorder closing (logout, settings) hands out nothing a player asked for.
            return;
        }
        worker.execute(() -> write(p, c));
    }

    private void write(Pending p, ReplayRecorder.Capture c) {
        ReportSettings s = settings;
        String pseudonym = TraceAnonymizer.pseudonym(key, p.player, "tester-");
        byte[] gzip;
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream(Math.max(1024, c.trace.length / 4));
            try (GZIPOutputStream z = new GZIPOutputStream(b, 8192)) {
                String comment = "report" + (p.reason.isEmpty() ? "" : ": " + p.reason);
                String[] scrub = Arrays.copyOf(p.scrub, p.scrub.length + 1);
                scrub[p.scrub.length] = p.realName;
                TraceAnonymizer.copy(c.trace, z, pseudonym, TraceAnonymizer.pseudonymUuid(key, p.player), comment,
                        scrub);
            }
            gzip = b.toByteArray();
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().warning("Report: could not build the trace: " + e);
            tell(p.player, ChatColor.RED + "Your report could not be saved.");
            return;
        }
        if (!dir.isDirectory() && !dir.mkdirs()) {
            plugin.getLogger().warning("Report: cannot create " + dir);
            tell(p.player, ChatColor.RED + "Your report could not be saved.");
            return;
        }
        if (nextNumber < 0) {
            nextNumber = highestNumber(dir) + 1;
        }
        int number = nextNumber++;
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        File file = new File(dir, String.format(java.util.Locale.ROOT, "%04d_%s-%s%s", number, pseudonym, stamp, SUFFIX));
        try {
            File tmp = new File(dir, file.getName() + ".tmp");
            Files.write(tmp.toPath(), gzip);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            plugin.getLogger().warning("Report: writing " + file.getName() + " failed: " + e);
            tell(p.player, ChatColor.RED + "Your report could not be saved.");
            return;
        }
        prune(dir, s.maxFiles);
        long kb = (gzip.length + 1023) / 1024;
        long seconds = Math.round(c.beforeNanos / 1e9);
        plugin.getLogger().info("Report #" + number + " saved: " + file.getName() + " (" + kb + " KB, " + seconds
                + " s)");
        String sent;
        if (!s.uploads()) {
            sent = "saved on the server";
        } else if (gzip.length > (long) s.maxUploadKb * 1024) {
            plugin.getLogger().warning("Report #" + number + ": " + kb + " KB is above report.max-upload-kb; kept on"
                    + " disk only.");
            sent = "saved on the server (too large to upload)";
        } else {
            String message = "Cryon report #" + number + " from " + pseudonym + " (" + seconds + " s, " + kb + " KB)"
                    + (p.reason.isEmpty() ? "" : ": " + p.reason);
            try {
                int code = ReportUpload.send(s.uploadUrl, message, file.getName(), gzip);
                if (code / 100 == 2) {
                    sent = "uploaded";
                } else {
                    plugin.getLogger().warning("Report #" + number + ": upload refused (HTTP " + code + "); kept on"
                            + " disk.");
                    sent = "saved on the server (upload failed)";
                }
            } catch (IOException e) {
                plugin.getLogger().warning("Report #" + number + ": upload failed (" + e.getMessage() + "); kept on"
                        + " disk.");
                sent = "saved on the server (upload failed)";
            }
        }
        tell(p.player, "Report #" + number + " " + sent + ": " + seconds + " s, " + kb + " KB. Thank you!");
    }

    private void tell(UUID id, String message) {
        if (!plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                p.sendMessage(PREFIX + message);
            }
        });
    }

    static int highestNumber(File dir) {
        int max = 0;
        String[] names = dir.list();
        if (names == null) {
            return 0;
        }
        for (String n : names) {
            int u = n.indexOf('_');
            if (u > 0 && n.endsWith(SUFFIX)) {
                try {
                    max = Math.max(max, Integer.parseInt(n.substring(0, u)));
                } catch (NumberFormatException ignored) {
                    // Not ours.
                }
            }
        }
        return max;
    }

    /** Deletes the oldest reports (by number) beyond {@code keep}. */
    static void prune(File dir, int keep) {
        File[] files = dir.listFiles((d, n) -> n.endsWith(SUFFIX) && n.indexOf('_') > 0);
        if (files == null || files.length <= keep) {
            return;
        }
        Arrays.sort(files, Comparator.comparingInt(ReportService::number));
        for (int i = 0; i < files.length - keep; i++) {
            if (!files[i].delete()) {
                break;
            }
        }
    }

    private static int number(File f) {
        String n = f.getName();
        try {
            return Integer.parseInt(n.substring(0, n.indexOf('_')));
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }
}
