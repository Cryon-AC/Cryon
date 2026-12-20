package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.spigot.menu.CheckMenu;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;

/**
 * Plugin entry point: the server-authoritative model (latency, own state, other players as each client sees them,
 * attack geometry), the combat checks built on it, and diagnostics. Checks raise alerts; confirmed ones cancel hits, set back or auto-ban (see CheckService#punish).
 */
public final class AntiCheatPlugin extends JavaPlugin {

    private final CheckService checks = new CheckService(this);
    private final SessionRegistry sessions = new SessionRegistry(checks);
    private PacketListenerCommon inbound;
    private PacketListenerCommon outbound;
    private PacketListenerCommon hitHold;
    private MainTick mainTick;
    private WallService walls;
    private Diagnostics diagnostics;
    private CheckMenu menu;
    private ReplayService replays;
    private TcpQueueProbe tcpProbe;
    private StatusPingProbe statusProbe;
    private PacketListenerCommon statusListener;
    private VelocityProbe velocityProbe;
    private MarginService margins;
    private TelemetryService telemetry;
    private UploadService upload;
    private GuardCloneService guardClones;

    @Override
    public void onEnable() {
        getLogger().info("Build: " + getDescription().getVersion());
        checks.load();
        checks.history().start();
        checks.startServices();
        // The plugin's work every tick, in one task and a fixed order (transactions, drains, replay blocks).
        mainTick = new MainTick(this, drainThreads());
        // Before the packet listeners, so every new session gets its replay buffer.
        replays = new ReplayService(this, sessions, checks, new File(getDataFolder(), "replays"));
        replays.start(mainTick);
        checks.alts().start(sessions);
        // Each client's own version, also behind a proxy with ViaVersion on it; before the first session.
        VersionGate versionGate = new VersionGate(this, sessions);
        ClientVersions versions = new ClientVersions(this, checks, versionGate);
        sessions.onCreate(versions::onCreate);
        InboundBridge inboundBridge = new InboundBridge(sessions, checks);
        inboundBridge.setVersions(versions);
        inbound = PacketEvents.getAPI().getEventManager()
                .registerListener(inboundBridge, PacketListenerPriority.LOWEST);
        // Last, so every other plugin has seen an attack before it is held for its verdict.
        hitHold = PacketEvents.getAPI().getEventManager()
                .registerListener(new HitHoldBridge(sessions, checks), PacketListenerPriority.MONITOR);
        outbound = PacketEvents.getAPI().getEventManager()
                .registerListener(new OutboundBridge(sessions, new EspShield(sessions, checks, getLogger())),
                        PacketListenerPriority.MONITOR);

        // One transaction per tick at the start of the tick (the scheduler runs before world and tracker updates).
        mainTick.add(Perf.Part.PINGS, new Pinger(sessions, checks));
        // WallA, PredictionA and the motion checks read blocks: drained once per tick while the main thread waits.
        walls = new WallService(this, sessions, checks.obstacles(), checks::validateHits, mainTick.pool(),
                mainTick.failures());
        walls.start(mainTick);
        getLogger().info("Main-thread drains: " + (walls.drainThreads() == 0 ? "main thread only"
                : "main thread + " + walls.drainThreads() + " worker threads"));
        velocityProbe = new VelocityProbe(this, sessions, checks);
        velocityProbe.start();
        tcpProbe = new TcpQueueProbe(this, sessions, checks);
        tcpProbe.start();
        inboundBridge.setProxyProbe(tcpProbe.proxy());
        if (tcpProbe.proxy() != null) {
            tcpProbe.proxy().setVersions(versions);
            versions.setProbe(tcpProbe.proxy());
        }
        versions.logSetup();
        statusProbe = new StatusPingProbe(this, sessions, checks);
        statusProbe.start();
        if (statusProbe.active()) {
            statusListener = PacketEvents.getAPI().getEventManager()
                    .registerListener(statusProbe, PacketListenerPriority.MONITOR);
            inboundBridge.setStatusProbe(statusProbe);
        }

        getServer().getPluginManager().registerEvents(new SwordBlockFix(checks), this);
        getServer().getPluginManager().registerEvents(new FishHooks(sessions), this);
        AuraBaitService auraBaits = new AuraBaitService(this, sessions, checks);
        FishBaitService fishBaits = new FishBaitService(this, sessions, checks);
        getServer().getPluginManager().registerEvents(auraBaits, this);
        getServer().getPluginManager().registerEvents(fishBaits, this);
        guardClones = new GuardCloneService(this, sessions, checks);
        getServer().getPluginManager().registerEvents(guardClones, this);
        guardClones.start();
        getServer().getPluginManager().registerEvents(versionGate, this);

        File traceDir = new File(getDataFolder(), "traces");
        menu = new CheckMenu(this, checks);
        menu.start();
        getDataFolder().mkdirs();
        margins = new MarginService(this, sessions, checks, new File(getDataFolder(), "margins.properties"));
        margins.start();
        diagnostics = new Diagnostics(this, sessions, checks, menu, traceDir, replays, margins);
        diagnostics.setTcpProbe(tcpProbe);
        diagnostics.setDecoys(auraBaits, fishBaits, velocityProbe);
        diagnostics.setGuardClones(guardClones);
        diagnostics.setStatusProbe(statusProbe);
        // Telemetry (A3) counts every session from the first join; the uploader (A2) sends finished files to GitHub.
        if (getConfig().getBoolean("telemetry.enabled", true)) {
            telemetry = new TelemetryService(this, sessions, new File(getDataFolder(), "telemetry"));
            telemetry.configure(getConfig().getInt("telemetry.keep-days", 90));
            telemetry.start();
            checks.setTelemetry(telemetry);
            margins.setTelemetry(telemetry);
        }
        upload = new UploadService(this, getDataFolder(), diagnostics.traceCommand(), replays, telemetry);
        upload.start();
        diagnostics.setTelemetry(telemetry, upload);
        PluginCommand command = getCommand("ac");
        if (command != null) {
            command.setExecutor(diagnostics);
            command.setTabCompleter(diagnostics);
        }
        mainTick.start();
        getLogger().info("Checks active: ReachA, ReachB, HitboxA, HitboxB, KillAuraA, KillAuraB, KillAuraD, KillAuraE, KillAuraF, KillAuraG, KillAuraI, KillAuraJ, KillAuraM, KillAuraN, KillAuraK (" + (checks.config().get(CheckType.KILLAURA_K).enabled ? "on" : "off") + "), KillAuraL (" + (checks.config().get(CheckType.KILLAURA_L).enabled ? "on" : "off") + "), AimA, AimB, AimC, AimD, AimE, AimF, AimG, AimH, AimI, AimJ, AimK, AimL, AimM, WallA, WallB, WallC, TimerA, "
                + "TimerB, TimerC, BacktrackA, BacktrackB, BacktrackC, BacktrackD, BacktrackE, FakeLagA, FakeLagB, FakeLagC, BlinkA, BlinkB, BlinkC, BlinkD, BlinkE, BlinkF, BlinkG, LagScoreA, CombatScoreA, ShiftA, PingSpoofC, PingSpoofE, PingSpoofF, VelocityA, VelocityB, VelocityC, VelocityE, VelocityF, VelocityG, VelocityH, AutoClickerA, AutoClickerB, AutoClickerC, AutoClickerD, AutoClickerE, AutoClickerF, AutoClickerG, AutoClickerH, AutoClickerI, AutoClickerJ, InventoryWalkA, InventoryWalkB, KeepSprintA, KeepSprintB, NoSlowA, KnockbackDelayA, KnockbackDelayB, KnockbackDisplaceA, KnockbackDisplaceB, KnockbackDisplaceC, FastBreakA, CriticalsA, CriticalsB, CriticalsC, CriticalsD, CriticalsE, SpeedA, SpeedB, SpeedC, FlyA, FlyB, BadPacketsC, BadPacketsD, BadPacketsE, BadPacketsF, BadPacketsG, BadPacketsH, BadPacketsI, BadPacketsJ, BadPacketsK, BadPacketsL, BadPacketsM, BadPacketsN, BadPacketsO, BadPacketsP, BadPacketsQ, BadPacketsR, BadPacketsS, BadPacketsT, BadPacketsU, HorseJumpA, AutoRespawnA, CrasherA, CrasherB, CrasherC, CrasherD, WTapA, WTapB, BlockHitA, HitSelectA, HitSelectB, AutoFishA, AutoFishB (" + (checks.config().get(CheckType.AUTOFISH_B).enabled ? "on" : "off") + "), ClientA, ClientB, ClientC, ClientD, ClientE, ClientF, NukerA, ChestStealerA, ChestStealerB, AutoPotA, AutoPotB, RefillA, RefillB, FastEatA, FastBowA, FastBowB, RegenA, TowerA, PacketOrderA, PacketOrderB, AutoBlockA, AutoBlockB, AutoToolA, FastLadderA. "
                + "Auto-ban: " + checks.autoBan() + ", cancel hits: " + checks.cancelHits() + ", setback: "
                + checks.setback() + ", timer drop: " + checks.timerDrop() + ", velocity probe: " + checks.velocityProbe() + ", auto-replay: " + checks.replayEnabled()
                + ". Anti-ESP: " + checks.shield() + ". Sword block fix: " + checks.swordBlockFix() + ".");
    }

    /** {@code drain-threads} in config.yml: {@code auto}, or a number of workers (0: main thread only), at most 16. */
    private int drainThreads() {
        String v = getConfig().getString("drain-threads", "auto").trim();
        if ("auto".equalsIgnoreCase(v)) {
            return com.rajozost.anticheat.core.perf.ParallelDrain.autoThreads(Runtime.getRuntime().availableProcessors());
        }
        try {
            return Math.max(0, Math.min(16, Integer.parseInt(v)));
        } catch (NumberFormatException e) {
            getLogger().warning("drain-threads: '" + v + "' is not auto or a number; using auto");
            return com.rajozost.anticheat.core.perf.ParallelDrain.autoThreads(Runtime.getRuntime().availableProcessors());
        }
    }

    @Override
    public void onDisable() {
        if (guardClones != null) {
            guardClones.stop();
        }
        if (mainTick != null) {
            mainTick.stop();
        }
        if (walls != null) {
            walls.stop();
        }
        if (tcpProbe != null) {
            tcpProbe.stop();
        }
        if (statusListener != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(statusListener);
        }
        if (statusProbe != null) {
            statusProbe.stop();
        }
        if (velocityProbe != null) {
            velocityProbe.stop();
        }
        if (inbound != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(inbound);
        }
        if (outbound != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(outbound);
        }
        if (hitHold != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(hitHold);
        }
        if (menu != null) {
            menu.stop();
        }
        if (margins != null) {
            margins.stop();
        }
        if (upload != null) {
            upload.stop();
        }
        if (telemetry != null) {
            checks.setTelemetry(null);
            telemetry.stop();
        }
        if (diagnostics != null) {
            diagnostics.closeAll();
        }
        if (replays != null) {
            replays.stop();
        }
        if (diagnostics != null) {
            // Sessions still online keep their combat counters (the history thread writes them on close).
            for (Session session : sessions.all()) {
                diagnostics.keepProfile(session);
            }
        }
        sessions.clear();
        checks.close();
        checks.history().close();
    }
}
