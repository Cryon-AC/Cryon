package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.killaura.GuardCloneChecks;
import com.rajozost.anticheat.core.perf.Perf;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.punish.BanRules;
import com.rajozost.anticheat.core.punish.BanTracker;
import com.rajozost.anticheat.core.punish.BanWave;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.killaura.AuraBaitChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.profile.CombatProfile;
import com.rajozost.anticheat.core.profile.ProfileStore;
import com.rajozost.anticheat.core.profile.ProfileTotals;
import com.rajozost.anticheat.core.check.refill.RefillChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.fasteat.FastEatChecks;
import com.rajozost.anticheat.core.check.regen.RegenChecks;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
import com.rajozost.anticheat.core.check.horsejump.HorseJumpChecks;
import com.rajozost.anticheat.core.check.autorespawn.AutoRespawnChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockHitChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.combatscore.CombatScoreChecks;
import com.rajozost.anticheat.core.check.lagscore.LagScoreChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.history.PlayerHistory;
import com.rajozost.anticheat.core.rating.CheatRating;
import com.rajozost.anticheat.core.rating.LinkQuality;
import com.rajozost.anticheat.replay.ConnectionEventsTee;
import com.rajozost.anticheat.replay.TraceWriter;
import com.rajozost.anticheat.spigot.menu.CheckMenu;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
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
 * (start/stop recording a replayable trace to {@code plugins/AntiCheat189/traces}), and check control:
 * {@code /ac checks}, {@code /ac toggle <check>}, {@code /ac alerts}, {@code /ac reload}, {@code /ac menu}, and
 * {@code /ac lookup <player>} (stored violation history, also for offline players).
 */
final class Diagnostics implements CommandExecutor, TabCompleter {

    private final Plugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final CheckMenu menu;
    private final File traceDir;
    private final Map<UUID, TraceWriter> traces = new ConcurrentHashMap<>();
    private final Map<UUID, TraceStats> traceStats = new ConcurrentHashMap<>();
    /** Main thread: the blocks written so far for each traced player. */
    private final Map<UUID, TraceBlocks> traceBlocks = new java.util.HashMap<>();
    private org.bukkit.scheduler.BukkitTask blockTask;
    /** Lower-case names of offline players whose next join is traced from its first packet, and who asked. */
    private final Map<String, CommandSender> armedTraces = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> debugWatchers = new ConcurrentHashMap<>(); // watched player -> watcher
    /** Watched player -> the context its debug listener sits on; a relog brings a new context that needs its own. */
    private final Map<UUID, PlayerContext> debugAttached = new ConcurrentHashMap<>();

    private final ReplayService replays;
    private final MarginService margins;

    private TcpQueueProbe tcpProbe;
    private StatusPingProbe statusProbe;

    /** {@code /ac net} also shows PingSpoofE's server-list ping. */
    void setStatusProbe(StatusPingProbe probe) {
        this.statusProbe = probe;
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
            sender.sendMessage(ChatColor.GRAY + "/ac probe <player> autofish|killaura|lasthit|velocity: lasthit [seconds] = fake guard in front of you + the KillAuraL clone behind it (tests alone whether the aura picks the clone), autofish [levels|silent|move|"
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
                sender.sendMessage(ChatColor.GRAY + "[AC] AutoFish bait on " + target.getName() + ": " + plan);
            }
        } else if (kind.equals("killaura")) {
            problem = auraBaits == null ? "not ready" : auraBaits.force(target, sender);
            if (problem == null) {
                sender.sendMessage(ChatColor.GRAY + "[AC] KillAura bait shown to " + target.getName()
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
                sender.sendMessage(ChatColor.GRAY + "[AC] Guard clone test for " + target.getName() + ": fake guard 2.8"
                        + " blocks in front, the clone behind it, for " + seconds + " s. Hit with the aura; the result follows.");
            }
        } else {
            problem = velocityProbe == null ? "not ready" : velocityProbe.force(target, sender);
            if (problem == null) {
                sender.sendMessage(ChatColor.GRAY + "[AC] Velocity probe sent to " + target.getName()
                        + " (result in 2 s).");
            }
        }
        if (problem != null) {
            sender.sendMessage(ChatColor.RED + "[AC] " + kind + " probe on " + target.getName() + ": " + problem);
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

    Diagnostics(Plugin plugin, SessionRegistry sessions, CheckService checks, CheckMenu menu, File traceDir,
                ReplayService replays, MarginService margins) {
        this.plugin = plugin;
        this.margins = margins;
        this.replays = replays;
        this.sessions = sessions;
        this.checks = checks;
        this.menu = menu;
        this.traceDir = traceDir;
        sessions.onRemove(this::closeTrace);
        sessions.onRemove(this::keepProfile);
        sessions.onRemove(s -> {
            UUID id = s.context().uuid();
            if (id != null) {
                debugAttached.remove(id, s.context());
            }
        });
        sessions.onCreate(this::startArmedTrace);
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
     * The player's usual ping (lag alerts) and fast click windows (AutoClickerF) from earlier sessions; read off the
     * network thread.
     */
    private void loadProfile(Session session) {
        UUID id = session.context().uuid();
        if (id != null) {
            checks.history().profile(id, t -> {
                if (t != null) {
                    session.setNormalPingMillis(t.normalPingMillis());
                    session.setLongTermClicks(t.fastClickWindows, t.nearTightClickWindows);
                }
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
        AutoClickerChecks clicker = session.check(AutoClickerChecks.class);
        if (clicker != null) {
            t.fastClickWindows = clicker.fastWindows();
            t.nearTightClickWindows = clicker.nearTightWindows();
        }
        return t;
    }

    /** Network thread, before the session's first play packet: an armed trace starts here, so it holds the join. */
    private void startArmedTrace(Session session) {
        String name = session.user().getName();
        CommandSender sender = name == null ? null : armedTraces.remove(name.toLowerCase(Locale.ROOT));
        if (sender != null && !traces.containsKey(session.context().uuid())) {
            startTrace(sender, session);
        }
    }

    /** The traced player left: close the file now instead of holding it open (and unflushed) until shutdown. */
    private void closeTrace(Session session) {
        UUID id = session.context().uuid();
        TraceWriter running = id == null ? null : traces.remove(id);
        TraceStats stats = id == null ? null : traceStats.remove(id);
        if (running == null) {
            return;
        }
        ChannelHelper.runInEventLoop(session.user().getChannel(), () -> {
            session.setTraceSink(null);
            try {
                running.close();
            } catch (IOException e) {
                plugin.getLogger().warning("Closing trace failed: " + e);
            }
        });
        plugin.getLogger().info("Trace stopped for " + session.context().name() + " (left the server)"
                + (stats == null ? "" : ": " + stats.summary()));
    }

    private static final String USAGE = "/ac info|debug|trace <player>, /ac probe <player> autofish [variant]|killaura|velocity, "
            + "/ac lookup <player> [entries], /ac alts <player>, "
            + "/ac profile <player>, /ac margins [reset], /ac checks, "
            + "/ac replays [player|keep <nr>], /ac test [on|off|list [player]|zip|clear], "
            + "/ac toggle <check>, /ac alerts, /ac reload, /ac version, /ac or /ac menu, /ac preset ClaudeConfig, "
            + "/ac banwave [run|cancel <player>|add <player> [reason]|clear|on|off], /ac discord [test|on|off], "
            + "/ac perf [reset|detail [seconds]], /ac net [player]";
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
            sender.sendMessage(ChatColor.GRAY + "Perf measurement reset.");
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
            sender.sendMessage(ChatColor.GRAY + "Measuring every check for " + seconds + " s ...");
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
        sender.sendMessage(ChatColor.AQUA + "AntiCheat usage" + ChatColor.GRAY + String.format(
                " over the last %.0f s (%d players, /ac perf reset starts over):", seconds,
                Bukkit.getOnlinePlayers().size()));
        for (Perf.Line l : lines) {
            if (l.section == Perf.Section.MAIN) {
                // Share of the 50 ms tick budget the anti-cheat's main-thread work takes on average.
                sender.sendMessage(ChatColor.GRAY + String.format(" %s: avg %.3f ms (%.2f %% of a tick), max %.2f ms",
                        l.section.label, l.averageMicros() / 1000.0D, l.averageMicros() / 500.0D,
                        l.maxNanos / 1.0E6D) + (l.allocBytes <= 0L ? "" : String.format(", allocates avg %.1f KB",
                        l.averageAllocBytes() / 1024.0D)));
            } else {
                sender.sendMessage(ChatColor.GRAY + String.format(" %s: %.0f/s, avg %.1f µs, max %.2f ms, "
                                + "%.2f %% of one CPU core", l.section.label, l.perSecond(), l.averageMicros(),
                        l.maxNanos / 1.0E6D, l.cpuShare() * 100.0D));
            }
        }
        Runtime rt = Runtime.getRuntime();
        long[] gc = Perf.gcSinceReset();
        sender.sendMessage(ChatColor.GRAY + String.format(" Heap (whole server): %d / %d MB, GC %d times (%d ms)"
                + " in the period. /ac perf detail shows every check.", (rt.totalMemory() - rt.freeMemory()) >> 20,
                rt.maxMemory() >> 20, gc[0], gc[1]));
    }

    private void perfDetail(CommandSender to) {
        java.util.List<Perf.Entry> entries = Perf.detailResult();
        long total = 0L;
        for (Perf.Entry e : entries) {
            total += e.nanos;
        }
        to.sendMessage(ChatColor.AQUA + "Perf per check" + ChatColor.GRAY + String.format(" (total %.1f ms CPU):",
                total / 1.0E6D));
        int n = 0;
        for (Perf.Entry e : entries) {
            if (n++ >= PERF_DETAIL_LINES) {
                break;
            }
            to.sendMessage(ChatColor.GRAY + String.format(" %-22s %8.1f ms  %5.1f %%  %8d calls, avg %.2f µs", e.name,
                    e.nanos / 1.0E6D, total == 0L ? 0.0D : 100.0D * e.nanos / total, e.calls,
                    e.calls == 0 ? 0.0D : e.nanos / 1000.0D / e.calls));
        }
        if (entries.isEmpty()) {
            to.sendMessage(ChatColor.GRAY + " No measurements (no players online?).");
        }
    }

    /** {@code /ac margins [reset]}: the closest any legit player came to each limit, over all sessions. */
    private void margins(CommandSender to, String[] args) {
        if (args.length >= 2 && args[1].equalsIgnoreCase("reset")) {
            if (!to.hasPermission("anticheat.admin")) {
                to.sendMessage(ChatColor.RED + "Requires anticheat.admin.");
                return;
            }
            margins.reset();
            to.sendMessage(ChatColor.GRAY + "Margins reset.");
            return;
        }
        to.sendMessage(ChatColor.GOLD + "Margins" + ChatColor.GRAY
                + ": highest value from a player who never failed the check (updated every 30 s)");
        SimpleDateFormat date = new SimpleDateFormat("dd/MM HH:mm", Locale.ROOT);
        for (com.rajozost.anticheat.core.profile.MarginBoard.Entry e : margins.entries()) {
            String limit = Double.isNaN(e.limit) ? "" : String.format(Locale.ROOT, " / %s", number(e.limit));
            if (Double.isNaN(e.value)) {
                to.sendMessage(ChatColor.DARK_GRAY + String.format(" %-16s %s: no measurements yet%s", e.check,
                        e.metric, limit.isEmpty() ? "" : " (limit" + limit.substring(2) + " " + e.unit + ")"));
                continue;
            }
            double share = e.share();
            ChatColor color = Double.isNaN(share) ? ChatColor.GRAY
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
                sender.sendMessage(ChatColor.GRAY + USAGE);
            }
            return true;
        }
        switch (args[0].toLowerCase()) {
            case "checks":
                listChecks(sender);
                return true;
            case "toggle":
                toggleCheck(sender, args);
                return true;
            case "alerts":
                if (!(sender instanceof Player)) {
                    sender.sendMessage(ChatColor.RED + "Only players receive alerts in chat.");
                } else {
                    boolean on = checks.toggleAlerts(((Player) sender).getUniqueId());
                    sender.sendMessage(ChatColor.GRAY + "Alerts " + (on ? "on" : "off"));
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
                sender.sendMessage(ChatColor.GRAY + plugin.getName() + " " + plugin.getDescription().getVersion());
                return true;
            case "reload":
                checks.load();
                sender.sendMessage(ChatColor.GRAY + "Configuration reloaded.");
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
                    sender.sendMessage(ChatColor.GRAY + "/ac alts <player>  (alt tracking: "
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
            case "test":
                test(sender, args);
                return true;
            case "preset":
                if (args.length < 2 || !args[1].equalsIgnoreCase(ClaudeConfig.NAME)) {
                    sender.sendMessage(ChatColor.GRAY + "/ac preset " + ClaudeConfig.NAME);
                } else {
                    checks.applyClaudeConfig(sender.getName());
                    sender.sendMessage(ChatColor.GRAY + ClaudeConfig.NAME + " applied (auto-ban is "
                            + (checks.autoBan() ? "on" : "off") + ").");
                }
                return true;
            case "banwave":
            case "bw":
                banWave(sender, args);
                return true;
            case "discord":
                discord(sender, args);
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
            default:
                break;
        }
        if (args.length < 2) {
            sender.sendMessage(ChatColor.GRAY + USAGE);
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        Session session = target == null ? null : sessions.get(target.getUniqueId());
        if (session == null && target == null && args[0].equalsIgnoreCase("trace")) {
            // Not online: the trace starts with the player's next join (login teleport, chunks, first ticks).
            String key = args[1].toLowerCase(Locale.ROOT);
            if (armedTraces.remove(key) != null) {
                sender.sendMessage(ChatColor.GRAY + "Trace on join cancelled for " + args[1]);
            } else {
                armedTraces.put(key, sender);
                sender.sendMessage(ChatColor.GRAY + args[1] + " is not online: the trace starts when " + args[1]
                        + " joins. Stop it with /ac trace " + args[1] + ".");
            }
            return true;
        }
        if (session == null) {
            sender.sendMessage(ChatColor.RED + "No anti-cheat session for " + args[1]);
            return true;
        }
        switch (args[0].toLowerCase()) {
            case "info":
                info(sender, session);
                return true;
            case "debug":
                toggleDebug(sender, session);
                return true;
            case "trace":
                toggleTrace(sender, session);
                return true;
            case "probe":
                probe(sender, target, session, args);
                return true;
            default:
                sender.sendMessage(ChatColor.GRAY + USAGE);
                return true;
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 2 && args[0].equalsIgnoreCase("preset")) {
            return java.util.Collections.singletonList(ClaudeConfig.NAME);
        }
        if (args.length == 2 && (args[0].equalsIgnoreCase("banwave") || args[0].equalsIgnoreCase("bw"))) {
            return startingWith(args[1], java.util.Arrays.asList("run", "cancel", "add", "clear", "on", "off"));
        }
        if (args.length == 3 && (args[0].equalsIgnoreCase("banwave") || args[0].equalsIgnoreCase("bw"))
                && args[1].equalsIgnoreCase("cancel")) {
            List<String> queued = new ArrayList<>();
            for (BanWave.Entry e : checks.banWave().entries()) {
                queued.add(e.name);
            }
            return startingWith(args[2], queued);
        }
        if (args.length == 3 && (args[0].equalsIgnoreCase("banwave") || args[0].equalsIgnoreCase("bw"))
                && args[1].equalsIgnoreCase("add")) {
            return null;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("margins")) {
            return startingWith(args[1], java.util.Collections.singletonList("reset"));
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("perf")) {
            return startingWith(args[1], java.util.Arrays.asList("reset", "detail"));
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("test")) {
            return startingWith(args[1], java.util.Arrays.asList("on", "off", "list", "zip", "clear"));
        }
        if (args.length == 3 && args[0].equalsIgnoreCase("probe")) {
            return startingWith(args[2], PROBES);
        }
        if (args.length == 4 && args[0].equalsIgnoreCase("probe") && args[2].equalsIgnoreCase("autofish")) {
            List<String> variants = new ArrayList<>(FishBaitService.Variant.ids());
            variants.add(0, "levels");
            return startingWith(args[3], variants);
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("discord")) {
            return startingWith(args[1], java.util.Arrays.asList("test", "on", "off"));
        }
        if (args.length != 2 || !(args[0].equalsIgnoreCase("lookup") || args[0].equalsIgnoreCase("profile"))) {
            return null; // Bukkit's default: online player names.
        }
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

    /**
     * {@code /ac net [player]}: whether BlinkG and PingSpoofC/D can read the kernel's TCP data for each player
     * (direct connection, proxy, host in front), and the network ping against the game ping.
     */
    private void net(CommandSender sender, String[] args) {
        String p = ChatColor.GRAY.toString();
        TcpQueueProbe probe = tcpProbe;
        String mode = probe == null ? "not started" : probe.serverMode();
        sender.sendMessage(ChatColor.GOLD + "Network (BlinkG, PingSpoofC/D): " + p
                + (mode != null ? mode : "each player is assessed on its own"));
        StatusPingProbe status = statusProbe;
        sender.sendMessage(ChatColor.GOLD + "Server list ping (PingSpoofE): " + p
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
            sender.sendMessage(ChatColor.WHITE + " " + session.context().name() + p + ": " + path + rtt + listPing);
        }
    }

    private static List<String> startingWith(String prefix, List<String> options) {
        List<String> out = new ArrayList<>();
        for (String o : options) {
            if (o.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))) {
                out.add(o);
            }
        }
        return out;
    }

    /**
     * {@code /ac banwave}: the queue and the next wave; {@code run} bans every queued player now, {@code cancel
     * <player>} takes one out, {@code add <player> [reason]} queues a player by hand, {@code clear} empties the queue,
     * {@code on}/{@code off} sets whether auto-bans are queued.
     */
    private void banWave(CommandSender sender, String[] args) {
        BanWave wave = checks.banWave();
        String sub = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "";
        String p = ChatColor.DARK_GRAY + "[" + ChatColor.RED + "AC" + ChatColor.DARK_GRAY + "] " + ChatColor.GRAY;
        switch (sub) {
            case "run": {
                List<BanWave.Entry> due = wave.runNow();
                if (due.isEmpty()) {
                    sender.sendMessage(p + "The ban wave queue is empty.");
                } else {
                    sender.sendMessage(p + "Running the ban wave now: " + due.size() + " player(s).");
                    checks.runBanWave(due, sender.getName());
                }
                return;
            }
            case "cancel":
            case "remove": {
                if (args.length < 3) {
                    sender.sendMessage(p + "/ac banwave cancel <player>");
                    return;
                }
                BanWave.Entry e = wave.remove(args[2]);
                if (e == null) {
                    sender.sendMessage(ChatColor.RED + args[2] + " is not in the ban wave queue.");
                } else {
                    checks.saveBanWave();
                    plugin.getLogger().info(sender.getName() + " removed " + e.name + " from the ban wave");
                    sender.sendMessage(p + ChatColor.WHITE + e.name + ChatColor.GRAY + " was removed from the ban wave"
                            + " (" + e.summary + ").");
                }
                return;
            }
            case "add": {
                if (args.length < 3) {
                    sender.sendMessage(p + "/ac banwave add <player> [reason]");
                    return;
                }
                Player target = Bukkit.getPlayerExact(args[2]);
                if (target == null) {
                    sender.sendMessage(ChatColor.RED + args[2] + " is not online (only online players can be added to the"
                            + " ban wave).");
                    return;
                }
                String reason = args.length > 3 ? String.join(" ", java.util.Arrays.copyOfRange(args, 3,
                        args.length)) : "manual";
                // By hand: ripe at the next wave regardless of min-queue (queued "long ago").
                BanWave.Entry e = new BanWave.Entry(target.getUniqueId(), target.getName(), "Manual", 0,
                        reason, reason, "manually by " + sender.getName(), 0, 0L, sender.getName());
                if (!checks.queueBan(e)) {
                    sender.sendMessage(ChatColor.RED + "The queue is full.");
                }
                return;
            }
            case "clear": {
                int n = wave.clear().size();
                checks.saveBanWave();
                plugin.getLogger().info(sender.getName() + " cleared the ban wave (" + n + ")");
                sender.sendMessage(p + "The ban wave queue was emptied (" + n + " removed).");
                return;
            }
            case "on":
            case "off":
                checks.setBanWaveEnabled(sub.equals("on"), sender.getName());
                sender.sendMessage(p + "Ban wave " + (sub.equals("on") ? ChatColor.GREEN + "on" : ChatColor.RED
                        + "off") + ChatColor.GRAY + (sub.equals("on") ? ": auto-bans are queued." : ": auto-bans"
                        + " run at once (the queue still runs at the next wave)."));
                return;
            default:
                break;
        }
        List<BanWave.Entry> queued = wave.entries();
        long now = System.currentTimeMillis();
        sender.sendMessage(p + "Ban wave " + (checks.banWaveEnabled() ? ChatColor.GREEN + "on" : ChatColor.RED
                + "off") + ChatColor.GRAY + ", auto-ban " + (checks.autoBan() ? ChatColor.GREEN + "on"
                : ChatColor.RED + "off") + ChatColor.GRAY + ". Next wave in " + ChatColor.WHITE
                + BanWave.duration(wave.nextWave() - now) + ChatColor.GRAY + ", " + queued.size() + " queued.");
        int shown = 0;
        for (BanWave.Entry e : queued) {
            if (shown++ >= 20) {
                sender.sendMessage(ChatColor.DARK_GRAY + "  ... and " + (queued.size() - 20) + " more");
                break;
            }
            sender.sendMessage(ChatColor.GRAY + "  " + ChatColor.WHITE + e.name + ChatColor.GRAY + " (" + e.summary
                    + ")" + ChatColor.DARK_GRAY + " queued " + BanWave.duration(now - e.queuedAt) + ", by " + e.by);
        }
        sender.sendMessage(ChatColor.DARK_GRAY + "/ac banwave run|cancel <player>|add <player> [reason]|clear|on|off");
    }

    /** {@code /ac discord}: status; {@code test} posts a test message; {@code on}/{@code off}. */
    private void discord(CommandSender sender, String[] args) {
        String sub = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "";
        String p = ChatColor.DARK_GRAY + "[" + ChatColor.RED + "AC" + ChatColor.DARK_GRAY + "] " + ChatColor.GRAY;
        if (sub.equals("on") || sub.equals("off")) {
            checks.setDiscordEnabled(sub.equals("on"), sender.getName());
        } else if (sub.equals("test")) {
            boolean ok = checks.discord().test("Test message from " + sender.getName() + " on "
                    + Bukkit.getServerName() + ".");
            sender.sendMessage(ok ? p + "Test message sent to Discord (arrives within a few seconds)."
                    : ChatColor.RED + "Discord is not active: set discord.enabled: true and discord.webhook-url in"
                    + " config.yml, and run /ac reload.");
            return;
        }
        DiscordWebhook.Settings s = checks.discord().settings();
        sender.sendMessage(p + "Discord " + (s.enabled ? ChatColor.GREEN + "on" : ChatColor.RED + "off")
                + ChatColor.GRAY + ", webhook " + (s.usable() ? (checks.discordActive() ? "ok" : ChatColor.RED
                + "rejected by Discord" + ChatColor.GRAY) : s.url.isEmpty() ? ChatColor.RED + "missing" + ChatColor.GRAY
                : ChatColor.RED + "invalid (must start with https://)" + ChatColor.GRAY) + ". Alerts "
                + (s.alerts ? (s.confirmedOnly ? "confirmed only" : "all") : "off") + ", bans "
                + (s.bans ? "on" : "off") + ".");
    }

    /**
     * {@code /ac profile <player>}: the long-term combat profile (all stored sessions plus the current one) and where
     * the player stands among the server's other players. Staff information, never a check.
     */
    private void profile(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.GRAY + "/ac profile <player>");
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
                to.sendMessage(ChatColor.GRAY + "No combat profile for " + ChatColor.WHITE + query + ChatColor.GRAY
                        + ".");
                return;
            }
            for (String line : profileLines(view, checks.config().get(CheckType.AUTOCLICKER_F).margin)) {
                to.sendMessage(line);
            }
        });
    }

    /** Measured on the corpus (docs/checks/profile.md). */
    static final String PROFILE_CENTRE_NOTE = "(does not separate alone: legit 11-27 %, Vape KillAura 360 6 %; a target standing still"
            + " gives up to 99 %)";
    static final String PROFILE_KNOCKBACK_NOTE = "(legit in our traces 60-73 %, standing still ~100 %; velocity cheats 1-28 %)";

    /** {@code clickMargin}: AutoClickerF's configured margin, to colour the click share. */
    static List<String> profileLines(HistoryService.ProfileView view, double clickMargin) {
        ProfileTotals t = view.totals;
        List<String> lines = new ArrayList<>();
        lines.add(ChatColor.GOLD + "Combat profile " + ChatColor.WHITE + t.name + ChatColor.GRAY + " (" + t.sessions
                + " sessions saved, " + t.hits + " hits)");
        if (t.hits == 0) {
            lines.add(ChatColor.GRAY + " No hits measured yet.");
        } else {
            StringBuilder b = new StringBuilder(ChatColor.GRAY + " Range:");
            double lower = 0.0D;
            for (int i = 0; i < CombatProfile.BUCKETS; i++) {
                String range = i < CombatProfile.REACH_EDGES.length
                        ? String.format("%.1f-%.1f", lower, CombatProfile.REACH_EDGES[i])
                        : String.format(">%.1f", lower);
                b.append(String.format(" %s %.0f%%", range, 100.0D * t.reach[i] / t.hits));
                if (i < CombatProfile.REACH_EDGES.length) {
                    lower = CombatProfile.REACH_EDGES[i];
                }
            }
            lines.add(b.toString());
            lines.add(ChatColor.GRAY + String.format(" Hits at 2.8+ blocks: %s%.1f%%%s%s", shareColor(view.far),
                    100.0D * t.farShare(), ChatColor.GRAY, rankText(view.far, "share of long hits")));
            lines.add(ChatColor.DARK_GRAY + " (legit in our traces: 6-25 %, 25 % at 200 ms ping; blatant reach/aura 40-70 %)");
        }
        if (t.combatClicks > 0) {
            lines.add(ChatColor.GRAY + String.format(" Accuracy in combat: %s%.0f%%%s (%d hits / %d clicks)%s",
                    shareColor(view.accuracy), 100.0D * t.accuracy(), ChatColor.GRAY, t.combatAttacks,
                    t.combatClicks, rankText(view.accuracy, "accuracy")));
        }
        if (t.aimed() > 0) {
            StringBuilder b = new StringBuilder(ChatColor.GRAY + " Aim at hit (degrees from centre):");
            double lower = 0.0D;
            for (int i = 0; i < CombatProfile.AIM_BUCKETS; i++) {
                String range = i < CombatProfile.AIM_EDGES.length
                        ? String.format("%.0f-%.0f", lower, CombatProfile.AIM_EDGES[i])
                        : String.format(">%.0f", lower);
                b.append(String.format(" %s %.0f%%", range, 100.0D * t.aim[i] / t.aimed()));
                if (i < CombatProfile.AIM_EDGES.length) {
                    lower = CombatProfile.AIM_EDGES[i];
                }
            }
            lines.add(b.toString());
            lines.add(ChatColor.GRAY + String.format(" Hits under 1 degree from centre: %s%.1f%%%s%s", shareColor(view.centre),
                    100.0D * t.centreShare(), ChatColor.GRAY, rankText(view.centre, "share")));
            lines.add(ChatColor.DARK_GRAY + " " + PROFILE_CENTRE_NOTE);
        }
        if (t.combatTicks > 0) {
            lines.add(ChatColor.GRAY + String.format(" Clicks in combat: %s%.1f CPS%s%s", shareColor(view.cps), t.combatCps(),
                    ChatColor.GRAY, rankText(view.cps, "CPS")));
            lines.add(ChatColor.DARK_GRAY + " (legit in our traces 9-12.5 CPS; autoclickers 14-24)");
        }
        if (t.fastClickWindows > 0) {
            double share = t.nearTightShare();
            ChatColor c = t.fastClickWindows < AutoClickerChecks.LONG_TERM_MIN_WINDOWS ? ChatColor.WHITE
                    : share > clickMargin ? ChatColor.RED : share > clickMargin / 2.0D ? ChatColor.GOLD : ChatColor.WHITE;
            lines.add(ChatColor.GRAY + String.format(" Even fast clicks: %s%.0f%%%s of %d click windows at 12.5+ CPS"
                    + " (AutoClickerF judges from %d, limit %.0f%%)", c, 100.0D * share, ChatColor.GRAY,
                    t.fastClickWindows, AutoClickerChecks.LONG_TERM_MIN_WINDOWS, 100.0D * clickMargin));
            lines.add(ChatColor.DARK_GRAY + " (hands in our traces 2-3 %; Vape Extra at ~15 CPS 16-41 %)");
        }
        if (t.knockbacks > 0) {
            int p = view.knockback.percentile();
            ChatColor c = p < 0 ? ChatColor.WHITE : p <= 1 ? ChatColor.RED : p <= 5 ? ChatColor.GOLD : ChatColor.WHITE;
            lines.add(ChatColor.GRAY + String.format(" Knockback taken: %s%.0f%%%s of what was sent (%d knockbacks)%s", c,
                    100.0D * t.knockbackShare(), ChatColor.GRAY, t.knockbacks,
                    p < 0 ? " (too few to compare with)"
                            : String.format(", less than %d%% of %d players", 100 - p, view.knockback.players)));
            lines.add(ChatColor.DARK_GRAY + " " + PROFILE_KNOCKBACK_NOTE);
        }
        if (t.hits < ProfileStore.MIN_HITS) {
            lines.add(ChatColor.DARK_GRAY + " Under " + ProfileStore.MIN_HITS + " hits: the numbers are uncertain.");
        }
        lines.add(ChatColor.DARK_GRAY + " Staff only: a hint over many sessions, never proof.");
        return lines;
    }

    private static ChatColor shareColor(ProfileStore.Rank rank) {
        int p = rank.percentile();
        return p >= 99 ? ChatColor.RED : p >= 95 ? ChatColor.GOLD : ChatColor.WHITE;
    }

    private static String rankText(ProfileStore.Rank rank, String what) {
        int p = rank.percentile();
        if (p < 0) {
            return " (too few other players to compare with)";
        }
        return String.format(", higher %s than %d%% of %d players", what, p, rank.players);
    }

    /** {@code /ac lookup <player> [entries]}: the stored history, also for offline players. */
    private void lookup(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage(ChatColor.GRAY + "/ac lookup <player> [number of latest, 1-" + PlayerHistory.RECENT + "]");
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
                to.sendMessage(ChatColor.GRAY + "No detections saved for " + ChatColor.WHITE + query
                        + ChatColor.GRAY + ".");
                return;
            }
            Player onlineNow = Bukkit.getPlayer(h.player);
            List<String> lines = HistoryText.lookup(h, shown, onlineNow != null);
            if (onlineNow != null) {
                Session live = sessions.get(onlineNow.getUniqueId());
                lines.add(1, ratingLine(h.player));
                if (live != null) {
                    lines.add(2, linkLine(live.context().latency()));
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

    private void listChecks(CommandSender sender) {
        CheckConfig cfg = checks.config();
        for (CheckType type : CheckType.values()) {
            CheckSettings s = cfg.get(type);
            sender.sendMessage((s.enabled ? ChatColor.GREEN + "ON  " : ChatColor.RED + "OFF ") + ChatColor.WHITE
                    + type.id() + ChatColor.GRAY + " - " + type.description() + ChatColor.DARK_GRAY + " (" + s + ")");
        }
    }

    private void toggleCheck(CommandSender sender, String[] args) {
        CheckType type = args.length < 2 ? null : CheckType.byId(args[1]);
        if (type == null) {
            sender.sendMessage(ChatColor.RED + "Unknown check. Checks: " + checkIds());
            return;
        }
        boolean on = checks.toggle(type);
        sender.sendMessage(ChatColor.GRAY + type.id() + " is now " + (on ? ChatColor.GREEN + "ON" : ChatColor.RED + "OFF"));
    }

    private static String checkIds() {
        StringBuilder b = new StringBuilder();
        for (CheckType type : CheckType.values()) {
            b.append(b.length() == 0 ? "" : ", ").append(type.id());
        }
        return b.toString();
    }

    private void info(CommandSender sender, Session session) {
        // Read-only snapshot from the main thread; values are primitives written by the network thread.
        PlayerContext ctx = session.context();
        LatencyTracker lat = ctx.latency();
        sender.sendMessage(ChatColor.AQUA + ctx.name() + ChatColor.GRAY + " (client "
                + (session.nativeClient() ? "1.8.x" : (session.versionName() == null ? "protocol " + session.protocol()
                : session.versionName()) + ", via-translated, only Reach/Hitbox") + ")");
        ClientChecks client = session.check(ClientChecks.class);
        if (client != null) {
            // The client's own word (brand, Forge mods, channels): evidence, not proof.
            StringBuilder c = new StringBuilder(" client: " + client.summary() + ";");
            for (CheckType type : CheckType.values()) {
                if (ClientChecks.judges(type)) {
                    c.append(String.format(" %s %d", type.id(), client.failures(type)));
                }
            }
            sender.sendMessage(ChatColor.GRAY + c.toString());
        }
        sender.sendMessage(ChatColor.GRAY + " transaction RTT: " + ms(lat.lastRttNanos()) + " ms, median "
                + ms(lat.medianRttNanos()) + " ms, pending " + lat.pendingCount()
                + ", anomalies " + lat.anomalyCount());
        sender.sendMessage(ChatColor.GRAY + " keep-alive RTT: " + ms(lat.lastKeepAliveRttNanos()) + " ms");
        sender.sendMessage(ratingLine(ctx.uuid()));
        sender.sendMessage(linkLine(lat));
        sender.sendMessage(ChatColor.GRAY + " client tick " + ctx.self().tick() + ", tracked players "
                + ctx.entities().size() + ", pending teleports " + ctx.pendingTeleports()
                + ", unanswered teleports " + ctx.unansweredTeleports()
                + ", attacks without swing " + ctx.attacksWithoutSwing()
                + ", game mode " + ctx.gameMode().latest()
                + ", impossible hits cancelled " + session.cancelledAttacks());
        HitHold hold = session.hitHold();
        sender.sendMessage(ChatColor.GRAY + " hit validation " + (checks.validateHits() ? "on" : "off")
                + ": hits passed " + hold.passed + ", refused reach " + hold.refusedReach + ", hitbox "
                + hold.refusedHitbox + ", backtrack " + hold.refusedBacktrack + ", wall " + hold.refusedWall + ", aimed through a wall " + hold.refusedAim
                + ", no tick end " + hold.refusedOverflow);
        StringBuilder vl = new StringBuilder();
        for (CheckType type : CheckType.values()) {
            int n = session.confirmed(type);
            if (n > 0) {
                vl.append(vl.length() == 0 ? "" : ", ").append(type.id()).append(' ').append(n).append('/')
                        .append(checks.banRules().banVl(type));
            }
        }
        sender.sendMessage(ChatColor.GRAY + " punishment: VL this session (confirmed/ban-vl) "
                + (vl.length() == 0 ? "none" : vl) + "; hits cancelled after a confirmed combat check "
                + session.mitigatedAttacks() + ", by the CPS cap " + session.cpsCappedAttacks() + ", setbacks "
                + session.setbacks());
        BanRules rules = checks.banRules();
        BanTracker tracker = checks.banTracker(ctx.uuid());
        StringBuilder ban = new StringBuilder(" auto-ban " + (checks.autoBan() ? "on" : "off") + ", "
                + rules.mode.name().toLowerCase(Locale.ROOT));
        if (rules.mode == BanRules.Mode.ADVANCED) {
            ban.append(String.format(Locale.ROOT, ": score %.1f/%.0f", tracker == null ? 0.0D
                    : tracker.score(System.nanoTime(), rules), rules.banScore));
        } else if (tracker != null) {
            ban.append(rules.countFlags ? ": flags" : ": confirmed");
            for (CheckType type : CheckType.values()) {
                int n = tracker.count(type);
                if (n > 0) {
                    ban.append(' ').append(type.id()).append(' ').append(n).append('/').append(rules.banVl(type));
                }
            }
        }
        long[] steps = checks.escalation();
        ban.append(steps.length == 0 ? "; ban " + checks.banMinutes() + " min" : "; escalation "
                + java.util.Arrays.toString(steps) + " min");
        sender.sendMessage(ChatColor.GRAY + ban.toString());
        CombatChecks combat = session.check(CombatChecks.class);
        if (combat == null) {
            sender.sendMessage(ChatColor.GRAY + " combat checks: not running");
            return;
        }
        StringBuilder line = new StringBuilder(" " + combat.evaluatedAttacks() + " attacks checked:");
        for (CheckType type : CheckType.values()) {
            if (type.family().equals("Timer") || KillAuraChecks.judges(type) || LagChecks.judges(type)
                    || AuraBaitChecks.judges(type)
                    || AutoClickerChecks.judges(type) || InventoryChecks.judges(type)
                    || KeepSprintChecks.judges(type) || NoSlowChecks.judges(type) || KnockbackDelayChecks.judges(type)
                    || KnockbackDisplaceChecks.judges(type) || FastBreakChecks.judges(type)
                    || CriticalsChecks.judges(type) || SpeedChecks.judges(type)
                    || FlyChecks.judges(type) || FlyChecks.judgesStep(type) || PingSpoofChecks.judges(type)
                    || LagScoreChecks.judges(type) || CombatScoreChecks.judges(type) || BadPacketsChecks.judges(type) || FastPlaceChecks.judges(type)
                    || ScaffoldChecks.judges(type) || PhaseChecks.judges(type) || AutoFishChecks.judges(type)
                    || WTapChecks.judges(type) || BlockHitChecks.judges(type) || HitSelectChecks.judges(type) || PredictionChecks.judges(type)
                    || InteractChecks.judges(type) || ClientChecks.judges(type) || NukerChecks.judges(type) || PacketOrderChecks.judges(type) || AutoBlockChecks.judges(type)
                    || ChestStealerChecks.judges(type) || AutoPotChecks.judges(type) || RefillChecks.judges(type)
                    || FastEatChecks.judges(type) || FastBowChecks.judges(type)
                    || RegenChecks.judges(type) || TowerChecks.judges(type) || TickBaseChecks.judges(type)
                    || HorseJumpChecks.judges(type)
                    || AutoRespawnChecks.judges(type)
                    || CrasherChecks.judges(type)) {
                continue;
            }
            line.append(String.format(" %s %d failed / %d flags (buffer %.2f);", type.id(),
                    combat.failedAttacks(type), combat.violations(type), combat.buffer(type)));
        }
        sender.sendMessage(ChatColor.GRAY + line.toString());
        TimerChecks timer = session.check(TimerChecks.class);
        if (timer != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(
                    " %d ticks checked: TimerA %d failed / %d flags (buffer %.2f); TimerB %d failed / %d flags"
                            + " (buffer %.2f); TimerC %d failed / %d flags (buffer %.2f, lead %.0fms, max %.0fms)",
                    timer.evaluatedTicks(),
                    timer.failedTicks(CheckType.TIMER_A), timer.violations(CheckType.TIMER_A),
                    timer.buffer(CheckType.TIMER_A), timer.failedTicks(CheckType.TIMER_B),
                    timer.violations(CheckType.TIMER_B), timer.buffer(CheckType.TIMER_B),
                    timer.failedTicks(CheckType.TIMER_C), timer.violations(CheckType.TIMER_C),
                    timer.buffer(CheckType.TIMER_C), timer.skewLeadNanos() / 1e6,
                    Math.max(0L, timer.maxSkewLeadNanos()) / 1e6));
            sender.sendMessage(ChatColor.GRAY + " timer mitigation " + (checks.timerDrop() ? "on" : "off")
                    + ": " + session.droppedTicks() + " movement packets dropped (ticks beyond real time)");
        }
        KillAuraChecks aura = session.check(KillAuraChecks.class);
        if (aura != null) {
            StringBuilder b = new StringBuilder(" KillAura:");
            for (CheckType type : CheckType.values()) {
                if (KillAuraChecks.judges(type)) {
                    b.append(String.format(" %s %d judged, %d failed / %d flags (buffer %.2f);", type.id(),
                            aura.judged(type), aura.failures(type), aura.violations(type), aura.buffer(type)));
                }
            }
            double step = aura.mouseStep();
            b.append(step > 0 ? String.format(" mouse step %.5f deg", step) : " mouse step not learned yet");
            AuraBaitChecks bait = session.check(AuraBaitChecks.class);
            if (bait != null) {
                b.append(String.format("; KillAuraK %d baits shown, %d hits, %d failed (%d behind, %d snap) / %d flags"
                        + " (buffer %.2f)", bait.baits(), bait.hits(), bait.failures(), bait.behindFailures(),
                        bait.snapFailures(), bait.violations(), bait.buffer()));
            }
            com.rajozost.anticheat.core.check.killaura.GuardCloneChecks clone = session.check(GuardCloneChecks.class);
            if (clone != null) {
                b.append(String.format("; KillAuraL %d clones, %d hits, %d judged (%d open), %d failed (%d with WallB,"
                        + " %d Wall gaps) / %d flags (buffer %.2f), %d clones untouched while WallB failed%s",
                        clone.clones(), clone.hits(), clone.judged(), clone.openHits(), clone.failures(),
                        clone.wallConfirmed(), clone.wallGaps(), clone.violations(), clone.buffer(),
                        clone.wallWithoutHit(), clone.active() ? ", clone shown now" : ""));
            }
            sender.sendMessage(ChatColor.GRAY + b.toString());
        }
        LagChecks lag = session.check(LagChecks.class);
        if (lag != null) {
            StringBuilder b = new StringBuilder(" Lag:");
            for (CheckType type : CheckType.values()) {
                if (LagChecks.judges(type)) {
                    b.append(String.format(" %s %d combat holds, %d failed / %d flags (buffer %.2f);", type.id(),
                            lag.combatHolds(type), lag.failures(type), lag.violations(type), lag.buffer(type)));
                }
            }
            sender.sendMessage(ChatColor.GRAY + b.toString());
        }
        AutoClickerChecks clicker = session.check(AutoClickerChecks.class);
        if (clicker != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(
                    " %d clicks: max %d in 1 s, max %.1f/s over 5 s; AutoClickerA %d failed / %d flags (buffer %.2f);"
                            + " AutoClickerB lowest ratio %.2f, %d failed / %d flags (buffer %.2f);"
                            + " AutoClickerC max %d in 0.5 s, %d failed / %d flags;"
                            + " AutoClickerD most 1-tick gaps %d of 100, %d failed / %d flags (buffer %.2f);"
                            + " AutoClickerE most tight in a row %d, %d failed / %d flags (buffer %.2f);"
                            + " AutoClickerF %d of %d fast windows near-tight (+%d of %d earlier), %d failed / %d flags"
                            + " (buffer %.2f)",
                    clicker.clicks(), clicker.maxSecondClicks(), clicker.maxWindowCps(),
                    clicker.failures(CheckType.AUTOCLICKER_A), clicker.violations(CheckType.AUTOCLICKER_A),
                    clicker.buffer(CheckType.AUTOCLICKER_A), clicker.minRhythmRatio(),
                    clicker.failures(CheckType.AUTOCLICKER_B), clicker.violations(CheckType.AUTOCLICKER_B),
                    clicker.buffer(CheckType.AUTOCLICKER_B), clicker.maxBurstClicks(),
                    clicker.failures(CheckType.AUTOCLICKER_C), clicker.violations(CheckType.AUTOCLICKER_C),
                    clicker.maxOneTickIntervals(), clicker.failures(CheckType.AUTOCLICKER_D),
                    clicker.violations(CheckType.AUTOCLICKER_D), clicker.buffer(CheckType.AUTOCLICKER_D),
                    clicker.maxTightRun(), clicker.failures(CheckType.AUTOCLICKER_E),
                    clicker.violations(CheckType.AUTOCLICKER_E), clicker.buffer(CheckType.AUTOCLICKER_E),
                    clicker.nearTightWindows(), clicker.fastWindows(), session.priorNearTightClickWindows(),
                    session.priorFastClickWindows(), clicker.failures(CheckType.AUTOCLICKER_F),
                    clicker.violations(CheckType.AUTOCLICKER_F), clicker.buffer(CheckType.AUTOCLICKER_F)));
        }
        InventoryChecks inventory = session.check(InventoryChecks.class);
        if (inventory != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" InventoryWalkA %d windows, most walking ticks %d, %d "
                            + "failed / %d flags (buffer %.2f)", inventory.windowsJudged(), inventory.maxWalkingTicks(),
                    inventory.failures(), inventory.violations(), inventory.buffer()));
            sender.sendMessage(ChatColor.GRAY + String.format(" InventoryWalkB %d ticks with a window open, %d "
                            + "failed / %d flags (buffer %.2f)", inventory.turnTicksJudged(), inventory.failuresB(),
                    inventory.violationsB(), inventory.bufferB()));
        }
        CriticalsChecks criticals = session.check(CriticalsChecks.class);
        if (criticals != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" CriticalsA %d failed / %d flags (buffer %.2f), %d out of "
                            + "combat; CriticalsB %d failed / %d flags (buffer %.2f), %d out of combat; CriticalsC %d combat "
                            + "jumps, air %.2f / ground %.2f, %d failed / %d flags (buffer %.2f); CriticalsD %d failed / "
                            + "%d flags (buffer %.2f)",
                    criticals.failures(CheckType.CRITICALS_A), criticals.violations(CheckType.CRITICALS_A),
                    criticals.buffer(CheckType.CRITICALS_A), criticals.unattached(CheckType.CRITICALS_A),
                    criticals.failures(CheckType.CRITICALS_B), criticals.violations(CheckType.CRITICALS_B),
                    criticals.buffer(CheckType.CRITICALS_B), criticals.unattached(CheckType.CRITICALS_B),
                    criticals.airPhases(), criticals.airMedian(), criticals.groundMedian(),
                    criticals.failures(CheckType.CRITICALS_C), criticals.violations(CheckType.CRITICALS_C),
                    criticals.buffer(CheckType.CRITICALS_C), criticals.failures(CheckType.CRITICALS_D),
                    criticals.violations(CheckType.CRITICALS_D), criticals.buffer(CheckType.CRITICALS_D)));
        }
        KeepSprintChecks keepSprint = session.check(KeepSprintChecks.class);
        if (keepSprint != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" KeepSprintA %d sprint hits, %d judged (%d passed), "
                            + "%d failed / %d flags (buffer %.2f), most kept x%.2f; after a flag echo %d slowed, %d kept",
                    keepSprint.sprintHits(), keepSprint.judged(), keepSprint.passes(), keepSprint.failures(),
                    keepSprint.violations(), keepSprint.buffer(), keepSprint.maxKept(), keepSprint.echoPasses(),
                    keepSprint.echoFailures()));
            sender.sendMessage(ChatColor.GRAY + String.format(" KeepSprintA not judged: %d next to blocks or with flight "
                    + "allowed, %d on ice/slime or an unsettled floor", keepSprint.blockedHits(), keepSprint.floorHits()));
            sender.sendMessage(ChatColor.GRAY + String.format(" KeepSprintB %d judged (%d passed), %d failed / %d flags "
                            + "(buffer %.2f), least kept x%.2f", keepSprint.judged(CheckType.KEEPSPRINT_B),
                    keepSprint.passes(CheckType.KEEPSPRINT_B), keepSprint.failures(CheckType.KEEPSPRINT_B),
                    keepSprint.violations(CheckType.KEEPSPRINT_B), keepSprint.buffer(CheckType.KEEPSPRINT_B),
                    keepSprint.minKept()));
        }
        NoSlowChecks noSlow = session.check(NoSlowChecks.class);
        if (noSlow != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" NoSlowA %d item uses (%d ticks in use), %d judged (%d "
                            + "passed), %d failed / %d flags (buffer %.2f), most +%.3f; %d unknown, %d raced, %d slot "
                            + "switches; while using: %d attacks, %d new uses, %d sprint starts",
                    noSlow.uses(), noSlow.usingTicks(), noSlow.judged(), noSlow.passes(), noSlow.failures(),
                    noSlow.violations(), noSlow.buffer(), noSlow.maxExcess(), noSlow.unknownUses(), noSlow.racedUses(),
                    noSlow.switchedTicks(),
                    noSlow.attacksWhileUsing(), noSlow.reusesWhileUsing(), noSlow.sprintsWhileUsing()));
        }
        SpeedChecks speed = session.check(SpeedChecks.class);
        if (speed != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" SpeedA %d ticks judged (%d passed), %d failed / %d "
                            + "flags (buffer %.2f), most +%.4f; SpeedB %d directions judged, %d failed / %d flags "
                            + "(buffer %.2f), most +%.4f", speed.judged(), speed.passes(CheckType.SPEED_A),
                    speed.failures(CheckType.SPEED_A), speed.violations(CheckType.SPEED_A),
                    speed.buffer(CheckType.SPEED_A), speed.maxExcess(CheckType.SPEED_A), speed.directed(),
                    speed.failures(CheckType.SPEED_B), speed.violations(CheckType.SPEED_B),
                    speed.buffer(CheckType.SPEED_B), speed.maxExcess(CheckType.SPEED_B)));
            sender.sendMessage(ChatColor.GRAY + String.format(" SpeedC %d ticks without sprint judged, %d failed / %d "
                    + "flags (buffer %.2f)", speed.walked(), speed.failures(CheckType.SPEED_C),
                    speed.violations(CheckType.SPEED_C), speed.buffer(CheckType.SPEED_C)));
        }
        VelocityChecks velocity = session.check(VelocityChecks.class);
        if (velocity != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" VelocityE %d exact jump resets, %d jumps 1-3 ticks early;"
                            + " %d failed / %d flags (buffer %.2f)", velocity.jumpResets(), velocity.earlyJumps(),
                    velocity.failures(CheckType.VELOCITY_E), velocity.violations(CheckType.VELOCITY_E),
                    velocity.buffer(CheckType.VELOCITY_E)));
            sender.sendMessage(ChatColor.GRAY + String.format(" VelocityF %d knockbacks judged exactly, %d cut beyond the"
                            + " keys; %d failed / %d flags (buffer %.2f)", velocity.cutJudged(), velocity.cuts(),
                    velocity.failures(CheckType.VELOCITY_F), velocity.violations(CheckType.VELOCITY_F),
                    velocity.buffer(CheckType.VELOCITY_F)));
        }
        VelocityHitChecks velocityHit = session.check(VelocityHitChecks.class);
        if (velocityHit != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" VelocityG %d knockbacks in fights, %d with a hit in the"
                            + " knockback tick (%d hits in the %d ticks around them); lowest chance 10^%.1f; %d failed /"
                            + " %d flags (buffer %.2f)", velocityHit.samples(), velocityHit.knockbackHits(),
                    velocityHit.baseHits(), velocityHit.samples() * VelocityHitChecks.BASE_TICKS,
                    velocityHit.lowestLog(), velocityHit.failures(), velocityHit.violations(), velocityHit.buffer()));
        }
        KnockbackDelayChecks knockbackDelay = session.check(KnockbackDelayChecks.class);
        if (knockbackDelay != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" KnockbackDelayA %d knockbacks judged, %d held (longest "
                            + "%.0f ms), connection otherwise %.1f%%; %d failed / %d flags (buffer %.2f)",
                    knockbackDelay.judged(), knockbackDelay.delayed(), knockbackDelay.maxOnsetMs(),
                    100.0D * knockbackDelay.baselineShare(), knockbackDelay.failures(), knockbackDelay.violations(),
                    knockbackDelay.buffer()));
            sender.sendMessage(ChatColor.GRAY + String.format(" KnockbackDelayB %d held 15+ ms; %d failed / %d flags "
                            + "(buffer %.2f)", knockbackDelay.slowed(),
                    knockbackDelay.failures(CheckType.KNOCKBACK_DELAY_B),
                    knockbackDelay.violations(CheckType.KNOCKBACK_DELAY_B),
                    knockbackDelay.buffer(CheckType.KNOCKBACK_DELAY_B)));
        }
        KnockbackDisplaceChecks knockbackDisplace = session.check(KnockbackDisplaceChecks.class);
        if (knockbackDisplace != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" KnockbackDisplaceA %d hits judged, largest returned "
                            + "flick %.1f deg (%.1f deg with the flicked ray missing); %d failed / %d flags (buffer %.2f)",
                    knockbackDisplace.judged(), knockbackDisplace.maxFlick(), knockbackDisplace.maxMissedFlick(),
                    knockbackDisplace.failures(), knockbackDisplace.violations(), knockbackDisplace.buffer()));
            sender.sendMessage(ChatColor.GRAY + String.format(" KnockbackDisplaceB (turned yaw held before the hit) %d "
                            + "failed / %d flags (buffer %.2f)",
                    knockbackDisplace.failures(CheckType.KNOCKBACK_DISPLACE_B),
                    knockbackDisplace.violations(CheckType.KNOCKBACK_DISPLACE_B),
                    knockbackDisplace.buffer(CheckType.KNOCKBACK_DISPLACE_B)));
            sender.sendMessage(ChatColor.GRAY + String.format(" KnockbackDisplaceC (flick not whole mouse steps of "
                            + "%.5f deg) %d added angles, %d failed / %d flags (buffer %.2f)",
                    knockbackDisplace.mouseStep(), knockbackDisplace.addedAngles(),
                    knockbackDisplace.failures(CheckType.KNOCKBACK_DISPLACE_C),
                    knockbackDisplace.violations(CheckType.KNOCKBACK_DISPLACE_C),
                    knockbackDisplace.buffer(CheckType.KNOCKBACK_DISPLACE_C)));
        }
        FastBreakChecks fastBreak = session.check(FastBreakChecks.class);
        if (fastBreak != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" FastBreakA %d breaks timed, fastest failed x%.2f; "
                            + "%d failed / %d flags (buffer %.2f)", fastBreak.judged(), fastBreak.maxSpeed(),
                    fastBreak.failures(), fastBreak.violations(), fastBreak.buffer()));
        }
        FastPlaceChecks fastPlace = session.check(FastPlaceChecks.class);
        if (fastPlace != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" FastPlaceA %d clicks, longest runs 1/2/3 ticks "
                            + "%d/%d/%d; %d failed / %d flags (buffer %.2f). FastPlaceC %d failed / %d flags "
                            + "(buffer %.2f). FastPlaceB %d clicks in a tick with another, %d failed / %d flags "
                            + "(buffer %.2f)", fastPlace.judged(), fastPlace.longestRun(1), fastPlace.longestRun(2),
                    fastPlace.longestRun(3), fastPlace.failures(CheckType.FASTPLACE_A),
                    fastPlace.violations(CheckType.FASTPLACE_A), fastPlace.buffer(CheckType.FASTPLACE_A),
                    fastPlace.failures(CheckType.FASTPLACE_C), fastPlace.violations(CheckType.FASTPLACE_C),
                    fastPlace.buffer(CheckType.FASTPLACE_C), fastPlace.sameTickClicks(),
                    fastPlace.failures(CheckType.FASTPLACE_B), fastPlace.violations(CheckType.FASTPLACE_B),
                    fastPlace.buffer(CheckType.FASTPLACE_B)));
        }
        ScaffoldChecks scaffold = session.check(ScaffoldChecks.class);
        if (scaffold != null) {
            StringBuilder clicks = new StringBuilder(" " + scaffold.judged() + " block clicks checked ("
                    + scaffold.snapsJudged() + " with calm looks around, " + scaffold.anchorsJudged()
                    + " with moved aim):");
            for (CheckType type : CheckType.values()) {
                if (ScaffoldChecks.judges(type)) {
                    clicks.append(String.format(" %s %d failed / %d flags (buffer %.2f);", type.id(),
                            scaffold.failures(type), scaffold.violations(type), scaffold.buffer(type)));
                }
            }
            sender.sendMessage(ChatColor.GRAY + clicks.toString());
        }
        InteractChecks interact = session.check(InteractChecks.class);
        if (interact != null) {
            StringBuilder uses = new StringBuilder(String.format(" Interact: %d against blocks, %d with a player near, "
                    + "%d digs:", interact.wallJudged(), interact.playerJudged(), interact.digsJudged()));
            for (CheckType type : CheckType.values()) {
                if (InteractChecks.judges(type)) {
                    uses.append(String.format(" %s %d failed / %d flags (buffer %.2f);", type.id(),
                            interact.failures(type), interact.violations(type), interact.buffer(type)));
                }
            }
            sender.sendMessage(ChatColor.GRAY + uses.toString());
        }
        FlyChecks fly = session.check(FlyChecks.class);
        if (fly != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" FlyA %d air ticks passed, largest miss in clear space "
                            + "%.4f; %d failed / %d flags (buffer %.2f). FlyB %d failed / %d flags (buffer %.2f)",
                    fly.passes(), fly.maxMiss(), fly.failures(CheckType.FLY_A), fly.violations(CheckType.FLY_A),
                    fly.buffer(CheckType.FLY_A), fly.failures(CheckType.FLY_B), fly.violations(CheckType.FLY_B),
                    fly.buffer(CheckType.FLY_B)));
            sender.sendMessage(ChatColor.GRAY + String.format(" StepA/B %d ground moves, range %+.4f..%+.4f; StepA %d "
                            + "failed / %d flags (buffer %.2f). StepB %d failed / %d flags (buffer %.2f)",
                    fly.stepJudged(), fly.minStep(), fly.maxStep(), fly.stepFailures(CheckType.STEP_A),
                    fly.stepViolations(CheckType.STEP_A), fly.stepBuffer(CheckType.STEP_A),
                    fly.stepFailures(CheckType.STEP_B), fly.stepViolations(CheckType.STEP_B),
                    fly.stepBuffer(CheckType.STEP_B)));
        }
        PhaseChecks phase = session.check(PhaseChecks.class);
        if (phase != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" Phase %d moves checked, deepest into a block %.4f; "
                            + "PhaseA %d failed / %d flags (buffer %.2f). PhaseB %d failed / %d flags (buffer %.2f)",
                    phase.judged(), phase.maxDepth(), phase.failures(CheckType.PHASE_A),
                    phase.violations(CheckType.PHASE_A), phase.buffer(CheckType.PHASE_A),
                    phase.failures(CheckType.PHASE_B), phase.violations(CheckType.PHASE_B),
                    phase.buffer(CheckType.PHASE_B)));
        }
        PredictionChecks prediction = session.check(PredictionChecks.class);
        if (prediction != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" Prediction %d ticks judged (%d strict), largest legit "
                            + "offset %.6f, %.1f simulations per tick%s; PredictionA %d failed / %d flags (buffer %.2f, "
                            + "largest offset %.4f), %d setback targets", prediction.judged(), prediction.strict(), prediction.maxPassed(),
                    prediction.simulationsPerTick(),
                    prediction.trig() == 0 ? "" : prediction.trig() == 1 ? ", Fast Math" : ", new Fast Math",
                    prediction.failures(), prediction.violations(), prediction.buffer(), prediction.maxOffset(),
                    prediction.setbackTargets()));
            sender.sendMessage(ChatColor.GRAY + String.format(" Jump %d jumps proven, %d instant, longest streak %d; "
                            + "JumpA %d failed / %d flags (buffer %.2f)", prediction.groundJumps(),
                    prediction.instantJumps(), prediction.longestJumpStreak(), prediction.jumpFailures(),
                    prediction.jumpViolations(), prediction.jumpBuffer()));
            sender.sendMessage(ChatColor.GRAY + String.format(" SprintA %d failed / %d flags (buffer %.2f)",
                    prediction.sprintFailures(), prediction.sprintViolations(), prediction.sprintBuffer()));
            sender.sendMessage(ChatColor.GRAY + String.format(" SprintB %d failed / %d flags (buffer %.2f)",
                    prediction.sprintBFailures(), prediction.sprintBViolations(), prediction.sprintBBuffer()));
            sender.sendMessage(ChatColor.GRAY + String.format(" NoSlowB %d ticks in use judged, %d failed / %d flags "
                            + "(buffer %.2f), most %.4f", prediction.noSlowJudged(), prediction.noSlowFailures(),
                    prediction.noSlowViolations(), prediction.noSlowBuffer(), prediction.noSlowMax()));
            sender.sendMessage(ChatColor.GRAY + String.format(" KillAuraH %d of %d key changes fit Movement fix (most"
                            + " %d of 16 in a row); %d failed / %d flags (buffer %.2f)", prediction.moveFix().fits(),
                    prediction.moveFix().changes(), prediction.moveFix().maxWindow(), prediction.moveFixFailures(),
                    prediction.moveFixViolations(), prediction.moveFixBuffer()));
            sender.sendMessage(ChatColor.GRAY + String.format(" GroundSpoof %d ticks judged; GroundSpoofA %d failed / "
                            + "%d flags (buffer %.2f); GroundSpoofB %d failed / %d flags (buffer %.2f)",
                    prediction.groundJudged(), prediction.groundFailures(CheckType.GROUNDSPOOF_A),
                    prediction.groundViolations(CheckType.GROUNDSPOOF_A), prediction.groundBuffer(CheckType.GROUNDSPOOF_A),
                    prediction.groundFailures(CheckType.GROUNDSPOOF_B),
                    prediction.groundViolations(CheckType.GROUNDSPOOF_B), prediction.groundBuffer(CheckType.GROUNDSPOOF_B)));
            sender.sendMessage(ChatColor.GRAY + String.format(" CriticalsE %d hops, %d with a height no input makes, "
                            + "%d critical hits; %d failed / %d flags (buffer %.2f)", prediction.criticalsHop().hops(),
                    prediction.criticalsHop().missedHops(), prediction.criticalsHop().criticals(),
                    prediction.criticalsHop().failures(), prediction.criticalsHop().violations(),
                    prediction.criticalsHop().buffer()));
            sender.sendMessage(ChatColor.GRAY + String.format(" VelocityD %d knockbacks judged by the engine, %d failed / %d"
                            + " flags (buffer %.2f)", prediction.knockbackJudged(), prediction.knockbackFailures(),
                    prediction.knockbackViolations(), prediction.knockbackBuffer()));
        }
        LagScoreChecks lagScore = session.check(LagScoreChecks.class);
        if (lagScore != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" LagScoreA %d failed / %d flags, highest score of 2+ lag"
                    + " checks %.2f (fails over 1)", lagScore.failures(), lagScore.violations(), lagScore.maxScore()));
        }
        CombatScoreChecks combatScore = session.check(CombatScoreChecks.class);
        if (combatScore != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" CombatScoreA %d failed / %d flags, highest score of 2+"
                    + " combat groups %.2f (fails over %.2f)", combatScore.check().failures(),
                    combatScore.check().violations(), combatScore.maxScore(), combatScore.limit()));
        }
        PingSpoofChecks pingSpoof = session.check(PingSpoofChecks.class);
        if (pingSpoof != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" PingSpoofA %d keep-alives in order, %d failed / %d flags"
                            + " (buffer %.2f). PingSpoofB %d failed / %d flags (buffer %.2f)", pingSpoof.judged(),
                    pingSpoof.failures(CheckType.PINGSPOOF_A), pingSpoof.violations(CheckType.PINGSPOOF_A),
                    pingSpoof.buffer(CheckType.PINGSPOOF_A), pingSpoof.failures(CheckType.PINGSPOOF_B),
                    pingSpoof.violations(CheckType.PINGSPOOF_B), pingSpoof.buffer(CheckType.PINGSPOOF_B)));
            if (pingSpoof.kernelSamples() > 0) {
                sender.sendMessage(ChatColor.GRAY + String.format(" PingSpoofC %d samples, network ping %.0f ms, game"
                                + " ping over it %.0f ms now / %.0f ms max, %d failed / %d flags (buffer %.2f)",
                        pingSpoof.kernelSamples(), pingSpoof.lastKernelRttNanos() / 1e6,
                        pingSpoof.lastExcessNanos() / 1e6, pingSpoof.maxExcessNanos() / 1e6,
                        pingSpoof.failures(CheckType.PINGSPOOF_C), pingSpoof.violations(CheckType.PINGSPOOF_C),
                        pingSpoof.buffer(CheckType.PINGSPOOF_C)));
            } else {
                sender.sendMessage(ChatColor.GRAY + " PingSpoofC no kernel samples (needs Linux, or AntiCheat189-Proxy behind a proxy)");
            }
            sender.sendMessage(ChatColor.GRAY + String.format(" PingSpoofD %d transactions with a kernel proof, longest"
                            + " hold %.0f ms, %d failed / %d flags (buffer %.2f)", pingSpoof.holdJudged(),
                    pingSpoof.holdJudged() > 0 ? pingSpoof.maxHoldNanos() / 1e6 : 0.0D,
                    pingSpoof.failures(CheckType.PINGSPOOF_D), pingSpoof.violations(CheckType.PINGSPOOF_D),
                    pingSpoof.buffer(CheckType.PINGSPOOF_D)));
            if (session.context().statusRttNanos() > 0) {
                sender.sendMessage(ChatColor.GRAY + String.format(" PingSpoofE server-list ping %.0f ms, fastest game"
                                + " answer over it %s after %d s, %d failed / %d flags (buffer %.2f)",
                        session.context().statusRttNanos() / 1e6, pingSpoof.statusJudgedSeconds() > 0
                                ? String.format(Locale.ROOT, "%.0f ms", pingSpoof.statusExcessNanos() / 1e6) : "-",
                        pingSpoof.statusJudgedSeconds(), pingSpoof.failures(CheckType.PINGSPOOF_E),
                        pingSpoof.violations(CheckType.PINGSPOOF_E), pingSpoof.buffer(CheckType.PINGSPOOF_E)));
            } else {
                sender.sendMessage(ChatColor.GRAY + " PingSpoofE no server-list ping before the join (direct connect,"
                        + " or behind BungeeCord)");
            }
            if (session.context().joinRttNanos() > 0) {
                sender.sendMessage(ChatColor.GRAY + String.format(" PingSpoofF ping at login %.0f ms, fastest game"
                                + " answer over it %s after %d s, %d failed / %d flags (buffer %.2f)",
                        session.context().joinRttNanos() / 1e6, pingSpoof.joinJudgedSeconds() > 0
                                ? String.format(Locale.ROOT, "%.0f ms", pingSpoof.joinExcessNanos() / 1e6) : "-",
                        pingSpoof.joinJudgedSeconds(), pingSpoof.failures(CheckType.PINGSPOOF_F),
                        pingSpoof.violations(CheckType.PINGSPOOF_F), pingSpoof.buffer(CheckType.PINGSPOOF_F)));
            } else {
                sender.sendMessage(ChatColor.GRAY + " PingSpoofF no ping at login (behind BungeeCord, not a 1.8.9"
                        + " client, or its address is not its own)");
            }
            sender.sendMessage(ChatColor.GRAY + String.format(" PingSpoofG fastest transaction minus fastest keep-alive"
                            + " (30 s) %s, max %s, %d judged, %d failed / %d flags (buffer %.2f)",
                    pingSpoof.gapJudged() > 0 ? String.format(Locale.ROOT, "%.1f ms", pingSpoof.lastGapNanos() / 1e6) : "-",
                    pingSpoof.gapJudged() > 0 ? String.format(Locale.ROOT, "%.1f ms", pingSpoof.maxGapNanos() / 1e6) : "-",
                    pingSpoof.gapJudged(), pingSpoof.failures(CheckType.PINGSPOOF_G),
                    pingSpoof.violations(CheckType.PINGSPOOF_G), pingSpoof.buffer(CheckType.PINGSPOOF_G)));
        }
        BadPacketsChecks badPackets = session.check(BadPacketsChecks.class);
        if (badPackets != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsA %d transaction answers in order, %d failed /"
                            + " %d flags (buffer %.2f). BadPacketsB %d failed / %d flags (buffer %.2f)",
                    badPackets.judged(), badPackets.failures(CheckType.BADPACKETS_A),
                    badPackets.violations(CheckType.BADPACKETS_A), badPackets.buffer(CheckType.BADPACKETS_A),
                    badPackets.failures(CheckType.BADPACKETS_B), badPackets.violations(CheckType.BADPACKETS_B),
                    badPackets.buffer(CheckType.BADPACKETS_B)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPackets %d ticks and %d slot changes judged:"
                            + " C %d failed / %d flags, D %d / %d, E %d / %d, F %d / %d",
                    badPackets.judgedTicks(), badPackets.judgedSlots(),
                    badPackets.failures(CheckType.BADPACKETS_C), badPackets.violations(CheckType.BADPACKETS_C),
                    badPackets.failures(CheckType.BADPACKETS_D), badPackets.violations(CheckType.BADPACKETS_D),
                    badPackets.failures(CheckType.BADPACKETS_E), badPackets.violations(CheckType.BADPACKETS_E),
                    badPackets.failures(CheckType.BADPACKETS_F), badPackets.violations(CheckType.BADPACKETS_F)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsG %d blocking ticks judged, %d failed / %d"
                            + " flags. BadPacketsH %d world actions with a window open, %d failed / %d flags",
                    badPackets.judgedBlockTicks(), badPackets.failures(CheckType.BADPACKETS_G),
                    badPackets.violations(CheckType.BADPACKETS_G), badPackets.judgedWindowActions(),
                    badPackets.failures(CheckType.BADPACKETS_H), badPackets.violations(CheckType.BADPACKETS_H)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsI %d item releases judged, %d failed / %d flags",
                    badPackets.judgedReleases(), badPackets.failures(CheckType.BADPACKETS_I),
                    badPackets.violations(CheckType.BADPACKETS_I)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsJ %d teleport answers judged, %d failed / %d flags",
                    badPackets.judgedTeleports(), badPackets.failures(CheckType.BADPACKETS_J),
                    badPackets.violations(CheckType.BADPACKETS_J)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsK %d actions after the movement packet, %d failed"
                            + " / %d flags", badPackets.postTicks(), badPackets.failures(CheckType.BADPACKETS_K),
                    badPackets.violations(CheckType.BADPACKETS_K)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsL %d positions judged, %d failed / %d flags",
                    badPackets.judgedPositions(), badPackets.failures(CheckType.BADPACKETS_L),
                    badPackets.violations(CheckType.BADPACKETS_L)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsM %d teleports ignored, %d failed / %d flags",
                    session.context().unansweredTeleports(), badPackets.failures(CheckType.BADPACKETS_M),
                    badPackets.violations(CheckType.BADPACKETS_M)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsN actions while dead: %d failed / %d flags",
                    badPackets.failures(CheckType.BADPACKETS_N), badPackets.violations(CheckType.BADPACKETS_N)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsO abilities without flight: %d failed / %d flags",
                    badPackets.failures(CheckType.BADPACKETS_O), badPackets.violations(CheckType.BADPACKETS_O)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsP %d steering packets, %d failed / %d flags",
                    badPackets.judgedSteers(), badPackets.failures(CheckType.BADPACKETS_P),
                    badPackets.violations(CheckType.BADPACKETS_P)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsQ %d canaries, %d other answers, %d failed / %d flags",
                    session.context().canariesSent(), session.context().foreignAnswers(),
                    badPackets.failures(CheckType.BADPACKETS_Q), badPackets.violations(CheckType.BADPACKETS_Q)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsR %d riding packets, %d failed / %d flags",
                    badPackets.judgedRidingPackets(), badPackets.failures(CheckType.BADPACKETS_R),
                    badPackets.violations(CheckType.BADPACKETS_R)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsS %d window clicks, %d failed / %d flags",
                    badPackets.judgedClicks(), badPackets.failures(CheckType.BADPACKETS_S),
                    badPackets.violations(CheckType.BADPACKETS_S)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsT %d C07/C08/C0B, %d failed / %d flags",
                    badPackets.judgedFields(), badPackets.failures(CheckType.BADPACKETS_T),
                    badPackets.violations(CheckType.BADPACKETS_T)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsU hits on removed players: %d failed / %d flags",
                    badPackets.failures(CheckType.BADPACKETS_U), badPackets.violations(CheckType.BADPACKETS_U)));
            sender.sendMessage(ChatColor.GRAY + String.format(" BadPacketsV %d yaw turns, %d failed / %d flags",
                    badPackets.judgedTurns(), badPackets.failures(CheckType.BADPACKETS_V),
                    badPackets.violations(CheckType.BADPACKETS_V)));
        }
        WTapChecks wtap = session.check(WTapChecks.class);
        if (wtap != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" WTapA %d sprint resets after hits, %d fast of the last 10,"
                    + " %d failed / %d flags (buffer %.2f)", wtap.judged(), wtap.fastInWindow(), wtap.failures(),
                    wtap.violations(), wtap.buffer()));
            sender.sendMessage(ChatColor.GRAY + String.format(" WTapB %d sprint actions judged, %d repeated / %d flags"
                    + " (NoStop)", wtap.judgedActions(), wtap.noStopFailures(), wtap.noStopViolations()));
        }
        BlockHitChecks blockHit = session.check(BlockHitChecks.class);
        if (blockHit != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" BlockHitA %d held blocks through hits, %d failed / %d flags"
                    + " (buffer %.2f)", blockHit.episodes(), blockHit.failures(), blockHit.violations(),
                    blockHit.buffer()));
        }
        HitSelectChecks hitSelect = session.check(HitSelectChecks.class);
        if (hitSelect != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" HitSelectA %d landed hits judged, best %d on time of 20 without"
                    + " an early click, %d failed / %d flags (buffer %.2f)", hitSelect.samples(), hitSelect.bestOnTime(),
                    hitSelect.failures(), hitSelect.violations(), hitSelect.buffer()));
            sender.sendMessage(ChatColor.GRAY + String.format(" HitSelectB %d waits for the first hit, %d failed / %d flags",
                    hitSelect.engagements(), hitSelect.failures(CheckType.HITSELECT_B),
                    hitSelect.violations(CheckType.HITSELECT_B)));
        }
        AutoFishChecks autoFish = session.check(AutoFishChecks.class);
        if (autoFish != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" AutoFishA %d reel-ins after a bite, %d failed / %d flags"
                    + " (buffer %.2f)", autoFish.judged(), autoFish.failures(), autoFish.violations(), autoFish.buffer()));
            sender.sendMessage(ChatColor.GRAY + String.format(" AutoFishB %d baits sent, %d judged, %d taken / %d flags"
                    + " (buffer %.2f)", autoFish.baits(), autoFish.baitsJudged(), autoFish.baitFailures(),
                    autoFish.baitViolations(), autoFish.baitBuffer()));
        }
        NukerChecks nuker = session.check(NukerChecks.class);
        if (nuker != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" NukerA %d ticks with digs, %d failed / %d flags"
                    + " (buffer %.2f)", nuker.judgedTicks(), nuker.failures(), nuker.violations(), nuker.buffer()));
        }
        PacketOrderChecks order = session.check(PacketOrderChecks.class);
        if (order != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" PacketOrderA %d ticks with clicks, %d failed / %d flags;"
                    + " PacketOrderB %d ticks with digs, %d failed / %d flags", order.judgedTargetTicks(),
                    order.failures(CheckType.PACKETORDER_A), order.violations(CheckType.PACKETORDER_A),
                    order.judgedDigTicks(), order.failures(CheckType.PACKETORDER_B),
                    order.violations(CheckType.PACKETORDER_B)));
        }
        AutoBlockChecks autoBlock = session.check(AutoBlockChecks.class);
        if (autoBlock != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" AutoBlockA %d block clicks, %d failed / %d flags;"
                    + " AutoBlockB %d release ticks, %d failed / %d flags", autoBlock.judgedClicks(),
                    autoBlock.failures(CheckType.AUTOBLOCK_A), autoBlock.violations(CheckType.AUTOBLOCK_A),
                    autoBlock.judgedTicks(), autoBlock.failures(CheckType.AUTOBLOCK_B),
                    autoBlock.violations(CheckType.AUTOBLOCK_B)));
        }
        ChestStealerChecks stealer = session.check(ChestStealerChecks.class);
        if (stealer != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" ChestStealerA %d windows, %d failed / %d flags;"
                    + " ChestStealerB %d click ticks, %d failed / %d flags", stealer.windowsJudged(),
                    stealer.failures(CheckType.CHESTSTEALER_A), stealer.violations(CheckType.CHESTSTEALER_A),
                    stealer.burstTicksJudged(), stealer.failures(CheckType.CHESTSTEALER_B),
                    stealer.violations(CheckType.CHESTSTEALER_B)));
        }
        CrasherChecks crasher = session.check(CrasherChecks.class);
        if (crasher != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" Crasher %d packets, %d window clicks, %d payloads judged:"
                    + " A %d failed / %d flags, B %d / %d, C %d / %d, D %d / %d", crasher.packets(),
                    crasher.clicksJudged(), crasher.payloadsJudged(),
                    crasher.failures(CheckType.CRASHER_A), crasher.violations(CheckType.CRASHER_A),
                    crasher.failures(CheckType.CRASHER_B), crasher.violations(CheckType.CRASHER_B),
                    crasher.failures(CheckType.CRASHER_C), crasher.violations(CheckType.CRASHER_C),
                    crasher.failures(CheckType.CRASHER_D), crasher.violations(CheckType.CRASHER_D)));
        }
        AutoPotChecks autoPot = session.check(AutoPotChecks.class);
        if (autoPot != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" AutoPotA %d ticks, %d failed / %d flags;"
                    + " AutoPotB %d uses, %d failed / %d flags (buffer %.2f)", autoPot.ticksJudged(),
                    autoPot.failures(CheckType.AUTOPOT_A), autoPot.violations(CheckType.AUTOPOT_A),
                    autoPot.usesJudged(), autoPot.failures(CheckType.AUTOPOT_B),
                    autoPot.violations(CheckType.AUTOPOT_B), autoPot.buffer(CheckType.AUTOPOT_B)));
        }
        RefillChecks refill = session.check(RefillChecks.class);
        if (refill != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" RefillA %d inventory clicks, %d failed / %d flags;"
                    + " RefillB %d opens, %d failed / %d flags (buffer %.2f)", refill.clicksJudged(),
                    refill.failures(CheckType.REFILL_A), refill.violations(CheckType.REFILL_A),
                    refill.opensJudged(), refill.failures(CheckType.REFILL_B),
                    refill.violations(CheckType.REFILL_B), refill.buffer(CheckType.REFILL_B)));
        }
        FastEatChecks fastEat = session.check(FastEatChecks.class);
        FastBowChecks fastBow = session.check(FastBowChecks.class);
        RegenChecks regen = session.check(RegenChecks.class);
        if (fastEat != null && fastBow != null && regen != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" FastEatA %d eats, %d failed / %d flags; FastBowA %d"
                    + " shots, %d failed / %d flags; RegenA %d heals, %d failed / %d flags", fastEat.judged(),
                    fastEat.failures(), fastEat.violations(), fastBow.judged(), fastBow.failures(),
                    fastBow.violations(), regen.judged(), regen.failures(), regen.violations()));
            sender.sendMessage(ChatColor.GRAY + String.format(" FastBowB %d releases, %d failed / %d flags (buffer %.2f)",
                    fastBow.releasesJudged(), fastBow.failures(CheckType.FASTBOW_B),
                    fastBow.violations(CheckType.FASTBOW_B), fastBow.buffer(CheckType.FASTBOW_B)));
        }
        TowerChecks tower = session.check(TowerChecks.class);
        if (tower != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" TowerA %d tower placements, %d failed / %d flags"
                    + " (buffer %.2f)", tower.placementsJudged(), tower.failures(), tower.violations(), tower.buffer()));
        }
        HorseJumpChecks horseJump = session.check(HorseJumpChecks.class);
        if (horseJump != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" HorseJumpA %d horse jumps judged, %d failed / %d flags"
                    + " (buffer %.2f)", horseJump.judged(), horseJump.failures(), horseJump.violations(), horseJump.buffer()));
        }
        AutoRespawnChecks autoRespawn = session.check(AutoRespawnChecks.class);
        if (autoRespawn != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" AutoRespawnA %d respawns judged (fewest %d ticks dead),"
                    + " %d failed / %d flags", autoRespawn.judged(), autoRespawn.fewestTicks(), autoRespawn.failures(),
                    autoRespawn.violations()));
        }
        TickBaseChecks tickBase = session.check(TickBaseChecks.class);
        if (tickBase != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" TickBaseA %d proven tick pauses, %d failed / %d flags"
                    + " (buffer %.2f)", tickBase.episodes(), tickBase.failures(), tickBase.violations(), tickBase.buffer()));
        }
        WallChecks walls = session.check(WallChecks.class);
        if (walls != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" WallA %d judged, %d failed / %d flags (buffer %.2f)",
                    walls.judged(), walls.failures(), walls.violations(), walls.buffer()));
            sender.sendMessage(ChatColor.GRAY + String.format(" WallC %d judged, %d failed / %d flags (buffer %.2f)",
                    walls.beamJudged(), walls.beamFailures(), walls.beamViolations(), walls.beamBuffer()));
        }
        EntityWallChecks entityWalls = session.check(EntityWallChecks.class);
        if (entityWalls != null) {
            sender.sendMessage(ChatColor.GRAY + String.format(" WallB %d judged (%d with the eye in a player), "
                            + "%d failed / %d flags (buffer %.2f)", entityWalls.judged(), entityWalls.eyeInside(),
                    entityWalls.failures(), entityWalls.violations(), entityWalls.buffer()));
        }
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
            sender.sendMessage(ChatColor.GRAY + "Debug off for " + session.context().name());
            return;
        }
        debugWatchers.put(watched, watcher);
        PlayerContext context = session.context();
        if (debugAttached.put(watched, context) != context) {
            context.addAttackListener(new DebugListener(watched));
        }
        sender.sendMessage(ChatColor.GRAY + "Debug on for " + session.context().name());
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
                    ? String.format("%s hit #%d: %s", player.name(), a.targetId, a.status)
                    : String.format("%s hit #%d ray %.3f (vanilla %.3f) point %.3f expand %.3f reach-expand %.3f cand %d%s%s",
                    player.name(), a.targetId, a.minRayDistance, a.vanillaRayDistance, a.minPointDistance,
                    a.requiredExpansion, a.reachExpansion, a.targetCandidates, a.lowResolution ? " lowres" : "",
                    a.attackerPositionApproximate ? " approx" : "");
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player p = Bukkit.getPlayer(watcher);
                if (p != null) {
                    p.sendMessage(ChatColor.DARK_GRAY + "[ac] " + ChatColor.GRAY + line);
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
                        : ChatColor.GRAY + "Kept for good: " + ChatColor.WHITE + "replays/" + ReplayService.SAVED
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
        sender.sendMessage(ChatColor.DARK_GRAY + " /ac replays keep <nr> moves one to replays/" + ReplayService.SAVED
                + " (never deleted automatically). The files are ordinary traces.");
    }

    private static void listReplays(CommandSender sender, java.util.List<File> files, String title) {
        sender.sendMessage(ChatColor.GRAY + title);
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
            sender.sendMessage(ChatColor.WHITE + " #" + ReplayService.number(name) + " " + who + ChatColor.GRAY + " "
                    + what + ", " + time.format(new Date(f.lastModified())) + ", " + (f.length() + 1023) / 1024
                    + " KB" + (kept ? ChatColor.GREEN + " (kept)" : ""));
        }
        if (files.size() > LOOKUP_DEFAULT) {
            sender.sendMessage(ChatColor.DARK_GRAY + " ... and " + (files.size() - LOOKUP_DEFAULT) + " older");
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
                sender.sendMessage(ChatColor.GRAY + "Test mode " + (on ? ChatColor.GREEN + "on" : ChatColor.RED
                        + "off") + ChatColor.GRAY + (on ? ": every flag from every player (also unconfirmed) saves "
                        + checks.replaySettings().beforeSeconds + " s before and " + checks.replaySettings().afterSeconds
                        + " s after in " + folder + "." : "."));
                return;
            case "list":
            case "liste":
                listReplays(sender, replays.listTests(args.length >= 3 ? args[2] : null),
                        "Test replays in " + folder + " (newest first):");
                return;
            case "zip":
                sender.sendMessage(ChatColor.GRAY + "Packing test replays ...");
                replays.zipTests(zip -> sender.sendMessage(zip == null
                        ? ChatColor.RED + "No test replays to pack (or the zip failed, see the console)."
                        : ChatColor.GRAY + "Ready: " + ChatColor.WHITE + "plugins/" + plugin.getName() + "/replays/"
                        + zip.getName() + ChatColor.GRAY + " (" + (zip.length() + 1023) / 1024 + " KB). Send it to"
                        + " Claude."));
                return;
            case "ryd":
            case "clear":
                replays.clearTests(n -> sender.sendMessage(ChatColor.GRAY + "Deleted " + n + " test replays."));
                return;
            default:
                ReplaySettings s = checks.replaySettings();
                int count = replays.listTests(null).size();
                sender.sendMessage(ChatColor.GRAY + "Test mode " + (s.testMode ? ChatColor.GREEN + "on"
                        : ChatColor.RED + "off") + ChatColor.GRAY + ", " + count + " test replays in " + folder
                        + " (cooldown " + s.testCooldownSeconds + " s per player, at most " + s.testMaxFiles + ").");
                sender.sendMessage(ChatColor.DARK_GRAY + " /ac test on|off, /ac test list [player], /ac test zip,"
                        + " /ac test clear");
        }
    }

    private void toggleTrace(CommandSender sender, Session session) {
        UUID id = session.context().uuid();
        Object channel = session.user().getChannel();
        TraceWriter running = traces.remove(id);
        TraceStats stats = traceStats.remove(id);
        if (running != null) {
            // Swap back and close on the network thread so no event is written after close.
            ChannelHelper.runInEventLoop(channel, () -> {
                session.setTraceSink(null);
                try {
                    running.close();
                } catch (IOException e) {
                    plugin.getLogger().warning("Closing trace failed: " + e);
                }
            });
            sender.sendMessage(ChatColor.GRAY + "Trace stopped for " + session.context().name()
                    + (stats == null ? "" : ": " + stats.summary()));
            return;
        }
        startTrace(sender, session);
    }

    /** Any thread: opens the trace file and attaches it on the session's network thread. */
    private void startTrace(CommandSender sender, Session session) {
        UUID id = session.context().uuid();
        Object channel = session.user().getChannel();
        if (!traceDir.isDirectory() && !traceDir.mkdirs()) {
            sender.sendMessage(ChatColor.RED + "Cannot create " + traceDir);
            return;
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
        // A running number first, so the files sort in the order they were recorded.
        String number = String.format("%03d", nextTraceNumber());
        File file = new File(traceDir, number + "_" + session.context().name() + "-" + stamp + ".actrace");
        try {
            TraceWriter writer = new TraceWriter(new BufferedOutputStream(new FileOutputStream(file), 1 << 16),
                    session.context().name(), id, "recorded by " + sender.getName());
            traces.put(id, writer);
            TraceStats counts = new TraceStats();
            traceStats.put(id, counts);
            // Speed and jump boost bound the Velocity checks; read here on the main thread, written as synthetic
            // effect records below. {potion id, amplifier}.
            Player tracedPlayer = Bukkit.getPlayer(id);
            java.util.List<int[]> effects = new java.util.ArrayList<>();
            if (tracedPlayer != null) {
                for (org.bukkit.potion.PotionEffect e : tracedPlayer.getActivePotionEffects()) {
                    effects.add(new int[]{e.getType().getId(), e.getAmplifier()});
                }
            }
            ChannelHelper.runInEventLoop(channel, () -> {
                // A trace started mid-session has missed the spawns of players already visible; write their
                // current server positions as synthetic spawns so the replay knows every target.
                long now = System.nanoTime();
                PlayerContext ctx = session.context();
                if (ctx.self().hasPosition() && ctx.self().hasLook()) {
                    writer.traceSelfState(now, ctx.self().x(), ctx.self().y(), ctx.self().z(), ctx.self().yaw(),
                            ctx.self().pitch(), ctx.self().onGround());
                }
                if (session.heldSlot() >= 0) {
                    // The held slot tells NoSlowA which inventory updates replace the stack in hand.
                    writer.serverHeldItemChange(now, session.heldSlot());
                }
                if (ctx.selfEntityId() != -1) {
                    writer.serverJoinGame(now, ctx.selfEntityId());
                    for (int[] e : effects) {
                        writer.serverEntityEffect(now, ctx.selfEntityId(), e[0], e[1]);
                    }
                    if (ctx.riding().riding(ctx.selfEntityId())) {
                        writer.serverAttachEntity(now, ctx.selfEntityId(), 0);
                    }
                }
                ctx.entities().forEach(p -> {
                    writer.serverSpawnPlayer(now, p.entityId(), p.serverFixedX(), p.serverFixedY(),
                            p.serverFixedZ());
                    if (ctx.riding().riding(p.entityId())) {
                        // The vehicle id itself is not needed to replay; any id other than -1 means riding.
                        writer.serverAttachEntity(now, p.entityId(), 0);
                    }
                });
                if (ctx.cameraEntityId() != -1 && ctx.cameraEntityId() != ctx.selfEntityId()) {
                    writer.serverCamera(now, ctx.cameraEntityId());
                }
                writer.serverGameMode(now, ctx.gameMode().applied());
                if (ctx.gameMode().latest() != ctx.gameMode().applied()) {
                    writer.serverGameMode(now, ctx.gameMode().latest());
                }
                session.setTraceSink(new ConnectionEventsTee(writer, counts));
            });
            if (Bukkit.isPrimaryThread()) {
                startBlockTask();
            } else {
                Bukkit.getScheduler().runTask(plugin, this::startBlockTask);
            }
            sender.sendMessage(ChatColor.GRAY + "Tracing " + session.context().name() + " to " + file.getName());
        } catch (IOException e) {
            sender.sendMessage(ChatColor.RED + "Cannot start trace: " + e.getMessage());
        }
    }

    private void startBlockTask() {
        if (blockTask == null) {
            blockTask = Bukkit.getScheduler().runTaskTimer(plugin, this::sampleBlocks, 1L, 1L);
        }
    }

    /**
     * Main thread, every tick while a trace runs: writes the blocks around each traced player that are new or changed
     * ({@link TraceBlocks}) on the player's network thread, where the trace is written, if the trace is still the same.
     */
    private void sampleBlocks() {
        if (traces.isEmpty()) {
            traceBlocks.clear();
            if (blockTask != null) {
                blockTask.cancel();
                blockTask = null;
            }
            return;
        }
        traceBlocks.keySet().retainAll(traces.keySet());
        for (Map.Entry<UUID, TraceWriter> e : traces.entrySet()) {
            UUID id = e.getKey();
            Player player = Bukkit.getPlayer(id);
            Session session = sessions.get(id);
            if (player == null || session == null) {
                continue;
            }
            TraceBlocks blocks = traceBlocks.get(id);
            if (blocks == null) {
                blocks = new TraceBlocks();
                traceBlocks.put(id, blocks);
            }
            org.bukkit.Location at = player.getLocation();
            int n = blocks.scan(player.getWorld(), at.getX(), at.getY(), at.getZ());
            if (n == 0) {
                continue;
            }
            int[] cells = java.util.Arrays.copyOf(blocks.result(), n * 4);
            TraceWriter writer = e.getValue();
            ChannelHelper.runInEventLoop(session.user().getChannel(), () -> {
                if (traces.get(id) != writer) {
                    return;
                }
                long now = System.nanoTime();
                for (int i = 0; i < cells.length; i += 4) {
                    writer.traceBlock(now, cells[i], cells[i + 1], cells[i + 2], cells[i + 3]);
                }
            });
        }
    }

    void closeAll() {
        for (TraceWriter writer : traces.values()) {
            try {
                writer.close();
            } catch (IOException ignored) {
                // Shutting down; nothing else to do.
            }
        }
        traces.clear();
        traceStats.clear();
        traceBlocks.clear();
        if (blockTask != null) {
            blockTask.cancel();
            blockTask = null;
        }
    }

    /** The live cheat rating: percent, verdict and the families behind it. Any thread. */
    String ratingLine(UUID player) {
        CheatRating r = checks.cheatRating(player);
        long now = System.nanoTime();
        long halfLife = checks.ratingHalfLifeNanos();
        int p = r == null ? 0 : r.percent(now, halfLife);
        String reasons = r == null ? "" : r.breakdown(now, halfLife);
        return ChatColor.GRAY + " Cheat rating now: " + CheckService.ratingColor(p) + p + "% " + ChatColor.GRAY + "("
                + CheatRating.verdict(p) + ")" + (reasons.isEmpty() ? "" : ": " + ChatColor.WHITE + reasons)
                + (r == null || r.peak() <= p ? "" : ChatColor.DARK_GRAY + ", peak " + r.peak() + "%");
    }

    /** The connection as the rating sees it: lagging now or unstable, round trip, jitter and recent spikes. */
    static String linkLine(LatencyTracker lat) {
        long now = System.nanoTime();
        LinkQuality.State state = LinkQuality.state(lat, now);
        ChatColor c = state == LinkQuality.State.STABLE ? ChatColor.GREEN : state == LinkQuality.State.LAGGING
                ? ChatColor.RED : ChatColor.YELLOW;
        return ChatColor.GRAY + " Connection: " + c + state.label + ChatColor.GRAY + ", ping " + ms(
                lat.smoothedRttNanos()) + " ms ±" + ms(lat.jitterNanos()) + " ms, lag spikes last 1-2 min "
                + String.format(Locale.ROOT, "%.1f", lat.recentSpikes(now))
                + ChatColor.DARK_GRAY + " (flags from lag-sensitive checks weigh less on an unstable connection)";
    }

    private static String ms(long nanos) {
        return nanos < 0 ? "-" : String.format("%.1f", nanos / 1_000_000.0);
    }

    private int nextTraceNumber() {
        int max = 0;
        String[] names = traceDir.list();
        if (names != null) {
            for (String name : names) {
                int underscore = name.indexOf('_');
                if (underscore <= 0) {
                    continue;
                }
                try {
                    max = Math.max(max, Integer.parseInt(name.substring(0, underscore)));
                } catch (NumberFormatException ignored) {
                    // Not a numbered trace.
                }
            }
        }
        // The counter file keeps numbering going when the folder is emptied between tests.
        File counter = new File(traceDir, ".trace-counter");
        try {
            if (counter.isFile()) {
                String saved = new String(java.nio.file.Files.readAllBytes(counter.toPath()),
                        java.nio.charset.StandardCharsets.UTF_8).trim();
                max = Math.max(max, Integer.parseInt(saved));
            }
        } catch (IOException | NumberFormatException ignored) {
            // Fall back to the folder scan.
        }
        int next = max + 1;
        try {
            java.nio.file.Files.write(counter.toPath(),
                    String.valueOf(next).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // Numbering still works from the folder scan.
        }
        return next;
    }
}
