package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.telemetry.TelemetryDay;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** {@code /ac telemetry} and {@code /ac upload}: today's counts and the uploader's state. */
final class TelemetryCommand {

    private TelemetryService telemetry;
    private UploadService upload;

    /** Both start after the commands; null while off. */
    void services(TelemetryService telemetry, UploadService upload) {
        this.telemetry = telemetry;
        this.upload = upload;
    }

    /** {@code /ac telemetry}: today's counts so far, the checks with the most flags first. */
    void telemetry(CommandSender to) {
        TelemetryService t = telemetry;
        if (t == null) {
            to.sendMessage(ChatColor.WHITE + "Telemetry is off (telemetry.enabled in config.yml, needs a restart).");
            return;
        }
        TelemetryDay d = t.snapshot();
        to.sendMessage(ChatTheme.PREFIX + "Telemetry " + d.day + ChatColor.WHITE + ": " + d.sessions
                + " sessions ended, " + t.online() + " online, " + Math.round(d.minutes) + " player minutes ("
                + t.dir().getName() + "/" + d.day + TelemetryService.SUFFIX + ")");
        List<Map.Entry<String, TelemetryDay.CheckStats>> rows =
                new ArrayList<>(d.checks().entrySet());
        rows.sort((a, b) -> a.getValue().flags != b.getValue().flags
                ? Long.compare(b.getValue().flags, a.getValue().flags)
                : Long.compare(b.getValue().failures, a.getValue().failures));
        int shown = 0;
        for (Map.Entry<String, TelemetryDay.CheckStats> e : rows) {
            if (shown++ >= 12) {
                to.sendMessage(ChatColor.GRAY + " ... " + (rows.size() - 12) + " more checks in the file");
                break;
            }
            TelemetryDay.CheckStats c = e.getValue();
            double per = d.flagsPerThousandMinutes(e.getKey());
            double share = d.flaggedShare(e.getKey());
            double max = c.unflagged.max();
            to.sendMessage((c.flags > 0 ? ChatColor.YELLOW : ChatColor.WHITE) + String.format(Locale.ROOT,
                    " %-16s %d failures, %d flags (%s per 1000 min), %s of sessions flagged, max unflagged %s",
                    e.getKey(), c.failures, c.flags, Double.isNaN(per) ? "-" : String.format(Locale.ROOT, "%.2f", per),
                    Double.isNaN(share) ? "-" : String.format(Locale.ROOT, "%.1f%%", 100.0D * share),
                    Double.isNaN(max) ? "-" : MarginsCommand.number(max)));
        }
        UploadService u = upload;
        to.sendMessage(ChatColor.WHITE + "Upload: " + (u == null ? "not started" : u.status()));
    }

    /** {@code /ac upload [now]}: the uploader's state; {@code now} scans at once. */
    void upload(CommandSender to, String[] args) {
        UploadService u = upload;
        if (u == null) {
            to.sendMessage(ChatColor.WHITE + "Upload: not started");
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("now")) {
            u.scanNow();
            to.sendMessage(ChatColor.WHITE + "Upload: scanning now.");
        }
        to.sendMessage(ChatColor.WHITE + "Upload: " + u.status());
    }
}
