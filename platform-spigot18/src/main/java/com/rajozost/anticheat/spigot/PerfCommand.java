package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.perf.Perf;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** {@code /ac perf}: what the anti-cheat costs the server. */
final class PerfCommand {

    private static final int PERF_DETAIL_DEFAULT = 30;
    private static final int PERF_DETAIL_MAX = 300;
    private static final int PERF_DETAIL_LINES = 15;

    private final Plugin plugin;

    PerfCommand(Plugin plugin) {
        this.plugin = plugin;
    }

    /**
     * {@code /ac perf}: the anti-cheat's own cost since the last reset (packets in/out on the network threads, the
     * main-thread work per server tick). {@code reset} starts a new window; {@code detail [s]} times every check for a
     * while and then lists the most expensive.
     */
    void perf(CommandSender sender, String[] args) {
        if (args.length >= 2 && args[1].equalsIgnoreCase("reset")) {
            Perf.reset();
            sender.sendMessage(ChatColor.WHITE + "Perf measurement reset.");
            return;
        }
        if (args.length >= 2 && args[1].equalsIgnoreCase("detail")) {
            int seconds = PERF_DETAIL_DEFAULT;
            if (args.length >= 3) {
                try {
                    seconds = Math.max(5, Math.min(PERF_DETAIL_MAX, Integer.parseInt(args[2])));
                } catch (NumberFormatException e) {
                    sender.sendMessage(ChatColor.RED + "/cryon perf detail [seconds 5-" + PERF_DETAIL_MAX + "]");
                    return;
                }
            }
            if (Perf.detailRunning()) {
                sender.sendMessage(ChatColor.RED + "A perf detail is already running.");
                return;
            }
            Perf.startDetail(seconds);
            sender.sendMessage(ChatColor.WHITE + "Measuring every check for " + seconds + " s ...");
            UUID who = sender instanceof Player ? ((Player) sender).getUniqueId() : null;
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                CommandSender to = who == null ? Bukkit.getConsoleSender() : Bukkit.getPlayer(who);
                if (to == null) {
                    to = Bukkit.getConsoleSender();
                }
                perfDetail(to);
            }, seconds * 20L + 1L);
            return;
        }
        List<Perf.Line> lines = Perf.snapshot();
        double seconds = lines.isEmpty() ? 0.0D : lines.get(0).seconds;
        sender.sendMessage(ChatTheme.PREFIX + "Usage" + ChatColor.WHITE + String.format(Locale.ROOT,
                " over the last %.0f s (%d players, /cryon perf reset starts over):", seconds,
                Bukkit.getOnlinePlayers().size()));
        for (Perf.Line l : lines) {
            if (l.section == Perf.Section.MAIN) {
                // Share of the 50 ms tick budget the anti-cheat's main-thread work takes on average: all of it.
                sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " %s: avg %.3f ms (%.2f %% of a tick), max %.2f ms",
                        l.section.label, l.averageMicros() / 1000.0D, l.averageMicros() / 500.0D,
                        l.maxNanos / 1.0E6D) + (l.allocBytes <= 0L ? "" : String.format(Locale.ROOT, ", allocates avg %.1f KB",
                        l.averageAllocBytes() / 1024.0D)));
                long[] parts = Perf.partsSinceReset();
                StringBuilder b = new StringBuilder("  of which");
                for (Perf.Part part : Perf.Part.values()) {
                    double ms = l.count == 0 ? 0.0D : parts[part.ordinal()] / 1.0E6D / l.count;
                    b.append(part.ordinal() == 0 ? " " : ", ").append(part.label)
                            .append(String.format(Locale.ROOT, " %.3f", ms));
                }
                sender.sendMessage(ChatColor.GRAY + b.append(" ms").toString());
            } else {
                sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " %s: %.0f/s, avg %.1f µs, max %.2f ms, "
                                + "%.2f %% of one CPU core", l.section.label, l.perSecond(), l.averageMicros(),
                        l.maxNanos / 1.0E6D, l.cpuShare() * 100.0D));
            }
        }
        Runtime rt = Runtime.getRuntime();
        long[] gc = Perf.gcSinceReset();
        sender.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " Heap (whole server): %d / %d MB, GC %d times (%d ms)"
                + " in the period. /cryon perf detail shows every check.", (rt.totalMemory() - rt.freeMemory()) >> 20,
                rt.maxMemory() >> 20, gc[0], gc[1]));
    }

    private void perfDetail(CommandSender to) {
        List<Perf.Entry> entries = Perf.detailResult();
        long total = 0L;
        for (Perf.Entry e : entries) {
            total += e.nanos;
        }
        to.sendMessage(ChatColor.AQUA + "Perf per check" + ChatColor.WHITE + String.format(Locale.ROOT, " (total %.1f ms CPU):",
                total / 1.0E6D));
        int n = 0;
        for (Perf.Entry e : entries) {
            if (n++ >= PERF_DETAIL_LINES) {
                break;
            }
            to.sendMessage(ChatColor.WHITE + String.format(Locale.ROOT, " %-22s %8.1f ms  %5.1f %%  %8d calls, avg %.2f µs", e.name,
                    e.nanos / 1.0E6D, total == 0L ? 0.0D : 100.0D * e.nanos / total, e.calls,
                    e.calls == 0 ? 0.0D : e.nanos / 1000.0D / e.calls));
        }
        if (entries.isEmpty()) {
            to.sendMessage(ChatColor.WHITE + " No measurements (no players online?).");
        }
    }
}
