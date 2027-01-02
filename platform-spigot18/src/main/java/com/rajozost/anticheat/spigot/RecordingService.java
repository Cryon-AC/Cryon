package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.rajozost.anticheat.replay.ContinuousRecorder;
import com.rajozost.anticheat.replay.RecordingStore;
import com.rajozost.anticheat.replay.TraceAnonymizer;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.util.Collection;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Constant recording ({@code recording.*}, off by default): every player's packets go to
 * {@code plugins/Cryon/recordings/} from login to logout, under the server's pseudonym for the player. Recording runs on
 * the network threads, compression and files on the {@link RecordingStore}'s thread; nothing runs on the main thread.
 */
final class RecordingService {

    private final SessionRegistry sessions;
    private final CheckService checks;
    private final byte[] key;
    private final RecordingStore store;

    RecordingService(Plugin plugin, SessionRegistry sessions, CheckService checks, File dir) {
        this.sessions = sessions;
        this.checks = checks;
        this.key = checks.pseudonymKey();
        this.store = new RecordingStore(dir, plugin.getLogger()::warning);
        sessions.onCreate(this::update);
        sessions.onRemove(session -> onNetwork(session, () -> stop(session)));
    }

    /** At start and whenever {@code recording.*} may have changed. */
    void settingsChanged() {
        RecordingSettings s = checks.settings().recordingSettings();
        store.limits((long) s.maxDiskMb << 20, TimeUnit.DAYS.toMillis(s.maxAgeDays));
        for (Session session : sessions.all()) {
            onNetwork(session, () -> update(session));
        }
    }

    /** Main thread, on disable: ends every recording and waits for the files. */
    void stop() {
        checks.setRecordings(null);
        Collection<Session> all = sessions.all();
        CountDownLatch ended = new CountDownLatch(all.size());
        for (Session session : all) {
            onNetwork(session, () -> {
                stop(session);
                ended.countDown();
            });
        }
        try {
            ended.await(2L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        store.close(5);
    }

    File dir() {
        return store.dir();
    }

    /** {@code /cryon record [on|off]}. */
    void command(CommandSender sender, String[] args) {
        String sub = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "";
        if (sub.equals("on") || sub.equals("off")) {
            checks.settings().setRecording(sub.equals("on"), sender.getName());
        }
        RecordingSettings s = checks.settings().recordingSettings();
        sender.sendMessage(ChatColor.WHITE + "Recording every player: " + (s.enabled ? ChatColor.GREEN + "on"
                : ChatColor.RED + "off") + ChatColor.WHITE + ", " + store.count() + " finished files, "
                + (store.bytes() + (1L << 20) - 1L >> 20) + " of at most " + s.maxDiskMb + " MB in recordings/"
                + (s.enabled && store.full() ? ChatColor.RED + " (paused: no room on the disk)" : ""));
        sender.sendMessage(ChatColor.GRAY + " /cryon record on|off. Players are stored under a pseudonym; the oldest files"
                + " are deleted first.");
    }

    private static void onNetwork(Session session, Runnable task) {
        ChannelHelper.runInEventLoop(session.user().getChannel(), task);
    }

    /** Network thread (or before the first packet): starts or ends the recording as the settings say. */
    private void update(Session session) {
        RecordingSettings s = checks.settings().recordingSettings();
        boolean records = session.recorders.recording() != null;
        UUID id = session.context().uuid();
        if (s.enabled && !records && id != null) {
            session.recorders.setRecording(recorder(session, id, s));
        } else if (!s.enabled && records) {
            stop(session);
        }
    }

    private static void stop(Session session) {
        ContinuousRecorder r = session.recorders.recording();
        if (r != null) {
            session.recorders.setRecording(null);
            r.close();
        }
    }

    private ContinuousRecorder recorder(Session session, UUID id, RecordingSettings s) {
        String pseudonym = TraceAnonymizer.pseudonym(key, id, "player-");
        ContinuousRecorder r = new ContinuousRecorder(session.context(), () -> store.open(pseudonym), pseudonym,
                TraceAnonymizer.pseudonymUuid(key, id), TimeUnit.MINUTES.toNanos(s.fileMinutes));
        // The chunk columns as BlockSync follows them, so a file replays PredictionA's world like the plugin's.
        r.keyframeExtra((w, nanos) -> session.blockSync().traceColumns(w, nanos,
                session.context().latency().ackedSequence()));
        return r;
    }
}
