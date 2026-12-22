package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.punish.SetbackFlight;
import com.rajozost.anticheat.core.punish.SetbackGovernor;
import com.rajozost.anticheat.core.punish.SetbackRotation;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.check.killaura.AuraBaitChecks;
import com.rajozost.anticheat.core.check.killaura.GuardCloneChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;
import com.rajozost.anticheat.core.version.UseRotations;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.strictness.AdaptiveStrictness;
import com.rajozost.anticheat.core.check.lagscore.LagScoreChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.profile.CombatProfile;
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
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.shield.PlayerEntities;
import com.rajozost.anticheat.core.shield.NameTags;
import com.rajozost.anticheat.replay.ConnectionEventsTee;
import com.rajozost.anticheat.replay.ReplayRecorder;

import org.bukkit.Location;
import org.bukkit.World;

import io.github.retrooper.packetevents.util.viaversion.ViaVersionUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;

/**
 * One connection: its PacketEvents user, its core context and the sink that receives its packets. The sink and the
 * context are only touched on the connection's network thread; fields used from other threads are atomic/volatile.
 */
public final class Session {

    static final int PROBE_SILENCE_MS = 100;
    static final int PROBE_EVERY_MS = 100;
    static final int PROBE_MAX_SILENCE_MS = 10_000;
    /** FakeLagC: a probe at least this often while the player ticks normally. */
    static final int PROBE_STEADY_MS = 250;
    private static final int PROBE_CAPACITY = 128;
    /** Probe ids count down from here; the server's own ids are its clock in milliseconds. */
    private static final long PROBE_ID_BASE = -1_000_000_000L;

    private final User user;
    /** The server engine: what an own transaction is on this server ({@link #nextTransaction}). */
    private final ServerEngine engine;
    private final PlayerContext context;
    // The client's version; set at login, and once more when a proxy names the real one (network thread).
    private volatile boolean nativeClient;
    private volatile boolean fullChecks;
    private final boolean viaHere;
    private final AtomicInteger transactionCounter = new AtomicInteger();
    static final int CANARY_MIN_TICKS = 40;
    static final int CANARY_MAX_TICKS = 120;
    /** Main thread only: ticks until the next canary. */
    private int canaryCountdown = CANARY_MIN_TICKS;
    private final AtomicBoolean postTransactionScheduled = new AtomicBoolean();
    private volatile ConnectionEvents sink;
    /** {@code /ac trace} recording in front of everything, or null (network thread). */
    private volatile ConnectionEvents traceSink;
    /** Auto-replay buffer in front of the context, or null (network thread). */
    private volatile ReplayRecorder replay;
    /** {@code /cryon report} buffer (players with {@code cryon.report}), or null (network thread). */
    private volatile ReplayRecorder report;
    /** When any check last reported this player (any thread); auto-replay samples blocks while recent. */
    private volatile long lastFlagNanos = Long.MIN_VALUE;
    private final AtomicInteger droppedTicks = new AtomicInteger();
    private volatile boolean inWorld;
    private volatile long lastFlyingNanos = -1;
    // Keep-alive probes (BlinkB) written and not yet answered; main thread writes, network thread takes.
    private final long[] probes = new long[PROBE_CAPACITY];
    private int probeNext;
    private long lastProbeNanos;
    /** Main thread: {@link #eventLoop()}. */
    private java.util.concurrent.Executor eventLoop;
    private boolean eventLoopLooked;
    private final AtomicInteger probeCounter = new AtomicInteger();
    /** Attacks and the packets after them, held until the tick's flying packet (network thread only). */
    private final HitHold hitHold = new HitHold();
    /** The attack the inbound bridge just passed to the checks, for the hold to pick up; -1 if none. */
    private long attackToHold = -1;
    private final AtomicInteger cancelledAttacks = new AtomicInteger();
    /** The guard clone shown to this player right now (KillAuraL), or null. */
    private volatile GuardCloneService.Clone guardClone;
    /** The player's usual ping in ms from earlier sessions (lag alerts), -1 until known. */
    private volatile long normalPingMillis = -1L;
    private volatile AdaptiveStrictness strictness;
    /** The latest client settings ({@code C15}) for alt linking: locale, then view, chat and skin packed; null until sent. */
    private volatile String settingsLocale;
    private volatile int settingsPacked = -1;
    /** AutoClickerF: fast and near-tight click windows of earlier sessions, from the long-term profile. */
    private volatile long priorFastClickWindows;
    private volatile long priorNearTightClickWindows;
    private volatile long priorHeals;
    private volatile long priorReflexHeals;
    /** Until when the server last saw no non-player entity near the eye ({@link PlayerObstacles}). */
    private volatile long entitiesClearUntil = Long.MIN_VALUE;
    /** Hotbar slot from the client's last C09 or the server's last S09, or -1 before either (network thread). */
    private volatile int heldSlot = -1;
    /** CrasherB: the window of the server's last S2D and its container's slots, until a close (network thread). */
    private int openWindowId = -1;
    private int openWindowSlots;
    /** When the player was last seen in bed (main thread), see {@link #markBed}. */
    private long bedNanos = Long.MIN_VALUE;
    /** The player's fishing hook from the last PlayerFishEvent FISHING, or null (main thread writes, network reads). */
    private volatile org.bukkit.entity.Entity fishHook;
    /** When the server last let the player fly (main thread), see {@link #markFlight}. */
    private volatile long flightNanos = Long.MIN_VALUE;
    /** The check objects of this session by class ({@link #register}); written once at attach, read anywhere. */
    private final ConcurrentHashMap<Class<?>, Object> checks = new ConcurrentHashMap<>(64);
    private final BlockSync blockSync = new BlockSync();
    private final CameraWatch camera = new CameraWatch();
    private volatile long serverTeleportNanos = WallChecks.NEVER;
    private volatile long serverNewWorldNanos = WallChecks.NEVER;
    private final AtomicLong marks = new AtomicLong();
    private volatile long markDone;
    /** {@link #queueMark} and {@link #markDone()} for the Phase drain. */
    final PhaseChecks.Marks phaseMarks = new PhaseChecks.Marks() {
        @Override
        public long queue() {
            return queueMark();
        }

        @Override
        public long done() {
            return markDone;
        }
    };
    private final PlayerEntities playerEntities = new PlayerEntities();
    private final NameTags nameTags = new NameTags();
    private volatile boolean spoofNames;
    // Punishment (CheckService.punish): confirmed violations per CheckType ordinal this session, and what they set off
    // (auto-ban counters live in CheckService's BanTracker per UUID, across rejoins).
    private final AtomicIntegerArray confirmedVl = new AtomicIntegerArray(CheckType.values().length);
    private volatile long cancelHitsUntil = Long.MIN_VALUE;
    private final AtomicInteger mitigatedAttacks = new AtomicInteger();
    private final AtomicInteger cpsCappedAttacks = new AtomicInteger();
    /** Network thread only: when the player was last told about the CPS cap. */
    private long cpsMessageNanos;
    private boolean cpsMessageSent;
    private volatile long lastMoveFailNanos = Long.MIN_VALUE;
    /** 0 none, else {@link #SETBACK_ASKED}, with {@link #SETBACK_PLACE} if a check that judges the position asked. */
    private final AtomicInteger setbackPending = new AtomicInteger();
    static final int SETBACK_ASKED = 1;
    static final int SETBACK_PLACE = 2;
    // Blink setback. Network thread: the position after the last tick before the newest stall of 150 ms+ (a blink's
    // start), and the target copied from it when a Blink check fails; the main thread reads the target after taking
    // the flag (the AtomicBoolean orders the plain fields).
    private long lastTickNanos = Long.MIN_VALUE;
    private boolean lastTickHasPos;
    private double lastTickX;
    private double lastTickY;
    private double lastTickZ;
    private long preStallNanos = Long.MIN_VALUE;
    private double preStallX;
    private double preStallY;
    private double preStallZ;
    private long blinkBackNanos;
    private double blinkBackX;
    private double blinkBackY;
    private double blinkBackZ;
    private final AtomicBoolean blinkBackPending = new AtomicBoolean();
    private final AtomicInteger setbacks = new AtomicInteger();
    /** Setback loop limit ({@code WallService.guard}); fed with every teleport answer on the network thread. */
    final SetbackGovernor setbackGovernor = new SetbackGovernor();
    /** Main thread: when a paused setback loop was last logged ({@link WallService}), at most once a minute. */
    long setbackStallLogged = Long.MIN_VALUE;
    /** Our setbacks to the safe position and Blink's, until the client processed them ({@link #setbackOnItsWay}). */
    final SetbackFlight setbackFlight = new SetbackFlight();
    /** Our setback teleports whose {@code S08} keeps the client's look ({@code OutboundBridge}). */
    final SetbackRotation setbackRotation = new SetbackRotation();
    /**
     * Main thread: {@link #setbackFlight} in flight, read before this tick's drains ({@code WallService.prepare}), so a
     * setback counted as processed had its answer in the ticks those drains saw.
     */
    boolean setbackOnItsWayAtDrain;
    /**
     * Main thread ({@code WallService.guard}, {@code /ac info}): setbacks requested, and of those the ones not sent:
     * held by the loop limit, no safe position yet, PredictionA's target already in flight, PredictionA's target
     * stale (from before one of our other setbacks the client has not processed yet), cancelled by another plugin, or
     * the player was dead, riding or had the bypass permission.
     */
    int setbackRequests;
    int setbackHeld;
    int setbackNoSafe;
    int setbackInFlight;
    int setbackStale;
    int setbackCancelled;
    int setbackExempt;
    int setbackLift;
    /** Main thread: asks in this fall for a setback out of it ({@link SetbackRules#FALL_ASKS}). */
    int fallAsks;
    /** Network thread: teleports the context saw processed (answered or passed) at the last {@link #noteTeleportAnswers}. */
    private long seenTeleportAnswers;
    // Last safe position: on the ground with no movement failure for 1 s, or where the server placed the player (join,
    // respawn, a teleport with a cause). Main thread only; safeWorld null until the first one.
    private World safeWorld;
    private double safeX;
    private double safeY;
    private double safeZ;

    /**
     * @param viaTickEnd     ViaVersion on this server ends each 1.21.2+ client tick with a flying packet (5.13+,
     *                       {@code AntiCheatPlugin.viaTickEnd})
     * @param viaSettings    the options of ViaVersion on this server ({@code ViaSettings} bits), or -1 without it
     * @param viaAttackSpeed the attack speed ViaVersion on this server writes into a 1.9+ client's own S20, 0 for none
     *                       ({@code AntiCheatPlugin.viaAttackSpeed})
     * @param engine         the server engine ({@code ServerEngines.select})
     */
    Session(User user, boolean viaTickEnd, int viaSettings, float viaAttackSpeed, ServerEngine engine) {
        this.user = user;
        this.engine = engine;
        this.context = new PlayerContext(user.getUUID(), user.getName());
        this.sink = context;
        if (engine.protocol() != Protocols.V1_8) {
            // Before everything else, also the client's version: the checks pick their server rules from it.
            context.serverVersion(System.nanoTime(), engine.protocol());
        }
        ClientVersion version = user.getClientVersion();
        // Protocol 47 covers 1.8 - 1.8.9. Other versions join through ViaVersion and behave differently.
        this.nativeClient = version != null && version.getProtocolVersion() == ClientVersion.V_1_8.getProtocolVersion();
        this.protocol = clientProtocol(version, () -> viaProtocol(user));
        this.versionName = version == null ? null
                : protocol == version.getProtocolVersion() ? version.getReleaseName() : Protocols.name(protocol);
        if (protocol != ClientVersion.V_1_8.getProtocolVersion()) {
            // Before any packet: the checks read it (1.7 movement, eye, INTERACT); a trace writes it first.
            context.clientVersion(System.nanoTime(), protocol);
            if (viaTickEnd && Protocols.sendsTickEnd(protocol)) {
                context.clientTickEnd(System.nanoTime());
            }
            if (viaSettings >= 0) {
                context.clientViaSettings(System.nanoTime(), viaSettings);
            }
            if (viaAttackSpeed > 0.0F && Protocols.newerThan18(protocol)) {
                context.serverViaAttackSpeed(System.nanoTime(), viaAttackSpeed);
            }
        }
        // OutboundBridge reports the server's echoes of the own flag byte (S1C index 0) from the first packet on.
        context.serverSelfFlags(System.nanoTime(), -1);
        this.fullChecks = nativeClient || context.legacyClient();
        this.blocks = BlockFeed.of(engine, context);
        this.viaHere = Protocols.newerThan18(protocol);
    }

    /**
     * The client's protocol number. PacketEvents names a release newer than the newest it knows as that one
     * ({@code ClientVersion.getById}); ViaVersion on this server knows the client's own number.
     */
    static int clientProtocol(ClientVersion version, IntSupplier via) {
        if (version == null) {
            return -1;
        }
        int known = version.getProtocolVersion();
        return version == ClientVersion.getLatest() ? Math.max(known, via.getAsInt()) : known;
    }

    /** ViaVersion's number for the client, or -1 without ViaVersion on this server. */
    private static int viaProtocol(User user) {
        try {
            return ViaVersionUtil.isAvailable() ? ViaVersionUtil.getProtocolVersion(user) : -1;
        } catch (RuntimeException | LinkageError e) {
            return -1; // not in the pipeline (yet), or a ViaVersion PacketEvents cannot read: its own word stands
        }
    }

    private boolean startedLate;
    /** Modern servers: which blocks the client sees, or null if they are not followed. */
    private final BlockFeed blocks;

    /** Modern servers: the client's own attributes without their modifiers, by {@code ConnectionEvents.ATTRIBUTE_}. */
    final double[] attributeBase = {Double.NaN, Double.NaN, Double.NaN, Double.NaN};

    BlockFeed blocks() {
        return blocks;
    }

    /** The player was online before this session began: what the server told the client until then is unknown. */
    boolean startedLate() {
        return startedLate;
    }

    void startedLate(boolean late) {
        startedLate = late;
        if (blocks != null && !late) {
            blocks.newWorld();
        }
    }

    /** Modern servers: who rides what for this client. Network thread only. */
    private final Riders riders = new Riders();

    Riders riders() {
        return riders;
    }

    // Position-and-look packets that may have been written for a use-item packet (1.17-1.20.6: the client's own,
    // 1.21+: ViaVersion's): held until the client's next packet tells. What the server writes in between is reported
    // first: it says nothing about the held one, and taken for a tick it made the client a tick too fast (TimerC).
    // Network thread only.
    private final UseRotations useRotations = new UseRotations();

    /** Network thread: holds a flying packet that may belong to a use-item packet; false if it is passed on. */
    boolean offerUse(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        // A modern client's teleport answer is told by its confirmation and never held.
        int pending = engine.protocol() == Protocols.V1_8 ? context.pendingTeleports() : 0;
        return useRotations.offer(protocol, context.self(), pending, nanos, x, y, z, yaw, pitch, onGround, sink);
    }

    /** Modern servers: the client confirmed a teleport, so its next flying packet is the answer. */
    private boolean confirmed;
    /**
     * Modern servers: the last flying packet was a teleport's answer. A teleport does not change what the client last
     * reported ({@code LocalPlayer.xLast}, {@code yRotLast}), so its tick may send the same position and rotation again.
     */
    private boolean answered;

    /** Network thread: {@code ACCEPT_TELEPORTATION}. */
    void teleportConfirmed() {
        confirmed = true;
    }

    /** Network thread, before a flying packet is passed on or held: whether it answers a teleport. */
    boolean takeConfirmed() {
        boolean answer = confirmed;
        confirmed = false;
        if (answer) {
            answered = true;
        }
        return answer;
    }

    /** Network thread: a flying packet of the client's own tick was passed on. */
    void ticked() {
        answered = false;
    }

    /** Network thread: the held packets were followed by something else. */
    void flushUse() {
        if (useRotations.held() == 0) {
            return;
        }
        if (answered) {
            answered = false;
            useRotations.release(sink);
        } else {
            useRotations.flush(context.self(), sink);
        }
    }

    /**
     * Network thread, before ViaVersion: a 1.21.2+ client's keys ({@link ViaInputTap}). The packets held for a use
     * were followed by this one, so they go first.
     */
    void clientInput(long nanos, int flags) {
        flushUse();
        sink.clientInput(nanos, flags);
    }

    /** The {@link ViaInputTap} in this connection's pipeline, or null. */
    volatile ViaInputTap inputTap;

    /** Network thread: a use-item packet follows the held ones at once: they were written for it. */
    void takeUse() {
        useRotations.take(sink);
    }

    /** The server engine this session runs on. */
    ServerEngine engine() {
        return engine;
    }

    private boolean tickMoved;

    /** Network thread, modern servers: the client's current tick has sent its movement packet. */
    boolean tickMoved() {
        return tickMoved;
    }

    void tickMoved(boolean moved) {
        tickMoved = moved;
    }

    private volatile int protocol;
    private volatile String versionName;
    /** Where the version came from, for {@code /ac info}. */
    private volatile String versionSource = "the login (PacketEvents)";

    /** The protocol the client joined with (47 = 1.8.x), or -1 when unknown. */
    public int protocol() {
        return protocol;
    }

    /** The client's version as text ("1.7.10"), or null when unknown. */
    public String versionName() {
        return versionName;
    }

    String versionSource() {
        return versionSource;
    }

    // ---- Behind a proxy: the version the proxy names after the join (ClientVersions) ---------------------------

    private final VersionHold versionHold = new VersionHold();
    /** VersionGate kicked (or let in and logged) this client: once, whether at the join or when the proxy named it. */
    final AtomicBoolean versionGated = new AtomicBoolean();
    // Network thread only.
    long versionPendingSince;
    boolean versionAsked;
    long versionNonce;
    boolean versionSigned;

    /** Network thread, before the first packet: wait for the proxy's word on the version. */
    void holdForVersion() {
        versionHold.hold();
    }

    boolean versionPending() {
        return versionHold.pending();
    }

    boolean versionMisjudged() {
        return versionHold.misjudged();
    }

    /** Any thread (CheckService.onViolation): false if {@code v} must not be judged now ({@link VersionHold}). */
    boolean admit(Violation v) {
        return versionHold.admit(v, System.nanoTime());
    }

    /**
     * Network thread: the version is known. Sets it (a change goes through the sink, so traces record it), leaves the
     * pending state and returns the held violations that may now be judged (never null).
     *
     * @param judged false for a client the server cannot judge (1.9+ behind a proxy-side ViaVersion)
     */
    List<Violation> settleVersion(int protocol, String name, String source, boolean judged) {
        if (protocol != this.protocol) {
            this.protocol = protocol;
            this.versionName = name;
            this.versionSource = source;
            this.nativeClient = protocol == ClientVersion.V_1_8.getProtocolVersion();
            sink.clientVersion(System.nanoTime(), protocol);
            this.fullChecks = judged;
        }
        return versionHold.settle(judged, System.nanoTime());
    }

    public User user() {
        return user;
    }

    /** BlinkG: this socket's rows in the kernel's TCP table, or null when it is not the client's own connection. */
    private volatile String[] tcpKeys;

    String[] tcpKeys() {
        return tcpKeys;
    }

    void setTcpKeys(String[] keys) {
        tcpKeys = keys;
    }

    /** {@code /ac net}: PingSpoofE's verdict on the player's game address at the join, or null. */
    private volatile com.rajozost.anticheat.proxyprobe.PeerGuard.Verdict statusPath;

    com.rajozost.anticheat.proxyprobe.PeerGuard.Verdict statusPath() {
        return statusPath;
    }

    void setStatusPath(com.rajozost.anticheat.proxyprobe.PeerGuard.Verdict verdict) {
        statusPath = verdict;
    }

    /** {@code /ac net}: why kernel TCP data is or is not read for this player (Danish), or null before the first look. */
    private volatile String netPath;

    String netPath() {
        return netPath;
    }

    void setNetPath(String path) {
        netPath = path;
    }

    // BlinkG behind a proxy (ProxyQueueProbe): the question in flight. Network thread only.
    long proxyNonce;
    long proxySent;
    boolean proxyOutstanding;
    // PingSpoofC's round-trip question in flight (ProxyQueueProbe). Network thread only.
    long rttNonce;
    long rttSent;
    boolean rttOutstanding;

    public PlayerContext context() {
        return context;
    }

    /** True for 1.8.x clients (protocol 47). */
    public boolean nativeClient() {
        return nativeClient;
    }

    /**
     * True for the clients every check is built for: 1.8.x, and 1.7 through ViaRewind (the checks follow 1.7.10 where
     * it differs, {@link PlayerContext#legacyClient}). 1.9+ through ViaVersion get the checks with version branches
     * (CheckService.attach), a client of unknown version only Reach/Hitbox.
     */
    public boolean fullChecks() {
        return fullChecks;
    }

    /** True if this server's ViaVersion translates the client (1.9+ at login), not a proxy's. */
    boolean viaHere() {
        return viaHere;
    }

    HitHold hitHold() {
        return hitHold;
    }

    /** Network thread: the packet now being received is attack {@code serial}, which reached the checks uncancelled. */
    void markAttackToHold(long serial) {
        attackToHold = serial;
    }

    /** Network thread: the serial {@link #markAttackToHold} set for the packet now being received, or -1; clears it. */
    long takeAttackToHold() {
        long serial = attackToHold;
        attackToHold = -1;
        return serial;
    }

    void countCancelledAttack() {
        cancelledAttacks.incrementAndGet();
    }

    /** Attacks dropped before the server processed them because they were impossible. */
    public int cancelledAttacks() {
        return cancelledAttacks.get();
    }

    /** Any thread: one more confirmed violation of {@code type}; returns the session's total for it. */
    int addConfirmed(CheckType type) {
        return confirmedVl.incrementAndGet(type.ordinal());
    }

    /** Confirmed violations of {@code type} this session. */
    public int confirmed(CheckType type) {
        return confirmedVl.get(type.ordinal());
    }

    void cancelHitsUntil(long nanos) {
        if (nanos > cancelHitsUntil) {
            cancelHitsUntil = nanos;
        }
    }

    boolean hitsCancelled(long now) {
        return now < cancelHitsUntil;
    }

    void countCpsCappedAttack() {
        cpsCappedAttacks.incrementAndGet();
    }

    /** Attacks dropped by the CPS cap. */
    public int cpsCappedAttacks() {
        return cpsCappedAttacks.get();
    }

    /** Network thread: true (and resets the timer) if the CPS-cap message was not sent in the last {@code every}. */
    boolean cpsMessageDue(long now, long every) {
        if (cpsMessageSent && now - cpsMessageNanos < every) {
            return false;
        }
        cpsMessageSent = true;
        cpsMessageNanos = now;
        return true;
    }

    void countMitigatedAttack() {
        mitigatedAttacks.incrementAndGet();
    }

    /** Attacks dropped because a combat check had confirmed cheating shortly before. */
    public int mitigatedAttacks() {
        return mitigatedAttacks.get();
    }

    void markMoveFail(long nanos) {
        lastMoveFailNanos = nanos;
    }

    long lastMoveFailNanos() {
        return lastMoveFailNanos;
    }

    /** {@code place}: asked by a check that judges the position itself ({@link SetbackRules#judgesPlace}). */
    void requestSetback(boolean place) {
        int asked = place ? SETBACK_ASKED | SETBACK_PLACE : SETBACK_ASKED;
        int was;
        do {
            was = setbackPending.get();
        } while ((was | asked) != was && !setbackPending.compareAndSet(was, was | asked));
    }

    /**
     * Network thread, every client tick (after the context took its position): remembers where the player stood
     * before each stall of {@value #STALL_NANOS} ns or more. O(1), no allocation.
     */
    void trackTick(PlayerContext player, long nanos) {
        if (lastTickHasPos && lastTickNanos != Long.MIN_VALUE && nanos - lastTickNanos >= STALL_NANOS) {
            preStallNanos = lastTickNanos;
            preStallX = lastTickX;
            preStallY = lastTickY;
            preStallZ = lastTickZ;
        }
        lastTickNanos = nanos;
        if (player.self().hasPosition()) {
            lastTickHasPos = true;
            lastTickX = player.self().x();
            lastTickY = player.self().y();
            lastTickZ = player.self().z();
        }
    }

    static final long STALL_NANOS = 150_000_000L;

    /**
     * Network thread, when a Blink check fails at the end of a burst: set the player back to where it stood when the
     * held stall began. Nothing if no stall was seen.
     */
    void requestBlinkSetback() {
        if (preStallNanos == Long.MIN_VALUE) {
            return;
        }
        blinkBackNanos = preStallNanos;
        blinkBackX = preStallX;
        blinkBackY = preStallY;
        blinkBackZ = preStallZ;
        blinkBackPending.set(true);
    }

    /**
     * Main thread: if a Blink setback is pending (cleared), writes its target into {@code into} and returns true,
     * unless the server teleported the player (or it respawned or changed world) after the blink began.
     */
    boolean takeBlinkSetback(World world, Location into) {
        long teleported = serverTeleportNanos;
        if (!blinkBackPending.getAndSet(false)
                || teleported != WallChecks.NEVER && teleported - blinkBackNanos > 0) {
            return false;
        }
        into.setWorld(world);
        into.setX(blinkBackX);
        into.setY(blinkBackY);
        into.setZ(blinkBackZ);
        return true;
    }

    /** Main thread: the setback requested since the last call ({@link #SETBACK_ASKED} bits, cleared), 0 if none. */
    int takeSetback() {
        return setbackPending.getAndSet(0);
    }

    void countSetback() {
        setbacks.incrementAndGet();
    }

    /**
     * Network thread, after every flying packet: tells the setback governor when the client processed a teleport,
     * answered or not (an answer skipped must not stop the setbacks, see {@link SetbackGovernor}). O(1).
     */
    void noteTeleportAnswers() {
        long processed = context.teleportAnswers() + context.unansweredTeleports();
        if (processed != seenTeleportAnswers) {
            seenTeleportAnswers = processed;
            // Before the flight ends: the main thread that sees it ended sees which ticks came before.
            PredictionChecks prediction = check(PredictionChecks.class);
            if (prediction != null) {
                prediction.teleportProcessed();
            }
            setbackGovernor.processed();
            setbackFlight.processed(processed);
        }
    }

    /**
     * Main thread, right after one of our teleports to the safe position (or a Blink setback) went out: in flight
     * until the client has processed its {@code S08} ({@link SetbackFlight}). The server queued that {@code S08} on the
     * connection's event loop during the teleport, so this task runs after it was written (and seen by the
     * context's teleport queue): it is the newest one there. One task per setback.
     */
    void setbackOnItsWay() {
        long serial = setbackFlight.sent();
        ChannelHelper.runInEventLoop(user.getChannel(), () -> {
            long processed = context.teleportAnswers() + context.unansweredTeleports();
            setbackFlight.written(serial, processed + context.pendingTeleports(), processed);
        });
    }

    /** Setbacks done after confirmed movement cheating. */
    public int setbacks() {
        return setbacks.get();
    }

    /** Main thread ({@code /ac info}): where the requested setbacks went. */
    String setbackOutcomes() {
        return "requested " + setbackRequests + "; not sent: loop limit " + setbackHeld + ", no safe position "
                + setbackNoSafe + ", target in flight " + setbackInFlight + ", target stale " + setbackStale
                + ", cancelled by a plugin " + setbackCancelled + ", exempt " + setbackExempt
                + ", would lift out of a fall " + setbackLift
                + "; loop limit reached " + setbackGovernor.stalls() + " times";
    }

    /** Main thread. */
    void setSafe(World world, double x, double y, double z) {
        safeWorld = world;
        safeX = x;
        safeY = y;
        safeZ = z;
    }

    /** Main thread: the last safe position in {@code world}, written into {@code into}; false if there is none. */
    boolean safe(World world, Location into) {
        if (safeWorld == null || safeWorld != world) {
            return false;
        }
        into.setWorld(world);
        into.setX(safeX);
        into.setY(safeY);
        into.setZ(safeZ);
        return true;
    }

    GuardCloneService.Clone guardClone() {
        return guardClone;
    }

    void setGuardClone(GuardCloneService.Clone clone) {
        this.guardClone = clone;
    }

    /** This player's adaptive strictness (F9), or null before {@code CheckService.attach}. */
    public AdaptiveStrictness strictness() {
        return strictness;
    }

    void setStrictness(AdaptiveStrictness strictness) {
        this.strictness = strictness;
    }

    long normalPingMillis() {
        return normalPingMillis;
    }

    void setNormalPingMillis(long millis) {
        this.normalPingMillis = millis;
    }

    /** Network thread: the client's settings packet ({@code C15}). */
    void setClientSettings(String locale, int viewDistance, int chat, int skin) {
        settingsPacked = (viewDistance & 0xFF) | (chat & 0xFF) << 8 | (skin & 0xFF) << 16;
        settingsLocale = locale == null ? "" : locale;
    }

    /** Locale from the last settings packet, or null before one. */
    String settingsLocale() {
        return settingsLocale;
    }

    /** View distance (bits 0-7), chat (8-15) and skin parts (16-23) from the last settings packet; -1 before one. */
    int settingsPacked() {
        return settingsPacked;
    }

    long priorFastClickWindows() {
        return priorFastClickWindows;
    }

    long priorNearTightClickWindows() {
        return priorNearTightClickWindows;
    }

    /** Any thread: earlier sessions' heals; handed to AutoPotC now or when it is attached. */
    void setLongTermHeals(long heals, long reflex) {
        priorHeals = heals;
        priorReflexHeals = reflex;
        AutoPotChecks pot = check(AutoPotChecks.class);
        if (pot != null) {
            pot.setLongTermHeals(heals, reflex);
        }
    }

    /** Registers AutoPot like {@link #register} and hands it the heals of earlier sessions. */
    AutoPotChecks registerAutoPot(AutoPotChecks checks) {
        register(checks);
        checks.setLongTermHeals(priorHeals, priorReflexHeals);
        return checks;
    }

    /** Any thread: earlier sessions' click windows; handed to AutoClickerF now or when it is attached. */
    void setLongTermClicks(long fast, long nearTight) {
        priorFastClickWindows = fast;
        priorNearTightClickWindows = nearTight;
        AutoClickerChecks clicker = check(AutoClickerChecks.class);
        if (clicker != null) {
            clicker.setLongTermClicks(fast, nearTight);
        }
    }

    long entitiesClearUntil() {
        return entitiesClearUntil;
    }

    void setEntitiesClearUntil(long nanos) {
        this.entitiesClearUntil = nanos;
    }

    /** The lag checks (Backtrack, FakeLag, Blink) on this connection, or null when the client is not a native 1.8 client. */

    int heldSlot() {
        return heldSlot;
    }

    void setHeldSlot(int slot) {
        this.heldSlot = slot;
    }

    /** Network thread: the server opened {@code windowId} with a container of {@code slots} slots (S2D). */
    void setOpenWindow(int windowId, int slots) {
        this.openWindowId = windowId;
        this.openWindowSlots = slots;
    }

    /** Network thread: the window was closed (S2E or C0D). */
    void closeOpenWindow() {
        this.openWindowId = -1;
    }

    /** Network thread: the slots of window {@code windowId} on the server, as {@link CrasherChecks#onWindowClick} wants. */
    int windowSlots(int windowId) {
        if (windowId == 0) {
            return CrasherChecks.PLAYER_WINDOW_SLOTS;
        }
        return windowId == openWindowId ? openWindowSlots : CrasherChecks.ANY_WINDOW;
    }

    /** Main thread: the player was in bed at {@code nanos} (the client puts itself on the bed, not by a move). */
    void markBed(long nanos) {
        bedNanos = nanos;
    }

    long bedNanos() {
        return bedNanos;
    }

    org.bukkit.entity.Entity fishHook() {
        return fishHook;
    }

    void setFishHook(org.bukkit.entity.Entity hook) {
        this.fishHook = hook;
    }

    /** The server allowed flight (or the player was flying) at {@code nanos}; main thread. */
    void markFlight(long nanos) {
        flightNanos = nanos;
    }

    long flightNanos() {
        return flightNanos;
    }

    /** AutoClickerA/B/C on this connection, or null when the client is not a native 1.8 client. */
    /** Registers AutoClicker like {@link #register} and hands it the click windows of earlier sessions. */
    AutoClickerChecks registerAutoClicker(AutoClickerChecks checks) {
        register(checks);
        checks.setLongTermClicks(priorFastClickWindows, priorNearTightClickWindows);
        return checks;
    }

    /**
     * Keeps {@code check} as this session's instance of its class (read with {@link #check}) and adds it to every
     * listener list of the player's context it implements, in the order of these calls.
     */
    <T> T register(T check) {
        keep(check);
        context.addListeners(check);
        return check;
    }

    /** Reach/Hitbox of a 1.9+ client ({@link #modernCombat()}). */
    private volatile CombatChecks modernCombat;

    /** Reach/Hitbox judging this client as 1.9+: attached for one, or waiting for the proxy to name it one. */
    CombatChecks keepModernCombat(CombatChecks checks) {
        modernCombat = checks;
        return checks;
    }

    /** The checks {@code WallService} drains for hits it has to look up in the world, or null. */
    CombatChecks modernCombat() {
        return modernCombat;
    }

    /** Keeps {@code check} without wiring it (fed by the platform itself, or wired through a gate). */
    <T> T keep(T check) {
        checks.put(check.getClass(), check);
        return check;
    }

    /** This session's instance of a check class, or null when it was not registered (e.g. a Via client). */
    public <T> T check(Class<T> type) {
        return type.cast(checks.get(type));
    }

    /**
     * Whether the blocks and chunks this client is sent are followed ({@link #blockSync}): a registered check judges
     * it against the world. PredictionA does for every version; the wall checks are only registered for 1.8 and older.
     */
    boolean followsBlocks() {
        return check(PredictionChecks.class) != null || check(WallChecks.class) != null;
    }

    /** What this client was sent about blocks; written on the network thread, read by WallA on the main thread. */
    BlockSync blockSync() {
        return blockSync;
    }

    /** Camera packets this client was sent; network thread only (written by the outbound listener, read by checks). */
    CameraWatch camera() {
        return camera;
    }

    /** Time of the player's last teleport, respawn, join or world change as the server saw it (main thread). */
    long serverTeleportNanos() {
        return serverTeleportNanos;
    }

    void markServerTeleport(long nanos) {
        this.serverTeleportNanos = nanos;
    }

    /**
     * Time of the player's last respawn, join or world change as the server saw it (main thread): the client builds a
     * new world, and the platform reads blocks from the one the player is in now.
     */
    long serverNewWorldNanos() {
        return serverNewWorldNanos;
    }

    void markServerNewWorld(long nanos) {
        this.serverNewWorldNanos = nanos;
        this.serverTeleportNanos = nanos;
    }

    /**
     * Queues the next mark (1, 2, ...) on this connection's network thread. Packets the main thread wrote before are
     * queued there too, so once {@link #markDone()} reaches the mark, the outbound listeners have seen all of them.
     */
    long queueMark() {
        long mark = marks.incrementAndGet();
        ChannelHelper.runInEventLoop(user.getChannel(), () -> markDone = mark);
        return mark;
    }

    /** The last mark that has run on the network thread. */
    long markDone() {
        return markDone;
    }

    /** Entity ids this client knows as players; network thread only (anti-ESP). */
    PlayerEntities playerEntities() {
        return playerEntities;
    }

    /** Teams, real names and name stands of other players as this client sees them; network thread only (anti-ESP). */
    NameTags nameTags() {
        return nameTags;
    }

    /**
     * Whether this client gets other players under the shared fake name. Fixed when the connection logs in, so one
     * client never mixes real and fake profile names.
     */
    boolean spoofNames() {
        return spoofNames;
    }

    void setSpoofNames(boolean value) {
        this.spoofNames = value;
    }

    ConnectionEvents sink() {
        return sink;
    }

    /** Network thread: starts ({@code trace} non-null) or stops an {@code /ac trace} recording. */
    void setTraceSink(ConnectionEvents trace) {
        this.traceSink = trace;
        rebuildSink();
    }

    /** Network thread (or before the first packet): attaches or removes the auto-replay buffer. */
    void setReplay(ReplayRecorder recorder) {
        this.replay = recorder;
        rebuildSink();
    }

    ReplayRecorder replay() {
        return replay;
    }

    /** Network thread (or before the first packet): attaches or removes the {@code /cryon report} buffer. */
    void setReport(ReplayRecorder recorder) {
        this.report = recorder;
        rebuildSink();
    }

    ReplayRecorder report() {
        return report;
    }

    private void rebuildSink() {
        ReplayRecorder r = replay;
        ConnectionEvents base = r == null ? context : new ConnectionEventsTee(r, context);
        ReplayRecorder rep = report;
        if (rep != null) {
            base = new ConnectionEventsTee(rep, base);
        }
        ConnectionEvents t = traceSink;
        sink = t == null ? base : new ConnectionEventsTee(t, base);
    }

    void markFlag(long nanos) {
        lastFlagNanos = nanos;
    }

    /**
     * Any thread: writes the flag into a running {@code /ac trace} and the auto-replay buffer (on the network thread,
     * where both are written), so the staff viewer shows it. Nothing happens when neither records.
     */
    void recordFlag(com.rajozost.anticheat.core.check.Violation v, long nanos) {
        if (replay == null && traceSink == null && report == null) {
            return;
        }
        ChannelHelper.runInEventLoop(user.getChannel(), () -> {
            // Read again here: a trace closed in between must not be written to.
            ReplayRecorder r = replay;
            ReplayRecorder rep = report;
            ConnectionEvents t = traceSink;
            int ping = v.pingNanos < 0 ? -1 : (int) Math.min(Integer.MAX_VALUE, v.pingNanos / 1_000_000L);
            if (r != null) {
                r.traceFlag(nanos, v.check.id(), v.confirmed, v.count, (float) v.magnitude, ping, v.detail);
            }
            if (rep != null) {
                rep.traceFlag(nanos, v.check.id(), v.confirmed, v.count, (float) v.magnitude, ping, v.detail);
            }
            if (t != null) {
                t.traceFlag(nanos, v.check.id(), v.confirmed, v.count, (float) v.magnitude, ping, v.detail);
            }
        });
    }

    long lastFlagNanos() {
        return lastFlagNanos;
    }

    void countDroppedTick() {
        droppedTicks.incrementAndGet();
    }

    /** Movement packets dropped by timer mitigation (ticks beyond real time). */
    public int droppedTicks() {
        return droppedTicks.get();
    }

    /**
     * Writes one own transaction ping. Ids are negative, cycling through -1 .. -32767, which keeps them apart from
     * inventory transactions (positive) and lets {@code LatencyTracker} recognise them.
     */
    void sendTransaction() {
        if (!inWorld) {
            // Before the client has a player entity (before its first movement packet), an S32 would crash it:
            // handleConfirmTransaction dereferences thePlayer.
            return;
        }
        user.sendPacket(nextTransaction());
    }

    /**
     * Network thread, while the player's own {@code S12} is being written: writes one own transaction ahead of it,
     * without a flush, so the velocity's flush carries both. Transaction v then sits right before the velocity instead
     * of at the start of the tick (milliseconds earlier on a busy server, where a frame boundary can fall between).
     */
    void writeTransactionBeforeSend() {
        if (inWorld) {
            user.writePacket(nextTransaction());
        }
    }

    /** Main tick: the transaction {@link #sendTransaction} would write now (the {@link Pinger} writes it), or null. */
    PacketWrapper<?> transactionPacket() {
        return inWorld ? nextTransaction() : null;
    }

    private PacketWrapper<?> nextTransaction() {
        int n = transactionCounter.getAndIncrement() & 0x7FFFFFFF;
        return engine.transaction((short) -(1 + n % 32767));
    }

    /**
     * Main thread, every tick: now and then (every {@value #CANARY_MIN_TICKS}-{@value #CANARY_MAX_TICKS} ticks, at
     * random) writes a canary for BadPacketsQ: an {@code S32} with the next own id, but accepted. The 1.8.9 client
     * reads and ignores it (1.7.10 too, and 1.9-1.16.5, whose {@code handleContainerAck} answers only an unaccepted
     * one); a client that makes its own transaction answers answers it. Not for 1.17+, where ViaVersion drops an
     * accepted {@code S32} ({@link Protocols#readsAcceptedTransactions}). Returns the canary for the {@link Pinger} to
     * write, or null.
     */
    PacketWrapper<?> canaryPacket() {
        if (!inWorld || !Protocols.readsAcceptedTransactions(context.protocol()) || --canaryCountdown > 0) {
            return null;
        }
        canaryCountdown = CANARY_MIN_TICKS
                + java.util.concurrent.ThreadLocalRandom.current().nextInt(CANARY_MAX_TICKS - CANARY_MIN_TICKS + 1);
        int n = transactionCounter.getAndIncrement() & 0x7FFFFFFF;
        return engine.canary((short) -(1 + n % 32767));
    }

    /**
     * Main thread: the player's own velocity ({@code S12}), right after a setback teleport. Sent through PacketEvents
     * (not {@code setVelocity}, which waits for the tracker and fires PlayerVelocityEvent), so it follows the
     * {@code S08} on the wire and the outbound bridge records it like any server velocity.
     */
    void sendSelfVelocity(double x, double y, double z) {
        int id = context().selfEntityId();
        if (!inWorld || id == -1) {
            return;
        }
        user.sendPacket(new WrapperPlayServerEntityVelocity(id, new Vector3d(x, y, z)));
    }

    /**
     * Main thread (setback resync): one {@code S22} with these blocks of chunk column {@code chunkX, chunkZ}, through
     * PacketEvents (the outbound bridge sees it as any block change). Before the {@code S08}: both are queued on the
     * connection's event loop in call order.
     */
    void sendBlocks(int chunkX, int chunkZ, WrapperPlayServerMultiBlockChange.EncodedBlock[] blocks) {
        if (!inWorld) {
            return;
        }
        user.sendPacket(new WrapperPlayServerMultiBlockChange(new Vector3i(chunkX, 0, chunkZ), null, blocks));
    }

    /** Network thread: a flying packet arrived. */
    void markFlying(long nanos) {
        lastFlyingNanos = nanos;
    }

    /**
     * Main thread, every tick. If {@code silent}: while no flying packet has come for {@value #PROBE_SILENCE_MS} ms,
     * writes an own keep-alive every {@value #PROBE_EVERY_MS} ms (up to {@value #PROBE_MAX_SILENCE_MS} ms). The 1.8.9
     * client answers keep-alives on its network thread, so an answer that comes while ticks do not proves the
     * connection works (BlinkB). If {@code steady}: also one at least every {@value #PROBE_STEADY_MS} ms while the
     * player ticks. A keep-alive the client answers ahead of a transaction written before it, while held ticks keep
     * coming, shows a client that holds its own packets and lets keep-alives through (FakeLagC); the server writes one
     * only every 2 s. The answers are dropped before the server sees them. A 1.9+ client answers them the same way
     * (1.19.4+ hold them while the window is frozen, {@code Protocols.defersKeepAliveWhileFrozen}); it sends nothing
     * while it stands still, and ViaVersion's idle packets do not count as its flying packets ({@code InboundBridge}). Returns the keep-alive for the
     * {@link Pinger} to write, or null.
     */
    PacketWrapper<?> probePacket(long now, boolean silent, boolean steady) {
        long last = lastFlyingNanos;
        if (!inWorld || last < 0 || now - last > PROBE_MAX_SILENCE_MS * 1_000_000L) {
            return null;
        }
        long since = now - lastProbeNanos;
        boolean due = silent && now - last >= PROBE_SILENCE_MS * 1_000_000L && since >= PROBE_EVERY_MS * 1_000_000L
                || steady && since >= PROBE_STEADY_MS * 1_000_000L;
        if (!due) {
            return null;
        }
        lastProbeNanos = now;
        long id = PROBE_ID_BASE - (probeCounter.getAndIncrement() & 0xFFFFF);
        synchronized (probes) {
            probes[probeNext] = id;
            probeNext = (probeNext + 1) % PROBE_CAPACITY;
        }
        return new WrapperPlayServerKeepAlive(id);
    }

    /**
     * Main thread: the connection's network thread (Netty's event loop), or null where it cannot be found. Looked up
     * once: a channel stays on one event loop for its life.
     */
    java.util.concurrent.Executor eventLoop() {
        if (!eventLoopLooked) {
            eventLoopLooked = true;
            eventLoop = Pinger.eventLoopOf(user.getChannel());
        }
        return eventLoop;
    }

    /** Network thread: true (and forgotten) if {@code id} answers one of our probes. */
    boolean takeProbe(long id) {
        synchronized (probes) {
            for (int i = 0; i < PROBE_CAPACITY; i++) {
                if (probes[i] == id) {
                    probes[i] = 0;
                    return true;
                }
            }
        }
        return false;
    }

    /** Marks that the client has a world and player entity (its first movement packet arrived). */
    void markInWorld() {
        inWorld = true;
    }

    /** Claims the right to schedule a post-burst transaction; false if one is already scheduled. */
    boolean claimPostTransaction() {
        return postTransactionScheduled.compareAndSet(false, true);
    }

    void releasePostTransaction() {
        postTransactionScheduled.set(false);
    }
}
