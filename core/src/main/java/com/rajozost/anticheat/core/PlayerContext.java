package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackCharge;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.check.fastbreak.BreakSpeed;
import com.rajozost.anticheat.core.latency.CalmJitter;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.TickRate;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.ClientSpeed;
import com.rajozost.anticheat.core.movement.LegacyBlocks;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.self.ClientBorder;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.self.StaleUse;
import com.rajozost.anticheat.core.tracking.EntityTracker;
import com.rajozost.anticheat.core.tracking.Generation;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.core.tracking.MobHulls;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.PutBacks;
import com.rajozost.anticheat.core.tracking.RidingTracker;
import com.rajozost.anticheat.core.tracking.IdleSkips;
import com.rajozost.anticheat.core.tracking.SkipClock;
import com.rajozost.anticheat.core.tracking.SkippedTicks;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.LowPrecisionVelocity;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.UseRotations;
import com.rajozost.anticheat.core.version.ViaSettings;
import com.rajozost.anticheat.geometry.Aabb;

import java.util.UUID;

/**
 * Everything the anti-cheat knows about one connection. Single writer: every {@link ConnectionEvents} method must be
 * called on the connection's network thread, in wire order. Other threads may only read values documented as safe.
 *
 * <h2>Attack timing</h2>
 * An attack ({@code C02}) is sent during client tick k, before the flying packet that ends tick k. Its geometry needs
 * the rotation from that flying packet, so attacks are queued and resolved when it arrives, before the tracked
 * entities are advanced by that tick.
 *
 * <h2>Packet order facts</h2>
 * Each attack also records where it sat in the inbound stream ({@link AttackResult#swung},
 * {@link AttackResult#afterEntityAction}, and the transaction and teleport answers seen when it arrived). A 1.8.9
 * client sends {@code C0A} then {@code C02} from {@code clickMouse}, all sneak/sprint {@code C0B}s later in the tick
 * from {@code onUpdateWalkingPlayer}, and transaction and teleport answers only from the packet handlers at the start
 * of a frame, never inside a tick (docs/reference/client-1.8.9.md T4, M3, P1, P2). These are facts for checks, not
 * verdicts.
 */
public final class PlayerContext implements ConnectionEvents {

    /** {@code S08} relative flags of yaw and pitch (1.8: Y_ROT 0x08, X_ROT 0x10). */
    public static final int RELATIVE_YAW = 0x08;
    public static final int RELATIVE_PITCH = 0x10;
    /** {@code S1C} flag byte: the player uses an item ({@code Entity.setEating}). */
    private static final int FLAG_USING_ITEM = 0x10;
    /** X (1), Y (2) and Z (4) bits of the S08 relative-flags field. */
    public static final int RELATIVE_POSITION = 0x07;
    /** C07 actions START_DESTROY_BLOCK, ABORT_DESTROY_BLOCK, STOP_DESTROY_BLOCK. */
    private static final int DIG_START = 0;
    private static final int DIG_ABORT = 1;
    private static final int DIG_FINISH = 2;
    /** {@code C07} actions that drop the held item (Q with and without Ctrl). */
    /** {@code C07} action when the client stops using an item (sword block, bow, food). */
    private static final int DIG_RELEASE_USE_ITEM = 5;
    /** Window slots of the hotbar in the player's own inventory window (window 0). */
    private static final int HOTBAR_FIRST_SLOT = 36;
    /** {@code C0E} mode 2: swap the hovered slot with the hotbar slot {@code button} (number keys). */
    private static final int CLICK_MODE_SWAP = 2;
    /** {@code C0E} mode 3: copy the slot's stack to the cursor (middle click in creative). */
    private static final int CLICK_MODE_CLONE = 3;
    /** {@code C0E} mode 6: collect the cursor's item from every slot (double click). */
    private static final int CLICK_MODE_COLLECT = 6;
    /** Off hand slot of a 1.9+ client's own inventory window. */
    private static final int OFFHAND_SLOT = 45;
    private static final int HOTBAR_LAST_SLOT = 44;
    /** C08 face of an item use without a block; it does not swing. */
    private static final int USE_ITEM_FACE = 255;
    /** blockHitDelay (5) plus one tick of packet order slack. */
    private static final int DIG_SWING_TICKS = 6;

    private final UUID uuid;
    private final String name;
    private final LatencyTracker latency = new LatencyTracker();
    private final SelfState self = new SelfState();
    /** Both trackers are ticked one after the other on the connection thread, so they build branches in one place. */
    private final Generation branchScratch = new Generation();
    private final EntityTracker entities = new EntityTracker(branchScratch);
    /** Mobs of a {@link MobSizes#tracked} type, for Reach/Hitbox on mobs (players stay in {@link #entities}). */
    private final EntityTracker mobs = new EntityTracker(branchScratch);
    /** Players shown only to this client ({@link #decoys}). */
    private final EntityTracker decoys = new EntityTracker(branchScratch);
    /** Fireballs as the client moves them (AntiFireball); empty storage until one is spawned. */
    private final Fireballs fireballs = new Fireballs();
    /** Time of the last {@code traceSelfState}: spawns written with it start a trace or replay segment. */
    private long snapshotNanos = Long.MIN_VALUE;
    /**
     * Traces before {@code traceEntityView}: how far the client may show an entity the trace starts with from its
     * server position, in blocks (half the box). About the lag of a moving player's view: 3 interpolation ticks and a
     * few in flight at a sprint-jump.
     */
    static final double SNAPSHOT_VIEW_HORIZONTAL = 1.5D;
    static final double SNAPSHOT_VIEW_VERTICAL = 1.0D;
    /** Mobs of a tracked type beyond {@link #MAX_MOBS}: the box of their server positions only (ReachB). */
    private final MobHulls mobHulls = new MobHulls(MAX_MOB_HULLS);
    /** Most mobs given the full model at once per viewer; spawns beyond it are kept as a box ({@link MobHulls}). */
    static final int MAX_MOBS = 96;
    /** Mobs beyond {@link #MAX_MOBS} kept as a box each; beyond this, the rest of a mob farm is not judged. */
    static final int MAX_MOB_HULLS = 1024;
    private final GameModeTracker gameMode = new GameModeTracker();
    /** The world border as the client has it at each tick (S44), for the prediction world. */
    private final ClientBorder border = new ClientBorder();
    private final RidingTracker riding = new RidingTracker();
    private final double[] dismountScratch = new double[6];
    private int selfEntityId = -1;
    private double lastAttackPointExcess = Double.NaN;
    /** The player whose pick a click of the next tick is tested against ({@link #probePick}), or -1. */
    private int pickProbe = -1;
    private boolean clickPickedProbe;
    private double lastInteractExcess = Double.NaN;
    private boolean lastInteractQueued;
    private final ContextListeners listeners = new ContextListeners();
    private final AttackQueue attacks = new AttackQueue(this, latency, self, entities, mobs, gameMode, listeners);
    /** A 1.9+ client's attack charge at each attack (1.8 and 1.7 have none). */
    private final AttackCharge charge = new AttackCharge();
    private final TeleportQueue teleports = new TeleportQueue(this, latency, self, listeners);
    private long clientPackets;
    private final TransactionAnswers answers = new TransactionAnswers();
    /** Own transaction written before the last respawn: until a later one is answered, the client may still ride. */
    private long ridingResetSeq = -1;
    /** An S07 the client has not certainly processed yet, written after transaction {@code respawnSeq}. */
    private boolean respawnPending;
    private int respawnsPending;
    private long respawnSeq = -1;
    /** {@link #serverRespawnKeeps} for the next S07, and what every S07 not certainly processed keeps. */
    private int nextRespawnKeeps = RESPAWN_KEEPS_ALL;
    private int respawnKeeps = RESPAWN_KEEPS_ALL;
    private static final int RESPAWN_KEEPS_ALL = -1;
    /** Whose keys the last {@link #clientInput} since that S07 shows: none came, one of the two players', the new one's. */
    private byte respawnInput;
    private static final byte INPUT_NONE = 0;
    private static final byte INPUT_EITHER = 1;
    private static final byte INPUT_NEW = 2;
    /** Ticks since the client made its player entity (join, respawn) that showed no movement of it; -1 after the first. */
    private int loadingTicks = -1;
    /** For at most how many ticks after the join a proxy may still name the version (its 2 s in {@code ClientVersions}). */
    static final int LATE_VERSION_TICKS = 40;
    /** {@link #clientVersion} was reported; never for a 1.8.9 client. */
    private boolean versionNamed;
    /** Since the join no version was named: the client may be one that loads its world ({@link #LATE_VERSION_TICKS}). */
    private boolean versionOpen;

    /**
     * Downlink jitter a fresh view allows on top of the floor at least: only updates written longer ago than floor +
     * this (or the player's own calm jitter, if larger) count as ones the client should already have shown.
     * Simulator (BacktrackWindowSimulationTest) and every legit trace with a floor of at most 80 ms: 0 hits outside.
     */
    public static long freshToleranceNanos = 30_000_000L;
    /**
     * Most a player's own calm jitter ({@link CalmJitter}) may widen the fresh view's cutoff beyond the floor, so a
     * client that holds packets while calm cannot open the window further. Also the most a slow line's window grows
     * while its calm jitter is unknown ({@link #highFloorUnknownWindowPerFloor}).
     */
    public static long maxCalmAllowanceNanos = 1_000_000_000L;
    /**
     * The window beyond the floor while the player's calm jitter is not known yet (fewer than 10 calm seconds in the
     * last minute, e.g. fighting right after joining): the benefit of the doubt for a lossy line (legit Clumsy Drop 4 %,
     * delta002: a 185 ms retransmission hold in a fight).
     */
    public static long unknownWindowNanos = 200_000_000L;
    /**
     * A floor above this is a slow line (or Clumsy), where holds grow with the round trip (TCP resends a lost segment
     * after a round trip plus its variance). Its window is at least {@link #highFloorWindowPerFloor} times the floor,
     * and while its calm jitter is unknown it grows from {@link #unknownWindowNanos} with the floor
     * ({@link #highFloorUnknownWindowPerFloor}). Until 2026-12-06 BacktrackE did not judge such lines at all, until
     * 2026-12-20 not before their calm jitter was known.
     */
    public static final long highFloorNanos = 80_000_000L;
    /**
     * A slow line's window while its calm jitter is unknown: {@link #unknownWindowNanos} plus this per unit of floor
     * above {@link #highFloorNanos}, at most {@link #maxCalmAllowanceNanos}. Continuous at 80 ms, so a constant delay
     * just over it gains nothing (review 2026-12-20: there was no fresh view at all, every hold of a client fighting
     * from the start on a floor over 80 ms passed). Legit Clumsy lag 75 with 3 % drop (floor 163 ms) holds up to 871 ms
     * in its first fights (window 905 ms); twice the floor refused 19 of its hits, five times one.
     */
    public static double highFloorUnknownWindowPerFloor = 8.5D;
    /**
     * Least window on a slow line, per unit of floor. Smallest that keeps every legit trace: 0.25 refuses one hit of
     * delta002 on Clumsy lag 75 (floor 160 ms, calm jitter 48 ms, held 98 ms).
     */
    public static double highFloorWindowPerFloor = 0.5D;
    /** A fresh client may still be interpolating towards targets written this long before its cutoff. */
    public static long interpolationNanos = 100_000_000L;
    private final ServerRotations serverRotations = new ServerRotations();

    // Camera packets (S43) onto another entity: transaction sequence written before the latest one.
    private long cameraAwaySeq = Long.MIN_VALUE;
    // S39 abilities: the latest flags and, until the client answered past them, the ones before.
    private int abilityFlags;
    private int abilityFlagsBefore;
    private long abilitySeq = -1;
    /** PingSpoofE: the server-list ping before the join, and when it was measured; -1 when unknown. */
    private long statusRttNanos = -1L;
    /** PingSpoofF: the keep-alive round trip before JoinGame; -1 when unknown. */
    private long joinRttNanos = -1L;
    private long statusAtNanos;
    private int cameraEntityId = -1;
    private boolean cameraAwayThisTick;

    private final WindowState window = new WindowState();
    /** Sequence written before the last packet that moved the player from the server (velocity, explosion, S08). */
    private long serverMotionSeq = Long.MIN_VALUE;
    private int newEntities;
    /** Own velocities written ({@code S12} for this player, {@code S27}). */
    private long serverMotions;
    /** When the last velocity or explosion for this player was written ({@code nanos} of its event). */
    private long serverMotionNanos = Long.MIN_VALUE;
    /**
     * Teleport answers after which the client's terrain screen is closed ({@link #terrainScreenMayBeOpen()}). The
     * session starts after JoinGame, so the screen may be open until the first answer.
     */
    private long terrainClosedAt = 1L;
    private final LifeState life = new LifeState();
    private long attacksWithoutSwing;
    /** A C0A arrived and nothing has broken the vanilla C0A, (C09,) C02 order since (flying, C0B, C07, C08, a C02). */
    private boolean swingArmed;
    /**
     * 1.9+ ({@link Protocols#swingsAfterAttack}): an attack arrived and waits for the swing that must follow it as the
     * next packet; {@link #clientPackets} at it, and packets since that may come between (see {@link #swingFollows}).
     */
    private boolean swingDue;
    private long swingDuePacket;
    private long swingDuePassed;
    private boolean swingDueQueued;
    private int swingDueTarget;
    private int noSwingTarget = -1;
    /** Ticks the client may have run without a flying packet before the last one (0: its span was one tick). */
    private int skippedBeforeTick;
    /** {@link #maySkipBeforeTick()}. */
    private int maySkipBeforeTick;
    /** {@link #oneTick}. */
    private boolean oneTick;
    /** {@link #likelyGap}: whether the last tick-ending flying packet moved the player too far for it to skip the next. */
    private boolean sliding;
    private boolean slidBefore;
    /**
     * Tick-ending flying packets still to come whose spans are not proven one tick: a client named one that skips ticks
     * after the join (its ViaVersion is on a proxy) was followed as one that never does, so neither the bounds nor what
     * the checks remember of its last ticks can be trusted before {@link SkippedTicks} has its window.
     */
    private int unprovenSpans;
    /** Swing packets ({@code C0A}) so far. */
    private long swings;
    /** A sneak/sprint C0B arrived in the current client tick. */
    private boolean entityActionThisTick;
    /** Left clicks (arm swings that are not part of digging or placing) since the previous tick-ending flying. */
    private int clicksThisTick;
    /** {@link #leftClicksThisTick()}, set at the flying packet that ends the span. */
    private int leftClicksThisTick;
    /** Attack packets since the previous tick-ending flying. */
    private int attacksThisTick;
    private int hiddenAttacksThisTick;
    /** {@link #clientUseRotation} packets that may have been the only flying packet of their tick. */
    private long useTicks;
    private long stillUseRotations;
    /** {@link #useTicks} counted since the previous tick-ending flying packet. */
    private boolean useTickThisTick;
    /** The last use rotation differs from the last flying packet's, and no flying packet came since. */
    private boolean useLook;
    private float useLookYaw;
    private float useLookPitch;
    private boolean tickEnd;
    /** {@link #clientInput}: the keys ({@code InputKeys}) held, whether they are reported, and the packets so far. */
    private int inputKeys;
    /** {@link #inputKeysThroughout}: the keys of every input state since the last tick-ending flying packet (AND). */
    private int inputKeysThroughout;
    private boolean inputReported;
    /** The keys came from the player before or after a respawn that keeps none: known again with the next input. */
    private boolean inputUnsure;
    private long inputPackets;
    /** {@link #clientViaSettings}: ViaVersion on this server's options ({@code ViaSettings} bits). */
    private int viaSettings = ViaSettings.DEFAULTS;
    private boolean viaSettingsReported;
    /** Ticks a client that skips idle ticks may have run without a flying packet ({@link #coverSkippedTicks}). */
    private final SkippedTicks skippedTicks = new SkippedTicks();
    /** Acknowledged sequence at the last simulated entity tick: where a skipped tick since then can start. */
    private long ackedAtEntityTick;
    /** Acknowledged sequence when the last flying packet with a position came. */
    private long ackedAtLastPosition = Long.MIN_VALUE;
    /** Movement-speed attribute of the server's last {@code S20} and of the one before ({@link IdleSkips}). */
    private double moveAttribute = ClientSpeed.DEFAULT_BASE;
    private double moveAttributeBefore = ClientSpeed.DEFAULT_BASE;
    private boolean selfFlagsReported;
    /** Item uses the server goes on with behind an attack, and its own flag for them ({@link #serverUsesItem()}). */
    private final StaleUse staleUse = new StaleUse();
    /**
     * {@code PlayerControllerMP.isHittingBlock}: set by a START, cleared by ABORT and FINISH. clickBlock leaves it as it
     * was when it breaks the block at once (creative, or hardness 0: grass, flowers, torches) and sends no ABORT later.
     */
    private boolean digging;
    /** A START waits for its {@link #digTarget}; {@link #digging} before it. */
    private boolean startPending;
    private boolean diggingBeforeStart;
    /** {@link #clientPackets} of the last C07 ABORT. */
    private long abortPacket = -1;
    /** {@link #clientPackets} of the last C09, and of the last C09 a hidden attack directly followed. */
    private long slotPacketCount = -1;
    private long hiddenSyncedSlot = -1;
    /** Client ticks since the last digging packet; swings this close to one are block hits, not clicks. */
    private int ticksSinceDig = Integer.MAX_VALUE;
    private boolean placeSwingPending;
    /** {@link #clientPackets} of the last {@code C0A}. */
    private long swingPacket = -1L;
    /**
     * {@link #clientPackets} of a 1.9+ item use ({@code C08} face 255): a swing directly after it is the use's
     * ({@code startUseItem}: a use that succeeds swings, e.g. a snowball held down every 4 ticks), not a click.
     */
    private long useSwingPacket = -1L;
    /** What the next C08 item use does ({@link #traceItemUse}), or {@link #USE_UNKNOWN}. */
    private int nextUseKind = USE_UNKNOWN;
    /** The item last used is the off hand's ({@link #clientOffhand}). */
    private boolean offhandUse;
    /** The held item of the next and of the current C08 item use ({@link #traceUsedItem}), -1 if not known. */
    private int nextUsedItem = -1;
    private int nextUsedData;
    private int usedItem = -1;
    private int usedData;
    /** Hotbar slot the client holds as of the last C09/S09 in wire order, or -1 before the first one. */
    private int heldSlot = -1;
    private long dropSeq = -1;
    /** The transactions written before the last packet that may have changed the stack in hand, and before the last S09. */
    private long handSeq = -1;
    private long serverSlotSeq = -1;
    /** Sequence written before the last S01 or S07: the client's new player starts in slot 0. */
    private long newPlayerSeq = -1;
    /** {@code FoodStats.needFood}: below it. */
    private static final int FULL_FOOD = 20;
    /** The last food level written (S06), -1 for none, and the transaction before the one that made a full client hungry. */
    private int foodSent = -1;
    private long hungrySeq = -1;
    /** The slot the client reported before the one an S09 gave it, and the tick of that report. */
    private int echoFrom = -1;
    /** The slot the client held before the S09s on their way to it. */
    private int slotBefore = -1;
    /** The slot of the last S09 until the client reports it (a C09 already on its way overwrites {@link #heldSlot}). */
    private int serverSlot = -1;
    private long echoTick = -2L;
    /**
     * The hotbar slots of the {@code S2F}s the client has not certainly processed, oldest first, each with the
     * transaction written before it. {@code slotChangeLost}: that of the newest one the ring had no room for.
     */
    private static final int SLOT_CHANGES = 32;
    private final int[] slotChanged = new int[SLOT_CHANGES];
    private final long[] slotChangeSeq = new long[SLOT_CHANGES];
    private int slotChangeHead;
    private int slotChangeCount;
    private long slotChangeLost = -1;
    /**
     * The slot of the client's last {@code C09}, raw, as {@code PlayerControllerMP.currentPlayerItem} holds it, or -1
     * while unknown (after a join, which traces also write mid-session).
     */
    private int lastSlotPacket = -1;
    /** Valid during {@link FlagCause#HELD_ITEM} callbacks: the {@code C09} repeated the previous one. */
    private boolean slotRepeated;
    /** Valid during {@link FlagCause#HELD_ITEM} callbacks: the slot of that {@code C09}, raw (may be outside 0-8). */
    private int slotPacket = -1;
    /** Valid during {@link TickListener} callbacks: the tick-ending flying packet carried a rotation. */
    private boolean tickHadLook;
    /** The tick's flying packet had the shape of a use rotation ({@link UseRotations#candidate}) no use followed. */
    private boolean tickMaybeUse;
    private boolean tickStatusOnly;
    /** The tick's position proves that no tick was skipped before it ({@link #movedTooFarForSkip}). */
    private boolean movedEveryTick;
    /** A C0A arrived since the previous flying packet. */
    private boolean swungThisTick;
    /** Valid during {@link TickListener} callbacks: a C0A arrived in the tick that just ended. */
    private boolean swungInTick;
    /**
     * ViaVersion (1.16+, {@code cancel-swing-in-inventory}) drops arm swings while a window the server opened is open in
     * its own view: from the {@code S2D} it wrote until an {@code S2E} or {@code C0D}, before the client may even have
     * processed it. Live, latched for the tick ({@link #swingDropThisTick}), and the latch of the tick that ended.
     */
    private boolean translatorWindowOpen;
    private boolean swingDropThisTick;
    private boolean swingDropInTick;
    /**
     * Packet order (BadPacketsJ): the first in-tick action packet since the last tick-ending flying packet, with the
     * acknowledged transaction and teleport answer count at its arrival; and, during tick listeners, the action
     * that turned out to be sent after its tick's flying packet ({@link #postActionThisTick()}).
     */
    private int orderKind = -1;
    /** {@link #clientPackets} at the last window click of a 1.20.5-1.21.4 client; the translator's answer follows it. */
    private long translatorAnswerDue = Long.MIN_VALUE;
    private int translatorAnswerWindow;
    private volatile int protocol = 47;
    /** The server's protocol ({@link #serverVersion}); 47 for 1.8.8. Set before any packet, read when checks attach. */
    private volatile int serverProtocol = Protocols.V1_8;
    private ModernSelf modernSelf;
    /** Null for a client that is never put back ({@link Protocols#putsBack}). */
    private PutBacks putBacks;
    /** A modern server's rotations without a teleport; null on a 1.8.8 server. */
    private ServerTurns turns;
    /** A modern server's tick rate as this client has it; null until the server sends one (1.8.8 never does). */
    private TickRate tickRate;
    /** Action packets ({@code ORDER_*}) since the previous tick-ending flying packet. */
    private int actionsThisTick;
    private long orderAcked;
    private long orderAnswers;
    private int postActionThisTick = -1;
    /** First world action ({@code WORLD_*}) of this span sent while the client was certainly dead, or -1. */
    private int deadActionThisTick = -1;
    /** Flags of a {@code C13} sent this span while the client certainly could not fly, or -1. */
    private int illegalAbilitiesThisTick = -1;
    /**
     * The last C07 START, ABORT or FINISH (any game mode, also a START that broke the block at once), or -1 while it is
     * not known: before the first one of the session (a trace or registration that began mid-game, or a new controller
     * after a join, may follow one it did not see).
     */
    private int lastDig = -1;
    private final ResumedDig resumedDig = new ResumedDig();
    private final LeftClicks leftClicks = new LeftClicks();
    /** {@link #clientPackets} at the last {@code C07} drop of a 1.9+ client; -1 for none. */
    private long dropPacket = -1L;
    /** A C07 ABORT ({@code 1}) or FINISH ({@code 2}) sent this span that no dig of the client allows, or -1. */
    private int strayDigThisTick = -1;
    /** AntiFireball: this tick's judged hits on large fireballs and the worst of them (AttackQueue.judgeFireball). */
    private int fireballHitsThisTick;
    private double fireballReachExpansion;
    private double fireballRayDistance;
    private double fireballReachLimit;
    /** AntiFireball: the type of a fireball the mouse-over cannot pick that was hit this tick, or -1. */
    private int unpickableHitThisTick = -1;
    /** Teleport answers matched by the previous tick-ending flying packet ({@link #teleportedAfterPick}). */
    private long answersAtTickEnd;
    /** The acknowledged sequence from which on a tick may be hidden: at the first teleport answer since then. */
    private long ackedAtAnswer;

    public PlayerContext(UUID uuid, String name) {
        this.uuid = uuid;
        this.name = name;
    }

    /** Receives a callback at the end of every client tick (after attacks of that tick were resolved). */
    /** World actions a 1.8.9 client cannot make while a screen is open; see {@link #windowWorldAction()}. */
    public static final int WORLD_ATTACK = 1;
    public static final int WORLD_SWING = 2;
    public static final int WORLD_DIG = 3;
    public static final int WORLD_USE = 4;
    /** A right click on an entity ({@code C02} INTERACT/INTERACT_AT); only reported by {@link #deadActionThisTick()}. */
    public static final int WORLD_INTERACT = 5;

    public interface TickListener {
        void onClientTick(PlayerContext player, long nanos);
    }

    /**
     * Receives every answer to an own transaction that advanced the acknowledged sequence, with that sequence and its
     * round trip. Called after {@link LatencyTracker} has updated, so {@code latency().ackedSequence() == sequence}.
     */
    public interface TransactionListener {
        void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos);

        /**
         * An answer a vanilla client never gives: {@code skipped} pending transactions passed over, or
         * {@link LatencyTracker#UNKNOWN_ANSWER} for an answer to none that is pending. Called before
         * {@link #onTransactionAck} for the same answer.
         */
        default void onTransactionAnomaly(PlayerContext player, int skipped, short actionId, long nanos) {
        }

        /**
         * A {@code C0F} the 1.8.9 client never sends, whatever its timing: one of the {@code ANSWER_*} kinds. The
         * client answers only an {@code S32} that was not accepted, for window 0 or its open window, and always
         * with {@code accepted = true} ({@code NetHandlerPlayClient.handleConfirmTransaction}).
         */
        default void onImpossibleAnswer(PlayerContext player, int kind, int windowId, short actionId, long nanos) {
        }
    }

    /** {@link TransactionListener#onImpossibleAnswer}: answered an own canary ({@code S32} with accepted = true). */
    public static final int ANSWER_CANARY = 1;
    /** {@link TransactionListener#onImpossibleAnswer}: an answer with {@code accepted = false}. */
    public static final int ANSWER_NOT_ACCEPTED = 2;
    /** {@link TransactionListener#onImpossibleAnswer}: answered a server transaction it was never asked to answer. */
    public static final int ANSWER_UNASKED = 3;

    /**
     * Receives every {@code S15-S18} move and {@code S18} teleport of a tracked player, on the thread that writes it,
     * after the tracker has applied it ({@code entities().get(entityId).serverX()} is the new position).
     * {@code seqBefore} is the last own transaction written before the packet.
     */
    public interface EntityMoveListener {
        void onEntityMove(PlayerContext player, int entityId, long seqBefore, long nanos);
    }

    public void addTransactionListener(TransactionListener listener) {
        listeners.transaction.add(listener);
    }

    /**
     * Receives every answer to a keep-alive the server wrote (its own or the anti-cheat's probes), with its round trip.
     * The 1.8.9 client answers keep-alives on its network thread, not in a game frame.
     */
    public interface KeepAliveListener {
        void onKeepAliveAck(PlayerContext player, long rttNanos, long nanos);

        /** A keep-alive answer whose id matches no pending keep-alive. */
        default void onUnknownKeepAlive(PlayerContext player, long id, long nanos) {
        }

        /**
         * A keep-alive is still unanswered although the client answered {@code later} transactions written after it (see
         * {@link LatencyTracker#ignoredKeepAlive()}).
         */
        default void onIgnoredKeepAlive(PlayerContext player, long later, long nanos) {
        }
    }

    public void addKeepAliveListener(KeepAliveListener listener) {
        listeners.keepAlive.add(listener);
    }

    /**
     * Receives what the server sets on this player's own motion, on the network thread when the packet is written
     * ({@code latency().sentSequence()} is the transaction written before it). Packets for other entities and those
     * that arrive before {@code S01 JoinGame} are not passed on.
     */
    public interface MotionListener {
        /** {@code S12} for this player: the client replaces its motion with {@code x, y, z} (blocks per tick). */
        void onServerVelocity(PlayerContext player, double x, double y, double z);

        /** {@code S27}: the client adds {@code x, y, z} to its motion. */
        void onServerExplosion(PlayerContext player, double x, double y, double z);

        /** {@code S1D}/{@code S1E} for this player; {@code amplifier} is -1 when the effect is removed. */
        void onServerEffect(PlayerContext player, int effectId, int amplifier);

        /**
         * {@code S20} for this player's movement speed: the client replaces the attribute's base and all its
         * modifiers with these (see {@link ConnectionEvents#serverMovementSpeed}). The arrays are the caller's.
         */
        default void onServerMovementSpeed(PlayerContext player, double base, long[] uuidMost, long[] uuidLeast,
                                           double[] amounts, int[] operations) {
        }

        /**
         * {@code S39} for this player: the client sets {@code isFlying} (flag 2) and the fly speed when it processes
         * it ({@code NetHandlerPlayClient.handlePlayerAbilities}); {@code latency().sentSequence()} is the transaction
         * written before it.
         */
        default void onServerAbilities(PlayerContext player, int flags, float flySpeed) {
        }

        /**
         * {@code C13}: the client started (flag 2) or stopped flying in the tick whose flying packet comes next
         * ({@code EntityPlayerSP.sendPlayerAbilities}: a double jump before the move, a landing after it).
         */
        default void onClientAbilities(PlayerContext player, int flags) {
        }

        /**
         * {@code S1C} for this player's flag byte ({@link ConnectionEvents#serverSelfFlags}): the client overwrites its
         * sprint flag with bit 8 when it processes it; {@code latency().sentSequence()} is the transaction written
         * before it.
         */
        default void onServerSelfFlags(PlayerContext player, int flags) {
        }
    }

    /**
     * Receives every client packet after which the server may change this player's own entity flags (sneaking,
     * sprinting, using an item), on arrival: {@code latency().sentSequence()} is the transaction written before it.
     * The server echoes a changed flag byte to the player itself ({@code S1C}, {@code sendToTrackingAndSelf}), which
     * overwrites the client's own sprint flag with the server's. An attack counts too: a sprinting hit that deals
     * damage makes the server stop the player's sprint itself ({@code EntityHuman.attack}).
     */
    public interface FlagListener {
        /** {@code target}: the attacked entity for {@link FlagCause#ATTACK}, otherwise -1. */
        void onFlagPacket(PlayerContext player, FlagCause cause, int target);
    }

    /** What may have changed the server's flags; see {@link FlagListener}. */
    public enum FlagCause {
        ATTACK, START_SPRINTING, STOP_SPRINTING, SNEAKING, USE_ITEM, RELEASE_ITEM, HELD_ITEM
    }

    public void addFlagListener(FlagListener listener) {
        listeners.flag.add(listener);
    }

    private long flagNanos;

    /** Valid during {@link FlagListener} callbacks: when the packet arrived. */
    public long flagNanos() {
        return flagNanos;
    }

    private void flagPacket(long nanos, FlagCause cause, int target) {
        flagNanos = nanos;
        for (FlagListener listener : listeners.flag) {
            try {
                listener.onFlagPacket(this, cause, target);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /**
     * Receives the start and possible end of the client's item use (sword block, bow, food, potion), on arrival. The
     * 1.8.9 client starts using its item in the tick it sends {@code C08} with face 255, and stops when it sends
     * {@code C07 RELEASE_USE_ITEM} or {@code C09}, drops the item, or the stack in its hand is replaced by the server
     * ({@code EntityPlayer.onUpdate} compares the stack by identity). Food, potions and milk also stop when the server
     * says they are finished ({@code S19} status 9), which is not reported here.
     */
    public interface ItemUseListener {
        /** {@code C08} with face 255; {@code kind} is one of {@link ConnectionEvents#USE_UNKNOWN} ... USE_UNCLEAR. */
        void onItemUse(PlayerContext player, int kind);

        /** As above with the packet's arrival time, for a check that measures time. */
        default void onItemUse(PlayerContext player, int kind, long nanos) {
            onItemUse(player, kind);
        }

        /**
         * The client stops, or may have stopped, using its item. {@code fromServer}: a server packet that the client
         * processes later ({@code latency().sentSequence()} is the transaction written before it), so an item use that
         * arrives before the client answered the next transaction may still be ended by it.
         */
        void onItemUseEnd(PlayerContext player, boolean fromServer);

        /**
         * A server packet changed a stack that may be the one in hand: a slot of another window (which holds the hotbar at
         * indices of its own), or of the hotbar while the slot in hand is not known. The use may go on after it.
         */
        default void onItemUseMayEnd(PlayerContext player) {
            onItemUseEnd(player, true);
        }

        /** The use the last end stopped may go on after all: the client is back in the slot an {@code S09} took it from. */
        default void onItemUseMayGoOn(PlayerContext player) {
        }

        /**
         * The server wrote an {@code S09}, also one to the slot in hand. Until the client has processed it, a switch of the
         * client's own may stop the use without a {@code C09}: the {@code S09} takes it back before it reports the slot.
         */
        default void onServerSlot(PlayerContext player) {
        }

        /**
         * 1.9+ clients: the server's flag byte for the player itself ({@code S1C}), {@code using} its bit 0x10. ViaVersion
         * turns the bit into the client's hand state ({@code EntityPacketRewriter1_9.handleEntityData}), and the client
         * starts or stops its item use by it ({@code LocalPlayer.onSyncedDataUpdated}, 1.9-1.21.11) when it processes
         * the packet, whatever its keys say: the byte of a release may stop the next use, and the byte of a tap shorter
         * than the round trip starts a use after its release. Checks that follow the client's use (not the server's)
         * need it.
         */
        default void onServerUseFlag(PlayerContext player, boolean using) {
        }

        /**
         * 1.9+ clients: the client changed its stacks itself, by a drop or a window click that may move the stack in use
         * (1.8.9 waits for the server), so it may be gone.
         */
        default void onOwnStackChange(PlayerContext player) {
        }
    }

    public void addItemUseListener(ItemUseListener listener) {
        listeners.itemUse.add(listener);
    }

    private void itemUseEnd(boolean fromServer) {
        if (fromServer) {
            handSeq = latency.sentSequence();
        }
        for (ItemUseListener listener : listeners.itemUse) {
            try {
                listener.onItemUseEnd(this, fromServer);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    private void itemUseMayGoOn() {
        for (ItemUseListener listener : listeners.itemUse) {
            try {
                listener.onItemUseMayGoOn(this);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    private void itemUseMayEnd() {
        handSeq = latency.sentSequence();
        for (ItemUseListener listener : listeners.itemUse) {
            try {
                listener.onItemUseMayEnd(this);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    private void ownStackChange() {
        if (!Protocols.newerThan18(protocol)) {
            return;
        }
        for (ItemUseListener listener : listeners.itemUse) {
            try {
                listener.onOwnStackChange(this);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /** Receives the player's {@code C07} packets and the platform's {@link #digTarget} records, on arrival. */
    public interface DigListener {
        /** {@code action} is the raw {@code C07} status ({@code DIG_*} constants). */
        void onDig(PlayerContext player, int action, long nanos);

        /** See {@link ConnectionEvents#digTarget}; follows the START or FINISH it describes. */
        void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency);
    }

    public void addDigListener(DigListener listener) {
        listeners.dig.add(listener);
    }

    /**
     * Receives the player's {@code C08} packets that target a block (face not {@link ConnectionEvents#PLACE_FACE_USE_ITEM})
     * and the platform's {@link #placeTarget} records, on arrival.
     */
    public interface PlaceListener {
        /** A {@code C08} with a block face: one {@code rightClickMouse()} on a block (place or activate). */
        void onBlockPlace(PlayerContext player, int face, long nanos);

        /** See {@link ConnectionEvents#placeTarget}; follows the {@code C08} it describes. */
        void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ);
    }

    public void addPlaceListener(PlaceListener listener) {
        listeners.place.add(listener);
    }

    /**
     * Receives the bites on this player's own fishing hook ({@link ConnectionEvents#serverFishBite}), on the network
     * thread when the splash is written: {@code latency().sentSequence()} is the transaction written before it.
     */
    public interface FishListener {
        void onFishBite(PlayerContext player, long nanos);
    }

    public void addFishListener(FishListener listener) {
        listeners.fish.add(listener);
    }

    /** Receives the rotation a 1.17+ client's use-item packet aims with ({@link ConnectionEvents#clientUseRotation}). */
    public interface UseRotationListener {
        /** Before the use it was written for; {@link #self()} still holds the last flying packet's rotation. */
        void onUseRotation(PlayerContext player, long nanos, float yaw, float pitch);
    }

    public void addUseRotationListener(UseRotationListener listener) {
        listeners.useRotation.add(listener);
    }

    /**
     * Receives the status-only packets a client that skips idle ticks ({@link #skipsTicks}) sends in no tick of its
     * own: onGround as it was, so ViaVersion wrote it for a skipped tick (its idle filler, on its own 50 ms clock), or a
     * client that no vanilla one is. The server runs a player tick for each.
     */
    public interface IdlePacketListener {
        void onIdlePacket(PlayerContext player, long nanos);
    }

    public void addIdlePacketListener(IdlePacketListener listener) {
        listeners.idlePacket.add(listener);
    }

    /**
     * Receives container windows the server opens and closes and the player's window clicks, on the network thread.
     * For {@link #onServerOpenWindow} {@code latency().sentSequence()} is the transaction written before the
     * {@code S2D}.
     */
    public interface WindowListener {
        /** {@code S2D OpenWindow}. */
        void onServerOpenWindow(PlayerContext player, int windowId, long nanos);

        /** {@code C0E ClickWindow}, raw 1.8 values. */
        void onWindowClick(PlayerContext player, int windowId, int slot, int button, int mode, long nanos);

        /** {@code C0D} from the client or {@code S2E} from the server: the window is gone. */
        void onWindowClose(PlayerContext player, boolean fromServer);

        /** {@code C16} open inventory: the client opens its own inventory (window 0) in this tick. */
        default void onOpenInventory(PlayerContext player, long nanos) {
        }
    }

    public void addWindowListener(WindowListener listener) {
        listeners.window.add(listener);
    }

    /** Receives {@link ConnectionEvents#serverHealth} on the network thread when the {@code S06} is written. */
    public interface HealthListener {
        void onHealth(PlayerContext player, float health, int food, long nanos);
    }

    public void addHealthListener(HealthListener listener) {
        listeners.health.add(listener);
    }

    /**
     * Receives {@link ConnectionEvents#serverSelfDeath} on the network thread: {@code S19} status 3, own {@code S1C}
     * health 0 or {@code S06} health 0 for this player, each when written. The tracker's {@code S1C} goes out with the
     * world tick, the {@code S06} at the player's next health sync, up to a server tick later.
     */
    public interface DeathListener {
        void onSelfDeath(PlayerContext player, long nanos);
    }

    public void addDeathListener(DeathListener listener) {
        listeners.death.add(listener);
    }

    /**
     * Receives every {@code C06} that answers an {@code S08} on the network thread, before the teleport leaves the
     * queue. {@code judged}: the S08 set at least one axis absolutely and its rotations are known; {@code matched}: the
     * answer carries one of them (1.8.9 answers from the packet handler with exactly the rotation it just set).
     */
    public interface TeleportAnswerListener {
        void onTeleportAnswer(PlayerContext player, long nanos, boolean judged, boolean matched, float yaw, float pitch,
                              float expectedYaw, float expectedPitch, int relativeFlags);
    }

    public void addTeleportAnswerListener(TeleportAnswerListener listener) {
        listeners.teleportAnswer.add(listener);
    }

    /** Receives every {@code C16 ClientStatus} action on the network thread, after the context applied it. */
    public interface StatusListener {
        void onClientStatus(PlayerContext player, long nanos, int action);
    }

    public void addStatusListener(StatusListener listener) {
        listeners.status.add(listener);
    }

    /**
     * Receives every right click on an entity ({@code C02} INTERACT and INTERACT_AT) on the network thread, on arrival.
     * {@link #clientPackets()} already counts it.
     */
    public interface InteractListener {
        void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z);

        /**
         * A right click on a player with a hit point ({@code INTERACT_AT}), judged at the end of its client tick (the
         * flying packet that carries the rotation it was aimed with), before entities move.
         */
        default void onHitPoint(PlayerContext player, com.rajozost.anticheat.core.combat.HitPointResult result) {
        }
    }

    public void addInteractListener(InteractListener listener) {
        listeners.interact.add(listener);
    }

    /** Receives the left clicks of a 1.9+ client on arrival, with their time: an attack, and a swing for one. */
    public interface LeftClickListener {
        void onAttackClick(PlayerContext player, int entityId, long nanos);

        /** A swing no placed block, used item or dig explains: of an attack before it, or a click on nothing. */
        void onSwingClick(PlayerContext player, long nanos);
    }

    public void addLeftClickListener(LeftClickListener listener) {
        listeners.leftClick.add(listener);
    }

    private void leftClick(int attacked, boolean attack, long nanos) {
        for (LeftClickListener listener : listeners.leftClick) {
            try {
                if (attack) {
                    listener.onAttackClick(this, attacked, nanos);
                } else {
                    listener.onSwingClick(this, nanos);
                }
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /**
     * End crystals the server spawns and removes for a 1.9+ client, on the network thread when the packet is written:
     * {@code latency().sentSequence()} is the transaction written before it. Position in 1/32 blocks.
     */
    public interface CrystalListener {
        void onCrystalSpawn(PlayerContext player, int entityId, int fixedX, int fixedY, int fixedZ);

        void onCrystalDestroy(PlayerContext player, int entityId);
    }

    public void addCrystalListener(CrystalListener listener) {
        listeners.crystal.add(listener);
    }

    /** Receives the exact right clicks on blocks and the numbers of the block predictions, on a modern server. */
    public interface BlockClickListener {
        /** {@link ConnectionEvents#clientClickPoint}, before the click reaches any other listener. */
        void onClickPoint(PlayerContext player, boolean offHand, int x, int y, int z, int face, float cursorX,
                          float cursorY, float cursorZ, long nanos);

        void onBlockSequence(PlayerContext player, int sequence, long nanos);
    }

    @Override
    public void clientClickPoint(long nanos, boolean offHand, int x, int y, int z, int face, float cursorX,
                                 float cursorY, float cursorZ) {
        for (BlockClickListener listener : listeners.blockClick) {
            try {
                listener.onClickPoint(this, offHand, x, y, z, face, cursorX, cursorY, cursorZ, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void clientBlockSequence(long nanos, int sequence) {
        for (BlockClickListener listener : listeners.blockClick) {
            try {
                listener.onBlockSequence(this, sequence, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /**
     * Receives the player's totem pops, its swap key ({@link ConnectionEvents#OFFHAND_SWAP}) and the slot changes that
     * take a totem in hand, on a modern server.
     */
    public interface OffhandListener {
        /** Written after transaction {@code latency().sentSequence()}. */
        void onTotemPop(PlayerContext player, long nanos);

        void onOffhandSwap(PlayerContext player, long nanos);

        void onTotemHeld(PlayerContext player, long nanos);
    }

    @Override
    public void serverTotemPop(long nanos) {
        for (OffhandListener listener : listeners.offhand) {
            try {
                listener.onTotemPop(this, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    private void crystalDestroyed(int entityId) {
        TrackedPlayer mob = mobs.get(entityId);
        if (mob == null || mob.mobType() != MobSizes.ENDER_CRYSTAL) {
            return;
        }
        for (CrystalListener listener : listeners.crystal) {
            try {
                listener.onCrystalDestroy(this, entityId);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /** Raw packet fields ({@link ConnectionEvents#clientRawFields}) and attacks on players the client has removed. */
    public interface PacketFieldListener {
        void onRawFields(PlayerContext player, int kind, int a, int b, int c, int d, int e, long nanos);

        /** An attack ({@code attack}) or right click on a player whose destroy ({@code S13}) the client processed. */
        void onRemovedTarget(PlayerContext player, int entityId, boolean attack, long nanos);

        /**
         * A 1.9+ client clicked an entity it had not been sent: the spawn is written only now ({@code spawnWritten}
         * false when the click arrived), or was written but certainly not processed ({@code true}).
         */
        default void onUnspawnedTarget(PlayerContext player, int entityId, boolean spawnWritten, long nanos) {
        }
    }

    public void addPacketFieldListener(PacketFieldListener listener) {
        listeners.packetField.add(listener);
    }

    @Override
    public void clientRawFields(long nanos, int kind, int a, int b, int c, int d, int e) {
        for (PacketFieldListener listener : listeners.packetField) {
            try {
                listener.onRawFields(this, kind, a, b, c, d, e, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    private final RemovedPlayers removed = new RemovedPlayers();
    /** Clicks of a 1.9+ client on entities it was never sent (crystal auras that guess the next entity id). */
    private final UnspawnedTargets unspawned = new UnspawnedTargets();

    /** True if the client has certainly removed player {@code id} from its world. */
    public boolean certainlyRemoved(int id) {
        return removed.certainlyRemoved(id, latency.ackedSequence());
    }

    /** A first-time spawn of {@code id} is being written. */
    private void entitySpawned(int id, long nanos) {
        if (unspawned.spawned(id, latency.sentSequence())) {
            unspawnedTarget(id, false, nanos);
        }
    }

    private void unspawnedTarget(int id, boolean spawnWritten, long nanos) {
        for (PacketFieldListener listener : listeners.packetField) {
            try {
                listener.onUnspawnedTarget(this, id, spawnWritten, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    private void removedTarget(int id, boolean attack, long nanos) {
        if (Protocols.newerThan18(protocol) && unspawned.clicked(id, latency.ackedSequence())) {
            unspawnedTarget(id, true, nanos);
        }
        if (!removed.isEmpty() && removed.certainlyRemoved(id, pickAcked())) {
            for (PacketFieldListener listener : listeners.packetField) {
                try {
                    listener.onRemovedTarget(this, id, attack, nanos);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        }
    }

    @Override
    public void clientInteractEntity(long nanos, int entityId, boolean at, float x, float y, float z) {
        clientPackets++;
        orderAction(ORDER_INTERACT);
        if (protocol >= Protocols.V1_15 && Protocols.useSwings(protocol)) {
            useSwingPacket = clientPackets;
        }
        if (deadActionThisTick < 0 && certainlyDead()) {
            deadActionThisTick = WORLD_INTERACT;
        }
        if (skipsTicks()) {
            // The click's pick came after the ticks the client may have run since its last flying packet: the entities
            // take them first, as for an attack judged at arrival (AttackQueue.judgeUnaimed); not an anchor, the next
            // flying packet counts this span again.
            coverSkippedTicksUntil(nanos);
        }
        lastInteractExcess = attacks.interactExcessNow(entityId, at, x, y, z);
        lastInteractQueued = at && !legacyClient()
                && attacks.enqueueHitPoint(nanos, entityId, x, y, z, lastInteractExcess);
        for (InteractListener listener : listeners.interact) {
            try {
                listener.onInteract(this, nanos, entityId, at, x, y, z);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
        removedTarget(entityId, false, nanos);
    }

    /**
     * Client packets the 1.8.9 client sends from its main thread (every {@code client*} event except
     * {@link #clientKeepAlive}, which it answers from the network thread), counted on arrival. Two packets the client
     * sends back to back from one method have consecutive counts.
     */
    public long clientPackets() {
        return clientPackets;
    }

    /** Receives the riding packets ({@code C0C} every riding tick, {@code C0B} riding jumps) on the network thread. */
    public interface VehicleListener {
        void onSteerVehicle(PlayerContext player, long nanos, float strafe, float forward, boolean jump,
                            boolean unmount);

        void onRidingJump(PlayerContext player, long nanos, int boost);

        /** {@code C0B OPEN_INVENTORY}: the inventory key while riding a horse. */
        default void onHorseInventory(PlayerContext player, long nanos) {
        }

        /** {@link ConnectionEvents#serverVehicle}. */
        default void onServerVehicle(PlayerContext player, int entityId, int kind, float width, float height,
                                     float speed, double gravity) {
        }

        /** {@link ConnectionEvents#clientVehicleMove}. */
        default void onVehicleMove(PlayerContext player, long nanos, double x, double y, double z, float yaw,
                                   float pitch) {
        }

        /** {@link ConnectionEvents#serverVehicleMove}. */
        default void onServerVehicleMove(PlayerContext player, double x, double y, double z) {
        }

        /** {@link ConnectionEvents#serverVehicleMotion}. */
        default void onServerVehicleMotion(PlayerContext player, int entityId, double x, double y, double z) {
        }
    }

    public void addVehicleListener(VehicleListener listener) {
        listeners.vehicle.add(listener);
    }

    @Override
    public void clientRidingJump(long nanos, int boost) {
        clientPackets++;
        for (VehicleListener listener : listeners.vehicle) {
            try {
                listener.onRidingJump(this, nanos, boost);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void serverVehicle(long nanos, int entityId, int kind, float width, float height, float speed,
                              double gravity) {
        for (VehicleListener listener : listeners.vehicle) {
            try {
                listener.onServerVehicle(this, entityId, kind, width, height, speed, gravity);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void clientVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
        clientPackets++;
        for (VehicleListener listener : listeners.vehicle) {
            try {
                listener.onVehicleMove(this, nanos, x, y, z, yaw, pitch);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void serverVehicleMove(long nanos, double x, double y, double z, float yaw, float pitch) {
        for (VehicleListener listener : listeners.vehicle) {
            try {
                listener.onServerVehicleMove(this, x, y, z);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void serverVehicleMotion(long nanos, int entityId, double x, double y, double z) {
        for (VehicleListener listener : listeners.vehicle) {
            try {
                listener.onServerVehicleMotion(this, entityId, x, y, z);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void clientSteerVehicle(long nanos, float strafe, float forward, boolean jump, boolean unmount) {
        clientPackets++;
        for (VehicleListener listener : listeners.vehicle) {
            try {
                listener.onSteerVehicle(this, nanos, strafe, forward, jump, unmount);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void serverHealth(long nanos, float health, int food) {
        if (foodSent >= FULL_FOOD && food < FULL_FOOD) {
            hungrySeq = latency.sentSequence();
        }
        foodSent = food;
        for (HealthListener listener : listeners.health) {
            try {
                listener.onHealth(this, health, food, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    public void addMotionListener(MotionListener listener) {
        listeners.motion.add(listener);
    }

    public void addAttackListener(AttackListener listener) {
        listeners.attack.add(listener);
    }

    public void addTickListener(TickListener listener) {
        listeners.tick.add(listener);
    }

    /**
     * Adds {@code listener} to the list of every listener interface it implements, so a check is wired by what it
     * declares. Each list keeps the order of these calls (a check registered later hears an event later).
     */
    public void addListeners(Object listener) {
        listeners.addAll(listener);
    }

    // ---- inbound -----------------------------------------------------------------------------------------------

    /**
     * A status-only packet that changes nothing, from a client that sends no such packet: 1.9+ clients send one only
     * when their ground changed. ViaVersion on a proxy, or with {@code nms-player-ticking} off, writes it for ticks the
     * client skipped, but on a clock of its own (every 50 ms, when its count of flying packets is behind): it lands
     * between two packets of one tick, and while the client's packets are held up it keeps coming, so it says nothing
     * about when the client's ticks ran. Only {@link IdlePacketListener}s see it (TimerA judges when it comes); every
     * client that skips idle ticks is followed by its own packets alone ({@link SkippedTicks}), as with ViaVersion's
     * defaults on the server, where no such packet comes.
     *
     * <p>A 1.21.2+ client also sends one when it begins or stops to touch a wall: a tick like any other where the
     * translator's cannot come.
     */
    private boolean idlePacket(boolean onGround) {
        if (!skipsTicks()) {
            return false;
        }
        // The filler has the last tick's ground, up to ViaVersion 5.13.0 also a teleport answer's.
        // The client itself sends the answer's ground too, in the tick after a teleport to where it reported to be last:
        // the S08 took its motion, so it touches no ground, and one step is too short for a position.
        boolean fills = !idleFillerHidden();
        return (fills || !Protocols.sendsTickEnd(protocol))
                && (onGround == self.tickGround()
                || fills && onGround == self.onGround() && !self.stoodAtAnswer(Protocols.movementThresholdSquared(protocol)));
    }

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z,
                             boolean hasLook, float yaw, float pitch, boolean onGround) {
        if (!hasPos && !hasLook && idlePacket(onGround)) {
            for (IdlePacketListener listener : listeners.idlePacket) {
                try {
                    listener.onIdlePacket(this, nanos);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
            return;
        }
        clientPackets++;
        if (swingDue) {
            attackWithoutSwing();
        }
        if (useLook) {
            useLook = false;
            if (!hasLook) {
                // The use turned, but this tick did not: the turn was the tick before, whose position-and-look packet
                // came right before the use's equal one and was taken for a use's too (UseRotations).
                self.turned(useLookYaw, useLookPitch);
            }
        }
        boolean teleportAnswer = teleports.onFlying(nanos, hasPos, x, y, z, hasLook, yaw, pitch, onGround,
                actionsThisTick > 0 && !skipsTicks()
                        && (!Protocols.sendsTickEnd(protocol) || teleports.answers() == answersAtTickEnd))
                || turns != null && turns.onFlying(latency.ackedSequence(), protocol, hasPos, hasLook, yaw, pitch,
                onGround);
        if (teleportAnswer && skipsTicks() && attacks.waiting()) {
            // Their ticks were idle (no packet ended them) and over before the client handled the S08: aimed from where
            // and as it last reported itself, not from where the S08 put it.
            resolveBeforeTickEnd(nanos, self.yaw(), self.pitch());
        }
        if (teleportAnswer) {
            skippedTicks.answered(nanos, latency.answeredNanos(nanos));
            if (teleports.answers() - 1L == answersAtTickEnd) {
                ackedAtAnswer = latency.ackedSequence();
            } else if (teleports.answeredTwice() && !skipsTicks() && !answersHideTicks()) {
                // The tick after the first one ended there too, in the air with no motion yet: this may be its packet.
                ackedAtAnswer = latency.ackedSequence();
                coverHiddenTicks(1);
            }
        }
        if (teleportAnswer && respawnPending && teleports.takeRespawnAnswer()) {
            // The answer to an S08 written after the S07 comes from the new player entity.
            respawnProcessed();
            self.newPlayerGround(onGround);
        }
        if (!teleportAnswer) {
            // The flying packet proves the camera is back on the player; the span since the previous one may have
            // been spent looking through another entity if such a camera packet was not certainly processed then.
            movedEveryTick = hasPos && (skipsTicks() || useTickThisTick) && movedTooFarForSkip(x, y, z, onGround);
            boolean anchored = true;
            int skipped = 0;
            double skipAllowance = 0.0D;
            if (skipsTicks()) {
                // Ticks run since the previous flying packet without one of their own come before this tick's
                // mouse-over, so before its clicks and attacks are resolved.
                long answered = latency.answeredNanos(nanos);
                if (latency.ackedSequence() != 0) {
                    skippedTicks.answers();
                }
                skipped = movedEveryTick ? 0 : mostTicksSince(nanos, 0L);
                anchored = movedEveryTick || skippedTicks.anchored();
                int most = movedEveryTick ? 0 : skippedTicks.mostUnsteady(skipped, nanos, answered);
                skippedTicks.arrive(nanos, answered);
                skipAllowance = skippedTicks.allowed();
                coverSkippedTicks(skipped, skipAllowance);
                if (!hasLook || yaw != self.yaw() || pitch != self.pitch() || protocol < Protocols.V1_17) {
                    skippedTicks.record(nanos, answered);
                }
                // else: a tick with two position-and-look packets, its own and one for a use that ViaVersion cancelled
                // (tickMaybeUse); a tick alone sends a look only when it turned. Counting both would hide a skipped tick.
                skippedBeforeTick = skipped;
                maySkipBeforeTick = most;
                if (unprovenSpans > 0) {
                    unprovenSpans--;
                    skippedBeforeTick = UNBOUNDED_GAP;
                    maySkipBeforeTick = UNBOUNDED_GAP;
                }
            } else {
                skipped = hiddenTicks();
                if (skipped > 0) {
                    skipAllowance = Double.POSITIVE_INFINITY;
                    coverHiddenTicks(skipped);
                }
                skippedBeforeTick = skipped;
                maySkipBeforeTick = skipped;
            }
            cameraAwayThisTick = cameraMayBeAway();
            if (loadingTicks >= 0 && (hasPos || hasLook
                    || ++loadingTicks >= (versionOpen ? LATE_VERSION_TICKS : Protocols.worldLoadTicks(protocol)))) {
                loadingTicks = -1;
                versionOpen = false;
            }
            tickHadLook = hasLook;
            tickMaybeUse = hasPos && hasLook
                    && UseRotations.candidate(protocol, self, x, y, z, onGround);
            tickStatusOnly = !hasPos && !hasLook && onGround == (skipsTicks() ? self.tickGround() : self.onGround());
            oneTick = anchored && skippedBeforeTick == 0;
            int leftClicksOfSpan = leftClicks.end(this, resumedDig, attacksThisTick + hiddenAttacksThisTick,
                    hasLook ? yaw : self.yaw(), hasLook ? pitch : self.pitch());
            clicksThisTick = resumedDig.clicks(this, clicksThisTick, attacksThisTick + hiddenAttacksThisTick,
                    hasLook ? yaw : self.yaw(), hasLook ? pitch : self.pitch());
            // On a modern server the end of a dig is only inferred (endUnseenDig): there the clicks clear of a dig count.
            leftClicksThisTick = modernSelf == null ? leftClicksOfSpan : clicksThisTick;
            slidBefore = sliding;
            sliding = hasPos && self.hasPosition() && slides(x - self.x(), z - self.z());
            // A click without a dig: did the tick's mouse-over certainly hold the probed player (HitSelectA)?
            clickPickedProbe = pickProbe >= 0 && clicksThisTick > 0 && ticksSinceDig > 0
                    && attacks.certainlyPicked(pickProbe, hasLook ? yaw : self.yaw(), hasLook ? pitch : self.pitch(),
                    oneTick);
            attacks.onTick(nanos);
            // The fireballs as the frame's packets left them (before its ticks), for this tick's mouse-over.
            fireballs.beforePick(latency.ackedSequence(), skipped, skipAllowance);
            attacks.resolve(hasLook ? yaw : self.yaw(), hasLook ? pitch : self.pitch(), oneTick);
            fireballs.advance();
            double viewerX = self.hasPosition() ? self.x() : Double.NaN;
            double viewerZ = self.hasPosition() ? self.z() : Double.NaN;
            if (teleports.maybeAnswer()) {
                // An answer runs no tick.
                entities.optionalTick(latency.ackedSequence(), viewerX, viewerZ);
                mobs.optionalTick(latency.ackedSequence(), viewerX, viewerZ);
            } else if (skipsTicks()) {
                entities.tick(latency.ackedSequence(), viewerX, viewerZ);
                mobs.tick(latency.ackedSequence(), viewerX, viewerZ);
            } else {
                long fresh = attacks.freshSeqAtTick(nanos);
                entities.tick(latency.ackedSequence(), viewerX, viewerZ, fresh);
                mobs.tick(latency.ackedSequence(), viewerX, viewerZ, fresh);
            }
            if (decoys.size() > 0) {
                if (teleports.maybeAnswer()) {
                    decoys.optionalTick(latency.ackedSequence(), viewerX, viewerZ);
                } else {
                    decoys.tick(latency.ackedSequence(), viewerX, viewerZ);
                }
            }
            riding.onTick(latency.ackedSequence());
            ackedAtEntityTick = latency.ackedSequence();
            if (skipsTicks()) {
                fireballs.settleClock(skippedTicks.now(), skippedTicks.floor());
                entities.settleClock(skippedTicks.now(), skippedTicks.floor());
                mobs.settleClock(skippedTicks.now(), skippedTicks.floor());
                decoys.settleClock(skippedTicks.now(), skippedTicks.floor());
            }
        }
        if (!teleportAnswer) {
            // Where the tick starts: World.isInsideBorder reads the position before the move.
            border.tick(nanos, latency.ackedSequence(), self.hasPosition(), self.x(), self.z(), legacyClient());
        }
        if (putBacks != null && !teleportAnswer) {
            putBacks.beforeTick(self, hasPos, x, y, z, latency.ackedSequence(),
                    teleports.answers() != answersAtTickEnd, latency.ackedSequence() <= serverMotionSeq + 2,
                    !self.positionExact() || skippedBeforeTick != 0);
        }
        // A teleport answer is sent from the packet handler, not from a tick, so it does not end a tick.
        self.onFlying(nanos, hasPos, x, y, z, hasLook, yaw, pitch, onGround, teleportAnswer);
        if (hasPos) {
            ackedAtLastPosition = latency.ackedSequence();
        }
        swingArmed = false;
        if (!teleportAnswer) {
            swungInTick = swungThisTick;
            swingDropInTick = swingDropThisTick;
            swingDropThisTick = translatorWindowOpen;
            if (digging && modernSelf != null && (attacksThisTick > 0 || !swungInTick)) {
                endUnseenDig();
            }
            // Not at an answer: it may come after the actions of an idle tick, and the span goes on.
            swungThisTick = false;
            // A transaction or teleport answer after an action of this span: the client handles server packets only
            // at the start of a frame, before its ticks, so the action came after the previous tick's flying packet.
            postActionThisTick = orderKind >= 0
                    && (latency.ackedSequence() != orderAcked || packetAnswers() != orderAnswers) ? orderKind : -1;
            orderKind = -1;
            actionsThisTick = 0;
            charge.onTickEnd(latency.ackedSequence());
            self.endTick();
            entityActionThisTick = false;
            serverRotations.endTick(latency.ackedSequence());
            gameMode.endTick();
            if (modernSelf != null && (hasPos || hasLook || !loadingWorld())) {
                modernSelf.endTick(latency.ackedSequence());
            }
            answersAtTickEnd = teleports.answers();
            if (tickRate != null) {
                tickRate.onTick(latency.ackedSequence());
            }
            java.util.concurrent.ConcurrentHashMap<Class<?>, java.util.concurrent.atomic.LongAdder[]> perf =
                    Perf.detail();
            if (perf == null) {
                for (TickListener listener : listeners.tick) {
                    try {
                        listener.onClientTick(this, nanos);
                    } catch (Throwable failure) {
                        ListenerFailures.failed(listener, failure);
                    }
                }
            } else {
                // /ac perf detail: each check's share of the tick (only while the breakdown runs).
                for (TickListener listener : listeners.tick) {
                    try {
                        long t0 = System.nanoTime();
                        listener.onClientTick(this, nanos);
                        Perf.detail(perf, listener.getClass(), System.nanoTime() - t0);
                    } catch (Throwable failure) {
                        ListenerFailures.failed(listener, failure);
                    }
                }
            }
            clicksThisTick = 0;
            attacksThisTick = 0;
            useTickThisTick = false;
            hiddenAttacksThisTick = 0;
            placeSwingPending = false;
            if (ticksSinceDig < Integer.MAX_VALUE) {
                ticksSinceDig++;
            }
            postActionThisTick = -1;
            deadActionThisTick = -1;
            illegalAbilitiesThisTick = -1;
            teleports.endTick();
            strayDigThisTick = -1;
            fireballHitsThisTick = 0;
            unpickableHitThisTick = -1;
            window.endTick();
            inputKeysThroughout = inputKeys;
        }
        if (hasPos || !skipsTicks()) {
            // The checks have seen this tick as part of the ride: its move led from before the ride to where it ended.
            riding.onOwnTick(selfEntityId, latency.ackedSequence());
        }
    }

    /**
     * On a modern server, whose blocks are not read here: the block of the last START was gone at once ({@code
     * MultiPlayerGameMode.startDestroyBlock} then does not set {@code isDestroying}), or something else broke it. A client
     * that digs swings in every tick ({@code Minecraft.continueAttack}; it cannot use an item meanwhile), and it sends an
     * ABORT in the tick it attacks an entity.
     */
    private void endUnseenDig() {
        digging = false;
        if (attacksThisTick > 0) {
            resumedDig.ended();
        } else {
            // The button may be held down in the air next to the block (missTime): back on it, it goes on.
            resumedDig.stopped();
        }
    }

    /** Kinds for {@link #postActionThisTick()}. */
    public static final int ORDER_SWING = 0;
    public static final int ORDER_DIG = 1;
    public static final int ORDER_PLACE = 2;
    public static final int ORDER_ENTITY_ACTION = 3;
    public static final int ORDER_HELD_ITEM = 4;
    public static final int ORDER_WINDOW_CLICK = 5;
    public static final int ORDER_INTERACT = 6;

    private void orderAction(int kind) {
        actionsThisTick++;
        if (orderKind < 0) {
            orderKind = kind;
            orderAcked = latency.ackedSequence();
            orderAnswers = packetAnswers();
        }
    }

    /**
     * Valid during {@link TickListener} callbacks: the first action packet ({@code ORDER_*}: C0A, C07, C08, C0B, C09,
     * C0E, C02 interact) of the span this tick closed that was followed by a transaction or teleport answer before the
     * flying packet, i.e. sent after the previous tick's flying packet ("post"); -1 for none. The 1.8.9 client sends all of
     * them from {@code runTick} key/screen handling or {@code onUpdateWalkingPlayer}, before the tick's flying packet,
     * and answers server packets only at the start of a frame (client reference T3, T4, M1, M3).
     */
    public int postActionThisTick() {
        return postActionThisTick;
    }

    /**
     * Action packets ({@code ORDER_*}: C0A, C07, C08, C0B, C09, C0E, C02 interact; attacks not counted) since the
     * previous tick-ending flying packet, the one being handled included.
     */
    public int actionsThisTick() {
        return actionsThisTick;
    }

    /** The window is proven open on the client by a proof sent after it processed the last server close. */
    public boolean windowCertainlyOpen() {
        return window.certainlyOpen();
    }

    private void worldAction(int kind) {
        if (deadActionThisTick < 0 && certainlyDead()) {
            deadActionThisTick = kind;
        }
        window.worldAction(kind);
    }

    @Override
    public void clientHiddenAttack(long nanos, int entityId) {
        clientPackets++;
        if (clientPackets == slotPacketCount + 1) {
            // attackEntity's syncCurrentPlayItem sent that C09.
            hiddenSyncedSlot = slotPacketCount;
        }
        charge.hidden();
        if (entityId == STAB) {
            return;
        }
        // The client swung for it (clickMouse): its C0A is not the swing of a later C02.
        swingArmed = false;
        if (Protocols.swingsAfterAttack(protocol)) {
            expectSwing(entityId, false);
        }
        hiddenAttacksThisTick++;
    }

    @Override
    public void clientAttack(long nanos, int entityId) {
        clientPackets++;
        attacks.onArrival(nanos);
        removedTarget(entityId, true, nanos);
        TrackedPlayer mob = mobs.size() > 0 ? mobs.get(entityId) : null;
        if (mob != null) {
            mob.onAttacked();
        }
        lastAttackPointExcess = attacks.pointExcessNow(entityId);
        worldAction(WORLD_ATTACK);
        boolean modern = Protocols.swingsAfterAttack(protocol);
        // 1.8.9 clickMouse() sends C0A directly before every C02; a 1.9+ client sends it directly after (swingFollows).
        boolean swung = !modern && swingArmed;
        swingArmed = false;
        attacksThisTick++;
        staleUse.onAttack();
        leftClick(entityId, true, nanos);
        // The charge of this attack is known to the listeners (attackCharge().last()).
        byte attackCharge = charge.onAttack(latency.ackedSequence());
        flagPacket(nanos, FlagCause.ATTACK, entityId);
        if (!modern && !swung) {
            // Recorded as a fact for KillAura checks.
            attacksWithoutSwing++;
        }
        if (skipsTicks() && attacks.full()) {
            // Judged now, beyond what the span holds (AttackQueue.judgeUnaimed): the entities first take the ticks the
            // client may have run since its last flying packet, as at a use; the next one counts this span again.
            coverSkippedTicksUntil(nanos);
        }
        boolean queued = attacks.enqueue(nanos, entityId, swung, entityActionThisTick, teleports.answers(),
                attackCharge);
        if (modern) {
            expectSwing(entityId, queued);
        }
    }

    /**
     * A 1.9+ attack: the swing must be the next packet ({@link #swingFollows}). One still waiting had none. A 1.21.11+
     * spectator swings for no attack.
     */
    private void expectSwing(int entityId, boolean queued) {
        if (swingDue) {
            attackWithoutSwing();
        }
        if (Protocols.spectatorAttacksWithoutSwing(protocol) && gameMode.possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        swingDue = true;
        swingDuePacket = clientPackets;
        swingDuePassed = 0L;
        swingDueQueued = queued;
        swingDueTarget = entityId;
    }

    /**
     * Whether this swing is the one a 1.9+ attack waits for: the next packet after it, but for the packets that may
     * come between (a transaction answer). Else the attack had none.
     */
    private boolean swingFollows() {
        if (!swingDue) {
            return false;
        }
        if (clientPackets - 1L - swingDuePassed != swingDuePacket) {
            attackWithoutSwing();
            return false;
        }
        swingDue = false;
        if (swingDueQueued) {
            attacks.markSwung();
        }
        return true;
    }

    private void attackWithoutSwing() {
        swingDue = false;
        attacksWithoutSwing++;
        noSwingTarget = swingDueTarget;
    }

    @Override
    public void clientSwing(long nanos) {
        clientPackets++;
        swingPacket = clientPackets;
        boolean ofAttack = swingFollows();
        charge.onSwing();
        orderAction(ORDER_SWING);
        swingArmed = true;
        swungThisTick = true;
        swings++;
        worldAction(WORLD_SWING);
        if (placeSwingPending) {
            // rightClickMouse() swings right after a successful C08 placement.
            placeSwingPending = false;
        } else if (useSwingPacket == clientPackets - 1L) {
            // A 1.9+ item use, or a 1.15+ right click on an entity, that succeeded swings right after it.
            useSwingPacket = -1L;
        } else {
            if (dropPacket != clientPackets - 1L) {
                leftClicks.swing(digging);
            }
            if (ofAttack && modernSelf != null || !digging && ticksSinceDig > DIG_SWING_TICKS) {
                clicksThisTick++;
                leftClick(-1, false, nanos);
            }
        }
    }

    @Override
    public void clientDigging(long nanos, int action) {
        clientPackets++;
        charge.onDigging(action);
        orderAction(ORDER_DIG);
        // Holding the button on a block swings every tick (sendClickBlockToController), also through the 5-tick
        // blockHitDelay after a break and when instant-breaking a block per tick (a new START each tick).
        ticksSinceDig = 0;
        // No vanilla C07 comes between clickMouse's C0A and C02.
        swingArmed = false;
        startPending = false;
        if (action == DIG_START || action == DIG_ABORT || action == DIG_FINISH) {
            if (strayDigThisTick < 0 && strayDig(action)) {
                strayDigThisTick = action;
            }
            lastDig = action;
            leftClicks.dig(action, gameMode.possibly(GameModeTracker.CREATIVE));
            if (action == DIG_START) {
                resumedDig.started();
            } else if (action == DIG_ABORT || Protocols.keepsBrokenBlock(protocol)) {
                resumedDig.stopped();
            } else {
                resumedDig.ended();
            }
        }
        if (action == DIG_START) {
            // clickBlock sends ABORT for the block it was hitting right before the START and keeps isHittingBlock.
            diggingBeforeStart = digging || abortPacket == clientPackets - 1;
            if (gameMode.possibly(GameModeTracker.SURVIVAL) || gameMode.possibly(GameModeTracker.ADVENTURE)) {
                digging = true;
                startPending = true;
            } else {
                digging = diggingBeforeStart; // creative: START only
            }
            worldAction(WORLD_DIG);
        } else if (action == DIG_ABORT || action == DIG_FINISH) {
            digging = false;
            if (action == DIG_ABORT) {
                abortPacket = clientPackets;
            }
        } else if (action == DIG_RELEASE_USE_ITEM) {
            staleUse.onRelease();
            flagPacket(nanos, FlagCause.RELEASE_ITEM, -1);
            itemUseEnd(false);
        } else if (action == DIG_DROP_STACK || action == DIG_DROP_ITEM) {
            dropSeq = latency.sentSequence();
            // From 1.15 Q swings right after a drop (Minecraft.handleKeybinds); 1.8.9 only sends the C07.
            dropPacket = Protocols.newerThan18(protocol) ? clientPackets : -1L;
            ownStackChange();
        }
        // A drop (Q) does not end the use on the client: EntityPlayerSP.dropOneItem only sends the C07. The use ends
        // when the server's S2F replaces the stack in hand (EntityPlayer.onUpdate: itemInUse != current item), which
        // serverSetSlot reports as a server end. Eat + jump + drop is legit full speed only from that tick on.
        for (DigListener listener : listeners.dig) {
            try {
                listener.onDig(this, action, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /**
     * BadPacketsX: no dig of the client allows this ABORT or FINISH after {@link #lastDig}. {@code PlayerControllerMP}
     * sends ABORT ({@code clickBlock}, {@code resetBlockRemoving}) only while {@code isHittingBlock}, which only a START
     * sets and every ABORT and FINISH clears. FINISH ({@code onPlayerDamageBlock}) asks {@code isHittingPosition}
     * instead: after an ABORT (the crosshair left the block, the button stayed down) the client goes on with the same
     * block without a new START. A FINISH ends that too up to 1.13.2 ({@link Protocols#keepsBrokenBlock}), but not in
     * adventure mode, where {@code onPlayerDestroyBlock} returns before that.
     */
    private boolean strayDig(int action) {
        if (action == DIG_ABORT) {
            return lastDig == DIG_ABORT || lastDig == DIG_FINISH;
        }
        return action == DIG_FINISH && lastDig == DIG_FINISH && !Protocols.keepsBrokenBlock(protocol)
                && !gameMode.possibly(GameModeTracker.ADVENTURE);
    }

    @Override
    public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
        if (startPending) {
            startPending = false;
            resumedDig.target(x, y, z);
            int id = legacyClient() && blockId > 0 && blockId < 4096 ? LegacyBlocks.map(blockId << 4) >>> 4 : blockId;
            if (BreakSpeed.damage(id, itemId, efficiency) == Double.POSITIVE_INFINITY) {
                // Hardness 0 breaks at once whatever the tool and effects (getPlayerRelativeBlockHardness is infinite).
                digging = diggingBeforeStart;
            }
        }
        if (putBacks != null && !BlockShapes.passable(blockId)) {
            putBacks.changed(x, y, z, isDoor(blockId) ? 1 : 0, reachesUp(blockId) ? 1.5D : 1.0D, true, self,
                    changeRange(), latency.sentSequence());
        }
        for (DigListener listener : listeners.dig) {
            try {
                listener.onDigTarget(this, x, y, z, blockId, itemId, efficiency);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /** How far from its eyes the client may change a block. */
    private double changeRange() {
        return modernSelf == null ? PutBacks.RANGE : Math.max(PutBacks.RANGE, modernSelf.blockRange());
    }

    private static boolean isDoor(int blockId) {
        return blockId == 64 || blockId == 71 || blockId >= 193 && blockId <= 197;
    }

    /** Fences, walls and fence gates; also any block 1.8 does not know. */
    private static boolean reachesUp(int blockId) {
        return blockId == 85 || blockId == 113 || blockId == 139 || blockId == 107 || blockId >= 183 && blockId <= 192
                || blockId < 0 || blockId > 197;
    }

    @Override
    public void placeTarget(long nanos, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        if (putBacks != null) {
            // A door, gate or trapdoor it may have opened; a door changes both halves.
            putBacks.changed(x, y, z, 1, 1.5D, false, self, changeRange(), latency.sentSequence());
        }
        for (PlaceListener listener : listeners.place) {
            try {
                listener.onPlaceTarget(this, x, y, z, cursorX, cursorY, cursorZ);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void clientOffhand(long nanos, int kind, int item, int use, int x, int y, int z, int face) {
        clientPackets++;
        swingArmed = false;
        if (kind == OFFHAND_SWING) {
            orderAction(ORDER_SWING);
            worldAction(WORLD_SWING);
            return;
        }
        if (kind == OFFHAND_SWAP) {
            orderAction(ORDER_DIG);
            worldAction(WORLD_DIG);
            // The server stops the use as it swaps the hands (handlePlayerAction: stopUsingItem).
            itemUseEnd(false);
            for (OffhandListener listener : listeners.offhand) {
                try {
                    listener.onOffhandSwap(this, nanos);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
            return;
        }
        // The off hand's turn comes only when the main hand's use did nothing: no swing of that one follows.
        placeSwingPending = false;
        useSwingPacket = -1L;
        if (kind == OFFHAND_INTERACT) {
            orderAction(ORDER_INTERACT);
            worldAction(WORLD_INTERACT);
            return;
        }
        orderAction(ORDER_PLACE);
        worldAction(WORLD_USE);
        if (kind == OFFHAND_USE && use != USE_NONE) {
            usedItem = item;
            usedData = 0;
            offhandUse = true;
            for (ItemUseListener listener : listeners.itemUse) {
                try {
                    listener.onItemUse(this, use);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        }
    }

    @Override
    public void clientBlockPlace(long nanos, int face) {
        clientPackets++;
        charge.onPlace(face, nextUseKind);
        orderAction(ORDER_PLACE);
        swingArmed = false; // rightClickMouse runs after the tick's clickMouse calls: never between C0A and C02
        worldAction(WORLD_USE);
        if (face != USE_ITEM_FACE) {
            placeSwingPending = Protocols.useSwings(protocol);
            usedItem = nextUsedItem;
            nextUsedItem = -1;
            for (PlaceListener listener : listeners.place) {
                try {
                    listener.onBlockPlace(this, face, nanos);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        } else {
            if (Protocols.newerThan18(protocol) && Protocols.useSwings(protocol)) {
                useSwingPacket = clientPackets;
            }
            int kind = nextUseKind;
            nextUseKind = USE_UNKNOWN;
            offhandUse = false;
            usedItem = nextUsedItem;
            usedData = nextUsedData;
            nextUsedItem = -1;
            staleUse.onUse();
            flagPacket(nanos, FlagCause.USE_ITEM, -1);
            for (ItemUseListener listener : listeners.itemUse) {
                try {
                    listener.onItemUse(this, kind, nanos);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        }
    }

    @Override
    public void clientEntityAction(long nanos, int action) {
        clientPackets++;
        orderAction(ORDER_ENTITY_ACTION);
        if (action == ACTION_START_SNEAKING || action == ACTION_STOP_SNEAKING
                || action == ACTION_START_SPRINTING || action == ACTION_STOP_SPRINTING) {
            // Sent from onUpdateWalkingPlayer, after every click of the tick (client reference M3).
            entityActionThisTick = true;
            swingArmed = false;
        }
        self.onEntityAction(action, ACTION_START_SNEAKING, ACTION_STOP_SNEAKING,
                ACTION_START_SPRINTING, ACTION_STOP_SPRINTING);
        if (action == ACTION_START_GLIDING && modernSelf != null) {
            modernSelf.onGlide(latency.sentSequence());
        }
        if (action == ACTION_OPEN_HORSE_INVENTORY) {
            for (VehicleListener listener : listeners.vehicle) {
                try {
                    listener.onHorseInventory(this, nanos);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        }
        if (action == ACTION_START_SPRINTING) {
            flagPacket(nanos, FlagCause.START_SPRINTING, -1);
        } else if (action == ACTION_STOP_SPRINTING) {
            flagPacket(nanos, FlagCause.STOP_SPRINTING, -1);
        } else if (action == ACTION_START_SNEAKING || action == ACTION_STOP_SNEAKING) {
            flagPacket(nanos, FlagCause.SNEAKING, -1);
        }
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        clientPackets++;
        if (swingDue) {
            // An answer goes out whenever the client handles the request, so it may come between.
            swingDuePassed++;
        }
        if (!accepted) {
            impossibleAnswer(ANSWER_NOT_ACCEPTED, windowId, actionId, nanos);
        }
        if (LatencyTracker.isOwnTransaction(windowId, actionId, accepted)) {
            if (answers.takeCanary(actionId, latency.ackedSequence())) {
                impossibleAnswer(ANSWER_CANARY, windowId, actionId, nanos);
                return;
            }
            long ackedBefore = latency.ackedSequence();
            int anomaly = latency.onTransactionAck(actionId, nanos);
            if (anomaly != 0) {
                for (TransactionListener listener : listeners.transaction) {
                    try {
                        listener.onTransactionAnomaly(this, anomaly, actionId, nanos);
                    } catch (Throwable failure) {
                        ListenerFailures.failed(listener, failure);
                    }
                }
            }
            if (latency.ackedSequence() != ackedBefore) {
                attacks.onAnswer(latency.lastRttNanos(), nanos);
                for (TransactionListener listener : listeners.transaction) {
                    try {
                        listener.onTransactionAck(this, latency.ackedSequence(), latency.lastRttNanos(), nanos);
                    } catch (Throwable failure) {
                        ListenerFailures.failed(listener, failure);
                    }
                }
            }
            long later = latency.ignoredKeepAlive();
            if (later > 0) {
                for (KeepAliveListener listener : listeners.keepAlive) {
                    try {
                        listener.onIgnoredKeepAlive(this, later, nanos);
                    } catch (Throwable failure) {
                        ListenerFailures.failed(listener, failure);
                    }
                }
            }
            gameMode.onAcked(latency.ackedSequence());
            if (modernSelf != null) {
                modernSelf.onAcked(latency.ackedSequence());
                turns.onAcked(latency.ackedSequence(), protocol);
            }
            teleports.onAcked(latency.ackedSequence(), anomaly > 0);
            if (respawnPending && latency.ackedSequence() > respawnSeq) {
                respawnProcessed();
            }
        } else {
            if (translatorAnswerDue == clientPackets - 1 && windowId == translatorAnswerWindow && actionId == 0
                    && accepted) {
                // ViaVersion's own answer right after a 1.20.5-1.21.4 click (Protocols.translatorAnswersClicks): not
                // the client's, and it answers nothing the server wrote.
                translatorAnswerDue = Long.MIN_VALUE;
                return;
            }
            answers.foreignAnswer();
            if (!answers.takeAsked(windowId, actionId, latency.ackedSequence()) && accepted && !answers.askedOverflowed()
                    && latency.ackedSequence() > 0) {
                // Before the first own answer, the S32 it answers may predate tracking (a trace started mid-session).
                impossibleAnswer(ANSWER_UNASKED, windowId, actionId, nanos);
            }
        }
    }

    private void impossibleAnswer(int kind, int windowId, short actionId, long nanos) {
        for (TransactionListener listener : listeners.transaction) {
            try {
                listener.onImpossibleAnswer(this, kind, windowId, actionId, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void clientKeepAlive(long nanos, long id) {
        attacks.onUplinkPacket(nanos);
        long rtt = latency.onKeepAliveAck(id, nanos);
        if (rtt >= 0) {
            for (KeepAliveListener listener : listeners.keepAlive) {
                try {
                    listener.onKeepAliveAck(this, rtt, nanos);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        } else {
            for (KeepAliveListener listener : listeners.keepAlive) {
                try {
                    listener.onUnknownKeepAlive(this, id, nanos);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        }
    }

    // ---- outbound ----------------------------------------------------------------------------------------------

    @Override
    public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        if (LatencyTracker.isOwnTransaction(windowId, actionId, accepted)) {
            if (accepted) {
                // An own canary: the client never answers an accepted S32, so it is not a pending ping.
                answers.canarySent(actionId, latency.sentSequence());
                return;
            }
            latency.onTransactionSent(actionId, nanos);
        } else if (!accepted) {
            answers.askedSent(windowId, actionId, latency.sentSequence(), latency.ackedSequence());
        }
    }

    /** Own canary transactions written to the client ({@code S32} with accepted = true). */
    public long canariesSent() {
        return answers.canariesSent();
    }

    /** Answers to transactions that are not the anti-cheat's own (rejected window clicks, or impossible ones). */
    public long foreignAnswers() {
        return answers.foreignAnswers();
    }

    @Override
    public void serverKeepAlive(long nanos, long id) {
        latency.onKeepAliveSent(id, nanos);
    }

    @Override
    public void serverSpawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
        if (!removed.isEmpty()) {
            removed.remove(entityId);
        }
        mobs.forget(entityId);
        mobHulls.forget(entityId);
        entities.onSpawn(entityId, fixedX, fixedY, fixedZ, latency.sentSequence());
        if (nanos == snapshotNanos) {
            snapshotView(entities.get(entityId));
        }
        entitySpawned(entityId, nanos);
    }

    @Override
    public void serverEntitySpawn(long nanos, int entityId, int type, double x, double y, double z) {
        entitySpawned(entityId, nanos);
        if (type == SPAWN_END_CRYSTAL) {
            int fixedX = (int) Math.floor(x * 32.0D);
            int fixedY = (int) Math.floor(y * 32.0D);
            int fixedZ = (int) Math.floor(z * 32.0D);
            if (fixedX == x * 32.0D && fixedY == y * 32.0D && fixedZ == z * 32.0D) {
                // A placed one stands in the middle of its block; one off the 1/32 grid is a command's or a plugin's.
                crystalSpawned(nanos, entityId, fixedX, fixedY, fixedZ);
            }
            return;
        }
        if (type != -1) {
            // Only players so far: a modern server's mobs have other boxes than MobSizes.
            return;
        }
        if (!removed.isEmpty()) {
            removed.remove(entityId);
        }
        entities.onSpawnAt(entityId, x, y, z, latency.sentSequence());
        if (nanos == snapshotNanos) {
            snapshotView(entities.get(entityId));
        }
    }

    @Override
    public void serverEntityStep(long nanos, int entityId, int ticks, boolean more) {
        TrackedPlayer player = entities.get(entityId);
        if (player != null) {
            player.onStep(ticks, more);
        }
    }

    @Override
    public void serverEntityDelta(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        if (entities.onDelta(entityId, deltaX, deltaY, deltaZ, latency.sentSequence()) != null) {
            entityMoved(entityId, nanos);
        }
    }

    @Override
    public void serverEntityPosition(long nanos, int entityId, double x, double y, double z, boolean base,
                                     boolean onGround) {
        riding.placed(entityId, latency.sentSequence());
        if (entities.onPosition(entityId, x, y, z, base, latency.sentSequence()) != null) {
            entityMoved(entityId, nanos);
        }
    }

    @Override
    public void serverEntityPose(long nanos, int entityId, int pose) {
        if (entityId == selfEntityId) {
            if (modernSelf != null) {
                modernSelf.onPose(pose, latency.sentSequence());
            }
            return;
        }
        TrackedPlayer player = entities.get(entityId);
        if (player != null) {
            player.onPose(pose, latency.sentSequence());
        }
    }

    @Override
    public void serverEntityAttribute(long nanos, int entityId, int attribute, double value) {
        if (entityId == selfEntityId) {
            if (modernSelf != null) {
                modernSelf.onAttribute(attribute, value, latency.sentSequence());
            }
            return;
        }
        TrackedPlayer player = attribute == ATTRIBUTE_SCALE ? entities.get(entityId) : null;
        if (player != null) {
            player.onScale(value, latency.sentSequence());
        }
    }

    /**
     * A spawn written with the start of a trace or replay segment (same time as its {@code traceSelfState}) is the
     * server position; the client may still be interpolating towards it or not have the latest moves. Traces from
     * 2026-12-22 on follow it with the box the live tracker knew ({@code traceEntityView}, which replaces this one);
     * older ones get {@link #SNAPSHOT_VIEW_HORIZONTAL} / {@link #SNAPSHOT_VIEW_VERTICAL} around it.
     */
    private static void snapshotView(TrackedPlayer p) {
        if (p == null) {
            return;
        }
        double x = p.serverX();
        double y = p.serverY();
        double z = p.serverZ();
        p.viewWithin(x - SNAPSHOT_VIEW_HORIZONTAL, y - SNAPSHOT_VIEW_VERTICAL, z - SNAPSHOT_VIEW_HORIZONTAL,
                x + SNAPSHOT_VIEW_HORIZONTAL, y + SNAPSHOT_VIEW_VERTICAL, z + SNAPSHOT_VIEW_HORIZONTAL);
    }

    @Override
    public void serverVersion(long nanos, int protocol) {
        this.serverProtocol = protocol;
        modernSelf = protocol == Protocols.V1_8 ? null : new ModernSelf();
        turns = protocol == Protocols.V1_8 ? null : new ServerTurns();
    }

    /** Reach, scale and pose the server gives this client; null on a 1.8.8 server. */
    public ModernSelf modernSelf() {
        return modernSelf;
    }

    @Override
    public void serverTickRate(long nanos, float rate, boolean frozen) {
        if (tickRate == null) {
            tickRate = new TickRate();
        }
        tickRate.state(rate, frozen, latency.sentSequence());
    }

    @Override
    public void serverTickSteps(long nanos, int steps) {
        if (tickRate != null) {
            tickRate.step(steps, latency.sentSequence());
        }
    }

    /** How long this client's ticks take under the server's {@code /tick}; null when it never sent a tick rate. */
    public TickRate tickRate() {
        return tickRate;
    }

    @Override
    public void clientVersion(long nanos, int protocol) {
        this.protocol = protocol;
        versionNamed = true;
        versionOpen = false;
        if (!Protocols.putsBack(protocol)) {
            putBacks = null;
        } else if (putBacks == null) {
            putBacks = new PutBacks();
        }
        if (clientPackets > 0) {
            unprovenSpans = SkippedTicks.WINDOW;
        }
        self.setLegacyEye(legacyClient());
        attacks.setVersion(protocol, tickEnd, serverProtocol);
        charge.teleportAborts(Protocols.teleportAbortsDig(protocol));
        // A modern server sends the pose itself (serverEntityPose).
        boolean flagPoses = serverProtocol == Protocols.V1_8;
        entities.setSneakBoxes(flagPoses && Protocols.othersCrouch(protocol),
                flagPoses && Protocols.othersShrink(protocol));
        entities.setVersion(protocol, serverProtocol);
        mobs.setVersion(protocol, serverProtocol);
        fireballs.setVersion(protocol);
        decoys.setSneakBoxes(Protocols.othersCrouch(protocol), Protocols.othersShrink(protocol));
        decoys.setVersion(protocol, serverProtocol);
    }

    @Override
    public void clientTickEnd(long nanos) {
        tickEnd = true;
        attacks.setVersion(protocol, true, serverProtocol);
    }

    @Override
    public void serverViaAttackSpeed(long nanos, float speed) {
        charge.viaAttackSpeed(speed);
    }

    @Override
    public void clientInput(long nanos, int flags) {
        inputReported = true;
        if ((flags & InputKeys.STATE) == 0 && respawnPending && respawnInput != INPUT_NEW) {
            // A client sends its keys only when they change: the same ones again are a new player's first. With two
            // respawns on the way they may be the first one's, and so they may right after one that left them unsure.
            respawnInput = respawnsPending == 1 && !inputUnsure && (flags & InputKeys.ALL) == inputKeys ? INPUT_NEW
                    : INPUT_EITHER;
        }
        inputUnsure = false;
        inputKeys = flags & InputKeys.ALL;
        if ((flags & InputKeys.STATE) == 0 && protocol >= Protocols.V1_21_6) {
            // ViaVersion makes a sneak action of the key only where it differs from what it holds, and it forgets that
            // with every respawn packet (SneakStorage).
            self.onShiftKey((flags & InputKeys.SHIFT) != 0);
        }
        if ((flags & InputKeys.STATE) == 0) {
            inputPackets++;
            inputKeysThroughout &= inputKeys;
        } else {
            inputKeysThroughout = inputKeys;
        }
    }

    @Override
    public void clientViaSettings(long nanos, int settings) {
        viaSettings = settings & ViaSettings.ALL;
        viaSettingsReported = true;
    }

    /** Resolves the attacks that wait, aimed with this look, at a packet that does not end their tick. */
    private void resolveBeforeTickEnd(long nanos, float yaw, float pitch) {
        cameraAwayThisTick = cameraMayBeAway();
        int skipped = 0;
        double skipAllowance = 0.0D;
        if (skipsTicks()) {
            // Not an anchor (it may not end a tick); the next flying packet counts this span again.
            skipped = mostTicksSince(nanos, 0L);
            skipAllowance = skippedTicks.allowance(nanos, latency.answeredNanos(nanos));
            coverSkippedTicks(skipped, skipAllowance);
        } else if (hiddenTicks() > 0) {
            skipped = hiddenTicks();
            skipAllowance = Double.POSITIVE_INFINITY;
            coverHiddenTicks(skipped);
        }
        fireballs.beforePick(latency.ackedSequence(), skipped, skipAllowance);
        attacks.resolve(yaw, pitch, !skipsTicks() && skipped == 0);
    }

    @Override
    public void clientUseRotation(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        // The use comes from the tick's key handling, after its attacks and before its own movement packet, with the
        // tick's rotation: those attacks were aimed with it, whether or not a flying packet of its own follows.
        resolveBeforeTickEnd(nanos, yaw, pitch);
        useLook = yaw != self.yaw() || pitch != self.pitch();
        useLookYaw = yaw;
        useLookPitch = pitch;
        for (UseRotationListener listener : listeners.useRotation) {
            try {
                listener.onUseRotation(this, nanos, yaw, pitch);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
        boolean still = Protocols.useCarriesRotation(protocol) && yaw == self.yaw() && pitch == self.pitch();
        if (still) {
            stillUseRotations++;
        }
        if (still && !useTickThisTick) {
            // ViaVersion's (1.21+) with the rotation last sent: the tick may move nothing, and then ViaVersion sends no
            // other flying packet for it (a turn would have sent one). Entities may have advanced a tick here. Once per
            // tick (a click's main and off hand each get one). A 1.17-1.20.6 client's own never stands for its tick.
            useTickThisTick = true;
            useTicks++;
            double viewerX = self.hasPosition() ? self.x() : Double.NaN;
            double viewerZ = self.hasPosition() ? self.z() : Double.NaN;
            if (skipsTicks()) {
                // A tick without a flying packet of its own if it is one: it counts against the skip clocks.
                double allowance = skippedTicks.allowance(nanos, latency.answeredNanos(nanos));
                fireballs.optionalTick(allowance);
                entities.optionalTick(latency.ackedSequence(), viewerX, viewerZ, allowance);
                mobs.optionalTick(latency.ackedSequence(), viewerX, viewerZ, allowance);
                decoys.optionalTick(latency.ackedSequence(), viewerX, viewerZ, allowance);
            } else {
                fireballs.optionalTick(Double.POSITIVE_INFINITY);
                entities.optionalTick(latency.ackedSequence(), viewerX, viewerZ);
                mobs.optionalTick(latency.ackedSequence(), viewerX, viewerZ);
                decoys.optionalTick(latency.ackedSequence(), viewerX, viewerZ);
            }
        }
    }

    /** A velocity, explosion or teleport may have moved the client since the last position it sent. */
    boolean pushMayBeUnseen() {
        return serverMotionSeq >= ackedAtLastPosition;
    }

    /**
     * True if this tick's position is farther from the last sent one than a tick after a skipped tick can move
     * ({@link IdleSkips}): the client sent a flying packet for every tick since. Only while nothing but its own
     * movement moved it: certainly not riding or allowed to fly, and every server move of the player (velocity,
     * explosion, teleport, death, respawn) processed before the last position it sent, and not to where it may be put back
     * out of a block it changed ({@link PutBacks}), which moves one that stood still. Never on a modern server, where
     * more moves a player (riptide, wind charges, elytra, its attributes) than is followed yet.
     */
    private boolean movedTooFarForSkip(double x, double y, double z, boolean onGround) {
        if (serverProtocol != Protocols.V1_8 || !self.hasPosition() || !selfCertainlyNotRiding() || selfPossiblyRiding()
                || possiblyMayFly()
                || pushMayBeUnseen()) {
            return false;
        }
        double dx = x - self.x();
        double dz = z - self.z();
        double moved = dx * dx + dz * dz;
        if (moved <= IdleSkips.LEAST * IdleSkips.LEAST) {
            return false;
        }
        // A 1.14+ client's box is 1.5 high crouching and 0.6 crawling. Only one that holds sneak jumps with the sprint
        // boost in either after a skipped tick: no crouching player starts to sprint on land, and one that still
        // sprints moves in every tick, or runs into something and stops sprinting (LocalPlayer.aiStep), unless
        // sneaking holds it back at an edge.
        boolean sneaks = self.sneaking() || self.sneakChangedWithin(2);
        boolean mayJump = IdleSkips.mayHaveJumped(self.y(), y - self.y(), onGround, POSE_HEIGHTS,
                protocol >= Protocols.V1_14 && sneaks ? POSE_HEIGHTS.length : 1);
        // Entities close enough to push the player: boxes overlapping, the client's view lagging the server's.
        int pushers = entities.near(x, z, Aabb.PLAYER_HALF_WIDTH, PUSH_LAG) + mobs.near(x, z, Aabb.PLAYER_HALF_WIDTH,
                PUSH_LAG) + decoys.near(x, z, Aabb.PLAYER_HALF_WIDTH, PUSH_LAG);
        // The sprint action of a tick comes right before its flying packet: not sprinting now, the tick walked.
        boolean maySprint = !self.sprintKnown() || self.sprinting();
        double most = IdleSkips.maxMoveAfterSkip(Protocols.movementThresholdSquared(protocol),
                Math.max(moveAttribute, moveAttributeBefore), maySprint, mayJump, pushers);
        // From where it may be put back it may jump at once, whatever its height says.
        return moved > most * most && (putBacks == null || !putBacks.mayLeave(self.x(), self.y(), self.z(), x, z,
                mayJump ? most : IdleSkips.maxMoveAfterSkip(Protocols.movementThresholdSquared(protocol),
                        Math.max(moveAttribute, moveAttributeBefore), maySprint, true, pushers)));
    }

    private static final double[] POSE_HEIGHTS = {(double) 1.8F, (double) 1.5F, (double) 0.6F};
    /**
     * How far the client may show an entity from where the server has it, for pushing: its interpolation lag (a
     * sprinting player's view trails the latest position by about 0.6) and the moves still in flight to the client.
     */
    private static final double PUSH_LAG = 1.0D;

    /**
     * The client may have run up to {@code count} ticks without a flying packet since the last simulated entity tick
     * ({@link SkippedTicks}): the entities follow them as optional ticks over the acknowledged sequences since then, so
     * an attack after a gap is judged against every view such ticks can have given, never dropped.
     */
    private void coverSkippedTicks(int count, double allowance) {
        if (count <= 0) {
            return;
        }
        long acked = latency.ackedSequence();
        double viewerX = self.hasPosition() ? self.x() : Double.NaN;
        double viewerZ = self.hasPosition() ? self.z() : Double.NaN;
        long from = Math.min(ackedAtEntityTick, acked);
        entities.skippedTicks(from, acked, count, allowance, viewerX, viewerZ);
        mobs.skippedTicks(from, acked, count, allowance, viewerX, viewerZ);
        decoys.skippedTicks(from, acked, count, allowance, viewerX, viewerZ);
    }

    /** As above, up to a packet arriving at {@code nanos} that ends no tick: the next flying packet counts its span again. */
    private void coverSkippedTicksUntil(long nanos) {
        coverSkippedTicks(mostTicksSince(nanos, 0L), skippedTicks.allowance(nanos, latency.answeredNanos(nanos)));
    }

    /** The most ticks since the last tick-ending flying packet that a teleport answer hid ({@link #answersHideTicks}). */
    private int hiddenTicks() {
        long answered = teleports.answers() - answersAtTickEnd;
        return answered == 0L || !answersHideTicks() ? 0 : (int) Math.min(answered, UNBOUNDED_GAP);
    }

    /**
     * Up to {@code count} ticks since {@link #ackedAtAnswer} that no flying packet ended for this model: each teleport
     * answer of a 1.21.2+ client may have hidden the one after it ({@link #answersHideTicks}).
     */
    private void coverHiddenTicks(int count) {
        long acked = latency.ackedSequence();
        double viewerX = self.hasPosition() ? self.x() : Double.NaN;
        double viewerZ = self.hasPosition() ? self.z() : Double.NaN;
        long from = Math.min(ackedAtAnswer, acked);
        entities.hiddenTicks(from, acked, count, viewerX, viewerZ);
        mobs.hiddenTicks(from, acked, count, viewerX, viewerZ);
        decoys.hiddenTicks(from, acked, count, viewerX, viewerZ);
    }

    /**
     * Fills {@code out} with what a click arriving at {@code nanos} may have been picked with: the eye and pick facts of
     * the client's release ({@link AttackGeometry#eyeFacts}), its reach and the rotations before the click's tick. For
     * checks that judge clicks on {@link #decoys}: the entities first take the ticks the client may have skipped, as for
     * an attack judged at arrival. No allocation.
     */
    public void clickFacts(long nanos, AttackResult out) {
        if (skipsTicks()) {
            coverSkippedTicksUntil(nanos);
        } else if (hiddenTicks() > 0) {
            coverHiddenTicks(hiddenTicks());
        }
        attacks.clickFacts(out);
    }

    /**
     * How far {@code decoy} is beyond the client's reach from every eye it may have clicked from, in any direction
     * ({@link AttackGeometry#minPointDistance}): positive values are impossible for a legitimate click.
     */
    public double clickExcess(TrackedPlayer decoy) {
        return attacks.clickExcess(decoy);
    }

    /** The eye heights the client may have now by its release and pose, into {@code out} ({@link AttackGeometry#MAX_EYES} long); how many. */
    public int eyeHeights(double[] out) {
        return attacks.eyeHeights(out);
    }

    /**
     * How many {@link #clientUseRotation} packets so far may have been the only flying packet of their tick (sent
     * with the rotation last sent), so a check that counts ticks gives one back for each.
     */
    public long useTicks() {
        return useTicks;
    }

    /**
     * {@link #clientUseRotation} packets so far with the rotation last sent, each counted ({@link #useTicks} counts one
     * per span between tick-ending flying packets): at least as many as the ticks they stood for, also when such ticks
     * follow each other (right clicks in consecutive ticks), so a check that must never count too few ticks adds these.
     */
    public long stillUseRotations() {
        return stillUseRotations;
    }

    /** {@link #clientTickEnd} was reported: the translator ends each tick with a flying packet. */
    public boolean tickEndReported() {
        return tickEnd;
    }

    /**
     * The client may still load the world after a join or respawn and not tick its player ({@link
     * Protocols#worldLoadTicks}), while every tick end still becomes a flying packet: these prove nothing about the
     * player, which neither falls nor takes knockback. Over with the first movement of its own (a new player always
     * sends its position). Always false for a client whose tick ends are not reported, but for the first ticks after the
     * join, in which a proxy may still name its version.
     */
    public boolean loadingWorld() {
        return versionOpen ? loadingTicks >= 0 : tickEnd && (loadingTicks >= 0 || respawnPending) && Protocols.worldLoadTicks(protocol) > 0;
    }

    /**
     * Valid during {@link TickListener} callbacks: a client that ends every tick with a flying packet may have sent no
     * movement by itself, however long it stood still: it loads the world ({@link #loadingWorld}), looks through another
     * entity ({@code sendPosition}: {@code isControlledCamera}) or is dead (removed after 20 ticks). 1.8 clients send no
     * flying packet in these ticks.
     */
    public boolean tickEndAlone() {
        return tickEnd && (loadingWorld() || cameraAwayThisTick || possiblyDead(latency.ackedSequence()));
    }

    /**
     * With {@link #clientTickEnd}: ViaVersion counts a teleport's answer as the movement of the tick after it
     * ({@code MovementTracker.markMovementReceived}), so that tick has no flying packet if it ended where the client last
     * sent it was. A server that gets the tick end itself (1.21.2+) sees every tick.
     */
    public boolean answersHideTicks() {
        return !skipsTicks() && Protocols.sendsTickEnd(protocol) && !Protocols.sendsTickEnd(serverProtocol);
    }

    /** A tick may end without a flying packet ({@link Protocols#skipsTicks}): 1.9+ unless {@link #clientTickEnd}. */
    public boolean skipsTicks() {
        return Protocols.skipsTicks(protocol, tickEnd);
    }

    /**
     * The translator reports this 1.21.2+ client's keys ({@link #clientInput}): {@link #inputKeys} are exact. False
     * while it is open whether the last ones were the player's before a respawn that kept none.
     */
    public boolean inputReported() {
        return inputReported && !inputUnsure;
    }

    /**
     * The keys ({@code InputKeys} bits) of the last {@link #clientInput}: at a flying packet, the keys of its tick (the
     * input of a tick precedes its movement packet and holds until the next). 0 when not {@link #inputReported}.
     */
    public int inputKeys() {
        return inputKeys;
    }

    /**
     * Valid during {@link TickListener} callbacks: the keys held in every input state since the previous tick-ending
     * flying packet, that one's included (the AND). A key missing here was up in some tick of the span, also in a tick
     * without a flying packet of its own (a use rotation that was the tick's only one, {@link #useTicks}).
     */
    public int inputKeysThroughout() {
        return inputKeysThroughout;
    }

    /** {@link #clientInput} packets so far (not the state records at the start of a stream). */
    public long inputPackets() {
        return inputPackets;
    }

    /** ViaVersion's options on this server ({@code ViaSettings}): its defaults unless {@link #viaSettingsReported}. */
    public int viaSettings() {
        return viaSettings;
    }

    /** {@link #clientViaSettings} was reported: ViaVersion on this server translates this client. */
    public boolean viaSettingsReported() {
        return viaSettingsReported;
    }

    @Override
    public void serverEntityFlags(long nanos, int entityId, int flags) {
        TrackedPlayer player = entities.get(entityId);
        if (player != null) {
            player.onFlags(flags, latency.sentSequence());
        }
    }

    /** The protocol the client joined with (47 = 1.8.x, 4/5 = 1.7 through ViaRewind). */
    public int protocol() {
        return protocol;
    }

    /**
     * The protocol of the server itself (47 = 1.8.8). Fixed for the session before its first packet; checks read it
     * when they are attached, never per packet ({@code docs/design/multi-server-version.md}).
     */
    public int serverProtocol() {
        return serverProtocol;
    }

    /**
     * A 1.7 client (protocol 4 or 5, translated by ViaRewind): 1.7.10 movement (step 0.5, 1.7 block shapes), no
     * {@code INTERACT_AT}, and digging and swinging while an item is in use.
     */
    public boolean legacyClient() {
        return protocol == 4 || protocol == 5;
    }

    /**
     * The acknowledged sequence of the server packets the client had handled when its current tick's
     * {@code getMouseOver} picked what its clicks hit. A 1.8.9 client handles packets at the start of a frame, before
     * its ticks: everything acknowledged so far. A 1.7.10 client runs {@code getMouseOver} first in {@code runTick}
     * and handles the tick's packets after it ({@code PlayerControllerMP.updateController}), before the clicks: only
     * what was acknowledged by the previous tick-ending flying packet. Valid until the tick's flying packet is handled.
     */
    long pickAcked() {
        return legacyClient() ? serverRotations.ackedAtLastTick() : latency.ackedSequence();
    }

    /**
     * True for a 1.7 client whose own teleport answer ({@code C06}) arrived in this tick before an action that was
     * aimed with {@code getMouseOver}: {@code answersAtArrival} teleport answers when the action arrived. 1.7.10
     * handles the {@code S08} after the tick's {@code getMouseOver}, so the action aimed from the eye and rotation
     * before the teleport, which the client never reports.
     */
    boolean teleportedAfterPick(long answersAtArrival) {
        return legacyClient() && answersAtArrival != answersAtTickEnd;
    }

    @Override
    public void serverSpawnMob(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ) {
        mobs.forget(entityId);
        mobHulls.forget(entityId);
        entitySpawned(entityId, nanos);
        if (!MobSizes.tracked(type, protocol())) {
            return;
        }
        if (mobs.size() >= MAX_MOBS) {
            mobHulls.onSpawn(entityId, type, fixedX, fixedY, fixedZ, latency.sentSequence(), latency.ackedSequence());
            return;
        }
        mobs.onSpawnMob(entityId, type, fixedX, fixedY, fixedZ, latency.sentSequence());
        if (nanos == snapshotNanos) {
            snapshotView(mobs.get(entityId));
        }
    }

    @Override
    public void serverSpawnObject(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ, int speedX,
                                  int speedY, int speedZ) {
        if (type == ConnectionEvents.OBJECT_ENDER_CRYSTAL && Protocols.newerThan18(protocol)) {
            crystalSpawned(nanos, entityId, fixedX, fixedY, fixedZ);
        } else {
            entitySpawned(entityId, nanos);
            if (Fireballs.isFireball(type)) {
                fireballs.onSpawn(entityId, type, fixedX, fixedY, fixedZ, speedX, speedY, speedZ,
                        latency.sentSequence(), skippedTicks.floor());
            }
        }
    }

    /** A box that stands still, for Reach/Hitbox as a mob's; forgotten when a plugin moves it ({@link #mobMoved}). */
    private void crystalSpawned(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
        serverSpawnMob(nanos, entityId, MobSizes.ENDER_CRYSTAL, fixedX, fixedY, fixedZ);
        for (CrystalListener listener : listeners.crystal) {
            try {
                listener.onCrystalSpawn(this, entityId, fixedX, fixedY, fixedZ);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /** End crystals have no interpolation model: the server never moves one, so one a plugin moves is not judged. */
    private void mobMoved(TrackedPlayer mob) {
        if (mob != null && mob.mobType() == MobSizes.ENDER_CRYSTAL) {
            mobs.forget(mob.entityId());
        }
    }

    @Override
    public void serverEntityRelativeMove(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        if (fireballs.any()) {
            fireballs.onMove(entityId, deltaX, deltaY, deltaZ, latency.sentSequence());
        }
        TrackedPlayer player = entities.onRelativeMove(entityId, deltaX, deltaY, deltaZ, latency.sentSequence());
        if (mobHulls.size() > 0) {
            promoteMob(entityId);
            mobHulls.onRelativeMove(entityId, deltaX, deltaY, deltaZ);
        }
        mobMoved(mobs.onRelativeMove(entityId, deltaX, deltaY, deltaZ, latency.sentSequence()));
        if (player != null) {
            entityMoved(entityId, nanos);
        }
    }

    @Override
    public void serverEntityRotation(long nanos, int entityId, boolean onGround) {
        if (fireballs.any()) {
            fireballs.onRotation(entityId, latency.sentSequence());
        }
        TrackedPlayer player = entities.onRotation(entityId, latency.sentSequence());
        if (mobHulls.size() > 0) {
            promoteMob(entityId);
            mobHulls.onRelativeMove(entityId, 0, 0, 0);
        }
        mobs.onRotation(entityId, latency.sentSequence());
        if (player != null) {
            entityMoved(entityId, nanos);
        }
    }

    /** A tracked player moved. */
    private void entityMoved(int entityId, long nanos) {
        if (listeners.entityMove.isEmpty()) {
            return;
        }
        long seq = latency.sentSequence();
        java.util.List<EntityMoveListener> list = listeners.entityMove;
        for (int i = 0, n = list.size(); i < n; i++) {
            EntityMoveListener listener = list.get(i);
            try {
                listener.onEntityMove(this, entityId, seq, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void serverEntityTeleport(long nanos, int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround) {
        if (fireballs.any()) {
            fireballs.onTeleport(entityId, fixedX, fixedY, fixedZ, latency.sentSequence());
        }
        riding.placed(entityId, latency.sentSequence());
        TrackedPlayer player = entities.onTeleport(entityId, fixedX, fixedY, fixedZ, latency.sentSequence());
        if (mobHulls.size() > 0) {
            promoteMob(entityId);
            mobHulls.onTeleport(entityId, fixedX, fixedY, fixedZ);
        }
        mobMoved(mobs.onTeleport(entityId, fixedX, fixedY, fixedZ, latency.sentSequence()));
        if (player != null) {
            entityMoved(entityId, nanos);
        }
    }

    @Override
    public void serverDestroyEntities(long nanos, int[] entityIds) {
        long seq = latency.sentSequence();
        for (int id : entityIds) {
            endRides(nanos, id);
            TrackedPlayer player = entities.get(id);
            if (player != null) {
                removed.add(id, seq);
                player.onDestroy(seq);
            }
            if (!listeners.crystal.isEmpty()) {
                crystalDestroyed(id);
            }
            mobs.onDestroy(id, seq);
            mobHulls.onDestroy(id, seq);
            fireballs.onDestroy(id, seq);
            unspawned.destroyed(id);
        }
    }

    /**
     * A mob kept as a box ({@link MobHulls}) gets the full model once it has room, at its server position with its box
     * as the hull (its client position is somewhere in it), before its next update is queued.
     */
    private void promoteMob(int entityId) {
        MobHulls.Hull h = mobHulls.get(entityId);
        if (h == null || mobs.size() >= MAX_MOBS || h.destroyWritten()) {
            return;
        }
        mobs.onSpawnMob(entityId, h.type, h.serverX(), h.serverY(), h.serverZ(), h.spawnSeq);
        TrackedPlayer mob = mobs.get(entityId);
        h.positionBox(dismountScratch);
        mob.seatWithin(dismountScratch);
        mobHulls.forget(entityId);
    }

    @Override
    public void serverPlayerPosLook(long nanos, double x, double y, double z, float yaw, float pitch, int relativeFlags) {
        serverMotionSeq = latency.sentSequence();
        // Every S08 sets the client's rotation (relative flags add to it, and setRotation wraps yaw to +-360).
        recordServerRotation();
        int flags = relativeFlags;
        if ((flags & RELATIVE_POSITION) != 0 && legacyClient()) {
            // 1.7.10's S08 has no relative axes: ViaRewind adds the last position the client sent, in a tick or an answer.
            x += (flags & 1) != 0 ? self.x() : 0.0D;
            y += (flags & 2) != 0 ? self.y() : 0.0D;
            z += (flags & 4) != 0 ? self.z() : 0.0D;
            flags &= ~RELATIVE_POSITION;
        }
        teleports.add(latency.sentSequence(), x, y, z, yaw, pitch, flags, serverMotions);
    }

    @Override
    public void serverTeleport(long nanos, int id, double x, double y, double z, double vx, double vy, double vz,
                               float yaw, float pitch, int relativeFlags) {
        serverMotionSeq = latency.sentSequence();
        recordServerRotation();
        if ((relativeFlags & RELATIVE_POSITION) != 0) {
            self.reset();
        }
        // Also a relative one: its id, not its position, tells the answer.
        teleports.addWithId(latency.sentSequence(), id, serverMotions);
    }

    @Override
    public void serverRotation(long nanos, float yaw, float pitch, int flags) {
        recordServerRotation();
        if (turns != null && (flags & ROTATION_LOOK_AT) == 0) {
            turns.add(latency.sentSequence(), (flags & RELATIVE_YAW) != 0 ? Float.NaN : yaw,
                    (flags & RELATIVE_PITCH) != 0 ? Float.NaN : pitch);
        }
    }

    @Override
    public void clientTeleportConfirm(long nanos, int id) {
        teleports.onConfirm(id);
    }

    @Override
    public void serverSelfDeath(long nanos) {
        // The first death packet counts (S19 or S1C, then S06); onDeath sets the motion.
        serverMotionSeq = latency.sentSequence();
        life.death(latency.sentSequence());
        for (DeathListener listener : listeners.death) {
            try {
                listener.onSelfDeath(this, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void serverSelfFlags(long nanos, int flags) {
        selfFlagsReported = true;
        staleUse.onServerFlags(Math.max(0, flags));
        if (flags < 0) {
            return;
        }
        for (MotionListener listener : listeners.motion) {
            try {
                listener.onServerSelfFlags(this, flags);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
        if (!Protocols.newerThan18(protocol)) {
            return;
        }
        for (ItemUseListener listener : listeners.itemUse) {
            try {
                listener.onServerUseFlag(this, (flags & FLAG_USING_ITEM) != 0);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /**
     * The stream reports the server's echoes of the own flag byte ({@link ConnectionEvents#serverSelfFlags}): live
     * from 2026-12-19 and in traces recorded since. Without it, an echo can only be guessed from the client packets
     * that may have changed the server's flags ({@link FlagListener}).
     */
    public boolean selfFlagsReported() {
        return selfFlagsReported;
    }

    /** The server's own view (own {@code S1C}, bit 16): this player is eating, drinking, blocking or drawing a bow. */
    public boolean serverUsesItem() {
        return staleUse.serverUses();
    }

    /** The use the server goes on with although the client attacked in it; {@link StaleUse#take()} from any thread. */
    public StaleUse staleUse() {
        return staleUse;
    }

    @Override
    public void serverFishBite(long nanos) {
        for (FishListener listener : listeners.fish) {
            try {
                listener.onFishBite(this, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /** Respawns and join games written so far; a change means the client gets a new player (fresh food, 20). */
    /** {@code S07} respawns (a new player entity), not counting joins. */
    public int respawnsOnly() {
        return life.respawnsOnly();
    }

    /** The own transaction written right before the last {@code S07}: answered after it once acknowledged past it. */
    public long lastRespawnSeq() {
        return life.lastRespawnSeq();
    }

    public int respawns() {
        return life.respawns();
    }

    /**
     * The own transaction written right before the last join or respawn. Until the client answers a later one, its
     * packets may still come from the player entity before it (a proxy server switch, a respawn in flight).
     */
    public long newEntitySeq() {
        return life.newEntitySeq();
    }

    /** The client processed the last S07: what follows comes from its new player entity. */
    private void respawnProcessed() {
        respawnPending = false;
        boolean unmoved = loadingTicks >= 0 || respawnsPending > 1;
        respawnsPending = 0;
        newEntities++;
        loadingTicks = 0;
        versionOpen = false;
        teleports.respawnProcessed();
        if (modernSelf != null) {
            modernSelf.newPlayer();
        }
        int protocol = this.protocol;
        boolean keepsKeys = Protocols.respawnKeepsKeys(protocol, respawnKeeps);
        if (keepsKeys) {
            self.resetKeepingKeys();
            if (protocol < Protocols.V1_21_6 ? unmoved : !inputReported) {
                // isShiftKeyDown() of a player that never ticked is false; and ViaVersion's SneakStorage forgot the key
                // when the server wrote the packet.
                self.newEntityMayStand(protocol >= Protocols.V1_21_6);
            }
        } else {
            self.newEntity();
        }
        if (!inputReported || Protocols.respawnKeepsInput(protocol, respawnKeeps)) {
            return;
        }
        // The new player has sent no keys (LocalPlayer.lastSentInput): none are held until it sends some.
        if (respawnInput == INPUT_NONE) {
            inputKeys = 0;
            inputKeysThroughout = 0;
        } else {
            inputUnsure = respawnInput == INPUT_EITHER && inputKeys != 0;
        }
        if (!keepsKeys && protocol >= Protocols.V1_21_6) {
            self.newEntitySneaks((inputKeys & InputKeys.SHIFT) != 0, inputUnsure);
        }
    }

    @Override
    public void serverRespawnKeeps(long nanos, int kept) {
        nextRespawnKeeps = kept;
    }

    @Override
    public void serverRespawn(long nanos) {
        newPlayerSeq = latency.sentSequence();
        charge.newPlayer(latency.sentSequence());
        fireballs.clear();
        life.respawn(latency.sentSequence());
        border.respawn(latency.sentSequence());
        terrainClosedAt = teleports.answers() + teleports.pending() + 1L;
        window.serverClose(latency.sentSequence());
        serverMotionSeq = latency.sentSequence();
        // The client keeps its old world and player entity until it processes the S07: attacks in flight resolve
        // against the entities as it saw them, and its own state stays until a later answer proves the new entity.
        entities.destroyAll(latency.sentSequence());
        mobs.destroyAll(latency.sentSequence());
        decoys.destroyAll(latency.sentSequence());
        mobHulls.destroyAll(latency.sentSequence());
        riding.clear();
        ridingResetSeq = latency.sentSequence();
        self.respawnWritten();
        if (tickRate != null) {
            tickRate.newWorld(latency.sentSequence());
        }
        if (modernSelf != null) {
            modernSelf.onRespawn(latency.sentSequence());
        }
        if (!respawnPending) {
            respawnKeeps = RESPAWN_KEEPS_ALL;
            respawnInput = INPUT_NONE;
        } else if (respawnInput == INPUT_NEW) {
            respawnInput = INPUT_EITHER; // the keys of a player that this packet replaces
        }
        respawnKeeps &= nextRespawnKeeps;
        nextRespawnKeeps = RESPAWN_KEEPS_ALL;
        respawnPending = true;
        respawnsPending++;
        respawnSeq = latency.sentSequence();
        teleports.markRespawn();
        recordServerRotation();
        // Respawning gives the client a new player entity, which becomes the camera.
        cameraEntityId = -1;
        itemUseEnd(true);
    }

    @Override
    public void serverCamera(long nanos, int entityId) {
        if (selfEntityId == -1 || entityId != selfEntityId || tickEnd && cameraElsewhere(cameraEntityId)) {
            // Back on the player only once the client processed it: a tick end is no proof, a 1.8 flying packet is.
            cameraAwaySeq = latency.sentSequence();
        }
        cameraEntityId = entityId;
    }

    private boolean cameraElsewhere(int entityId) {
        return entityId != -1 && entityId != selfEntityId;
    }

    /** The client may have looked through another entity since its previous flying packet: 1.8 sends none then. */
    public boolean cameraMayBeAway() {
        return cameraAwaySeq != Long.MIN_VALUE && cameraAwaySeq >= serverRotations.ackedAtLastTick()
                || tickEnd && cameraElsewhere(cameraEntityId);
    }

    @Override
    public void traceSelfState(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        self.restore(x, y, z, yaw, pitch, onGround);
        snapshotNanos = nanos;
    }

    @Override
    public void traceEntityView(long nanos, int entityId, double minX, double minY, double minZ, double maxX,
                                double maxY, double maxZ) {
        TrackedPlayer p = entities.get(entityId);
        if (p == null) {
            p = mobs.get(entityId);
        }
        if (p != null) {
            p.viewWithin(minX, minY, minZ, maxX, maxY, maxZ);
        }
    }

    @Override
    public void serverJoinGame(long nanos, int entityId) {
        newPlayerSeq = latency.sentSequence();
        charge.newPlayer(latency.sentSequence());
        fireballs.clear();
        loadingTicks = 0;
        versionOpen = !versionNamed;
        life.join(latency.sentSequence());
        border.join(latency.sentSequence());
        terrainClosedAt = teleports.answers() + teleports.pending() + 1L;
        selfEntityId = entityId;
        unspawned.known(entityId);
        // handleJoinGame makes a new PlayerControllerMP (currentPlayerItem 0), but traces and late registrations see a
        // join written mid-session: the controller's slot is unknown until the next C09.
        lastSlotPacket = -1;
        cameraEntityId = -1;
        // The new controller is not hitting a block (isHittingBlock false); a respawn keeps the controller.
        digging = false;
        lastDig = -1;
        resumedDig.ended();
        leftClicks.newController();
        startPending = false;
        // A new player (rotation 0/0, reporting from 0, 0, 0). The session starts in PlayerJoinEvent, after JoinGame: an
        // S08 a spawn plugin wrote earlier in that event is applied (and answered) unseen, before any transaction the
        // session writes.
        recordServerRotation();
    }

    @Override
    public void serverAttachEntity(long nanos, int entityId, int vehicleId) {
        int from = riding.vehicle(entityId);
        riding.onAttach(entityId, vehicleId, latency.sentSequence(), pickAcked());
        if (vehicleId == -1 && from != -1) {
            // The client puts the rider on top of its vehicle when it dismounts (Entity.mountEntity(null)), off the path
            // of the rider's own updates (none came while it rode): the rider is judged on that box and its old place
            // until its next updates are interpolated.
            TrackedPlayer rider = trackedEntity(entityId);
            if (rider != null && attacks.dismountBox(from, dismountScratch)) {
                rider.seatWithin(dismountScratch);
            } else if (rider != null) {
                // A boat, a minecart, a seat of armor stands: no model of where it is.
                riding.unplace(entityId);
                rider.onPutOff();
            } else if (entityId == selfEntityId) {
                // The player says where it is in its next tick; its last position is from before the ride.
                riding.unplace(entityId);
            }
        }
        if (modernSelf != null && entityId == selfEntityId && vehicleId != -1) {
            // Boarding a boat turns the player to its bow (ClientPacketListener.handleSetEntityPassengersPacket).
            recordServerRotation();
        }
    }

    /**
     * The client takes {@code entityId} out of its world: {@code World.removeEntity} puts whoever rides it off it
     * ({@code riddenByEntity.mountEntity(null)}, as an {@code S1B} without a vehicle does) and it rides nothing itself.
     * A 1.8.8 server writes the rider nothing else when its vehicle dies or a plugin removes it: its
     * {@code World.updateEntities} only forgets the vehicle, and {@code EntityPlayerMP.mountEntity}, which writes the
     * {@code S1B}, never runs.
     */
    private void endRides(long nanos, int entityId) {
        for (int rider = riding.riderOf(entityId); rider != -1; rider = riding.riderOf(entityId)) {
            serverAttachEntity(nanos, rider, -1);
        }
        riding.onRemoved(entityId, latency.sentSequence(), pickAcked());
    }

    /** The full model of a player or mob, or null. */
    private TrackedPlayer trackedEntity(int entityId) {
        TrackedPlayer player = entities.get(entityId);
        return player != null ? player : mobs.get(entityId);
    }

    @Override
    public void serverGameMode(long nanos, int mode) {
        gameMode.onServerGameMode(mode, latency.sentSequence());
    }

    @Override
    public void serverEntityVelocity(long nanos, int entityId, int velX, int velY, int velZ) {
        if (selfEntityId == -1 || entityId != selfEntityId) {
            fireballs.onVelocity(entityId, velX, velY, velZ, latency.sentSequence());
            return;
        }
        serverMotionSeq = latency.sentSequence();
        serverMotionNanos = nanos;
        serverMotions++;
        // NetHandlerPlayClient.handleEntityVelocity: setVelocity(vel / 8000.0D); 1.21.9+ gets it rounded.
        double x = velX / 8000.0D;
        double y = velY / 8000.0D;
        double z = velZ / 8000.0D;
        if (Protocols.lowPrecisionVelocity(protocol)) {
            double scale = LowPrecisionVelocity.scale(x, y, z);
            x = LowPrecisionVelocity.component(x, scale);
            y = LowPrecisionVelocity.component(y, scale);
            z = LowPrecisionVelocity.component(z, scale);
        }
        for (MotionListener listener : listeners.motion) {
            try {
                listener.onServerVelocity(this, x, y, z);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void serverExplosion(long nanos, float motionX, float motionY, float motionZ) {
        serverMotionSeq = latency.sentSequence();
        serverMotionNanos = nanos;
        serverMotions++;
        for (MotionListener listener : listeners.motion) {
            try {
                listener.onServerExplosion(this, motionX, motionY, motionZ);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier) {
        if (selfEntityId != -1 && entityId == selfEntityId) {
            for (MotionListener listener : listeners.motion) {
                try {
                    listener.onServerEffect(this, effectId, amplifier);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        }
    }

    @Override
    public void serverMovementSpeed(long nanos, double base, long[] uuidMost, long[] uuidLeast, double[] amounts,
                                    int[] operations) {
        charge.ownAttributes(latency.sentSequence());
        moveAttributeBefore = moveAttribute;
        moveAttribute = IdleSkips.attributeValue(base, amounts, operations);
        for (MotionListener listener : listeners.motion) {
            try {
                listener.onServerMovementSpeed(this, base, uuidMost, uuidLeast, amounts, operations);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void serverRemoveEntityEffect(long nanos, int entityId, int effectId) {
        if (selfEntityId != -1 && entityId == selfEntityId) {
            for (MotionListener listener : listeners.motion) {
                try {
                    listener.onServerEffect(this, effectId, -1);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        }
    }

    // ---- attack resolution -------------------------------------------------------------------------------------

    /** Attacks seen so far; the latest attack has this number ({@link AttackResult#serial}). */
    public long attackSerial() {
        return attacks.attackSerial();
    }

    /**
     * Every attack up to this {@link #attackSerial()} has been resolved (its {@link AttackListener}s have run) or
     * discarded (respawn, or more than 16 in one tick).
     */
    public long attacksSettledThrough() {
        return attacks.attacksSettledThrough();
    }

    /**
     * True if the client certainly rides nothing now: its own entity is known, every respawn and every attach or
     * dismount written for it has been processed (a transaction written after it was answered), and none left it
     * riding. The client only mounts when an {@code S1B} names it, so its riding is a subset of the server's.
     */
    public boolean selfCertainlyNotRiding() {
        long acked = latency.ackedSequence();
        return selfEntityId != -1 && acked > ridingResetSeq && riding.certainlyOnFoot(selfEntityId, acked);
    }

    /**
     * True if the player may ride an entity on the client now, or left one and has not ended a tick since: its eye and
     * its last move are then not what its reported positions say.
     */
    public boolean selfPossiblyRiding() {
        return selfEntityId != -1 && riding.possiblyRiding(selfEntityId, latency.ackedSequence());
    }

    boolean anyRiding(int targetId) {
        long acked = pickAcked();
        return riding.possiblyRiding(targetId, acked) || (selfEntityId != -1 && riding.possiblyRiding(selfEntityId, acked));
    }

    // ---- server-set rotations ----------------------------------------------------------------------------------

    private void recordServerRotation() {
        serverRotations.record(latency.sentSequence());
    }

    // ---- accessors ---------------------------------------------------------------------------------------------

    @Override
    public void clientHeldItemChange(long nanos, int slot) {
        clientPackets++;
        charge.onHeldItemChange(slot);
        orderAction(ORDER_HELD_ITEM);
        // The same slot again keeps the stack in hand, and with it the server's item use.
        boolean changed = heldSlot < 0 || slot != heldSlot;
        // An S09 took the client to another slot and a key took it back before the tick looked at the stack in use: it
        // reports both, a tick apart, and the use goes on.
        long tick = self.tick() - packetAnswers();
        // Before its first report the slot it was in is not known: any may be the one it went back to.
        boolean back = (slot == echoFrom || echoFrom < 0) && tick - echoTick == 1L;
        long acked = latency.ackedSequence();
        // A report sent before the S09 can have reached the client is its own, not the echo.
        if ((!changed || slot == serverSlot) && slot != lastSlotPacket && acked >= serverSlotSeq) {
            echoFrom = lastSlotPacket;
            echoTick = tick;
        }
        if (acked > serverSlotSeq) {
            serverSlot = -1;
        }
        // syncCurrentPlayItem sends C09 only when the slot differs from the last one it sent.
        slotRepeated = lastSlotPacket >= 0 && slot == lastSlotPacket;
        slotPacket = slot;
        lastSlotPacket = slot;
        slotPacketCount = clientPackets;
        if (slot >= 0 && slot <= 8) {
            heldSlot = slot;
            slotBefore = slot;
        }
        int item = nextUsedItem;
        nextUsedItem = -1;
        // Switching items stops an item use on the server.
        flagPacket(nanos, FlagCause.HELD_ITEM, -1);
        if (changed && !offhandUse) {
            itemUseEnd(false);
            if (back) {
                itemUseMayGoOn();
            }
        }
        if (changed && item == ITEM_TOTEM) {
            for (OffhandListener listener : listeners.offhand) {
                try {
                    listener.onTotemHeld(this, nanos);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        }
    }

    /** {@link #clickedItem()} when the click carried no item record (traces before 2026-11-23). */
    public static final int NO_ITEM = Integer.MIN_VALUE;

    @Override
    public void clientClickedItem(long nanos, int itemId) {
        window.clickedItem(itemId);
    }

    /** {@link #clickAction()} when the click carried no action record (traces before 2026-11-23). */
    public static final int NO_ACTION = Integer.MIN_VALUE;

    @Override
    public void clientClickAction(long nanos, int actionNumber) {
        window.clickAction(actionNumber);
    }

    /**
     * The action number of the {@code C0E} being dispatched, or {@link #NO_ACTION}; only valid inside
     * {@link WindowListener#onWindowClick}.
     */
    public int clickAction() {
        return window.clickAction();
    }

    /**
     * A {@code C0E} before the one being dispatched was dropped after its action record (CrasherB), so the client's
     * counter of some window moved without a dispatched click; only valid inside {@link WindowListener#onWindowClick}.
     */
    public boolean clickDropped() {
        return window.clickDropped();
    }

    /**
     * The 1.8 item id the {@code C0E} being dispatched carries (-1 for an empty slot), or {@link #NO_ITEM}; only valid
     * inside {@link WindowListener#onWindowClick}.
     */
    public int clickedItem() {
        return window.clickedItem();
    }

    @Override
    public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
        clientPackets++;
        charge.onWindowClick();
        // 1.13+ handle the screen's input while the frame polls its events, after its ticks: no tick's action.
        if (Protocols.windowClicksInTick(protocol)) {
            orderAction(ORDER_WINDOW_CLICK);
        }
        if (Protocols.translatorAnswersClicks(protocol)) {
            translatorAnswerDue = clientPackets;
            translatorAnswerWindow = windowId;
        }
        boolean hand = movesHand(windowId, slot, button, mode);
        window.click(windowId, latency.ackedSequence(), hand);
        if (hand || takesUsedStack(windowId, slot, button, mode)) {
            ownStackChange();
        }
        for (WindowListener listener : listeners.window) {
            try {
                listener.onWindowClick(this, windowId, slot, button, mode, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
        window.clickDispatched();
    }

    @Override
    public void clientCloseWindow(long nanos, int windowId) {
        clientPackets++;
        window.clientClose();
        translatorWindowOpen = false;
        for (WindowListener listener : listeners.window) {
            try {
                listener.onWindowClose(this, false);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void clientStatus(long nanos, int action) {
        clientPackets++;
        if (action == STATUS_OPEN_INVENTORY) {
            // Minecraft.runTick sends C16 right before displayGuiScreen(new GuiInventory).
            window.openInventory(latency.ackedSequence());
            for (WindowListener listener : listeners.window) {
                try {
                    listener.onOpenInventory(this, nanos);
                } catch (Throwable failure) {
                    ListenerFailures.failed(listener, failure);
                }
            }
        }
        for (StatusListener listener : listeners.status) {
            try {
                listener.onClientStatus(this, nanos, action);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void serverOpenWindow(long nanos, int windowId) {
        // Open on the client only once it processed the packet: proven by the first click.
        window.serverOpen(windowId);
        translatorWindowOpen = true;
        swingDropThisTick = true;
        for (WindowListener listener : listeners.window) {
            try {
                listener.onServerOpenWindow(this, windowId, nanos);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void serverCloseWindow(long nanos, int windowId) {
        window.serverClose(latency.sentSequence());
        translatorWindowOpen = false;
        for (WindowListener listener : listeners.window) {
            try {
                listener.onWindowClose(this, true);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void serverHeldItemChange(long nanos, int slot) {
        charge.onServerHeldItemChange(slot, latency.sentSequence());
        if (slot < 0 || slot > 8) {
            return;
        }
        if (latency.ackedSequence() > serverSlotSeq) {
            slotBefore = heldSlot;
        }
        serverSlotSeq = latency.sentSequence();
        serverSlot = slot;
        if (slot != heldSlot) {
            heldSlot = slot;
            itemUseEnd(true);
            if (slot == slotBefore) {
                // Away and back while neither had arrived: a client that gets both before one tick never sees another
                // stack in its hand, and the use goes on.
                itemUseMayGoOn();
            }
        }
        for (ItemUseListener listener : listeners.itemUse) {
            try {
                listener.onServerSlot(this);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    @Override
    public void traceItemUse(long nanos, int kind) {
        nextUseKind = kind;
    }

    @Override
    public void traceUsedItem(long nanos, int itemId, int data) {
        nextUsedItem = itemId;
        nextUsedData = data;
        if (itemId == ITEM_SPEAR && Protocols.picksWithItemRange(protocol)) {
            attacks.spear();
        }
    }

    /**
     * During {@link ItemUseListener#onItemUse}: the 1.8 item id of the used item ({@link #traceUsedItem}), -1 if not
     * known (traces before 2026-12-19). On a modern server also during {@link PlaceListener#onBlockPlace}.
     */
    public int usedItemId() {
        return usedItem;
    }

    /** During {@link ItemUseListener#onItemUse}: the used item's damage value (potion type). */
    public int usedItemData() {
        return usedData;
    }

    @Override
    public void serverSetSlot(long nanos, int windowId, int slot) {
        charge.onSetSlot(windowId, slot, latency.sentSequence());
        if (windowId == -1) {
            // The stack on the cursor.
            return;
        }
        if (windowId == 0 && slot >= HOTBAR_FIRST_SLOT && slot <= HOTBAR_LAST_SLOT) {
            slotChange(slot - HOTBAR_FIRST_SLOT);
        }
        if (offhandUse && slot == OFFHAND_SLOT || windowId == 0 && heldSlot >= 0 && slot == HOTBAR_FIRST_SLOT + heldSlot) {
            itemUseEnd(true);
        } else if (windowId != 0 || heldSlot < 0 && slot >= HOTBAR_FIRST_SLOT && slot <= HOTBAR_LAST_SLOT) {
            // Another window holds the hotbar at other indices: any change may replace the stack in hand.
            itemUseMayEnd();
        }
    }

    private void slotChange(int slot) {
        long acked = latency.ackedSequence();
        while (slotChangeCount > 0 && acked > slotChangeSeq[slotChangeHead]) {
            slotChangeHead = (slotChangeHead + 1) % SLOT_CHANGES;
            slotChangeCount--;
        }
        if (slotChangeCount == SLOT_CHANGES) {
            slotChangeLost = slotChangeSeq[slotChangeHead];
            slotChangeHead = (slotChangeHead + 1) % SLOT_CHANGES;
            slotChangeCount--;
        }
        int i = (slotChangeHead + slotChangeCount++) % SLOT_CHANGES;
        slotChanged[i] = slot;
        slotChangeSeq[i] = latency.sentSequence();
    }

    @Override
    public void serverSlotItem(long nanos, int windowId, int slot, int item) {
        charge.slotItem(windowId, slot, item);
    }

    @Override
    public void serverWindowItems(long nanos, int windowId) {
        charge.onWindowItems(windowId, latency.sentSequence());
        itemUseEnd(true);
    }

    /**
     * The client is hitting a block ({@code PlayerControllerMP.isHittingBlock}): holding the button on it swings and
     * syncs the slot every tick without a packet until its ABORT or FINISH.
     */
    public boolean digging() {
        return digging;
    }

    /**
     * {@link #clientPackets()} of the last {@code C09} that a hidden attack ({@link #clientHiddenAttack}) directly
     * followed, i.e. that attack's slot sync; -1 for none.
     */
    public long slotSyncedByHiddenAttack() {
        return hiddenSyncedSlot;
    }

    /**
     * The attack button may still be down since the last dig's ABORT: the client then digs on at the same block, with a
     * swing and a slot sync every tick, without a new START ({@link ResumedDig}).
     */
    public boolean mayResumeDig() {
        return resumedDig.mayHold();
    }

    /**
     * True if a {@code C0A} arrived since the previous flying packet. {@code clickMouse} swings before its
     * {@code C02} or {@code C07} START; holding the button swings after the START it sends.
     */
    public boolean swungThisTick() {
        return swungThisTick;
    }

    /** {@link #clientPackets()} of the last {@code C0A}, -1 before the first. */
    public long lastSwingPacket() {
        return swingPacket;
    }

    /** Valid during {@link TickListener} callbacks: a {@code C0A} arrived in the tick that just ended. */
    public boolean swungInTick() {
        return swungInTick;
    }

    /**
     * Valid during {@link TickListener} callbacks: ViaVersion may have dropped an arm swing of the tick that just ended,
     * because a window the server opened was open in its view ({@link Protocols#swingDroppedInWindow}).
     */
    public boolean swingMayBeDroppedInTick() {
        return swingDropInTick && modernSelf == null && Protocols.swingDroppedInWindow(protocol);
    }

    /** Between flying packets: ViaVersion may have dropped an arm swing since the last one ({@link #swingMayBeDroppedInTick}). */
    public boolean swingMayBeDropped() {
        return swingDropThisTick && modernSelf == null && Protocols.swingDroppedInWindow(protocol);
    }

    /** The hotbar slot (0-8) the client holds in wire order, or -1 before the first slot change was seen. */
    public int heldSlot() {
        return heldSlot;
    }

    /**
     * The transaction after which the client's stack in hand may be replaced by a slot packet on its way, also one
     * written while the server took another slot for the one in hand; {@link Long#MAX_VALUE} with none on its way.
     */
    public long handChangeSeq() {
        long acked = latency.ackedSequence();
        if (acked <= slotChangeLost) {
            return acked;
        }
        for (int k = 0; k < slotChangeCount; k++) {
            int i = (slotChangeHead + k) % SLOT_CHANGES;
            if (slotChanged[i] == heldSlot && acked <= slotChangeSeq[i]) {
                return slotChangeSeq[i];
            }
        }
        return Long.MAX_VALUE;
    }

    /**
     * The slot of the client's last {@code C09}, or -1. The client also reports the slot an {@code S09} gave it, in the
     * next tick ({@code syncCurrentPlayItem}), and a switch of its own just before that is never reported.
     */
    public int reportedSlot() {
        return lastSlotPacket;
    }

    /**
     * True if the client may hold another stack than the one the server has in the player's hand: a packet that changes it
     * is on its way, or the client dropped from it (Q). {@code EntityPlayerSP.dropOneItem} only sends the {@code C07}, and
     * the client keeps the stack until the server's {@code S2F}, written after the next transaction at the latest.
     */
    public boolean handMayDiffer() {
        long acked = latency.ackedSequence();
        return acked <= handSeq || dropSeq >= 0 && acked < dropSeq + 2 || handChangeSeq() != Long.MAX_VALUE;
    }

    /** True if the client may not be hungry ({@code FoodStats.needFood}): it has not processed an S06 that says so. */
    public boolean mayBeFull() {
        return foodSent >= FULL_FOOD || latency.ackedSequence() <= hungrySeq;
    }

    /**
     * True if the client may hold another item than the one the server has in the player's hand: an {@code S09}, or a slot
     * packet with another item, is on its way.
     */
    public boolean handItemMayDiffer() {
        long acked = latency.ackedSequence();
        return acked <= serverSlotSeq || acked <= (heldSlot < 0 ? handSeq : charge.otherItemSeq(heldSlot));
    }

    /**
     * True if the client may have changed its slot for the server after it answered transaction {@code acked}: it had not
     * proven by then that it processed the last {@code S09}, respawn or join.
     */
    public boolean serverMayHaveChangedSlotAfter(long acked) {
        return acked <= serverSlotSeq || acked <= newPlayerSeq;
    }

    /**
     * Valid during {@link FlagCause#HELD_ITEM} callbacks: the {@code C09} names the slot the client's last {@code C09}
     * named. {@code PlayerControllerMP.syncCurrentPlayItem} sends one only when the slot changed (a server {@code S09}
     * changes the client's slot, not the controller's, so its echo is a change too).
     */
    public boolean slotRepeated() {
        return slotRepeated;
    }

    /** Valid during {@link FlagCause#HELD_ITEM} callbacks: the raw slot of that {@code C09}. */
    public int slotPacket() {
        return slotPacket;
    }

    /**
     * Valid during {@link TickListener} callbacks: the tick-ending flying packet carried a rotation ({@code C05} or
     * {@code C06}); {@code self().yaw()}/{@code pitch()} are then its values. Teleport answers are not ticks.
     */
    public boolean tickHadLook() {
        return tickHadLook;
    }

    /**
     * The tick's flying packet was a position-and-look at the position last sent with the onGround last sent, the shape
     * of a 1.17+ use rotation ({@link UseRotations}): if ViaVersion cancelled the use after it (a sword's main-hand use
     * while it blocks with a shield), it went on as a flying packet, and the client's own next one carries the same
     * rotation, because a use never moves {@code yRotLast}. Never for 1.8.9 or 1.9-1.16.
     */
    public boolean tickMaybeUse() {
        return tickMaybeUse;
    }

    /**
     * Valid during {@link TickListener} callbacks: the tick-ending flying packet carried neither a position nor a
     * rotation and left onGround as it was ({@code C03} with the same ground). A 1.8 client sends one in every idle
     * tick; a 1.9+ client only when its ground changes, 1.21.2+ also when it touches or leaves a wall. The idle packets
     * a translator writes for skipped ticks never get here ({@code idlePacket}).
     */
    public boolean tickStatusOnly() {
        return tickStatusOnly;
    }

    /**
     * Valid during {@link TickListener} callbacks, for a client that skips idle ticks ({@link #skipsTicks}) or a tick
     * with a {@link #clientUseRotation} before it: the tick's position is farther from the last sent one than a tick
     * after a skipped one can move ({@link IdleSkips}), so the client sent a flying packet for every tick since. A tick
     * without this proof may still follow the previous one directly.
     */
    public boolean movedEveryTick() {
        return movedEveryTick;
    }

    /**
     * ViaVersion runs on this server and its idle filler never reaches the checks: the server ticks an idle player
     * itself ({@code nms-player-ticking}), or no one does ({@code simulate-pt} off). Every flying packet is then the
     * client's own (or written for one of its uses). False if the filler may arrive, or if it is not known.
     */
    public boolean idleFillerHidden() {
        return viaSettingsReported && ((viaSettings & ViaSettings.NMS_PLAYER_TICKING) != 0
                || (viaSettings & ViaSettings.SIMULATE_PT) == 0);
    }

    public UUID uuid() {
        return uuid;
    }

    public String name() {
        return name;
    }

    public LatencyTracker latency() {
        return latency;
    }

    /** What the packets prove about a 1.9+ client's attack charge (meaningless for 1.8 and 1.7 clients). */
    public AttackCharge attackCharge() {
        return charge;
    }

    public SelfState self() {
        return self;
    }

    public EntityTracker entities() {
        return entities;
    }

    /**
     * Players the server shows only this client to see whether it attacks them (KillAuraK's bait, KillAuraL's clone):
     * followed exactly like the real ones, tick for tick, but unknown to every check that reads {@link #entities}.
     */
    public EntityTracker decoys() {
        return decoys;
    }

    /** Mobs beyond the full model's cap ({@link MobHulls}). */
    public MobHulls mobHulls() {
        return mobHulls;
    }

    /** The fireballs this client shows ({@link Fireballs}). */
    public Fireballs fireballs() {
        return fireballs;
    }

    /** Mobs this client knows about (see {@link MobSizes}); separate from the players in {@link #entities()}. */
    public EntityTracker mobs() {
        return mobs;
    }

    public GameModeTracker gameMode() {
        return gameMode;
    }

    /** The client's world border per tick ({@link ClientBorder#at} on the main thread). */
    public ClientBorder border() {
        return border;
    }

    @Override
    public void serverWorldBorder(long nanos, int action, double centerX, double centerZ, double oldDiameter,
            double newDiameter, long lerpMillis, int worldSize) {
        border.border(action, centerX, centerZ, oldDiameter, newDiameter, lerpMillis, worldSize,
                latency.sentSequence(), nanos);
    }

    /** Window the client claims to have open (0 = its own inventory), or -1 when none is. */
    public int openWindow() {
        return window.openWindow();
    }

    /** True when the open window is certainly open on the client (it sent C16 for it, or clicked in it). */
    public boolean windowProven() {
        return window.proven();
    }

    /** Valid during {@link TickListener} callbacks: C0E clicks of this tick. */
    /**
     * World actions (attack, arm swing, dig start, block or item click) that arrived this tick while a window was
     * certainly open on the client. {@code displayGuiScreen} releases every key binding and mouse input goes to the
     * screen, so a 1.8.9 client sends none of them until it closed the window (C0D) or the server closed it.
     */
    public int windowWorldActionsThisTick() {
        return window.worldActionsThisTick();
    }

    /** The last of {@link #windowWorldActionsThisTick()}: {@link #WORLD_ATTACK} ... {@link #WORLD_USE}. */
    public int windowWorldAction() {
        return window.worldAction();
    }

    /** C16 and window clicks that arrived this tick. */
    public int windowProofsThisTick() {
        return window.proofsThisTick();
    }

    public int windowClicksThisTick() {
        return window.clicksThisTick();
    }

    /**
     * Window clicks this tick that may have moved a sword or bow in hand, which ends its use on the client without a
     * packet (KillAuraE/J, AutoBlockA, BadPacketsG). Always 0 up to 1.8.9: the inventory key lets every key go
     * ({@code setIngameNotInFocus}) and {@code runTick}, which reads the use key behind that screen too
     * ({@code GuiInventory.allowUserInput}), releases the item in that same tick, so a click in window 0 comes after a
     * {@code C07} release; until 2026-12-22 one click without effect (mode 3 in survival) hid a whole block. From 1.9:
     * only clicks in the own inventory (window 0) on the hotbar slot in hand, or a number-key swap ({@code mode} 2) with
     * that slot, can: a sword or bow is a stack of one, so no shift click, drag or double click elsewhere can merge into
     * it or collect it, and any other window was opened with an {@code S30} that already ended the use on the client
     * before it could click there. A middle click ({@code mode} 3) copies the stack in creative and does nothing else. A
     * click on any other slot or in a window the server never opened (which it ignores) moved nothing; until 2026-12-20
     * (review) every click counted, so one ignored click per block made the use invisible to these checks.
     */
    public int handClicksThisTick() {
        return window.handClicksThisTick();
    }

    /** The click may move the stack in the held hotbar slot (any hotbar slot while the held slot is unknown). */
    private boolean movesHand(int windowId, int slot, int button, int mode) {
        if (windowId != 0 || mode == CLICK_MODE_CLONE || !Protocols.newerThan18(protocol)) {
            return false;
        }
        if (heldSlot < 0) {
            return mode == CLICK_MODE_SWAP || slot >= HOTBAR_FIRST_SLOT && slot <= HOTBAR_LAST_SLOT;
        }
        return slot == HOTBAR_FIRST_SLOT + heldSlot || mode == CLICK_MODE_SWAP && button == heldSlot;
    }

    /**
     * A 1.9+ client's other clicks that may take away the stack it uses: collecting its item into the cursor (food), and
     * the off hand's shield (its slot, which ViaVersion sends as a throw outside the window, and its swap key). In a
     * window the server opened any click may; a click in one it never opened moves nothing.
     */
    private boolean takesUsedStack(int windowId, int slot, int button, int mode) {
        if (mode == CLICK_MODE_CLONE) {
            return false;
        }
        return windowId == 0 ? mode == CLICK_MODE_COLLECT || slot < 0 || slot >= OFFHAND_SLOT
                || mode == CLICK_MODE_SWAP && (button < 0 || button > 8) : windowId == window.serverWindow();
    }

    /**
     * Sequence written before the last packet with which the server moved this player (velocity, explosion, teleport,
     * respawn); the client has applied it once {@code latency().ackedSequence()} reached it.
     */
    public long serverMotionSeq() {
        return serverMotionSeq;
    }

    /**
     * When the velocity or explosion being dispatched (the last one) was written. Network thread (the writer), like
     * the listeners that read it.
     */
    public long serverMotionNanos() {
        return serverMotionNanos;
    }

    /**
     * True if the client may be dead at {@code acked} ({@code latency().ackedSequence()}): from the acknowledgement of
     * the transaction before its death packet until one after its respawn. A dead client moves by the motion
     * {@code EntityPlayer.onDeath} set, with no input and a 0.2 box, which no movement check models; it cannot attack.
     */
    /**
     * True if the client is certainly dead now: it answered a transaction written after its death packet ({@code S06}
     * health 0 or {@code S19} status 3, both set the health to 0 on the client) and has not answered the one written
     * just before its respawn ({@code S07}), so it processed the death and not yet the respawn.
     */
    public boolean certainlyDead() {
        return life.certainlyDead(latency.ackedSequence());
    }

    /**
     * Valid during {@link TickListener} callbacks: the first world action of this span ({@code WORLD_ATTACK},
     * {@code WORLD_SWING}, {@code WORLD_DIG} start, {@code WORLD_USE} block/item click, or {@code WORLD_INTERACT}) sent
     * while {@link #certainlyDead()}, or -1. A dead 1.8.9 client has {@code GuiGameOver} open from the first tick
     * after the death, and no screen passes clicks or keys to the world.
     */
    public int deadActionThisTick() {
        return deadActionThisTick;
    }

    public boolean possiblyDead(long acked) {
        return life.possiblyDead(acked);
    }

    public RidingTracker riding() {
        return riding;
    }

    /** This player's own entity id, or -1 before {@code S01 JoinGame}. */
    public int selfEntityId() {
        return selfEntityId;
    }

    /** {@link #answersStalled}: own transactions unanswered this long beyond the floor make every hit impossible. */
    public static final long ANSWER_STALL_NANOS = 1_000_000_000L;

    /**
     * True if the oldest own transaction has waited more than {@link #ANSWER_STALL_NANOS} beyond the floor round
     * trip (or beyond nothing, once no answer is left to give a floor). A client that stops answering keeps every
     * teleport pending, so its attacks have no known attacker state and cannot be judged; it also aims at a world it
     * stopped acknowledging. A legit downlink frozen that long loses the hit (its view is a second old anyway).
     */
    public boolean answersStalled(long nanos) {
        long floor = latency.floorNanos(nanos);
        return latency.oldestPendingAgeNanos(nanos) > ANSWER_STALL_NANOS + Math.max(0L, floor);
    }

    /**
     * How far beyond {@code floor} this player's answers come while not fighting ({@link CalmJitter#allowanceNanos}), or
     * -1 while fewer than 10 of the last 60 seconds were calm. Network thread.
     */
    public long calmAllowanceNanos(long nanos, long floor) {
        return attacks.calmAllowanceNanos(nanos, floor);
    }

    /**
     * How far the latest right click on an entity lay beyond the entity reach when it arrived (positive = impossible),
     * or NaN when it could not be judged. Set before the interact listeners run.
     */
    public double lastInteractExcess() {
        return lastInteractExcess;
    }

    /**
     * During {@link InteractListener#onInteract}: whether this right click's hit point was queued, so its geometry (and
     * its {@link #lastInteractExcess}) reaches {@link InteractListener#onHitPoint} at the end of its tick.
     */
    public boolean lastInteractQueued() {
        return lastInteractQueued;
    }

    /**
     * For the attack just received ({@link #clientAttack}): blocks by which even the nearest point of the target's
     * hitbox is beyond reach, or NaN if it cannot be judged. Positive means no legitimate client could have hit.
     */
    public double lastAttackPointExcess() {
        return lastAttackPointExcess;
    }

    /** Attacks dropped because more than 16 arrived in one client tick (a client that skips ticks has them judged). */
    public long droppedAttacks() {
        return attacks.droppedAttacks();
    }

    /** Attacks of a tick-skipping client judged on arrival, beyond what its span holds ({@code UNAIMED}). */
    public long unaimedAttacks() {
        return attacks.unaimedAttacks();
    }

    /**
     * Attacks that arrived without their arm swing: for 1.8 directly before them (a {@code C0A} with no flying packet,
     * sneak/sprint action or other attack in between), for 1.9+ as the next packet after them
     * ({@link Protocols#swingsAfterAttack}; a transaction answer may come between). A 1.9+ attack is
     * counted when the packet after it arrives.
     */
    public long attacksWithoutSwing() {
        return attacksWithoutSwing;
    }

    /** The target of the last 1.9+ attack counted in {@link #attacksWithoutSwing}, or -1. */
    public int noSwingTarget() {
        return noSwingTarget;
    }

    /**
     * Ticks the client may have run without a flying packet before the last tick-ending one ({@link SkippedTicks}
     * bound, 0 when its move proves none): 0 means that packet's span was one tick. Always 0 for a client that ends
     * every tick with one, but after a teleport answer that hides a tick ({@link #answersHideTicks}). Never 0 where the
     * delay fell since every earlier packet, so that arrival times cannot tell ({@link SkippedTicks#most}: the burst
     * after a long stall). It is a measurement all the same, wrong for about one span with a skipped tick in 5,000;
     * {@link #tickCertain} cannot err.
     */
    public int skippedBeforeTick() {
        return skippedBeforeTick;
    }

    /**
     * {@link #skippedBeforeTick} for checks that fail a single tick: at least one more, unless the move itself proves that
     * none was skipped ({@link #movedEveryTick}) or the line is steady enough for the bound to hold
     * ({@link SkippedTicks#mostUnsteady}). On a line that loses packets both ways the bound is a tick too low for one span with
     * a skipped tick in 300; this one for 4 of 396,000 on 16 simulated networks ({@code SkippedTicksSimulationTest}).
     */
    public int maySkipBeforeTick() {
        return maySkipBeforeTick;
    }

    /** {@link #tickGap} when nothing bounds the ticks the span may hold ({@link #unprovenSpans}). */
    private static final int UNBOUNDED_GAP = 1 << 16;

    /**
     * Whether everything the client sent since the previous tick-ending flying packet certainly lies in the last one's
     * tick, whatever the network did: the client ends every tick with a flying packet, or this one moved it further than
     * a tick after a skipped one can ({@link #movedEveryTick}).
     */
    public boolean tickCertain() {
        return !skipsTicks() || movedEveryTick && skippedBeforeTick == 0;
    }

    /**
     * True when the ticks the client may have run without a flying packet are known within limits: always for one that
     * ends every tick with one, else once a window of flying packets bounds them ({@link SkippedTicks#anchored}).
     */
    boolean skippedTicksBounded() {
        return !skipsTicks() || skippedTicks.anchored() && unprovenSpans == 0 && skippedBeforeTick < UNBOUNDED_GAP;
    }

    /**
     * Valid during {@link TickListener} callbacks: the most ticks beyond one that the span since the previous
     * tick-ending flying packet may hold, for checks that count ticks; 0 when it is one tick
     * ({@link #skippedBeforeTick}). Always 0 for a client that ends every tick with a flying packet (1.8; 1.21.2+ with
     * {@link #clientTickEnd}, but where {@link #answersHideTicks}). One skipped tick may show in the gaps of many
     * packets: a check that adds them up, or leaves a span out for one, counts them with a {@link SkipClock}.
     */
    public int tickGap() {
        return skippedBeforeTick;
    }

    /**
     * Valid during {@link TickListener} callbacks: the span since the previous tick-ending flying packet was certainly
     * one tick: {@link #tickGap} is 0 and measured against a full second of packets ({@link SkippedTicks#anchored}).
     */
    public boolean oneTick() {
        return oneTick;
    }

    /**
     * Between tick-ending flying packets: for a packet arriving at {@code nanos}, the most ticks beyond its own the
     * client may have run since the last tick-ending flying packet ({@link #tickGap} as a flying packet arriving then
     * would get it). 0 for a client that ends every tick with a flying packet.
     */
    public int tickGapAt(long nanos) {
        return gapAt(nanos, 0L);
    }

    /**
     * Between tick-ending flying packets: the most ticks the client may have ended since the last one when it clicked
     * in a window at {@code nanos}. Up to 1.12.2 a click is part of a tick, which has not ended; from 1.13 it comes
     * between ticks, so one more may have ({@link Protocols#windowClicksInTick}). 0 for a client that ends every tick
     * with a flying packet.
     */
    public int ticksEndedBeforeClick(long nanos) {
        return gapAt(nanos, Protocols.windowClicksInTick(protocol) ? 0L : SkippedTicks.TICK_NANOS);
    }

    private int gapAt(long nanos, long more) {
        return skipsTicks() && unprovenSpans > 0 ? UNBOUNDED_GAP : mostTicksSince(nanos, more);
    }

    /** {@link #tickGapAt}, with room for {@code more} nanoseconds of ticks since the packet's own. */
    private int mostTicksSince(long nanos, long more) {
        return skipsTicks()
                ? skippedTicks.most(skippedTicks.bound(nanos + more), nanos, latency.answeredNanos(nanos)) : 0;
    }

    /**
     * Valid during {@link TickListener} callbacks: {@link #tickGap}, but 0 instead of up to {@value #SLIDE_GAP} while the
     * player slid on from its last sent move. A tick without a packet moves less than the threshold ({@code
     * LocalPlayer.sendPosition}), and with the keys let go a tick keeps {@value #GROUND_FRICTION} of the last one's move
     * on normal ground (more on ice and in the air). Only keys against the motion stop a player faster, so this is no
     * proof for one tick: it is for checks that judge how a player's hits are timed over many of them, where a client
     * that delays its packets at every hit would otherwise always seem to have skipped a tick there.
     */
    public int likelyGap() {
        return slidBefore && skippedBeforeTick <= SLIDE_GAP ? 0 : skippedBeforeTick;
    }

    /** As {@link #likelyGap}, for a packet arriving at {@code nanos} ({@link #tickGapAt}). */
    public int likelyGapAt(long nanos) {
        int gap = tickGapAt(nanos);
        return sliding && gap <= SLIDE_GAP ? 0 : gap;
    }

    private boolean slides(double dx, double dz) {
        double most = Protocols.movementThreshold(protocol) / GROUND_FRICTION;
        return dx * dx + dz * dz > most * most;
    }

    /** {@link #likelyGap}: more ticks than this are no delayed packet but a player who stopped. */
    private static final int SLIDE_GAP = 2;
    /** Share of a tick's move the next one keeps on normal ground: 0.6 (slipperiness) times 0.91. */
    private static final double GROUND_FRICTION = 0.546D;

    /** The earliest {@link SkippedTicks#clock} of the last second's flying packets, for {@link #skippedSince}. */
    public double skipClockFloor() {
        return skippedTicks.floor();
    }

    /**
     * Valid during {@link TickListener} callbacks: the most ticks the client may have run without a flying packet
     * between an earlier one and this one. {@code gaps} is the sum of {@link #tickGap} from that packet to this one, both
     * counted, {@code floor} the {@link #skipClockFloor} at that packet. The sum counts a delay again in every span it
     * reaches into; the clock counts it once.
     */
    public long skippedSince(long gaps, double floor) {
        if (gaps == 0L) {
            return gaps;
        }
        double ticks = (skippedTicks.now() - floor + SkippedTicks.SLACK_NANOS) / SkippedTicks.TICK_NANOS;
        return Math.max(0L, Math.min(gaps, (long) ticks));
    }

    /** The tick-ending flying packets of a client that skips idle ticks ({@link SkipClock}). */
    public SkippedTicks skippedTicks() {
        return skippedTicks;
    }

    /**
     * A time the client's tick now arriving cannot have run before: when the server wrote the transaction the client
     * answered last (the same TCP stream, so the answer came first), or the smallest long before any answer.
     */
    public long clientClock() {
        return latency.ackedSequence() == 0 ? Long.MIN_VALUE : latency.lastAckNanos() - latency.lastRttNanos();
    }

    /** Swing packets ({@code C0A}) received so far: a 1.9+ client swings once in every tick it digs. */
    public long swings() {
        return swings;
    }

    /** Teleport answers matched so far: each is a frame-start packet, sent from the client's packet handler. */
    public long teleportAnswers() {
        return teleports.answers();
    }

    /**
     * The times something other than its own move placed the client: {@link #teleportAnswers} and the ticks that fit a
     * client put back out of a block ({@link PutBacks}).
     */
    public long placements() {
        return teleports.answers() + (putBacks == null ? 0L : putBacks.count());
    }

    /** During {@link TickListener} callbacks: where the client may have been put back before this tick, or null. */
    public PutBacks putBack() {
        return putBacks != null && putBacks.possible() ? putBacks : null;
    }

    /**
     * During {@link TickListener} callbacks: the axes ({@link #RELATIVE_POSITION} bits) whose motion every teleport
     * answered since the last tick left alone, relative ones ({@code handlePlayerPosLook} clears the motion of an
     * absolute axis only). All of them if none was answered.
     */
    public int teleportAnswerKeeps() {
        return teleports.answerKeeps();
    }

    /** During {@link TickListener} callbacks: the tick's packet may have been the last teleport's answer instead. */
    public boolean maybeTeleportAnswer() {
        return teleports.maybeAnswer();
    }

    /** During {@link TickListener} callbacks after an answer: {@code MovementPredictor.Tick#resetDoubt}. */
    public int teleportAnswerDoubt() {
        return teleports.answerDoubt();
    }

    /**
     * Own velocities ({@link #serverMotions}) written before the teleport answered last: the client handled them before
     * it.
     */
    public long teleportAnswerMotions() {
        return teleports.answerMotions();
    }

    /** Own velocities written before the last answered teleport with an absolute x: it cleared what they set of it. */
    public long teleportClearedX() {
        return teleports.clearedX();
    }

    public long teleportClearedY() {
        return teleports.clearedY();
    }

    public long teleportClearedZ() {
        return teleports.clearedZ();
    }

    /**
     * Own velocities written before the first teleport the client has not answered ({@link Long#MAX_VALUE} with none):
     * it handles its packets in order, so none written later has reached it.
     */
    public long pendingTeleportMotions() {
        return teleports.pendingMotions();
    }

    /** Teleports given up without an answer matched to them: where the client went, and when, is not known. */
    public long lostTeleports() {
        return teleports.lost();
    }

    /** Respawns the client has processed: a change means that its packets come from a new player entity. */
    public int newEntities() {
        return newEntities;
    }

    /** Own velocities written so far ({@code S12} for this player, {@code S27}), counted before the listeners run. */
    public long serverMotions() {
        return serverMotions;
    }

    /**
     * Movement packets so far that the client sent from its packet handler instead of a tick: its answers to teleports
     * and, on a modern server, to rotations ({@link #serverRotation}).
     */
    public long packetAnswers() {
        return turns == null ? teleports.answers() : teleports.answers() + turns.answers();
    }

    /** x of the last teleport answer; see {@link #teleportAnswers()}. */
    public double teleportAnswerX() {
        return teleports.answerX();
    }

    public double teleportAnswerY() {
        return teleports.answerY();
    }

    public double teleportAnswerZ() {
        return teleports.answerZ();
    }

    /**
     * Valid during {@link TickListener} callbacks: true if the client may have applied a server-set rotation (an S08
     * of any kind, or a respawn) since the previous tick-ending flying packet, so this tick's rotation change need not
     * come from the mouse.
     */
    public boolean rotationForcedThisTick() {
        return serverRotations.forcedThisTick();
    }

    /**
     * Valid during attack and {@link TickListener} callbacks: true if the client may have rendered through another
     * entity (S43) since the previous tick-ending flying packet. Such a span can hold many ticks without flying
     * packets, and its clicks aim from the other entity's eyes.
     */
    /**
     * True if the client may be allowed to fly or flying ({@code S39} flags 2 or 4) by the latest abilities, or by
     * the ones before while the latest is not certainly processed.
     */
    public boolean possiblyMayFly() {
        int flags = abilityFlags | (latency.ackedSequence() > abilitySeq ? 0 : abilityFlagsBefore);
        return (flags & 6) != 0;
    }

    @Override
    public void statusPing(long nanos, long rttNanos, long ageNanos) {
        if (rttNanos > 0) {
            statusRttNanos = rttNanos;
            statusAtNanos = nanos - Math.max(0L, ageNanos);
        }
    }

    @Override
    public void joinPing(long nanos, long rttNanos) {
        if (rttNanos > 0) {
            joinRttNanos = rttNanos;
        }
    }

    /** PingSpoofF: the keep-alive round trip before JoinGame, or -1. */
    public long joinRttNanos() {
        return joinRttNanos;
    }

    /** PingSpoofE: the server-list round trip measured before the join, or -1. */
    public long statusRttNanos() {
        return statusRttNanos;
    }

    /** PingSpoofE: when {@link #statusRttNanos()} was measured. */
    public long statusAtNanos() {
        return statusAtNanos;
    }

    @Override
    public void clientAbilities(long nanos, int flags) {
        clientPackets++;
        // sendPlayerAbilities runs only when the client starts or stops flying, which needs the server's may-fly or
        // flying flag (double jump with allowFlying, spectator, or landing while flying). Judged once an S39 was seen.
        if (abilitySeq != -1 && !possiblyMayFly() && illegalAbilitiesThisTick < 0) {
            illegalAbilitiesThisTick = flags;
        }
        for (MotionListener listener : listeners.motion) {
            try {
                listener.onClientAbilities(this, flags);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    /**
     * Valid during {@link TickListener} callbacks: a {@code C07} ABORT ({@code 1}) or FINISH ({@code 2}) sent this span
     * that no dig of the client allows ({@link #strayDig}), or -1 (BadPacketsX).
     */
    public int strayDigThisTick() {
        return strayDigThisTick;
    }

    /**
     * A hit on a fireball resolved this tick: {@code type} is its {@code S0E} type; for a large one the box growth
     * every look and branch needs to be hit within {@code reachLimit} (0: some could) and the nearest ray entry
     * ({@link com.rajozost.anticheat.geometry.Intersections#MISS} if no look meets it); NaN for one that cannot be
     * picked.
     */
    void fireballHit(int type, double reachExpansion, double rayDistance, double reachLimit) {
        if (type != Fireballs.LARGE) {
            unpickableHitThisTick = type;
            return;
        }
        if (fireballHitsThisTick == 0 || reachExpansion > fireballReachExpansion) {
            fireballReachExpansion = reachExpansion;
            fireballRayDistance = rayDistance;
            fireballReachLimit = reachLimit;
        }
        fireballHitsThisTick++;
    }

    /** Valid during {@link TickListener} callbacks: hits on large fireballs judged this tick (AntiFireballA). */
    public int fireballHitsThisTick() {
        return fireballHitsThisTick;
    }

    /** The worst of this tick's judged fireball hits: how much its box must grow to be hit within reach. */
    public double fireballReachExpansion() {
        return fireballReachExpansion;
    }

    /** The worst hit's nearest ray entry, {@code Intersections.MISS} when no look meets the box. */
    public double fireballRayDistance() {
        return fireballRayDistance;
    }

    public double fireballReachLimit() {
        return fireballReachLimit;
    }

    /** Valid during {@link TickListener} callbacks: the type of an unpickable fireball hit this tick, or -1. */
    public int unpickableHitThisTick() {
        return unpickableHitThisTick;
    }

    /**
     * Valid during {@link TickListener} callbacks: the flags of a {@code C13 PlayerAbilities} sent this span while the
     * server had certainly not let the client fly ({@link #possiblyMayFly()} false), or -1.
     */
    public int illegalAbilitiesThisTick() {
        return illegalAbilitiesThisTick;
    }

    @Override
    public void serverAbilities(long nanos, int flags, float flySpeed, float walkSpeed) {
        abilityFlagsBefore = latency.ackedSequence() > abilitySeq ? abilityFlags : abilityFlags | abilityFlagsBefore;
        abilityFlags = flags;
        abilitySeq = latency.sentSequence();
        for (MotionListener listener : listeners.motion) {
            try {
                listener.onServerAbilities(this, flags, flySpeed);
            } catch (Throwable failure) {
                ListenerFailures.failed(listener, failure);
            }
        }
    }

    public boolean cameraAwayThisTick() {
        return cameraAwayThisTick;
    }

    /**
     * Asks whether the next tick's left click, if it has one without a dig, was made while the tick's mouse-over
     * certainly held player {@code entityId} ({@link #clickPickedProbe}); -1 stops asking. A vanilla client then sends
     * {@code C02} on it with the swing. Costs one geometry test per such click.
     */
    public void probePick(int entityId) {
        pickProbe = entityId;
    }

    /**
     * Valid during {@link TickListener} callbacks: this tick had a left click without a dig, and every legitimate look of
     * the tick entered the probed player's box within 3.0 ({@link #probePick}; never with an omitted position, a
     * teleport, riding, spectator or another camera).
     */
    public boolean clickPickedProbe() {
        return clickPickedProbe;
    }

    /**
     * The most the client's eye can be from {@code target}'s box where both stand now, over its eye heights, its
     * release's pick border and every candidate of the target; the target must not be degraded.
     */
    public double maxPointDistance(TrackedPlayer target) {
        return attacks.maxPointDistance(target);
    }

    /** Valid during {@link TickListener} callbacks: left clicks of this tick, without digging and placing swings. */
    public int clicksThisTick() {
        return clicksThisTick;
    }

    /**
     * Valid during {@link TickListener} callbacks: every left click of this tick, also those on a block and right after
     * a release or a dig ({@link LeftClicks}), which {@link #clicksThisTick()} leaves out.
     */
    public int leftClicksThisTick() {
        return leftClicksThisTick;
    }

    /** Valid during {@link TickListener} callbacks: ticks since the last dig packet ({@code C07}), 0 for this tick's. */
    public int ticksSinceDig() {
        return ticksSinceDig;
    }

    /** Valid during {@link TickListener} callbacks: attack packets of this tick, with or without an arm swing. */
    public int attacksThisTick() {
        return attacksThisTick;
    }

    /**
     * Valid during {@link TickListener} callbacks: every hit that may have slowed the client's sprint this tick, the
     * {@link #attacksThisTick} plus {@link #clientHiddenAttack}s on entities only this client has.
     */
    public int movementAttacksThisTick() {
        return attacksThisTick + hiddenAttacksThisTick;
    }

    /** Entity id of the last camera packet, or -1 if none was sent (the player's own view). */
    public int cameraEntityId() {
        return cameraEntityId;
    }

    /** Teleports the client processed without the exact vanilla answer (a protocol anomaly). */
    public long unansweredTeleports() {
        return turns == null ? teleports.unanswered() : teleports.unanswered() + turns.unanswered();
    }

    /** Teleport ids the client confirmed that no pending teleport has (a vanilla client confirms each one once). */
    public long unknownTeleportConfirms() {
        return teleports.unknownConfirms();
    }

    /**
     * Of {@link #unansweredTeleports()}: those in a burst of setbacks to the place the client had already answered, lost
     * together with transaction answers ({@link #setbackBurstLost()}).
     */
    public long unansweredTeleportsInLostBurst() {
        return teleports.unansweredAfterSkip();
    }

    /**
     * In {@link TransactionListener#onTransactionAnomaly}: the skipped stretch held a burst of five or more setbacks to the
     * place the client had already answered (seen on a legit player stuck in a block).
     */
    public boolean setbackBurstLost() {
        return teleports.burstLost(latency.ackedSequence());
    }

    /**
     * True while the client may show its terrain screen ({@code GuiDownloadTerrain}): opened by JoinGame and by a
     * Respawn into another dimension, closed by {@code handlePlayerPosLook} when it handles the first S08 after it (the
     * answer to that S08 comes from the same handler). While it is open, 1.8.9 and 1.7.10 send a {@code C00} with id 0
     * every 20 ticks ({@code updateScreen}), an id the server never wrote.
     */
    public boolean terrainScreenMayBeOpen() {
        return teleports.answers() < terrainClosedAt;
    }

    /** Teleports sent but not yet answered by the client. */
    public int pendingTeleports() {
        return teleports.pending();
    }

    /** The own transaction written before the oldest teleport the client has not answered (-1: none). */
    long oldestTeleportSeq() {
        return teleports.oldestSeq();
    }
}
