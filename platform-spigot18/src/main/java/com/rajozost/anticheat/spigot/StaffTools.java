package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.spigot.menu.CheckMenu;
import java.io.File;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * What staff see and use on every server: {@code /cryon} and the menu, replays and recordings, margins, telemetry with
 * its upload, and the reports of testers. Main thread.
 */
final class StaffTools {

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final ReplayService replays;
    private final RecordingService recordings;
    private CheckMenu menu;
    private MarginService margins;
    /** Null on a modern server: it plays 1.8's packets. */
    private PlaybackService watching;
    private Diagnostics diagnostics;
    private TelemetryService telemetry;
    private UploadService upload;
    private ReportService reports;

    /** Before the packet listeners, so every new session gets its replay buffer. */
    StaffTools(JavaPlugin plugin, SessionRegistry sessions, CheckService checks, MainTick mainTick) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
        replays = new ReplayService(plugin, sessions, checks, new File(plugin.getDataFolder(), "replays"));
        replays.start(mainTick);
        recordings = new RecordingService(plugin, sessions, checks, new File(plugin.getDataFolder(), "recordings"));
        checks.setRecordings(recordings);
        recordings.settingsChanged();
    }

    /** After every service the commands ask; the ones this server has are set on {@link #diagnostics()} next. */
    void start(MainTick mainTick) {
        File folder = plugin.getDataFolder();
        folder.mkdirs();
        menu = new CheckMenu(plugin, checks, sessions.engine(), ClientVersions.otherReleases(plugin));
        menu.start();
        margins = new MarginService(plugin, sessions, checks, new File(folder, "margins.properties"));
        margins.start();
        if (sessions.engine().fullPlatform()) {
            watching = new PlaybackService(plugin, sessions, replays);
            watching.start(mainTick);
        }
        diagnostics = new Diagnostics(plugin, sessions, checks, menu, new File(folder, "traces"), replays, watching,
                recordings, margins);
        plugin.getServer().getPluginManager().registerEvents(diagnostics.watch(), plugin);
        // Telemetry (A3) counts every session from the first join; the uploader (A2) sends finished files to GitHub.
        if (plugin.getConfig().getBoolean("telemetry.enabled", true)) {
            telemetry = new TelemetryService(plugin, sessions, new File(folder, "telemetry"));
            telemetry.configure(plugin.getConfig().getInt("telemetry.keep-days", 90));
            telemetry.start();
            checks.setTelemetry(telemetry);
            margins.setTelemetry(telemetry);
        }
        upload = new UploadService(plugin, folder, diagnostics.traces(), replays, recordings.dir(), telemetry);
        upload.start();
        diagnostics.telemetry().services(telemetry, upload);
        // /cryon report: testers send the last minutes of their own trace (pseudonymized).
        reports = new ReportService(plugin, sessions, checks.pseudonymKey(), new File(folder, "reports"));
        checks.setReports(reports);
        reports.start();
        // /cryon (alias /ac): staff commands, and report for testers.
        PluginCommand cryon = plugin.getCommand("cryon");
        if (cryon != null) {
            CryonCommand router = new CryonCommand(diagnostics, reports);
            cryon.setExecutor(router);
            cryon.setTabCompleter(router);
        }
    }

    Diagnostics diagnostics() {
        return diagnostics;
    }

    /** First of what players see: it puts staff back where they were. */
    void stopWatching() {
        if (watching != null) {
            watching.stop();
        }
    }

    /** After the packet listeners. */
    void stop() {
        if (menu != null) {
            menu.stop();
        }
        if (margins != null) {
            margins.stop();
        }
        if (upload != null) {
            upload.stop();
        }
        if (reports != null) {
            checks.setReports(null);
            reports.stop();
        }
        if (telemetry != null) {
            checks.setTelemetry(null);
            telemetry.stop();
        }
        if (diagnostics != null) {
            diagnostics.closeAll();
        }
        replays.stop();
        recordings.stop();
        if (diagnostics != null) {
            for (Session session : sessions.all()) {
                // Sessions still online keep their combat counters (the history thread writes them on close).
                diagnostics.profiles().keep(session);
            }
        }
    }
}
