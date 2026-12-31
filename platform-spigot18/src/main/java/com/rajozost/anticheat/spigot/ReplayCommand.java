package com.rajozost.anticheat.spigot;

import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** {@code /ac replays}, {@code /ac view} and {@code /ac test}: the saved replays, the viewer page and test mode. */
final class ReplayCommand {

    private static final int SHOWN = 10;

    private final Plugin plugin;
    private final CheckService checks;
    private final ReplayService replays;
    private final File traceDir;

    ReplayCommand(Plugin plugin, CheckService checks, ReplayService replays, File traceDir) {
        this.plugin = plugin;
        this.checks = checks;
        this.replays = replays;
        this.traceDir = traceDir;
    }

    /** {@code /ac replays [player]}: the newest auto-replays; {@code /ac replays keep <nr>} keeps one for good. */
    void list(CommandSender sender, String[] args) {
        if (args.length >= 3 && (args[1].equalsIgnoreCase("keep") || args[1].equalsIgnoreCase("gem"))) {
            try {
                File kept = replays.keep(Integer.parseInt(args[2]));
                sender.sendMessage(kept == null ? ChatColor.RED + "No replay #" + args[2]
                        : ChatColor.WHITE + "Kept for good: " + ChatColor.AQUA + "replays/" + ReplayService.SAVED
                        + "/" + kept.getName());
            } catch (NumberFormatException e) {
                sender.sendMessage(ChatColor.RED + "/cryon replays keep <nr>");
            } catch (IOException e) {
                sender.sendMessage(ChatColor.RED + "Could not move: " + e.getMessage());
            }
            return;
        }
        String player = args.length >= 2 ? args[1] : null;
        List<File> files = replays.list(player);
        show(sender, files, "Auto-replay " + (checks.settings().replayEnabled() ? "on" : "off") + ", "
                + files.size() + " saved" + (player == null ? "" : " for " + player) + " in plugins/"
                + plugin.getName() + "/replays (newest first):");
        sender.sendMessage(ChatColor.GRAY + " /cryon replays keep <nr> moves one to replays/" + ReplayService.SAVED
                + " (never deleted automatically). The files are ordinary traces.");
    }

    /**
     * {@code /ac view <nr>} / {@code /ac view trace <nr>}: writes the staff viewer page with that replay or trace inside
     * (docs/VIEWER.md). Works from the console, so staff without a Minecraft client can make one.
     */
    void view(CommandSender sender, String[] args) {
        boolean trace = args.length >= 3 && args[1].equalsIgnoreCase("trace");
        String nr = trace ? args[2] : args.length >= 2 ? args[1] : "";
        int number;
        try {
            number = Integer.parseInt(nr.startsWith("#") ? nr.substring(1) : nr);
        } catch (NumberFormatException e) {
            sender.sendMessage(ChatColor.WHITE + "/cryon view <replay nr> or /cryon view trace <trace nr>: a web page that replays"
                    + " it in 3D (plain viewer: plugins/" + plugin.getName() + "/viewer/viewer.html)");
            return;
        }
        String folder = "plugins/" + plugin.getName() + "/" + replays.viewerDir().getName() + "/";
        replays.view(number, trace ? traceDir : null, (page, error) -> sender.sendMessage(page == null
                ? ChatColor.RED + error
                : ChatColor.WHITE + "Viewer ready: " + ChatColor.AQUA + folder + page.getName() + ChatColor.WHITE + " ("
                + (page.length() + 1023) / 1024 + " KB). Open it in a browser; it needs no internet."));
    }

    private static void show(CommandSender sender, List<File> files, String title) {
        sender.sendMessage(ChatColor.WHITE + title);
        SimpleDateFormat time = new SimpleDateFormat("dd-MM HH:mm");
        for (int i = 0; i < files.size() && i < SHOWN; i++) {
            File f = files.get(i);
            String name = f.getName();
            // <nr>_<player>-<yyyyMMdd>-<HHmmss>-<checks>.actrace
            String rest = name.substring(name.indexOf('_') + 1, name.length() - ".actrace".length());
            String[] parts = rest.split("-", 4);
            String who = parts[0];
            String what = parts.length == 4 ? parts[3].replace('+', ',') : "?";
            boolean kept = f.getParentFile().getName().equals(ReplayService.SAVED);
            sender.sendMessage(ChatColor.AQUA + " #" + ReplayService.number(name) + " " + who + ChatColor.WHITE + " "
                    + what + ", " + time.format(new Date(f.lastModified())) + ", " + (f.length() + 1023) / 1024
                    + " KB" + (kept ? ChatColor.GREEN + " (kept)" : ""));
        }
        if (files.size() > SHOWN) {
            sender.sendMessage(ChatColor.GRAY + " ... and " + (files.size() - SHOWN) + " older");
        }
    }

    /**
     * {@code /ac test [on|off]}: test mode (every flag of every player saves a replay to {@code replays/test/});
     * {@code list [player]} the newest, {@code zip} packs them into one file, {@code ryd} deletes them.
     */
    void test(CommandSender sender, String[] args) {
        String sub = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "";
        String folder = "plugins/" + plugin.getName() + "/replays/" + ReplayService.TEST;
        switch (sub) {
            case "on":
            case "til":
            case "off":
            case "fra":
                boolean on = sub.equals("on") || sub.equals("til");
                checks.settings().setTestMode(on, sender.getName());
                sender.sendMessage(ChatColor.WHITE + "Test mode " + (on ? ChatColor.GREEN + "on" : ChatColor.RED
                        + "off") + ChatColor.WHITE + (on ? ": every flag from every player (also unconfirmed) saves "
                        + checks.settings().replaySettings().beforeSeconds
                        + " s before and " + checks.settings().replaySettings().afterSeconds
                        + " s after in " + folder + "." : "."));
                return;
            case "list":
            case "liste":
                show(sender, replays.listTests(args.length >= 3 ? args[2] : null),
                        "Test replays in " + folder + " (newest first):");
                return;
            case "zip":
                sender.sendMessage(ChatColor.WHITE + "Packing test replays ...");
                replays.zipTests(zip -> sender.sendMessage(zip == null
                        ? ChatColor.RED + "No test replays to pack (or the zip failed, see the console)."
                        : ChatColor.WHITE + "Ready: " + ChatColor.AQUA + "plugins/" + plugin.getName() + "/replays/"
                        + zip.getName() + ChatColor.WHITE + " (" + (zip.length() + 1023) / 1024 + " KB). Send it to"
                        + " the developers."));
                return;
            case "ryd":
            case "clear":
                replays.clearTests(n -> sender.sendMessage(ChatColor.WHITE + "Deleted " + n + " test replays."));
                return;
            default:
                ReplaySettings s = checks.settings().replaySettings();
                int count = replays.listTests(null).size();
                sender.sendMessage(ChatColor.WHITE + "Test mode " + (s.testMode ? ChatColor.GREEN + "on"
                        : ChatColor.RED + "off") + ChatColor.WHITE + ", " + count + " test replays in " + folder
                        + " (cooldown " + s.testCooldownSeconds + " s per player, at most " + s.testMaxFiles + ").");
                sender.sendMessage(ChatColor.GRAY + " /cryon test on|off, /cryon test list [player], /cryon test zip,"
                        + " /cryon test clear");
        }
    }
}
