package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.punish.BanWave;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Tab completion of the staff commands; what never changes is in {@link StaffCommands}. */
final class StaffTabs {

    private final CheckService checks;
    private final ReplayService replays;
    private final File traceDir;
    private final LastHitCommand lastHit;

    StaffTabs(CheckService checks, ReplayService replays, File traceDir, LastHitCommand lastHit) {
        this.checks = checks;
        this.replays = replays;
        this.traceDir = traceDir;
        this.lastHit = lastHit;
    }

    /** Bukkit's contract: null means the names of the online players. */
    List<String> complete(CommandSender sender, String[] args) {
        if (!sender.hasPermission(Permissions.ADMIN)) {
            return Collections.emptyList();
        }
        List<String> fixed = StaffCommands.fixed(args, sender instanceof Player);
        if (fixed != null) {
            return fixed;
        }
        StaffCommands.Entry entry = StaffCommands.entry(args[0]);
        if (entry == StaffCommands.Entry.BANWAVE && args.length == 3 && args[1].equalsIgnoreCase("cancel")) {
            List<String> queued = new ArrayList<>();
            for (BanWave.Entry e : checks.banWave().entries()) {
                queued.add(e.name);
            }
            return StaffCommands.matching(args[2], queued);
        }
        if (((entry == StaffCommands.Entry.VIEW || entry == StaffCommands.Entry.PLAY) && args.length == 2)
                || (entry == StaffCommands.Entry.REPLAYS && args.length == 3
                && (args[1].equalsIgnoreCase("keep") || args[1].equalsIgnoreCase("gem")))) {
            String prefix = args[args.length - 1];
            List<String> numbers = new ArrayList<>();
            if (entry == StaffCommands.Entry.VIEW && "trace".startsWith(prefix.toLowerCase(Locale.ROOT))) {
                numbers.add("trace");
            }
            if (entry == StaffCommands.Entry.PLAY) {
                numbers.addAll(StaffCommands.matching(prefix, PlaybackCommand.CONTROLS));
            }
            for (File f : replays.list(null)) {
                if (numbers.size() >= 20) {
                    break;
                }
                String nr = String.valueOf(ReplayService.number(f.getName()));
                if (nr.startsWith(prefix) && !numbers.contains(nr)) {
                    numbers.add(nr);
                }
            }
            return numbers;
        }
        if (entry == StaffCommands.Entry.VIEW && args.length == 3 && args[1].equalsIgnoreCase("trace")) {
            // Inspect at most a bounded number of directory entries on this explicit staff command request.
            List<String> numbers = new ArrayList<>();
            try (DirectoryStream<Path> files =
                         Files.newDirectoryStream(traceDir.toPath(), "*.actrace")) {
                int examined = 0;
                for (Path f : files) {
                    if (examined++ >= 1000 || numbers.size() >= 20) {
                        break;
                    }
                    int number = ReplayService.number(f.getFileName().toString());
                    String nr = String.valueOf(number);
                    if (number >= 0 && nr.startsWith(args[2]) && !numbers.contains(nr)) {
                        numbers.add(nr);
                    }
                }
            } catch (IOException ignored) {
                // No readable traces: a number can still be entered manually.
            }
            return numbers;
        }
        if (entry == StaffCommands.Entry.LASTHIT) {
            return lastHit.complete(args);
        }
        if (entry == StaffCommands.Entry.PROBE && args.length > 2) {
            return probe(args);
        }
        if (args.length == 2 && (entry == StaffCommands.Entry.LOOKUP || entry == StaffCommands.Entry.PROFILE)) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    out.add(p.getName());
                }
            }
            for (String name : checks.history().names()) {
                if (out.size() >= 50) {
                    break;
                }
                if (name.toLowerCase(Locale.ROOT).startsWith(prefix) && !out.contains(name)) {
                    out.add(name);
                }
            }
            return out;
        }
        if (entry == StaffCommands.Entry.REPLAYS && args.length == 2) {
            List<String> options = new ArrayList<>();
            options.add("keep");
            for (Player p : Bukkit.getOnlinePlayers()) {
                options.add(p.getName());
            }
            return StaffCommands.matching(args[1], options);
        }
        return StaffCommands.playerArgument(args) ? null : Collections.emptyList();
    }

    private static List<String> probe(String[] args) {
        if (args.length == 3) {
            return StaffCommands.matching(args[2], ProbeCommand.PROBES);
        }
        if (args.length == 4 && args[2].equalsIgnoreCase("autofish")) {
            List<String> variants = new ArrayList<>(FishBait.ids());
            variants.add(0, "levels");
            return StaffCommands.matching(args[3], variants);
        }
        return args.length == 4 && args[2].equalsIgnoreCase("totem")
                ? StaffCommands.matching(args[3], Collections.singletonList("pop")) : Collections.emptyList();
    }
}
