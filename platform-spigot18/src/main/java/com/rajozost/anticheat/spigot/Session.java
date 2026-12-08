package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerWindowConfirmation;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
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
import com.rajozost.anticheat.core.check.combatscore.CombatScoreChecks;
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
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.shield.PlayerEntities;
import com.rajozost.anticheat.core.shield.Pseudonyms;
import com.rajozost.anticheat.replay.ConnectionEventsTee;
import com.rajozost.anticheat.replay.ReplayRecorder;

import org.bukkit.Location;
import org.bukkit.World;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;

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
    private final PlayerContext context;
    private final boolean nativeClient;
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
    /** When any check last reported this player (any thread); auto-replay samples blocks while recent. */
    private volatile long lastFlagNanos = Long.MIN_VALUE;
    private final AtomicInteger droppedTicks = new AtomicInteger();
    private volatile boolean inWorld;
    private volatile long lastFlyingNanos = -1;
    // Keep-alive probes (BlinkB) written and not yet answered; main thread writes, network thread takes.
    private final long[] probes = new long[PROBE_CAPACITY];
    private int probeNext;
    private long lastProbeNanos;
    private final AtomicInteger probeCounter = new AtomicInteger();
    private volatile CombatChecks combatChecks;
    private volatile HitValidator hitValidator;
    /** Attacks and the packets after them, held until the tick's flying packet (network thread only). */
    private final HitHold hitHold = new HitHold();
    /** The attack the inbound bridge just passed to the checks, for the hold to pick up; -1 if none. */
    private long attackToHold = -1;
    private final AtomicInteger cancelledAttacks = new AtomicInteger();
    private volatile TimerChecks timerChecks;
    private volatile KillAuraChecks killAuraChecks;
    private volatile AuraBaitChecks auraBaitChecks;
    private volatile GuardCloneChecks guardCloneChecks;
    /** The guard clone shown to this player right now (KillAuraL), or null. */
    private volatile GuardCloneService.Clone guardClone;
    /** The player's usual ping in ms from earlier sessions (lag alerts), -1 until known. */
    private volatile long normalPingMillis = -1L;
    /** The latest client settings ({@code C15}) for alt linking: locale, then view, chat and skin packed; null until sent. */
    private volatile String settingsLocale;
    private volatile int settingsPacked = -1;
    /** AutoClickerF: fast and near-tight click windows of earlier sessions, from the long-term profile. */
    private volatile long priorFastClickWindows;
    private volatile long priorNearTightClickWindows;
    private volatile WallChecks wallChecks;
    private volatile EntityWallChecks entityWallChecks;
    /** Until when the server last saw no non-player entity near the eye ({@link PlayerObstacles}). */
    private volatile long entitiesClearUntil = Long.MIN_VALUE;
    private volatile LagChecks lagChecks;
    private volatile InventoryChecks inventoryChecks;
    private volatile CriticalsChecks criticalsChecks;
    private volatile VelocityChecks velocityChecks;
    private volatile KeepSprintChecks keepSprintChecks;
    private volatile NoSlowChecks noSlowChecks;
    private volatile SpeedChecks speedChecks;
    /** Hotbar slot from the client's last C09 or the server's last S09, or -1 before either (network thread). */
    private volatile int heldSlot = -1;
    private volatile KnockbackDelayChecks knockbackDelayChecks;
    private volatile KnockbackDisplaceChecks knockbackDisplaceChecks;
    private volatile FastBreakChecks fastBreakChecks;
    private volatile FastPlaceChecks fastPlaceChecks;
    private volatile ScaffoldChecks scaffoldChecks;
    private volatile InteractChecks interactChecks;
    private volatile ClientChecks clientChecks;
    private volatile FlyChecks flyChecks;
    private volatile PhaseChecks phaseChecks;
    private volatile PredictionChecks predictionChecks;
    /** When the player was last seen in bed (main thread), see {@link #markBed}. */
    private long bedNanos = Long.MIN_VALUE;
    private volatile PingSpoofChecks pingSpoofChecks;
    private volatile LagScoreChecks lagScoreChecks;
    private volatile CombatScoreChecks combatScoreChecks;
    private volatile BadPacketsChecks badPacketsChecks;
    private volatile AutoFishChecks autoFishChecks;
    private volatile NukerChecks nukerChecks;
    private volatile PacketOrderChecks packetOrderChecks;
    private volatile AutoBlockChecks autoBlockChecks;
    private volatile ChestStealerChecks chestStealerChecks;
    private volatile AutoPotChecks autoPotChecks;
    private volatile CrasherChecks crasherChecks;
    private volatile CombatProfile combatProfile;
    private volatile RefillChecks refillChecks;
    private volatile FastEatChecks fastEatChecks;
    private volatile FastBowChecks fastBowChecks;
    private volatile RegenChecks regenChecks;
    private volatile TowerChecks towerChecks;
    private volatile HorseJumpChecks horseJumpChecks;
    private volatile AutoRespawnChecks autoRespawnChecks;
    private volatile TickBaseChecks tickBaseChecks;
    private volatile WTapChecks wTapChecks;
    private volatile BlockHitChecks blockHitChecks;
    private volatile HitSelectChecks hitSelectChecks;
    private volatile VelocityHitChecks velocityHitChecks;
    /** The player's fishing hook from the last PlayerFishEvent FISHING, or null (main thread writes, network reads). */
    private volatile org.bukkit.entity.Entity fishHook;
    /** When the server last let the player fly (main thread), see {@link #markFlight}. */
    private volatile long flightNanos = Long.MIN_VALUE;
    private volatile AutoClickerChecks autoClickerChecks;
    private final BlockSync blockSync = new BlockSync();
    private final CameraWatch camera = new CameraWatch();
    private volatile long serverTeleportNanos = WallChecks.NEVER;
    private final AtomicLong marks = new AtomicLong();
    private volatile long markDone;
    private final PlayerEntities playerEntities = new PlayerEntities();
    private volatile Pseudonyms pseudonyms;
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
    private final AtomicBoolean setbackPending = new AtomicBoolean();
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
    // Last position no movement check failed at (main thread only; safeWorld null until the first one).
    private World safeWorld;
    private double safeX;
    private double safeY;
    private double safeZ;

    Session(User user) {
        this.user = user;
        this.context = new PlayerContext(user.getUUID(), user.getName());
        this.sink = context;
        ClientVersion version = user.getClientVersion();
        // Protocol 47 covers 1.8 - 1.8.9. Other versions join through ViaVersion and behave differently.
        this.nativeClient = version != null && version.getProtocolVersion() == ClientVersion.V_1_8.getProtocolVersion();
        this.protocol = version == null ? -1 : version.getProtocolVersion();
        this.versionName = version == null ? null : version.getReleaseName();
    }

    private final int protocol;
    private final String versionName;

    /** The protocol the client joined with (47 = 1.8.x), or -1 when unknown. */
    public int protocol() {
        return protocol;
    }

    /** The client's version as text ("1.7.10"), or null when unknown. */
    public String versionName() {
        return versionName;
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

    /** True for 1.8.x clients, the only ones the combat model is built for. */
    public boolean nativeClient() {
        return nativeClient;
    }

    /** The combat checks running on this connection, or null when the client is not a native 1.8 client. */
    public HitValidator hitValidator() {
        return hitValidator;
    }

    void setHitValidator(HitValidator validator) {
        this.hitValidator = validator;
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

    public CombatChecks combatChecks() {
        return combatChecks;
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

    void requestSetback() {
        setbackPending.set(true);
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

    /** Main thread: true (and cleared) if a setback was requested since the last call. */
    boolean takeSetback() {
        return setbackPending.getAndSet(false);
    }

    void countSetback() {
        setbacks.incrementAndGet();
    }

    /** Setbacks done after confirmed movement cheating. */
    public int setbacks() {
        return setbacks.get();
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

    void setCombatChecks(CombatChecks checks) {
        this.combatChecks = checks;
    }

    /** The timer checks running on this connection, or null when the client is not a native 1.8 client. */
    public TimerChecks timerChecks() {
        return timerChecks;
    }

    void setTimerChecks(TimerChecks checks) {
        this.timerChecks = checks;
    }

    /** KillAuraA, B and D on this connection, or null when the client is not a native 1.8 client. */
    public KillAuraChecks killAuraChecks() {
        return killAuraChecks;
    }

    void setKillAuraChecks(KillAuraChecks checks) {
        this.killAuraChecks = checks;
    }

    /** KillAuraK (the bait) on this connection, or null when the client is not a native 1.8 client. */
    public AuraBaitChecks auraBaitChecks() {
        return auraBaitChecks;
    }

    void setAuraBaitChecks(AuraBaitChecks checks) {
        this.auraBaitChecks = checks;
    }

    /** KillAuraL (the guard clone) on this connection, or null when the client is not a native 1.8 client. */
    public GuardCloneChecks guardCloneChecks() {
        return guardCloneChecks;
    }

    void setGuardCloneChecks(GuardCloneChecks checks) {
        this.guardCloneChecks = checks;
    }

    GuardCloneService.Clone guardClone() {
        return guardClone;
    }

    void setGuardClone(GuardCloneService.Clone clone) {
        this.guardClone = clone;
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

    /** Any thread: earlier sessions' click windows; handed to AutoClickerF now or when it is attached. */
    void setLongTermClicks(long fast, long nearTight) {
        priorFastClickWindows = fast;
        priorNearTightClickWindows = nearTight;
        AutoClickerChecks clicker = autoClickerChecks;
        if (clicker != null) {
            clicker.setLongTermClicks(fast, nearTight);
        }
    }

    /** WallA on this connection (judged on the main thread), or null when the client is not a native 1.8 client. */
    public WallChecks wallChecks() {
        return wallChecks;
    }

    void setWallChecks(WallChecks checks) {
        this.wallChecks = checks;
    }

    /** WallB on this connection (judged on the network thread), or null when the client is not a native 1.8 client. */
    public EntityWallChecks entityWallChecks() {
        return entityWallChecks;
    }

    void setEntityWallChecks(EntityWallChecks checks) {
        this.entityWallChecks = checks;
    }

    long entitiesClearUntil() {
        return entitiesClearUntil;
    }

    void setEntitiesClearUntil(long nanos) {
        this.entitiesClearUntil = nanos;
    }

    /** The lag checks (Backtrack, FakeLag, Blink) on this connection, or null when the client is not a native 1.8 client. */
    /** InventoryWalkA on this connection, or null when the client is not a native 1.8 client. */
    public InventoryChecks inventoryChecks() {
        return inventoryChecks;
    }

    void setInventoryChecks(InventoryChecks checks) {
        this.inventoryChecks = checks;
    }

    /** CriticalsA/B/C on this connection, or null when the client is not a native 1.8 client. */
    public CriticalsChecks criticalsChecks() {
        return criticalsChecks;
    }

    void setCriticalsChecks(CriticalsChecks checks) {
        this.criticalsChecks = checks;
    }

    public LagChecks lagChecks() {
        return lagChecks;
    }

    void setLagChecks(LagChecks checks) {
        this.lagChecks = checks;
    }

    /** VelocityA/B on this connection (judged on the main thread), or null when the client is not a native 1.8 client. */
    public VelocityChecks velocityChecks() {
        return velocityChecks;
    }

    void setVelocityChecks(VelocityChecks checks) {
        this.velocityChecks = checks;
    }

    /** KeepSprintA and KeepSprintB on this connection (judged on the main thread), or null when the client is not a native 1.8 client. */
    public KeepSprintChecks keepSprintChecks() {
        return keepSprintChecks;
    }

    void setKeepSprintChecks(KeepSprintChecks checks) {
        this.keepSprintChecks = checks;
    }

    /** NoSlowA on this connection (judged on the main thread), or null when the client is not a native 1.8 client. */
    public NoSlowChecks noSlowChecks() {
        return noSlowChecks;
    }

    void setNoSlowChecks(NoSlowChecks checks) {
        this.noSlowChecks = checks;
    }

    /** SpeedA/B on this connection (judged on the main thread), or null when the client is not a native 1.8 client. */
    public SpeedChecks speedChecks() {
        return speedChecks;
    }

    void setSpeedChecks(SpeedChecks checks) {
        this.speedChecks = checks;
    }

    int heldSlot() {
        return heldSlot;
    }

    void setHeldSlot(int slot) {
        this.heldSlot = slot;
    }

    /** KnockbackDelayA on this connection, or null when the client is not a native 1.8 client. */
    public KnockbackDelayChecks knockbackDelayChecks() {
        return knockbackDelayChecks;
    }

    void setKnockbackDelayChecks(KnockbackDelayChecks checks) {
        this.knockbackDelayChecks = checks;
    }

    /** KnockbackDisplaceA on this connection, or null when the client is not a native 1.8 client. */
    public KnockbackDisplaceChecks knockbackDisplaceChecks() {
        return knockbackDisplaceChecks;
    }

    void setKnockbackDisplaceChecks(KnockbackDisplaceChecks checks) {
        this.knockbackDisplaceChecks = checks;
    }

    /** FastBreakA on this connection, or null when the client is not a native 1.8 client. */
    public FastBreakChecks fastBreakChecks() {
        return fastBreakChecks;
    }

    void setFastBreakChecks(FastBreakChecks checks) {
        this.fastBreakChecks = checks;
    }

    /** FastPlaceA/B on this connection, or null when the client is not a native 1.8 client. */
    public FastPlaceChecks fastPlaceChecks() {
        return fastPlaceChecks;
    }

    void setFastPlaceChecks(FastPlaceChecks checks) {
        this.fastPlaceChecks = checks;
    }

    /** ScaffoldA/B/C on this connection, or null when the client is not a native 1.8 client. */
    public ScaffoldChecks scaffoldChecks() {
        return scaffoldChecks;
    }

    void setScaffoldChecks(ScaffoldChecks checks) {
        this.scaffoldChecks = checks;
    }

    /** ClientA-D (brand, Forge mods, plugin channels) on this connection; every client has one. */
    public ClientChecks clientChecks() {
        return clientChecks;
    }

    void setClientChecks(ClientChecks checks) {
        this.clientChecks = checks;
    }

    /** InteractA-D on this connection, or null when the client is not a native 1.8 client. */
    public InteractChecks interactChecks() {
        return interactChecks;
    }

    void setInteractChecks(InteractChecks checks) {
        this.interactChecks = checks;
    }

    /** FlyA/FlyB on this connection (judged on the main thread), or null when the client is not a native 1.8 client. */
    public FlyChecks flyChecks() {
        return flyChecks;
    }

    void setFlyChecks(FlyChecks checks) {
        this.flyChecks = checks;
    }

    /** PhaseA/PhaseB on this connection (judged on the main thread), or null when the client is not native 1.8. */
    public PhaseChecks phaseChecks() {
        return phaseChecks;
    }

    void setPhaseChecks(PhaseChecks checks) {
        this.phaseChecks = checks;
    }

    /** PredictionA on this connection (predicted on the main thread), or null when the client is not native 1.8. */
    public PredictionChecks predictionChecks() {
        return predictionChecks;
    }

    void setPredictionChecks(PredictionChecks checks) {
        this.predictionChecks = checks;
    }

    /** Main thread: the player was in bed at {@code nanos} (the client puts itself on the bed, not by a move). */
    void markBed(long nanos) {
        bedNanos = nanos;
    }

    long bedNanos() {
        return bedNanos;
    }

    /** PingSpoofA/B on this connection, or null when the client is not a native 1.8 client. */
    public PingSpoofChecks pingSpoofChecks() {
        return pingSpoofChecks;
    }

    void setPingSpoofChecks(PingSpoofChecks checks) {
        this.pingSpoofChecks = checks;
    }

    /** LagScoreA on this connection, or null when the client is not a native 1.8 client. */
    public LagScoreChecks lagScoreChecks() {
        return lagScoreChecks;
    }

    void setLagScoreChecks(LagScoreChecks checks) {
        this.lagScoreChecks = checks;
    }

    /** CombatScoreA on this connection, or null when the client is not a native 1.8 client. */
    public CombatScoreChecks combatScoreChecks() {
        return combatScoreChecks;
    }

    void setCombatScoreChecks(CombatScoreChecks checks) {
        this.combatScoreChecks = checks;
    }

    /** BadPacketsA/B on this connection, or null when the client is not a native 1.8 client. */
    public BadPacketsChecks badPacketsChecks() {
        return badPacketsChecks;
    }

    void setBadPacketsChecks(BadPacketsChecks checks) {
        this.badPacketsChecks = checks;
    }

    /** AutoFishA on this connection, or null when the client is not a native 1.8 client. */
    public AutoFishChecks autoFishChecks() {
        return autoFishChecks;
    }

    void setAutoFishChecks(AutoFishChecks checks) {
        this.autoFishChecks = checks;
    }

    /** NukerA on this connection, or null when the client is not a native 1.8 client. */
    public NukerChecks nukerChecks() {
        return nukerChecks;
    }

    void setNukerChecks(NukerChecks checks) {
        this.nukerChecks = checks;
    }

    /** PacketOrderA/B on this connection, or null when the client is not a native 1.8 client. */
    public PacketOrderChecks packetOrderChecks() {
        return packetOrderChecks;
    }

    void setPacketOrderChecks(PacketOrderChecks checks) {
        this.packetOrderChecks = checks;
    }

    /** AutoBlockA/B on this connection, or null when the client is not a native 1.8 client. */
    public AutoBlockChecks autoBlockChecks() {
        return autoBlockChecks;
    }

    void setAutoBlockChecks(AutoBlockChecks checks) {
        this.autoBlockChecks = checks;
    }

    /** ChestStealerA/B on this connection, or null when the client is not a native 1.8 client. */
    public ChestStealerChecks chestStealerChecks() {
        return chestStealerChecks;
    }

    void setChestStealerChecks(ChestStealerChecks checks) {
        this.chestStealerChecks = checks;
    }

    /** Long-term combat counters of this session, or null when the client is not a native 1.8 client. */
    public CombatProfile combatProfile() {
        return combatProfile;
    }

    void setCombatProfile(CombatProfile profile) {
        this.combatProfile = profile;
    }

    /** CrasherA-D on this connection, or null when the client is not a native 1.8 client. */
    public CrasherChecks crasherChecks() {
        return crasherChecks;
    }

    void setCrasherChecks(CrasherChecks checks) {
        this.crasherChecks = checks;
    }

    /** AutoPotA/B on this connection, or null when the client is not a native 1.8 client. */
    public AutoPotChecks autoPotChecks() {
        return autoPotChecks;
    }

    void setAutoPotChecks(AutoPotChecks checks) {
        this.autoPotChecks = checks;
    }

    /** RefillA/B on this connection, or null when the client is not a native 1.8 client. */
    public RefillChecks refillChecks() {
        return refillChecks;
    }

    void setRefillChecks(RefillChecks checks) {
        this.refillChecks = checks;
    }

    /** FastEatA on this connection, or null when the client is not a native 1.8 client. */
    public FastEatChecks fastEatChecks() {
        return fastEatChecks;
    }

    void setFastEatChecks(FastEatChecks checks) {
        this.fastEatChecks = checks;
    }

    /** FastBowA on this connection, or null when the client is not a native 1.8 client. */
    public FastBowChecks fastBowChecks() {
        return fastBowChecks;
    }

    void setFastBowChecks(FastBowChecks checks) {
        this.fastBowChecks = checks;
    }

    /** RegenA on this connection, or null when the client is not a native 1.8 client. */
    public RegenChecks regenChecks() {
        return regenChecks;
    }

    void setRegenChecks(RegenChecks checks) {
        this.regenChecks = checks;
    }

    /** TowerA on this connection, or null when the client is not a native 1.8 client. */
    public TowerChecks towerChecks() {
        return towerChecks;
    }

    void setTowerChecks(TowerChecks checks) {
        this.towerChecks = checks;
    }

    /** HorseJumpA on this connection, or null when the client is not a native 1.8 client. */
    public HorseJumpChecks horseJumpChecks() {
        return horseJumpChecks;
    }

    void setHorseJumpChecks(HorseJumpChecks checks) {
        this.horseJumpChecks = checks;
    }

    /** AutoRespawnA on this connection, or null when the client is not a native 1.8 client. */
    public AutoRespawnChecks autoRespawnChecks() {
        return autoRespawnChecks;
    }

    void setAutoRespawnChecks(AutoRespawnChecks checks) {
        this.autoRespawnChecks = checks;
    }

    public TickBaseChecks tickBaseChecks() {
        return tickBaseChecks;
    }

    void setTickBaseChecks(TickBaseChecks checks) {
        this.tickBaseChecks = checks;
    }

    /** WTapA on this connection, or null when the client is not a native 1.8 client. */
    public WTapChecks wTapChecks() {
        return wTapChecks;
    }

    void setWTapChecks(WTapChecks checks) {
        this.wTapChecks = checks;
    }

    /** BlockHitA on this connection, or null when the client is not a native 1.8 client. */
    public BlockHitChecks blockHitChecks() {
        return blockHitChecks;
    }

    void setBlockHitChecks(BlockHitChecks checks) {
        this.blockHitChecks = checks;
    }

    /** HitSelectA on this connection, or null when the client is not a native 1.8 client. */
    public VelocityHitChecks velocityHitChecks() {
        return velocityHitChecks;
    }

    void setVelocityHitChecks(VelocityHitChecks checks) {
        this.velocityHitChecks = checks;
    }

    public HitSelectChecks hitSelectChecks() {
        return hitSelectChecks;
    }

    void setHitSelectChecks(HitSelectChecks checks) {
        this.hitSelectChecks = checks;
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
    public AutoClickerChecks autoClickerChecks() {
        return autoClickerChecks;
    }

    void setAutoClickerChecks(AutoClickerChecks checks) {
        this.autoClickerChecks = checks;
        checks.setLongTermClicks(priorFastClickWindows, priorNearTightClickWindows);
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

    /** The names this client sees other players under; network thread only (anti-ESP). */
    Pseudonyms pseudonyms() {
        return pseudonyms;
    }

    /**
     * Whether this client sees pseudonyms instead of other players' names. Fixed when the connection logs in, so
     * one client never mixes real names and pseudonyms (its teams and scores would stop matching).
     */
    boolean spoofNames() {
        return spoofNames;
    }

    void setSpoofNames(boolean value, Pseudonyms pseudonyms) {
        this.pseudonyms = pseudonyms;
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

    private void rebuildSink() {
        ReplayRecorder r = replay;
        ConnectionEvents base = r == null ? context : new ConnectionEventsTee(r, context);
        ConnectionEvents t = traceSink;
        sink = t == null ? base : new ConnectionEventsTee(t, base);
    }

    void markFlag(long nanos) {
        lastFlagNanos = nanos;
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
        int n = transactionCounter.getAndIncrement() & 0x7FFFFFFF;
        short id = (short) -(1 + n % 32767);
        user.sendPacket(new WrapperPlayServerWindowConfirmation(0, id, false));
    }

    /**
     * Main thread, every tick: now and then (every {@value #CANARY_MIN_TICKS}-{@value #CANARY_MAX_TICKS} ticks, at
     * random) writes a canary for BadPacketsQ: an {@code S32} with the next own id, but accepted. The 1.8.9 client
     * reads and ignores it; a client that makes its own transaction answers answers it. 1.8 clients only (ViaVersion
     * turns {@code S32} into pings for 1.17+).
     */
    void sendCanary() {
        if (!inWorld || !nativeClient || --canaryCountdown > 0) {
            return;
        }
        canaryCountdown = CANARY_MIN_TICKS
                + java.util.concurrent.ThreadLocalRandom.current().nextInt(CANARY_MAX_TICKS - CANARY_MIN_TICKS + 1);
        int n = transactionCounter.getAndIncrement() & 0x7FFFFFFF;
        short id = (short) -(1 + n % 32767);
        user.sendPacket(new WrapperPlayServerWindowConfirmation(0, id, true));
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
     * only every 2 s. The answers are dropped before the server sees them.
     */
    void probe(long now, boolean silent, boolean steady) {
        long last = lastFlyingNanos;
        if (!inWorld || last < 0 || now - last > PROBE_MAX_SILENCE_MS * 1_000_000L) {
            return;
        }
        long since = now - lastProbeNanos;
        boolean due = silent && now - last >= PROBE_SILENCE_MS * 1_000_000L && since >= PROBE_EVERY_MS * 1_000_000L
                || steady && since >= PROBE_STEADY_MS * 1_000_000L;
        if (!due) {
            return;
        }
        lastProbeNanos = now;
        long id = PROBE_ID_BASE - (probeCounter.getAndIncrement() & 0xFFFFF);
        synchronized (probes) {
            probes[probeNext] = id;
            probeNext = (probeNext + 1) % PROBE_CAPACITY;
        }
        user.sendPacket(new WrapperPlayServerKeepAlive(id));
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
