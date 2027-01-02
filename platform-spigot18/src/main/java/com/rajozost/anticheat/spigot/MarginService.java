package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.movement.MoveFixTracker;
import com.rajozost.anticheat.core.profile.CombatProfile;
import com.rajozost.anticheat.core.profile.MarginBoard;
import com.rajozost.anticheat.core.perf.Perf;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.logging.Level;

/**
 * {@code /ac margins}: every 30 s (and when a player leaves) each session offers its highest legit values to the
 * {@link MarginBoard}; a session that has failed a check offers nothing for it, so the board shows how close the
 * players who never failed came to each limit. Kept in {@code plugins/Cryon/margins.properties}.
 */
final class MarginService {

    static final long PERIOD_TICKS = 600L;

    private final Plugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final File file;
    private final MarginBoard board = new MarginBoard();
    /** Rate-limits a failing write, so a full or hanging disk cannot log a stack trace every 30 s. */
    private final FailureLog writeFailures;
    private BukkitTask task;
    private volatile boolean dirty;
    /** Each ended session's highest legit values also go to the day's telemetry (null when telemetry is off). */
    private volatile TelemetryService telemetry;
    /** Metric name -> {check, unit, limit} as last defined (replaced whole, read from any thread). */
    private volatile java.util.Map<String, Object[]> defined = java.util.Collections.emptyMap();

    MarginService(Plugin plugin, SessionRegistry sessions, CheckService checks, File file) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
        this.file = file;
        this.writeFailures = new FailureLog(plugin.getLogger());
        defineAll();
        if (file.isFile()) {
            try {
                board.load(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            } catch (IOException e) {
                plugin.getLogger().log(Level.WARNING, "Could not read " + file, e);
            }
        }
        sessions.onRemove(s -> {
            offer(s, true);
            dirty = true;
        });
    }

    void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::tick), PERIOD_TICKS, PERIOD_TICKS);
    }

    void setTelemetry(TelemetryService telemetry) {
        this.telemetry = telemetry;
    }

    /** Sessions still online end here: no remove event follows a shutdown. */
    void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        for (Session s : sessions.all()) {
            offer(s, true);
        }
        save();
    }

    /** The limits follow the live config (a reload changes them). */
    private void defineAll() {
        CheckConfig c = checks.rules().config();
        board.define("reach.ray", "ReachA", "blocks", 3.0D);
        board.define("reach.point", "HitboxA", "blocks", 3.0D);
        board.define("prediction.offset", "PredictionA", "blocks", Double.NaN);
        board.define("knockback.hold", "KnockbackDelayB", "ms",
                KnockbackDelayChecks.SMALL_ONSET_MS + c.get(CheckType.KNOCKBACK_DELAY_B).margin);
        board.define("cps.5s", "AutoClickerA", "cps", c.get(CheckType.AUTOCLICKER_A).margin);
        board.define("cps.1s", "AutoClickerA", "clicks", Double.NaN);
        board.define("ping.excess", "PingSpoofC", "ms", c.get(CheckType.PINGSPOOF_C).margin);
        board.define("ping.hold", "PingSpoofD", "ms", c.get(CheckType.PINGSPOOF_D).margin);
        board.define("movefix.window", "KillAuraH", "of 16", MoveFixTracker.NEED);
        board.define("steal.1s", "ChestStealerC", "slots",
                ChestStealerChecks.RATE_LIMIT + c.get(CheckType.CHESTSTEALER_C).margin);
        java.util.Map<String, Object[]> next = new java.util.HashMap<>();
        for (MarginBoard.Entry e : board.entries()) {
            next.put(e.metric, new Object[]{e.check, e.unit, e.limit});
        }
        defined = next;
    }

    private void tick() {
        defineAll();
        for (Session s : sessions.all()) {
            offer(s, false);
        }
        if (dirty) {
            flush();
        }
    }

    /** Any thread: the session's maxima so far, skipping each check it has failed. */
    private void offer(Session s, boolean ended) {
        String name = s.context().name();
        if (name == null) {
            return;
        }
        long now = System.currentTimeMillis();
        CombatProfile profile = s.check(CombatProfile.class);
        if (profile != null) {
            put("reach.ray", profile.maxRayWithin(), name, now, ended);
            put("reach.point", profile.maxPointWithin(), name, now, ended);
        }
        PredictionChecks prediction = s.check(PredictionChecks.class);
        if (prediction != null) {
            if (prediction.failures() == 0L) {
                put("prediction.offset", prediction.maxPassed(), name, now, ended);
            }
            if (prediction.moveFixFailures() == 0L) {
                put("movefix.window", prediction.moveFix().maxWindow(), name, now, ended);
            }
        }
        KnockbackDelayChecks kb = s.check(KnockbackDelayChecks.class);
        if (kb != null && kb.failures(CheckType.KNOCKBACK_DELAY_B) == 0L) {
            put("knockback.hold", kb.maxOnsetMs(), name, now, ended);
        }
        AutoClickerChecks clicker = s.check(AutoClickerChecks.class);
        if (clicker != null && clicker.failures(CheckType.AUTOCLICKER_A) == 0L) {
            put("cps.5s", clicker.maxWindowCps(), name, now, ended);
            put("cps.1s", clicker.maxSecondClicks(), name, now, ended);
        }
        ChestStealerChecks stealer = s.check(ChestStealerChecks.class);
        if (stealer != null && stealer.failures(CheckType.CHESTSTEALER_C) == 0L) {
            put("steal.1s", stealer.maxRateSum(), name, now, ended);
        }
        PingSpoofChecks ping = s.check(PingSpoofChecks.class);
        if (ping != null) {
            if (ping.kernelPing().samples() > 0L && ping.failures(CheckType.PINGSPOOF_C) == 0L) {
                put("ping.excess", ping.kernelPing().maxExcessNanos() / 1e6, name, now, ended);
            }
            if (ping.kernelHold().judged() > 0L && ping.failures(CheckType.PINGSPOOF_D) == 0L) {
                put("ping.hold", ping.kernelHold().maxHoldNanos() / 1e6, name, now, ended);
            }
        }
    }

    private void put(String metric, double value, String name, long now, boolean ended) {
        board.offer(metric, value, name, now);
        if (ended && value > 0.0D) {
            board.counted(metric);
            TelemetryService t = telemetry;
            Object[] d = t == null ? null : defined.get(metric);
            if (d != null) {
                t.sessionMetric(metric, (String) d[0], (String) d[1], (Double) d[2], value);
            }
        }
        dirty = true;
    }

    List<MarginBoard.Entry> entries() {
        return board.entries();
    }

    void reset() {
        board.reset();
        flush();
    }

    /**
     * Serialises the board here, on the caller's thread, then writes the file on the violations-log writer, so the
     * main thread never waits on the disk. Falls back to this thread only if that writer has already stopped.
     */
    private void flush() {
        dirty = false;
        String data = board.save();
        if (!checks.log().runOnWriter(() -> writeData(data))) {
            writeData(data);
        }
    }

    /** Shutdown: the writer may be gone, so write on this thread (the main thread, once per disable). */
    private void save() {
        dirty = false;
        writeData(board.save());
    }

    private void writeData(String data) {
        try {
            File tmp = new File(file.getPath() + ".tmp");
            Files.write(tmp.toPath(), data.getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            writeFailures.failed("Writing " + file.getName(), e);
        }
    }
}
