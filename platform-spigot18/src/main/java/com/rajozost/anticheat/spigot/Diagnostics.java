package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.profile.OutcomeScore;
import com.rajozost.anticheat.core.strictness.AdaptiveStrictness;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.punish.BanWave;
import com.rajozost.anticheat.core.profile.CombatProfile;
import com.rajozost.anticheat.core.profile.ProfileStore;
import com.rajozost.anticheat.core.profile.ProfileTotals;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.history.PlayerHistory;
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
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * {@code /ac info <player>}, {@code /ac debug <player>} (live attack geometry), {@code /ac trace <player>}
 * (start/stop recording a replayable trace to {@code plugins/Cryon/traces}), and check control:
 * {@code /ac checks}, {@code /ac toggle <check>}, {@code /ac alerts}, {@code /ac reload}, {@code /ac menu}, and
 * {@code /ac lookup <player>} (stored violation history, also for offline players).
 */
final class Diagnostics implements CommandExecutor, TabCompleter {

    private final Plugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final CheckMenu menu;
    private final Map<UUID, UUID> debugWatchers = new ConcurrentHashMap<>(); // watched player -> watcher
    /** Watched player -> the context its debug listener sits on; a relog brings a new context that needs its own. */
    private final Map<UUID, PlayerContext> debugAttached = new ConcurrentHashMap<>();

    private final ReplayService replays;
    private final InfoCommand info;
    private final BanWaveCommand banWaves;
    private final TraceCommand traceCommand;
    private final MarginService margins;

    private TcpQueueProbe tcpProbe;
    private StatusPingProbe statusProbe;

    /** {@code /ac net} also shows PingSpoofE's server-list ping. */
    void setStatusProbe(StatusPingProbe probe) {
        this.statusProbe = probe;
    }

    private TelemetryService telemetry;
    private UploadService upload;

    /** {@code /ac telemetry} and {@code /ac upload}. */
    void setTelemetry(TelemetryService telemetry, UploadService upload) {
        this.telemetry = telemetry;
        this.upload = upload;
    }

    TraceCommand traceCommand() {
        return traceCommand;
    }

    /** {@code /ac net} reads how each player's connection is classified. */
    /** The decoy probes {@code /ac probe} can force. */
    void setDecoys(AuraBaitService aura, FishBaitService fish, VelocityProbe velocity) {
        this.auraBaits = aura;
        this.fishBaits = fish;
        this.velocityProbe = velocity;
    }

    private AuraBaitService auraBaits;
    private GuardCloneService guardClones;

    void setGuardClones(GuardCloneService clones) {
        this.guardClones = clones;
    }
    private FishBaitService fishBaits;
    private VelocityProbe velocityProbe;
    /** Per target and probe: when it may be forced again (nanos). Main thread. */
    private final java.util.Map<String, Long> probeCooldown = new java.util.HashMap<>();
    static final long PROBE_COOLDOWN_SECONDS = 15L;
    static final java.util.List<String> PROBES = java.util.Arrays.asList("autofish", "killaura", "lasthit", "velocity");

    /**
     * {@code /ac probe <player> <probe>}: forces one decoy probe on a suspect, also with its check off, and sends the
     * result to the staff member. At most one per player and probe every {@value #PROBE_COOLDOWN_SECONDS} s.
     */
    private void probe(CommandSender sender, Player target, Session session, String[] args) {
        String kind = args.length >= 3 ? args[2].toLowerCase(Locale.ROOT) : "";
        if (!PROBES.contains(kind)) {
            sender.sendMessage(ChatColor.WHITE + "/ac probe <player> autofish|killaura|lasthit|velocity: lasthit [seconds] = fake guard in front of you + the KillAuraL clone behind it (tests alone whether the aura picks the clone), autofish [levels|silent|move|"
                    + "dip|splash|particles|real|pulse [size [ticks]]] = fake bite (silent and move are invisible, the others are tests; pulse without a size tries 0.01-0.12; silent = pulse 0.06 + silent splash), killaura = fake player behind the back for 3 ticks, velocity = small hop"
                    + " (visible, ~0.2 block)");
            return;
        }
        String key = target.getUniqueId() + "/" + kind;
        long now = System.nanoTime();
        Long next = probeCooldown.get(key);
        if (next != null && now - next < 0) {
            sender.sendMessage(ChatColor.RED + "Wait " + ((next - now) / 1_000_000_000L + 1) + " s before the next " + kind
                    + " probe on " + target.getName() + ".");
            return;
        }
        String problem;
        if (kind.equals("autofish")) {
            // No variant: the level test (stops at the first level taken, the invisible ones come first).
            boolean levels = args.length < 4 || args[3].equalsIgnoreCase("levels");
            FishBaitService.Variant variant = levels ? FishBaitService.Variant.SILENT : args.length >= 4
                    ? FishBaitService.Variant.of(args[3]) : FishBaitService.Variant.SILENT;
            double pulse = -1.0D;
            if (variant == FishBaitService.Variant.PULSE && args.length >= 5) {
                try {
                    pulse = Double.parseDouble(args[4].replace(',', '.'));
                } catch (NumberFormatException e) {
                    pulse = 0.0D;
                }
            }
            int ticks = 1;
            if (variant == FishBaitService.Variant.PULSE && args.length >= 6) {
                try {
                    ticks = Integer.parseInt(args[5]);
                } catch (NumberFormatException e) {
                    ticks = 0;
                }
            }
            problem = fishBaits == null ? "not ready" : variant == null
                    ? "unknown variant; pick levels|" + String.join("|", FishBaitService.Variant.ids())
                    : variant == FishBaitService.Variant.PULSE && args.length >= 5 && !(pulse > 0.0D && pulse <= FishBaitService.MAX_PULSE)
                    ? "pulse size must be between 0 and " + FishBaitService.pulse(FishBaitService.MAX_PULSE)
                    + " (e.g. 0.03)" : ticks < 1 || ticks > FishBaitService.MAX_PULSE_TICKS
                    ? "pulse ticks must be 1-" + FishBaitService.MAX_PULSE_TICKS + " (e.g. pulse 0.06 2)" : null;
            if (problem == null) {
                String plan = levels ? fishBaits.forceLevels(target, session, sender)
                        : variant == FishBaitService.Variant.PULSE && pulse < 0.0D
                        ? fishBaits.forcePulses(target, session, sender)
                        : fishBaits.force(target, session, sender, variant, Math.max(pulse, 0.0D), ticks);
                sender.sendMessage(ChatTheme.PREFIX + "AutoFish bait on " + target.getName() + ": " + plan);
            }
        } else if (kind.equals("killaura")) {
            problem = auraBaits == null ? "not ready" : auraBaits.force(target, sender);
            if (problem == null) {
                sender.sendMessage(ChatTheme.PREFIX + "KillAura bait shown to " + target.getName()
                        + " (result in 2 s).");
            }
        } else if (kind.equals("lasthit")) {
            int seconds = GuardCloneService.TEST_SECONDS;
            if (args.length >= 4) {
                try {
                    seconds = Integer.parseInt(args[3]);
                } catch (NumberFormatException e) {
                    seconds = -1;
                }
            }
            problem = guardClones == null ? "not ready" : seconds < 1 || seconds > GuardCloneService.MAX_TEST_SECONDS
                    ? "seconds must be 1-" + GuardCloneService.MAX_TEST_SECONDS
                    : guardClones.test(target, sender, seconds);
            if (problem == null) {
                sender.sendMessage(ChatTheme.PREFIX + "Guard clone test for " + target.getName() + ": fake guard 2.8"
                        + " blocks in front, the clone behind it, for " + seconds + " s. Hit with the aura; the result follows.");
            }
        } else {
            problem = velocityProbe == null ? "not ready" : velocityProbe.force(target, sender);
            if (problem == null) {
                sender.sendMessage(ChatTheme.PREFIX + "Velocity probe sent to " + target.getName()
                        + " (result in 2 s).");
            }
        }
        if (problem != null) {
            sender.sendMessage(ChatTheme.PREFIX + ChatColor.RED + kind + " probe on " + target.getName() + ": " + problem);
            return;
        }
        probeCooldown.put(key, now + PROBE_COOLDOWN_SECONDS * 1_000_000_000L);
        if (probeCooldown.size() > 256) {
            probeCooldown.values().removeIf(t -> now - t >= 0);
        }
    }

    void setTcpProbe(TcpQueueProbe probe) {
        this.tcpProbe = probe;
    }

    /** Transaction answers a session needs before its median ping goes into the profile (about a minute). */
    private static final long MIN_PING_ANSWERS = 600L;

    private final File traceDir;

    Diagnostics(Plugin plugin, SessionRegistry sessions, CheckService checks, CheckMenu menu, File traceDir,
                ReplayService replays, MarginService margins) {
        this.plugin = plugin;
        this.margins = margins;
        this.replays = replays;
        this.info = new InfoCommand(checks);
        this.banWaves = new BanWaveCommand(plugin, sessions, checks);
        this.sessions = sessions;
        this.checks = checks;
        this.menu = menu;
        this.traceDir = traceDir;
        this.traceCommand = new TraceCommand(plugin, sessions, traceDir);
        sessions.onRemove(traceCommand::closeTrace);
        sessions.onRemove(this::keepProfile);
        sessions.onRemove(s -> {
            UUID id = s.context().uuid();
            if (id != null) {
                debugAttached.remove(id, s.context());
            }
        });
        sessions.onCreate(traceCommand::startArmedTrace);
        sessions.onCreate(this::loadProfile);
    }

    /** A session that ends adds its combat counters to the player's long-term profile ({@code /ac profile}). */
    void keepProfile(Session session) {
        ProfileTotals totals = profileSnapshot(session);
        if (totals != null && session.context().uuid() != null) {
            checks.history().recordProfile(session.context().uuid(), session.context().name(), totals);
        }
    }

    /**
     * The player's usual ping (lag alerts) and its heals (AutoPotC) from earlier sessions; read off the
     * network thread.
     */
    private void loadProfile(Session session) {
        UUID id = session.context().uuid();
        if (id != null) {
            checks.history().profile(id, t -> {
                if (t != null) {
                    session.setNormalPingMillis(t.normalPingMillis());
                    session.setLongTermHeals(t.heals, t.reflexHeals);
                }
                long sessions = t == null ? 0L : t.sessions;
                // Adaptive strictness (F9): the highest earlier rating, and whether the history is long and clean.
                checks.history().find(id, h -> {
                    AdaptiveStrictness adaptive = session.strictness();
                    if (adaptive == null) {
                        return;
                    }
                    boolean clean = sessions >= checks.strictnessSettings().cleanSessions
                            && (h == null || h.confirmed() == 0L);
                    adaptive.setHistory(h == null ? 0 : h.peakRating(), h == null ? 0L : h.peakRatingMillis(),
                            System.currentTimeMillis(), clean);
                });
            });
        }
    }

    /** The session's combat profile so far, with the knockback it took (VelocityChecks); null without a profile. */
    static ProfileTotals profileSnapshot(Session session) {
        CombatProfile profile = session.check(CombatProfile.class);
        if (profile == null) {
            return null;
        }
        ProfileTotals t = profile.snapshot();
        VelocityChecks velocity = session.check(VelocityChecks.class);
        if (velocity != null) {
            t.knockbacks = velocity.knockbacks();
            t.knockbackTaken = velocity.knockbackTaken();
        }
        long rtt = session.context().latency().medianRttNanos();
        if (rtt >= 0 && session.context().latency().ackedSequence() >= MIN_PING_ANSWERS) {
            t.pingSessions = 1;
            t.pingMillisSum = Math.round(rtt / 1e6);
        }
        AutoPotChecks pot = session.check(AutoPotChecks.class);
        if (pot != null) {
            t.heals = pot.heals();
            t.reflexHeals = pot.reflexHeals();
        }
        return t;
    }

    private static final int LOOKUP_DEFAULT = 10;
    private static final int PERF_DETAIL_DEFAULT = 30;
    private static final int PERF_DETAIL_MAX = 300;
    private static final int PERF_DETAIL_LINES = 15;

    /**
     * {@code /ac perf}: the anti-cheat's own cost since the last reset (packets in/out on the network threads, the
     * main-thread work per server tick). {@code reset} starts a new window; {@code detail [s]} times every check for a
     * while and then lists the most expensive.
     */
    private void perf(CommandSender sender, String[] args) {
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
                    sender.sendMessage(ChatColor.RED + "/ac perf detail [seconds 5-" + PERF_DETAIL_MAX + "]");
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
        java.util.List<Perf.Line> lines = Perf.snapshot();
        double seconds = lines.isEmpty() ? 0.0D : lines.get(0).seconds;
        sender.sendMessage(ChatTheme.PREFIX + "Usage" + ChatColor.WHITE + String.format(Locale.ROOT,
                " over the last %.0f s (%d players, /ac perf reset starts over):", seconds,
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
                + " in the period. /ac perf detail shows every check.", (rt.totalMemory() - rt.freeMemory()) >> 20,
                rt.maxMemory() >> 20, gc[0], gc[1]));
    }

    private void perfDetail(CommandSender to) {
        java.util.List<Perf.Entry> entries = Perf.detailResult();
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

    /** {@code /ac margins [reset]}: the closest any legit player came to each limit, over all sessions. */
    private void margins(CommandSender to, String[] args) {
        if (args.length >= 2 && args[1].equalsIgnoreCase("reset")) {
            if (!to.hasPermission(Permissions.ADMIN)) {
                to.sendMessage(ChatColor.RED + "Requires cryon.admin.");
                return;
            }
            margins.reset();
            to.sendMessage(ChatColor.WHITE + "Margins reset.");
            return;
        }
        to.sendMessage(ChatTheme.PREFIX + "Margins" + ChatColor.WHITE
                + ": highest value from a player who never failed the check (updated every 30 s)");
        SimpleDateFormat date = new SimpleDateFormat("dd/MM HH:mm", Locale.ROOT);
        for (com.rajozost.anticheat.core.profile.MarginBoard.Entry e : margins.entries()) {
            String limit = Double.isNaN(e.limit) ? "" : String.format(Locale.ROOT, " / %s", number(e.limit));
            if (Double.isNaN(e.value)) {
                to.sendMessage(ChatColor.GRAY + String.format(Locale.ROOT, " %-16s %s: no measurements yet%s", e.check,
                        e.metric, limit.isEmpty() ? "" : " (limit" + limit.substring(2) + " " + e.unit + ")"));
                continue;
            }
            double share = e.share();
            ChatColor color = Double.isNaN(share) ? ChatColor.WHITE
                    : share >= 0.95D ? ChatColor.RED : share >= 0.8D ? ChatColor.YELLOW : ChatColor.GREEN;
            to.sendMessage(color + String.format(Locale.ROOT, " %-16s %s: %s%s %s%s, %s %s (%d sessions)", e.check,
                    e.metric, number(e.value), limit, e.unit,
                    Double.isNaN(share) ? "" : String.format(Locale.ROOT, " (%.0f%%)", 100.0D * share),
                    e.player, date.format(new Date(e.millis)), e.players));
        }
    }

    private static String number(double v) {
        return Math.abs(v) >= 10.0D ? String.format(Locale.ROOT, "%.1f", v)
                : Math.abs(v) >= 0.1D ? String.format(Locale.ROOT, "%.3f", v) : String.format(Locale.ROOT, "%.5f", v);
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
                listChecks(sender, args);
                return true;
            case "toggle":
                toggleCheck(sender, args);
                return true;
            case "alerts":
                if (!(sender instanceof Player)) {
                    sender.sendMessage(ChatColor.RED + "Only players receive alerts in chat.");
                } else {
                    boolean on = checks.toggleAlerts(((Player) sender).getUniqueId());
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
                sender.sendMessage(ChatColor.WHITE + plugin.getName() + " " + plugin.getDescription().getVersion());
                return true;
            case "reload":
                if (checks.load()) {
                    sender.sendMessage(ChatColor.WHITE + "Configuration reloaded.");
                } else {
                    sender.sendMessage(ChatColor.RED + "config.yml cannot be read (see the console); nothing changed"
                            + " and nothing is saved until it is fixed.");
                }
                return true;
            case "lookup":
                lookup(sender, args);
                return true;
            case "profile":
                profile(sender, args);
                return true;
            case "alts":
            case "alt":
                if (args.length != 2) {
                    sender.sendMessage(ChatColor.WHITE + "/ac alts <player>  (alt tracking: "
                            + checks.alts().status() + ")");
                } else if (!checks.alts().enabled()) {
                    sender.sendMessage(ChatColor.RED + "Alt tracking is disabled (alts.enabled in config.yml).");
                } else {
                    checks.alts().lookup(sender, args[1]);
                }
                return true;
            case "replays":
            case "replay":
                replays(sender, args);
                return true;
            case "view":
                view(sender, args);
                return true;
            case "test":
                test(sender, args);
                return true;
            case "preset":
                if (args.length < 2 || !args[1].equalsIgnoreCase(ClaudeConfig.NAME)) {
                    sender.sendMessage(ChatColor.WHITE + "/ac preset " + ClaudeConfig.NAME);
                } else {
                    checks.applyClaudeConfig(sender.getName());
                    sender.sendMessage(ChatColor.WHITE + ClaudeConfig.NAME + " applied (auto-ban is "
                            + (checks.autoBan() ? "on" : "off") + ").");
                }
                return true;
            case "banwave":
            case "bw":
                banWaves.banWave(sender, args);
                return true;
            case "discord":
                banWaves.discord(sender, args);
                return true;
            case "perf":
                perf(sender, args);
                return true;
            case "margins":
            case "margin":
                margins(sender, args);
                return true;
            case "net":
                net(sender, args);
                return true;
            case "telemetry":
                telemetry(sender);
                return true;
            case "upload":
                upload(sender, args);
                return true;
            default:
                break;
        }
        StaffCommands.Entry entry = StaffCommands.entry(args[0]);
        if (entry == null || args.length < 2) {
            showHelp(sender, args[0]);
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        Session session = target == null ? null : sessions.get(target.getUniqueId());
        if (session == null && target == null && args[0].equalsIgnoreCase("trace")) {
            traceCommand.toggleArmed(sender, args[1]);
            return true;
        }
        if (session == null) {
            sender.sendMessage(ChatColor.RED + "No anti-cheat session for " + args[1]);
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "info":
                info.show(sender, session, args.length > 2 && InfoCommand.verbose(args[2]));
                return true;
            case "debug":
                toggleDebug(sender, session);
                return true;
            case "trace":
                traceCommand.toggleTrace(sender, session);
                return true;
            case "probe":
                probe(sender, target, session, args);
                return true;
            default:
                showHelp(sender, null);
                return true;
        }
    }

    private static void showHelp(CommandSender sender, String command) {
        if (command != null) {
            StaffCommands.Entry entry = StaffCommands.entry(command);
            if (entry == null) {
                sender.sendMessage(ChatColor.RED + "Unknown command. Use /ac help.");
            } else {
                sender.sendMessage(ChatColor.AQUA + "/ac " + entry.usage + ChatColor.WHITE + " — " + entry.description);
            }
            return;
        }
        sender.sendMessage(ChatTheme.PREFIX + "Staff commands" + ChatColor.WHITE + " (/ac help <command>)");
        for (StaffCommands.Entry entry : StaffCommands.Entry.values()) {
            if (sender instanceof Player || !entry.playerOnly) {
                sender.sendMessage(ChatColor.AQUA + "/ac " + entry.usage + ChatColor.WHITE + " — " + entry.description);
            }
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission(Permissions.ADMIN)) {
            return java.util.Collections.emptyList();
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
        if ((entry == StaffCommands.Entry.VIEW && args.length == 2)
                || (entry == StaffCommands.Entry.REPLAYS && args.length == 3
                && (args[1].equalsIgnoreCase("keep") || args[1].equalsIgnoreCase("gem")))) {
            String prefix = args[args.length - 1];
            List<String> numbers = new ArrayList<>();
            if (entry == StaffCommands.Entry.VIEW && "trace".startsWith(prefix.toLowerCase(Locale.ROOT))) {
                numbers.add("trace");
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
            try (java.nio.file.DirectoryStream<java.nio.file.Path> files =
                         java.nio.file.Files.newDirectoryStream(traceDir.toPath(), "*.actrace")) {
                int examined = 0;
                for (java.nio.file.Path f : files) {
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
        if (entry == StaffCommands.Entry.PROBE && args.length == 3) {
            return StaffCommands.matching(args[2], PROBES);
        }
        if (entry == StaffCommands.Entry.PROBE && args.length == 4 && args[2].equalsIgnoreCase("autofish")) {
            List<String> variants = new ArrayList<>(FishBaitService.Variant.ids());
            variants.add(0, "levels");
            return StaffCommands.matching(args[3], variants);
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
        return StaffCommands.playerArgument(args) ? null : java.util.Collections.emptyList();
    }

    /** {@code /ac telemetry}: today's counts so far, the checks with the most flags first. */
    private void telemetry(CommandSender to) {
        TelemetryService t = telemetry;
        if (t == null) {
            to.sendMessage(ChatColor.WHITE + "Telemetry is off (telemetry.enabled in config.yml, needs a restart).");
            return;
        }
        com.rajozost.anticheat.core.telemetry.TelemetryDay d = t.snapshot();
        to.sendMessage(ChatTheme.PREFIX + "Telemetry " + d.day + ChatColor.WHITE + ": " + d.sessions
                + " sessions ended, " + t.online() + " online, " + Math.round(d.minutes) + " player minutes ("
                + t.dir().getName() + "/" + d.day + TelemetryService.SUFFIX + ")");
        List<java.util.Map.Entry<String, com.rajozost.anticheat.core.telemetry.TelemetryDay.CheckStats>> rows =
                new ArrayList<>(d.checks().entrySet());
        rows.sort((a, b) -> a.getValue().flags != b.getValue().flags
                ? Long.compare(b.getValue().flags, a.getValue().flags)
                : Long.compare(b.getValue().failures, a.getValue().failures));
        int shown = 0;
        for (java.util.Map.Entry<String, com.rajozost.anticheat.core.telemetry.TelemetryDay.CheckStats> e : rows) {
            if (shown++ >= 12) {
                to.sendMessage(ChatColor.GRAY + " ... " + (rows.size() - 12) + " more checks in the file");
                break;
            }
            com.rajozost.anticheat.core.telemetry.TelemetryDay.CheckStats c = e.getValue();
            double per = d.flagsPerThousandMinutes(e.getKey());
            double share = d.flaggedShare(e.getKey());
            double max = c.unflagged.max();
            to.sendMessage((c.flags > 0 ? ChatColor.YELLOW : ChatColor.WHITE) + String.format(Locale.ROOT,
                    " %-16s %d failures, %d flags (%s per 1000 min), %s of sessions flagged, max unflagged %s",
                    e.getKey(), c.failures, c.flags, Double.isNaN(per) ? "-" : String.format(Locale.ROOT, "%.2f", per),
                    Double.isNaN(share) ? "-" : String.format(Locale.ROOT, "%.1f%%", 100.0D * share),
                    Double.isNaN(max) ? "-" : number(max)));
        }
        UploadService u = upload;
        to.sendMessage(ChatColor.WHITE + "Upload: " + (u == null ? "not started" : u.status()));
    }

    /** {@code /ac upload [now]}: the uploader's state; {@code now} scans at once. */
    private void upload(CommandSender to, String[] args) {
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

    /**
     * {@code /ac net [player]}: whether BlinkG and PingSpoofC/D can read the kernel's TCP data for each player
     * (direct connection, proxy, host in front), and the network ping against the game ping.
     */
    private void net(CommandSender sender, String[] args) {
        String p = ChatColor.WHITE.toString();
        TcpQueueProbe probe = tcpProbe;
        String mode = probe == null ? "not started" : probe.serverMode();
        sender.sendMessage(ChatTheme.PREFIX + "Network (BlinkG, PingSpoofC/D): " + p
                + (mode != null ? mode : "each player is assessed on its own"));
        if (probe != null && probe.forwarded() > 0) {
            sender.sendMessage(ChatColor.RED + " " + probe.forwarded() + " player(s) behind a TCP proxy with IP"
                    + " forwarding (classic TCPShield/HAProxy): it acknowledges TCP for them, so BlinkG and"
                    + " PingSpoofC/D/E cannot judge them. TCPShield Sentry Tunnel or a direct connection keeps them.");
        }
        StatusPingProbe status = statusProbe;
        sender.sendMessage(ChatTheme.PREFIX + "Server list ping (PingSpoofE): " + p
                + (status == null ? "not started" : status.describe()));
        if (probe != null && probe.sharedAddresses() > 0) {
            sender.sendMessage(p + " " + probe.sharedAddresses() + " IPs remembered as shared (proxy/host in front or"
                    + " household), stored as hashes in shared-addresses.txt");
        }
        List<Session> list = new ArrayList<>();
        if (args.length >= 2) {
            Player target = Bukkit.getPlayerExact(args[1]);
            Session one = target == null ? null : sessions.get(target.getUniqueId());
            if (one == null) {
                sender.sendMessage(ChatColor.RED + "No session for " + args[1]);
                return;
            }
            list.add(one);
        } else {
            list.addAll(sessions.all());
        }
        int shown = 0;
        for (Session session : list) {
            if (shown++ >= 20) {
                sender.sendMessage(p + " ... and " + (list.size() - 20) + " more: /ac net <player>");
                break;
            }
            String path = probe == null ? "not started" : probe.describe(session);
            PingSpoofChecks ping = session.check(PingSpoofChecks.class);
            String rtt;
            if (ping != null && ping.kernelSamples() > 0) {
                rtt = String.format(Locale.ROOT, ", network ping %.0f ms, game ping %.0f ms above it",
                        ping.lastKernelRttNanos() / 1e6, ping.lastExcessNanos() / 1e6);
            } else if (probe != null && probe.proxy() != null) {
                rtt = ", the proxy has not measured (TCPShield/host in front of the proxy, or proxy not on Linux epoll)";
            } else {
                rtt = "";
            }
            long statusRtt = session.context().statusRttNanos();
            String listPing = statusRtt > 0 ? String.format(Locale.ROOT, "; server list ping %.0f ms", statusRtt / 1e6)
                    : session.statusPath() != null && session.statusPath() != com.rajozost.anticheat.proxyprobe.PeerGuard
                    .Verdict.OWN ? "; server list ping not used: " + session.statusPath().text
                    : "; no server list ping before join";
            sender.sendMessage(ChatColor.AQUA + " " + session.context().name() + p + ": " + path + rtt + listPing);
        }
    }

    /**
     * {@code /ac profile <player>}: the long-term combat profile (all stored sessions plus the current one) and where
     * the player stands among the server's other players. Staff information, never a check.
     */
    private void profile(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.WHITE + "/ac profile <player>");
            return;
        }
        String query = args[1];
        Player online = Bukkit.getPlayerExact(query);
        Session live = online == null ? null : sessions.get(online.getUniqueId());
        ProfileTotals now = live == null ? null : profileSnapshot(live);
        UUID self = sender instanceof Player ? ((Player) sender).getUniqueId() : null;
        checks.history().profile(query, online == null ? null : online.getUniqueId(), now, view -> {
            CommandSender to = self == null ? sender : Bukkit.getPlayer(self);
            if (to == null) {
                return;
            }
            if (view == null) {
                to.sendMessage(ChatColor.WHITE + "No combat profile for " + ChatColor.AQUA + query + ChatColor.WHITE
                        + ".");
                return;
            }
            for (String line : profileLines(view)) {
                to.sendMessage(line);
            }
        });
    }

    /** Measured on the corpus (docs/checks/profile.md). */
    static final String PROFILE_CENTRE_NOTE = "(does not separate alone: legit 11-27 %, Vape KillAura 360 6 %; a target standing still"
            + " gives up to 99 %)";
    static final String PROFILE_KNOCKBACK_NOTE = "(legit in our traces 60-73 %, standing still ~100 %; velocity cheats 1-28 %)";

    static List<String> profileLines(HistoryService.ProfileView view) {
        ProfileTotals t = view.totals;
        List<String> lines = new ArrayList<>();
        lines.add(ChatTheme.PREFIX + "Combat profile " + ChatColor.AQUA + t.name + ChatColor.WHITE + " (" + t.sessions
                + " sessions saved, " + t.hits + " hits)");
        if (t.hits == 0) {
            lines.add(ChatColor.WHITE + " No hits measured yet.");
        } else {
            StringBuilder b = new StringBuilder(ChatColor.WHITE + " Range:");
            double lower = 0.0D;
            for (int i = 0; i < CombatProfile.BUCKETS; i++) {
                String range = i < CombatProfile.REACH_EDGES.length
                        ? String.format(Locale.ROOT, "%.1f-%.1f", lower, CombatProfile.REACH_EDGES[i])
                        : String.format(Locale.ROOT, ">%.1f", lower);
                b.append(String.format(Locale.ROOT, " %s %.0f%%", range, 100.0D * t.reach[i] / t.hits));
                if (i < CombatProfile.REACH_EDGES.length) {
                    lower = CombatProfile.REACH_EDGES[i];
                }
            }
            lines.add(b.toString());
            lines.add(ChatColor.WHITE + String.format(Locale.ROOT, " Hits at 2.8+ blocks: %s%.1f%%%s%s", shareColor(view.far),
                    100.0D * t.farShare(), ChatColor.WHITE, rankText(view.far, "share of long hits")));
            lines.add(ChatColor.GRAY + " (legit in our traces: 6-25 %, 25 % at 200 ms ping; blatant reach/aura 40-70 %)");
        }
        if (t.combatClicks > 0) {
            lines.add(ChatColor.WHITE + String.format(Locale.ROOT, " Accuracy in combat: %s%.0f%%%s (%d hits / %d clicks)%s",
                    shareColor(view.accuracy), 100.0D * t.accuracy(), ChatColor.WHITE, t.combatAttacks,
                    t.combatClicks, rankText(view.accuracy, "accuracy")));
        }
        if (t.aimed() > 0) {
            StringBuilder b = new StringBuilder(ChatColor.WHITE + " Aim at hit (degrees from centre):");
            double lower = 0.0D;
            for (int i = 0; i < CombatProfile.AIM_BUCKETS; i++) {
                String range = i < CombatProfile.AIM_EDGES.length
                        ? String.format(Locale.ROOT, "%.0f-%.0f", lower, CombatProfile.AIM_EDGES[i])
                        : String.format(Locale.ROOT, ">%.0f", lower);
                b.append(String.format(Locale.ROOT, " %s %.0f%%", range, 100.0D * t.aim[i] / t.aimed()));
                if (i < CombatProfile.AIM_EDGES.length) {
                    lower = CombatProfile.AIM_EDGES[i];
                }
            }
            lines.add(b.toString());
            lines.add(ChatColor.WHITE + String.format(Locale.ROOT, " Hits under 1 degree from centre: %s%.1f%%%s%s", shareColor(view.centre),
                    100.0D * t.centreShare(), ChatColor.WHITE, rankText(view.centre, "share")));
            lines.add(ChatColor.GRAY + " " + PROFILE_CENTRE_NOTE);
        }
        if (t.combatTicks > 0) {
            lines.add(ChatColor.WHITE + String.format(Locale.ROOT, " Clicks in combat: %s%.1f CPS%s%s", shareColor(view.cps), t.combatCps(),
                    ChatColor.WHITE, rankText(view.cps, "CPS")));
            lines.add(ChatColor.GRAY + " (legit in our traces 9-12.5 CPS; autoclickers 14-24)");
        }
        if (t.knockbacks > 0) {
            int p = view.knockback.percentile();
            ChatColor c = p < 0 ? ChatColor.AQUA : p <= 1 ? ChatColor.RED : p <= 5 ? ChatColor.GOLD : ChatColor.AQUA;
            lines.add(ChatColor.WHITE + String.format(Locale.ROOT, " Knockback taken: %s%.0f%%%s of what was sent (%d knockbacks)%s", c,
                    100.0D * t.knockbackShare(), ChatColor.WHITE, t.knockbacks,
                    p < 0 ? " (too few to compare with)"
                            : String.format(Locale.ROOT, ", less than %d%% of %d players", 100 - p, view.knockback.players)));
            lines.add(ChatColor.GRAY + " " + PROFILE_KNOCKBACK_NOTE);
        }
        outcomeLines(lines, t, view.outcome);
        if (t.hits < ProfileStore.MIN_HITS) {
            lines.add(ChatColor.GRAY + " Under " + ProfileStore.MIN_HITS + " hits: the numbers are uncertain.");
        }
        lines.add(ChatColor.GRAY + " Staff only: a hint over many sessions, never proof.");
        return lines;
    }

    /** F7: what the fights gave (hit rate by distance, speed and angle) against the server. */
    private static void outcomeLines(List<String> lines, ProfileTotals t, OutcomeScore o) {
        long clicks = 0;
        for (long c : t.distanceClicks) {
            clicks += c;
        }
        if (clicks == 0) {
            return;
        }
        StringBuilder b = new StringBuilder(ChatColor.WHITE + " Hit rate by distance:");
        String[] range = {"<2.5", "2.5-3.2", "3.2+"};
        for (int i = 0; i < CombatProfile.DISTANCES; i++) {
            b.append(' ').append(range[i]).append(' ').append(percent(t.distanceRate(i)));
        }
        b.append(String.format(Locale.ROOT, ", slow/fast target %s/%s, within/beyond 10deg %s/%s", percent(t.speedRate(0)),
                percent(t.speedRate(1)), percent(t.angleRate(0)), percent(t.angleRate(1))));
        lines.add(b.toString());
        if (o == null) {
            return;
        }
        StringBuilder r = new StringBuilder(ChatColor.WHITE + " Outcome score: ");
        r.append(o.score < 0 ? ChatColor.AQUA + "-" : (o.score >= 95 ? ChatColor.RED : o.score >= 85 ? ChatColor.GOLD
                : ChatColor.AQUA) + String.valueOf(o.score) + "/100").append(ChatColor.WHITE)
                .append(o.band < 0 ? " vs all players:" : " vs players at the same ping:");
        for (int m = 0; m < OutcomeScore.METRICS; m++) {
            r.append(' ').append(OutcomeScore.NAMES[m]).append(' ')
                    .append(o.percentile[m] < 0 ? "-" : o.percentile[m] + "%");
        }
        lines.add(r.toString());
        lines.add(ChatColor.GRAY + " (percentile of each number among the others; a strong player is high in one,"
                + " a cheat that wins by its method in all. Not a reason to ban on its own.)");
    }

    private static String percent(double share) {
        return share != share ? "-" : String.format(Locale.ROOT, "%.0f%%", 100.0D * share);
    }

    private static ChatColor shareColor(ProfileStore.Rank rank) {
        int p = rank.percentile();
        return p >= 99 ? ChatColor.RED : p >= 95 ? ChatColor.GOLD : ChatColor.AQUA;
    }

    private static String rankText(ProfileStore.Rank rank, String what) {
        int p = rank.percentile();
        if (p < 0) {
            return " (too few other players to compare with)";
        }
        return String.format(Locale.ROOT, ", higher %s than %d%% of %d players", what, p, rank.players);
    }

    /** {@code /ac lookup <player> [entries]}: the stored history, also for offline players. */
    private void lookup(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.WHITE + "/ac lookup <player> [number of latest, 1-" + PlayerHistory.RECENT + "]");
            return;
        }
        if (!checks.history().enabled()) {
            sender.sendMessage(ChatColor.RED + "History is disabled (history.enabled in config.yml).");
            return;
        }
        int entries = LOOKUP_DEFAULT;
        if (args.length >= 3) {
            try {
                entries = Math.max(1, Math.min(PlayerHistory.RECENT, Integer.parseInt(args[2])));
            } catch (NumberFormatException e) {
                sender.sendMessage(ChatColor.RED + "The count must be a number.");
                return;
            }
        }
        String query = args[1];
        // An online player's current name finds the history even if it was stored under an older name.
        Player online = Bukkit.getPlayerExact(query);
        int shown = entries;
        UUID self = sender instanceof Player ? ((Player) sender).getUniqueId() : null;
        Consumer<PlayerHistory> done = h -> {
            CommandSender to = self == null ? sender : Bukkit.getPlayer(self);
            if (to == null) {
                return;
            }
            if (h == null) {
                to.sendMessage(ChatColor.WHITE + "No detections saved for " + ChatColor.AQUA + query
                        + ChatColor.WHITE + ".");
                return;
            }
            Player onlineNow = Bukkit.getPlayer(h.player);
            List<String> lines = HistoryText.lookup(h, shown, onlineNow != null);
            if (onlineNow != null) {
                Session live = sessions.get(onlineNow.getUniqueId());
                lines.add(1, info.ratingLine(h.player));
                if (live != null) {
                    lines.add(2, InfoCommand.linkLine(live.context().latency()));
                }
            }
            for (String line : lines) {
                to.sendMessage(line);
            }
        };
        if (online != null) {
            checks.history().find(online.getUniqueId(), done);
        } else {
            checks.history().find(query, done);
        }
    }

    /** {@code /ac checks}: the 24 checks; {@code /ac checks <check>}: that check's rules. */
    private void listChecks(CommandSender sender, String[] args) {
        CheckConfig cfg = checks.config();
        if (args.length > 1) {
            Check check = Check.byName(args[1]);
            if (check == null) {
                sender.sendMessage(ChatColor.RED + "Unknown check. Checks: " + checkNames());
                return;
            }
            sender.sendMessage(ChatColor.AQUA + check.label() + ChatColor.WHITE + " - " + check.text());
            for (CheckType rule : check.rules()) {
                CheckSettings s = cfg.get(rule);
                sender.sendMessage((s.enabled ? ChatColor.GREEN + "ON  " : ChatColor.RED + "OFF ") + ChatColor.AQUA
                        + Check.rule(rule) + ChatColor.WHITE + " - " + rule.description() + ChatColor.GRAY + " (" + s
                        + ")");
            }
            return;
        }
        for (Check check : Check.values()) {
            int on = 0;
            for (CheckType rule : check.rules()) {
                on += cfg.get(rule).enabled ? 1 : 0;
            }
            sender.sendMessage((on > 0 ? ChatColor.GREEN + "ON  " : ChatColor.RED + "OFF ") + ChatColor.AQUA
                    + check.label() + ChatColor.WHITE + " - " + check.text() + ChatColor.GRAY + " (" + on + "/"
                    + check.rules().size() + " rules on)");
        }
        sender.sendMessage(ChatColor.GRAY + "The rules of one check: /ac checks <check>");
    }

    /** {@code /ac toggle Reach} for a check, {@code /ac toggle ReachA} (or {@code Reach (A)}) for one rule. */
    private void toggleCheck(CommandSender sender, String[] args) {
        String name = args.length < 2 ? "" : String.join(" ", java.util.Arrays.copyOfRange(args, 1, args.length));
        Check check = Check.byName(name);
        CheckType rule = check != null ? null : Check.parseRule(name);
        if (check == null && rule == null) {
            sender.sendMessage(ChatColor.RED + "Unknown check. Checks: " + checkNames());
            return;
        }
        boolean on;
        if (check != null) {
            on = !checks.enabled(check);
            checks.setCheck(check, "enabled", on, "command");
        } else {
            on = checks.toggle(rule);
        }
        sender.sendMessage(ChatColor.WHITE + (check != null ? check.label() : Check.label(rule)) + " is now "
                + (on ? ChatColor.GREEN + "ON" : ChatColor.RED + "OFF"));
    }

    private static String checkNames() {
        StringBuilder b = new StringBuilder();
        for (Check check : Check.values()) {
            b.append(b.length() == 0 ? "" : ", ").append(check.label());
        }
        return b.toString();
    }

    private void toggleDebug(CommandSender sender, Session session) {
        UUID watched = session.context().uuid();
        if (!(sender instanceof Player)) {
            sender.sendMessage(ChatColor.RED + "Only players can watch debug output.");
            return;
        }
        UUID watcher = ((Player) sender).getUniqueId();
        if (watcher.equals(debugWatchers.get(watched))) {
            debugWatchers.remove(watched);
            sender.sendMessage(ChatColor.WHITE + "Debug off for " + session.context().name());
            return;
        }
        debugWatchers.put(watched, watcher);
        PlayerContext context = session.context();
        if (debugAttached.put(watched, context) != context) {
            context.addAttackListener(new DebugListener(watched));
        }
        sender.sendMessage(ChatColor.WHITE + "Debug on for " + session.context().name());
    }

    private final class DebugListener implements AttackListener {
        private final UUID watched;

        DebugListener(UUID watched) {
            this.watched = watched;
        }

        @Override
        public void onAttack(PlayerContext player, AttackResult a) {
            UUID watcher = debugWatchers.get(watched);
            if (watcher == null) {
                return;
            }
            String line = a.status != AttackResult.Status.OK
                    ? String.format(Locale.ROOT, "%s hit #%d: %s", player.name(), a.targetId, a.status)
                    : String.format(Locale.ROOT, "%s hit #%d ray %.3f (vanilla %.3f) point %.3f expand %.3f reach-expand %.3f cand %d%s%s",
                    player.name(), a.targetId, a.minRayDistance, a.vanillaRayDistance, a.minPointDistance,
                    a.requiredExpansion, a.reachExpansion, a.targetCandidates, a.lowResolution ? " lowres" : "",
                    a.attackerPositionApproximate ? " approx" : "");
            if (!plugin.isEnabled()) {
                return;
            }
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player p = Bukkit.getPlayer(watcher);
                if (p != null) {
                    p.sendMessage(ChatTheme.PREFIX + line);
                }
            });
        }
    }

    /** {@code /ac replays [player]}: the newest auto-replays; {@code /ac replays keep <nr>} keeps one for good. */
    private void replays(CommandSender sender, String[] args) {
        if (args.length >= 3 && (args[1].equalsIgnoreCase("keep") || args[1].equalsIgnoreCase("gem"))) {
            try {
                File kept = replays.keep(Integer.parseInt(args[2]));
                sender.sendMessage(kept == null ? ChatColor.RED + "No replay #" + args[2]
                        : ChatColor.WHITE + "Kept for good: " + ChatColor.AQUA + "replays/" + ReplayService.SAVED
                        + "/" + kept.getName());
            } catch (NumberFormatException e) {
                sender.sendMessage(ChatColor.RED + "/ac replays gem <nr>");
            } catch (IOException e) {
                sender.sendMessage(ChatColor.RED + "Could not move: " + e.getMessage());
            }
            return;
        }
        String player = args.length >= 2 ? args[1] : null;
        java.util.List<File> files = replays.list(player);
        listReplays(sender, files, "Auto-replay " + (checks.replayEnabled() ? "on" : "off") + ", "
                + files.size() + " saved" + (player == null ? "" : " for " + player) + " in plugins/"
                + plugin.getName() + "/replays (newest first):");
        sender.sendMessage(ChatColor.GRAY + " /ac replays keep <nr> moves one to replays/" + ReplayService.SAVED
                + " (never deleted automatically). The files are ordinary traces.");
    }

    /**
     * {@code /ac view <nr>} / {@code /ac view trace <nr>}: writes the staff viewer page with that replay or trace inside
     * (docs/VIEWER.md). Works from the console, so staff without a Minecraft client can make one.
     */
    private void view(CommandSender sender, String[] args) {
        boolean trace = args.length >= 3 && args[1].equalsIgnoreCase("trace");
        String nr = trace ? args[2] : args.length >= 2 ? args[1] : "";
        int number;
        try {
            number = Integer.parseInt(nr.startsWith("#") ? nr.substring(1) : nr);
        } catch (NumberFormatException e) {
            sender.sendMessage(ChatColor.WHITE + "/ac view <replay nr> or /ac view trace <trace nr>: a web page that replays"
                    + " it in 3D (plain viewer: plugins/" + plugin.getName() + "/viewer/viewer.html)");
            return;
        }
        String folder = "plugins/" + plugin.getName() + "/" + replays.viewerDir().getName() + "/";
        replays.view(number, trace ? traceDir : null, (page, error) -> sender.sendMessage(page == null
                ? ChatColor.RED + error
                : ChatColor.WHITE + "Viewer ready: " + ChatColor.AQUA + folder + page.getName() + ChatColor.WHITE + " ("
                + (page.length() + 1023) / 1024 + " KB). Open it in a browser; it needs no internet."));
    }

    private static void listReplays(CommandSender sender, java.util.List<File> files, String title) {
        sender.sendMessage(ChatColor.WHITE + title);
        SimpleDateFormat time = new SimpleDateFormat("dd-MM HH:mm");
        for (int i = 0; i < files.size() && i < LOOKUP_DEFAULT; i++) {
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
        if (files.size() > LOOKUP_DEFAULT) {
            sender.sendMessage(ChatColor.GRAY + " ... and " + (files.size() - LOOKUP_DEFAULT) + " older");
        }
    }

    /**
     * {@code /ac test [on|off]}: test mode (every flag of every player saves a replay to {@code replays/test/});
     * {@code list [player]} the newest, {@code zip} packs them into one file, {@code ryd} deletes them.
     */
    private void test(CommandSender sender, String[] args) {
        String sub = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "";
        String folder = "plugins/" + plugin.getName() + "/replays/" + ReplayService.TEST;
        switch (sub) {
            case "on":
            case "til":
            case "off":
            case "fra":
                boolean on = sub.equals("on") || sub.equals("til");
                checks.setTestMode(on, sender.getName());
                sender.sendMessage(ChatColor.WHITE + "Test mode " + (on ? ChatColor.GREEN + "on" : ChatColor.RED
                        + "off") + ChatColor.WHITE + (on ? ": every flag from every player (also unconfirmed) saves "
                        + checks.replaySettings().beforeSeconds + " s before and " + checks.replaySettings().afterSeconds
                        + " s after in " + folder + "." : "."));
                return;
            case "list":
            case "liste":
                listReplays(sender, replays.listTests(args.length >= 3 ? args[2] : null),
                        "Test replays in " + folder + " (newest first):");
                return;
            case "zip":
                sender.sendMessage(ChatColor.WHITE + "Packing test replays ...");
                replays.zipTests(zip -> sender.sendMessage(zip == null
                        ? ChatColor.RED + "No test replays to pack (or the zip failed, see the console)."
                        : ChatColor.WHITE + "Ready: " + ChatColor.AQUA + "plugins/" + plugin.getName() + "/replays/"
                        + zip.getName() + ChatColor.WHITE + " (" + (zip.length() + 1023) / 1024 + " KB). Send it to"
                        + " Claude."));
                return;
            case "ryd":
            case "clear":
                replays.clearTests(n -> sender.sendMessage(ChatColor.WHITE + "Deleted " + n + " test replays."));
                return;
            default:
                ReplaySettings s = checks.replaySettings();
                int count = replays.listTests(null).size();
                sender.sendMessage(ChatColor.WHITE + "Test mode " + (s.testMode ? ChatColor.GREEN + "on"
                        : ChatColor.RED + "off") + ChatColor.WHITE + ", " + count + " test replays in " + folder
                        + " (cooldown " + s.testCooldownSeconds + " s per player, at most " + s.testMaxFiles + ").");
                sender.sendMessage(ChatColor.GRAY + " /ac test on|off, /ac test list [player], /ac test zip,"
                        + " /ac test clear");
        }
    }

    /** Plugin shutdown: closes every running trace. */
    void closeAll() {
        traceCommand.closeAll();
    }
}
