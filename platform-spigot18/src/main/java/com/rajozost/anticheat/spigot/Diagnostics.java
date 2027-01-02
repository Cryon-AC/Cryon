package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.spigot.menu.CheckMenu;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * The staff commands ({@code /ac ...}, {@code cryon.admin}): finds the one asked for and hands it to its class. A new
 * command: an entry in {@link StaffCommands}, a class that answers it, and its case here.
 */
final class Diagnostics implements CommandExecutor, TabCompleter {

    private final Plugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final CheckMenu menu;
    private final StaffTabs tabs;
    private final InfoCommand info;
    private final BanWaveCommand banWaves;
    private final TraceCommand traces;
    private final ChecksCommand checkList;
    private final LookupCommand lookup;
    private final ProfileCommand profile;
    private final SessionProfiles profiles;
    private final ReplayCommand replay;
    private final PlaybackCommand playback;
    private final RecordingService recordings;
    private final PerfCommand perf;
    private final MarginsCommand margins;
    private final DebugCommand debug;
    private final NetCommand net;
    private final TelemetryCommand telemetry = new TelemetryCommand();
    private final LastHitCommand lastHit;
    private final ProbeCommand probes;
    private final WatchCommand watch;

    Diagnostics(Plugin plugin, SessionRegistry sessions, CheckService checks, CheckMenu menu, File traceDir,
                ReplayService replays, PlaybackService watching, RecordingService recordings,
                MarginService marginService) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
        this.menu = menu;
        this.lastHit = new LastHitCommand(checks);
        this.watch = new WatchCommand(checks);
        this.probes = new ProbeCommand(plugin);
        this.tabs = new StaffTabs(checks, replays, traceDir, lastHit);
        this.info = new InfoCommand(checks);
        this.banWaves = new BanWaveCommand(plugin, checks);
        this.traces = new TraceCommand(plugin, sessions, traceDir);
        this.checkList = new ChecksCommand(checks);
        this.lookup = new LookupCommand(checks, sessions);
        this.profile = new ProfileCommand(checks, sessions);
        this.profiles = new SessionProfiles(checks);
        this.replay = new ReplayCommand(plugin, checks, replays, traceDir);
        this.playback = new PlaybackCommand(watching);
        this.recordings = recordings;
        this.perf = new PerfCommand(plugin);
        this.margins = new MarginsCommand(marginService);
        this.debug = new DebugCommand(plugin);
        this.net = new NetCommand(sessions);
        sessions.onRemove(traces::closeTrace);
        sessions.onRemove(profiles::keep);
        sessions.onRemove(debug::forget);
        sessions.onCreate(traces::startArmedTrace);
        sessions.onCreate(profiles::load);
    }

    TraceCommand traces() {
        return traces;
    }

    SessionProfiles profiles() {
        return profiles;
    }

    NetCommand net() {
        return net;
    }

    TelemetryCommand telemetry() {
        return telemetry;
    }

    LastHitCommand lastHit() {
        return lastHit;
    }

    WatchCommand watch() {
        return watch;
    }

    ProbeCommand probes() {
        return probes;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            // Plain /ac opens the menu (same as /ac menu); the console gets the usage.
            if (sender instanceof Player) {
                menu.open((Player) sender);
            } else {
                showHelp(sender, null);
            }
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "help":
                showHelp(sender, args.length > 1 ? args[1] : null);
                return true;
            case "checks":
                checkList.list(sender, args);
                return true;
            case "toggle":
                checkList.toggle(sender, args);
                return true;
            case "alerts":
                if (!(sender instanceof Player)) {
                    sender.sendMessage(ChatColor.RED + "Only players receive alerts in chat.");
                } else {
                    boolean on = checks.alerts().toggleAlerts(((Player) sender).getUniqueId());
                    sender.sendMessage(ChatColor.WHITE + "Alerts " + (on ? "on" : "off"));
                }
                return true;
            case "menu":
                if (sender instanceof Player) {
                    menu.open((Player) sender);
                } else {
                    sender.sendMessage(ChatColor.RED + "Only players can open the menu.");
                }
                return true;
            case "version":
                sender.sendMessage(ChatColor.WHITE + plugin.getName() + " " + plugin.getDescription().getVersion()
                        + ", Minecraft " + sessions.engine().describe());
                return true;
            case "reload":
                if (checks.load()) {
                    sender.sendMessage(ChatColor.WHITE + "Configuration reloaded. " + WatchCommand.summary(checks));
                } else {
                    sender.sendMessage(ChatColor.RED + "config.yml cannot be read (see the console); nothing changed"
                            + " and nothing is saved until it is fixed.");
                }
                return true;
            case "lookup":
                lookup.lookup(sender, args);
                return true;
            case "profile":
                profile.profile(sender, args);
                return true;
            case "alts":
            case "alt":
                if (args.length != 2) {
                    sender.sendMessage(ChatColor.WHITE + "/cryon alts <player>  (alt tracking: "
                            + checks.alts().status() + ")");
                } else if (!checks.alts().enabled()) {
                    sender.sendMessage(ChatColor.RED + "Alt tracking is disabled (alts.enabled in config.yml).");
                } else {
                    checks.alts().lookup(sender, args[1]);
                }
                return true;
            case "replays":
            case "replay":
                replay.list(sender, args);
                return true;
            case "view":
                replay.view(sender, args);
                return true;
            case "play":
                playback.play(sender, args);
                return true;
            case "test":
                replay.test(sender, args);
                return true;
            case "record":
                recordings.command(sender, args);
                return true;
            case "preset":
                if (args.length < 2 || !args[1].equalsIgnoreCase(ClaudeConfig.NAME)) {
                    sender.sendMessage(ChatColor.WHITE + "/cryon preset " + ClaudeConfig.NAME);
                } else {
                    checks.applyClaudeConfig(sender.getName());
                    sender.sendMessage(ChatColor.WHITE + ClaudeConfig.NAME + " applied (auto-ban is "
                            + (checks.settings().autoBan() ? "on" : "off") + ").");
                }
                return true;
            case "watch":
            case "watch-only":
                watch.run(sender, args);
                return true;
            case "banwave":
            case "bw":
                banWaves.banWave(sender, args);
                return true;
            case "lasthit":
                lastHit.run(sender, args);
                return true;
            case "perf":
                perf.perf(sender, args);
                return true;
            case "margins":
            case "margin":
                margins.margins(sender, args);
                return true;
            case "net":
                net.net(sender, args);
                return true;
            case "telemetry":
                telemetry.telemetry(sender);
                return true;
            case "upload":
                telemetry.upload(sender, args);
                return true;
            default:
                onPlayer(sender, args);
                return true;
        }
    }

    /** {@code /cryon <command> <player>}: the commands about someone's connection. */
    private void onPlayer(CommandSender sender, String[] args) {
        StaffCommands.Entry entry = StaffCommands.entry(args[0]);
        if (entry == null || args.length < 2) {
            showHelp(sender, args[0]);
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        Session session = target == null ? null : sessions.get(target.getUniqueId());
        if (session == null && target == null && args[0].equalsIgnoreCase("trace")) {
            traces.toggleArmed(sender, args[1]);
            return;
        }
        if (session == null) {
            sender.sendMessage(target != null && sessions.leavesOut(target.getUniqueId())
                    ? ChatColor.YELLOW + target.getName() + " plays Bedrock Edition (Geyser): Cryon does not judge them."
                    : ChatColor.RED + "No anti-cheat session for " + args[1]);
            return;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "info":
                info.show(sender, session, args.length > 2 && InfoCommand.verbose(args[2]));
                return;
            case "debug":
                debug.toggle(sender, session);
                return;
            case "trace":
                traces.toggleTrace(sender, session);
                return;
            case "probe":
                probes.probe(sender, target, session, args);
                return;
            default:
                showHelp(sender, null);
                return;
        }
    }

    private static void showHelp(CommandSender sender, String command) {
        if (command != null) {
            StaffCommands.Entry entry = StaffCommands.entry(command);
            if (command.equalsIgnoreCase("report")) {
                sender.sendMessage(REPORT_HELP);
            } else if (entry == null) {
                sender.sendMessage(ChatColor.RED + "Unknown command. Use /cryon help.");
            } else {
                sender.sendMessage(ChatColor.AQUA + "/cryon " + entry.usage + ChatColor.WHITE + " - " + entry.description);
            }
            return;
        }
        sender.sendMessage(ChatTheme.PREFIX + "Staff commands" + ChatColor.WHITE + " (/cryon help <command>)");
        for (StaffCommands.Entry entry : StaffCommands.Entry.values()) {
            if (sender instanceof Player || !entry.playerOnly) {
                sender.sendMessage(ChatColor.AQUA + "/cryon " + entry.usage + ChatColor.WHITE + " - " + entry.description);
            }
        }
        if (sender instanceof Player) {
            sender.sendMessage(REPORT_HELP);
        }
    }

    /**
     * The one command that is not staff's: it is answered by {@link ReportService}, and listed here to be found. The
     * permission is not named: the 1.8 server makes a link of a word with a dot in it.
     */
    private static final String REPORT_HELP = ChatColor.AQUA + "/cryon report [what happened]" + ChatColor.WHITE
            + " - Save your own last minutes for a false flag report (in game, with the report permission).";

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return tabs.complete(sender, args);
    }

    /** Plugin shutdown: closes every running trace. */
    void closeAll() {
        traces.closeAll();
    }
}
