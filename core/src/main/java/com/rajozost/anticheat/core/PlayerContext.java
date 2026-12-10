package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.CombatEvidence;
import com.rajozost.anticheat.core.latency.CalmJitter;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.EntityTracker;
import com.rajozost.anticheat.core.tracking.RidingTracker;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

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

    private static final int MAX_PENDING_ATTACKS = 16;
    private static final int TELEPORT_CAPACITY = 16;
    private static final int TELEPORT_ROTATIONS = 4;
    /** {@code S08} relative flags of yaw and pitch (1.8: Y_ROT 0x08, X_ROT 0x10). */
    public static final int RELATIVE_YAW = 0x08;
    public static final int RELATIVE_PITCH = 0x10;
    private static final int ROTATION_CAPACITY = 16;
    /** X, Y and Z bits of the S08 relative-flags field. */
    private static final int RELATIVE_POSITION_FLAGS = 0x07;
    /** C07 actions START_DESTROY_BLOCK, ABORT_DESTROY_BLOCK, STOP_DESTROY_BLOCK. */
    private static final int DIG_START = 0;
    private static final int DIG_ABORT = 1;
    private static final int DIG_FINISH = 2;
    /** {@code C07} actions that drop the held item (Q with and without Ctrl). */
    /** {@code C07} action when the client stops using an item (sword block, bow, food). */
    private static final int DIG_RELEASE_USE_ITEM = 5;
    /** Window slots of the hotbar in the player's own inventory window (window 0). */
    private static final int HOTBAR_FIRST_SLOT = 36;
    private static final int HOTBAR_LAST_SLOT = 44;
    /** C08 face of an item use without a block; it does not swing. */
    private static final int USE_ITEM_FACE = 255;
    /** blockHitDelay (5) plus one tick of packet order slack. */
    private static final int DIG_SWING_TICKS = 6;

    private final UUID uuid;
    private final String name;
    private final LatencyTracker latency = new LatencyTracker();
    private final SelfState self = new SelfState();
    private final EntityTracker entities = new EntityTracker();
    private final GameModeTracker gameMode = new GameModeTracker();
    private final RidingTracker riding = new RidingTracker();
    private int selfEntityId = -1;
    private double lastAttackPointExcess = Double.NaN;
    private final AttackGeometry geometry = new AttackGeometry();
    private final AttackResult attackResult = new AttackResult();
    private final CombatEvidence evidence = new CombatEvidence();
    private final CopyOnWriteArrayList<AttackListener> attackListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<TickListener> tickListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<TransactionListener> transactionListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<KeepAliveListener> keepAliveListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<FlagListener> flagListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<MotionListener> motionListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<ItemUseListener> itemUseListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<DigListener> digListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<PlaceListener> placeListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<FishListener> fishListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<WindowListener> windowListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<HealthListener> healthListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<DeathListener> deathListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<TeleportAnswerListener> teleportAnswerListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<VehicleListener> vehicleListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<StatusListener> statusListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<InteractListener> interactListeners = new CopyOnWriteArrayList<>();
    private long clientPackets;
    // Own canaries (S32 window 0, own id, accepted = true) the client may still be processing: id and the sequence
    // written before each. The client processes them in order, so once a later own transaction is acknowledged a
    // canary can no longer be answered by a client that read it.
    private static final int CANARY_CAPACITY = 8;
    private final short[] canaryIds = new short[CANARY_CAPACITY];
    private final long[] canarySeqs = new long[CANARY_CAPACITY];
    private int canaryCount;
    private long canariesSent;
    // The server's own S32 with accepted = false (a rejected window click) the client may still answer.
    private static final int ASKED_CAPACITY = 16;
    private final int[] askedWindows = new int[ASKED_CAPACITY];
    private final short[] askedIds = new short[ASKED_CAPACITY];
    private final long[] askedSeqs = new long[ASKED_CAPACITY];
    private int askedCount;
    private boolean askedOverflowed;
    private long foreignAnswers;
    /** Own transaction written before the last respawn: until a later one is answered, the client may still ride. */
    private long ridingResetSeq = -1;

    // Attacks waiting for the end of their tick, with their packet order facts.
    private final int[] pendingTargets = new int[MAX_PENDING_ATTACKS];
    private final long[] pendingNanos = new long[MAX_PENDING_ATTACKS];
    private final boolean[] pendingSwung = new boolean[MAX_PENDING_ATTACKS];
    private final boolean[] pendingAfterAction = new boolean[MAX_PENDING_ATTACKS];
    private final long[] pendingAcked = new long[MAX_PENDING_ATTACKS];
    private final long[] pendingAnswers = new long[MAX_PENDING_ATTACKS];
    private final long[] pendingSerials = new long[MAX_PENDING_ATTACKS];
    /** Attacks seen so far ({@link #attackSerial()}). */
    private long attackSerial;
    /** {@link #attackSerial} when the pending attacks were last resolved or discarded. */
    private long attacksSettledThrough;

    // Fresh view per pending attack (see AttackResult.freshRayDistance): x, y, z, radius per point.
    /** Points of a fresh view; a view that needs more is not judged. */
    private static final int MAX_FRESH_POINTS = 24;
    /**
     * Downlink jitter a fresh view allows on top of the floor at least: only updates written longer ago than floor +
     * this (or the player's own calm jitter, if larger) count as ones the client should already have shown.
     * Simulator (BacktrackWindowSimulationTest) and every legit trace with a floor of at most 80 ms: 0 hits outside.
     */
    public static long freshToleranceNanos = 30_000_000L;
    /**
     * Most a player's own calm jitter ({@link CalmJitter}) may widen the fresh view's cutoff beyond the floor, so a
     * client that holds packets while calm cannot open the window further.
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
     * after a round trip plus its variance). Its fresh view needs the player's own calm jitter (no benefit of the doubt
     * while it is unknown) and a window of at least {@link #highFloorWindowPerFloor} times the floor. Until 2026-12-06
     * BacktrackE did not judge such lines at all.
     */
    public static final long highFloorNanos = 80_000_000L;
    /**
     * Least window on a slow line, per unit of floor. Smallest that keeps every legit trace: 0.25 refuses one hit of
     * delta002 on Clumsy lag 75 (floor 160 ms, calm jitter 48 ms, held 98 ms).
     */
    public static double highFloorWindowPerFloor = 0.5D;
    private final CalmJitter calmJitter = new CalmJitter();
    /** A fresh client may still be interpolating towards targets written this long before its cutoff. */
    public static long interpolationNanos = 100_000_000L;
    private static final long TICK_NANOS = 50_000_000L;
    private final long[] pendingHeld = new long[MAX_PENDING_ATTACKS];
    private final boolean[] pendingStalled = new boolean[MAX_PENDING_ATTACKS];
    private final long[] pendingFloor = new long[MAX_PENDING_ATTACKS];
    private final long[] pendingWindow = new long[MAX_PENDING_ATTACKS];
    private final int[] pendingFreshCount = new int[MAX_PENDING_ATTACKS];
    private final double[] pendingFresh = new double[MAX_PENDING_ATTACKS * MAX_FRESH_POINTS * 4];
    private int pendingCount;
    private long droppedAttacks;

    // Server-set rotations (S08 of any kind, S07) the client may not have applied yet, as transaction sequence written
    // before each.
    private final long[] rotationSeqs = new long[ROTATION_CAPACITY];
    private int rotationCount;
    private boolean rotationOverflow;
    private long ackedAtLastTick;
    private boolean rotationForcedThisTick;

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

    // Teleports (S08) the client has not confirmed yet, as transaction sequence written before each.
    private final long[] teleportSeqs = new long[TELEPORT_CAPACITY];
    private final double[] teleportX = new double[TELEPORT_CAPACITY];
    private final double[] teleportY = new double[TELEPORT_CAPACITY];
    private final double[] teleportZ = new double[TELEPORT_CAPACITY];
    // Further identical teleports (same position, no transaction between) folded into an entry; each gets an answer.
    private final int[] teleportRepeats = new int[TELEPORT_CAPACITY];
    // The rotations an S08 (and its merged repeats) set: up to TELEPORT_ROTATIONS distinct ones, -1 when more or when
    // the repeats' relative flags differ. Flags are the S08's relative rotation bits.
    private final float[] teleportYaws = new float[TELEPORT_CAPACITY * TELEPORT_ROTATIONS];
    private final float[] teleportPitches = new float[TELEPORT_CAPACITY * TELEPORT_ROTATIONS];
    private final int[] teleportRotations = new int[TELEPORT_CAPACITY];
    private final int[] teleportRotationFlags = new int[TELEPORT_CAPACITY];
    private int teleportCount;

    private long unansweredTeleports;
    /** A C06 at the first pending teleport's position, in another rotation, from where the client already stood. */
    private boolean teleportAnswerDeferred;
    /**
     * The last teleport matched to an answer, until the transaction written after it is answered: its sequence (-1
     * none), position and the answer's rotation ({@link #lateAnswer}).
     */
    private long answeredSeq = -1;
    private double answeredX;
    private double answeredY;
    private double answeredZ;
    private float answeredYaw;
    private float answeredPitch;
    private long deferredAnswerNanos;
    private float deferredAnswerYaw;
    private float deferredAnswerPitch;
    /** Position of the last teleport answer (the server's own position, where the client stood after it). */
    private double teleportAnswerX;
    private double teleportAnswerY;
    private double teleportAnswerZ;
    private long teleportAnswers;
    /** Window the client has open (0 = its own inventory), or -1. See {@link #openWindow()}. */
    private int openWindow = -1;
    /** The open window is proven open on the client: it sent C16 for it or clicked in it. */
    private boolean windowProven;
    private int windowClicksThisTick;
    /** The 1.8 item id the current {@code C0E} carries (-1 empty), {@link #NO_ITEM} when the platform sent none. */
    private int clickedItem = NO_ITEM;
    /**
     * Acked sequence when the open window was last proven (C16 or a click), and the sequence written before the last
     * server close ({@code S2E}) or respawn. A proof sent before the client processed that close (a click already in
     * flight) does not show a window that is still open; one with {@code acked > close} does.
     */
    private long windowProofAcked = Long.MIN_VALUE;
    private long serverWindowCloseSeq = Long.MIN_VALUE;
    /** World actions (see {@link #WORLD_ATTACK} ...) that arrived this tick while the window was certainly open. */
    private int windowWorldActionsThisTick;
    private int windowWorldAction;
    /** Window proofs (C16, clicks) that arrived this tick. */
    private int windowProofsThisTick;
    /** Sequence written before the last packet that moved the player from the server (velocity, explosion, S08). */
    private long serverMotionSeq = Long.MIN_VALUE;
    /** Sequence written before this player's death ({@link #serverSelfDeath}), or -1 while alive. */
    private long deathSeq = -1;
    /** Sequence written before the respawn that follows {@link #deathSeq}, or -1 before it was sent. */
    private long deathRespawnSeq = -1;
    private long attacksWithoutSwing;
    /** A C0A arrived and nothing has broken the vanilla C0A, C02 order since (flying, C0B, another C02). */
    private boolean swingArmed;
    /** A sneak/sprint C0B arrived in the current client tick. */
    private boolean entityActionThisTick;
    /** Left clicks (arm swings that are not part of digging or placing) since the previous tick-ending flying. */
    private int clicksThisTick;
    /** Attack packets since the previous tick-ending flying. */
    private int attacksThisTick;
    private int hiddenAttacksThisTick;
    private boolean digging;
    /** Client ticks since the last digging packet; swings this close to one are block hits, not clicks. */
    private int ticksSinceDig = Integer.MAX_VALUE;
    private boolean placeSwingPending;
    /** What the next C08 item use does ({@link #traceItemUse}), or {@link #USE_UNKNOWN}. */
    private int nextUseKind = USE_UNKNOWN;
    /** Hotbar slot the client holds as of the last C09/S09 in wire order, or -1 before the first one. */
    private int heldSlot = -1;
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
    /** A C0A arrived since the previous flying packet. */
    private boolean swungThisTick;
    /** Valid during {@link TickListener} callbacks: a C0A arrived in the tick that just ended. */
    private boolean swungInTick;
    /**
     * Packet order (BadPacketsJ): the first in-tick action packet since the last tick-ending flying packet, with the
     * acknowledged transaction and teleport answer count at its arrival; and, during tick listeners, the action
     * that turned out to be sent after its tick's flying packet ({@link #postActionThisTick()}).
     */
    private int orderKind = -1;
    private long orderAcked;
    private long orderAnswers;
    private int postActionThisTick = -1;
    /** First world action ({@code WORLD_*}) of this span sent while the client was certainly dead, or -1. */
    private int deadActionThisTick = -1;
    /** Flags of a {@code C13} sent this span while the client certainly could not fly, or -1. */
    private int illegalAbilitiesThisTick = -1;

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

    public void addTransactionListener(TransactionListener listener) {
        transactionListeners.add(listener);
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
    }

    public void addKeepAliveListener(KeepAliveListener listener) {
        keepAliveListeners.add(listener);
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
        flagListeners.add(listener);
    }

    private void flagPacket(FlagCause cause, int target) {
        for (FlagListener listener : flagListeners) {
            listener.onFlagPacket(this, cause, target);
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

        /**
         * The client stops, or may have stopped, using its item. {@code fromServer}: a server packet that the client
         * processes later ({@code latency().sentSequence()} is the transaction written before it), so an item use that
         * arrives before the client answered the next transaction may still be ended by it.
         */
        void onItemUseEnd(PlayerContext player, boolean fromServer);
    }

    public void addItemUseListener(ItemUseListener listener) {
        itemUseListeners.add(listener);
    }

    private void itemUseEnd(boolean fromServer) {
        for (ItemUseListener listener : itemUseListeners) {
            listener.onItemUseEnd(this, fromServer);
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
        digListeners.add(listener);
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
        placeListeners.add(listener);
    }

    /**
     * Receives the bites on this player's own fishing hook ({@link ConnectionEvents#serverFishBite}), on the network
     * thread when the splash is written: {@code latency().sentSequence()} is the transaction written before it.
     */
    public interface FishListener {
        void onFishBite(PlayerContext player, long nanos);
    }

    public void addFishListener(FishListener listener) {
        fishListeners.add(listener);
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
        windowListeners.add(listener);
    }

    /** Receives {@link ConnectionEvents#serverHealth} on the network thread when the {@code S06} is written. */
    public interface HealthListener {
        void onHealth(PlayerContext player, float health, int food, long nanos);
    }

    public void addHealthListener(HealthListener listener) {
        healthListeners.add(listener);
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
        deathListeners.add(listener);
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
        teleportAnswerListeners.add(listener);
    }

    /** Receives every {@code C16 ClientStatus} action on the network thread, after the context applied it. */
    public interface StatusListener {
        void onClientStatus(PlayerContext player, long nanos, int action);
    }

    public void addStatusListener(StatusListener listener) {
        statusListeners.add(listener);
    }

    /**
     * Receives every right click on an entity ({@code C02} INTERACT and INTERACT_AT) on the network thread, on arrival.
     * {@link #clientPackets()} already counts it.
     */
    public interface InteractListener {
        void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z);
    }

    public void addInteractListener(InteractListener listener) {
        interactListeners.add(listener);
    }

    /** Raw packet fields ({@link ConnectionEvents#clientRawFields}) and attacks on players the client has removed. */
    public interface PacketFieldListener {
        void onRawFields(PlayerContext player, int kind, int a, int b, int c, int d, int e, long nanos);

        /** An attack ({@code attack}) or right click on a player whose destroy ({@code S13}) the client processed. */
        void onRemovedTarget(PlayerContext player, int entityId, boolean attack, long nanos);
    }

    private final CopyOnWriteArrayList<PacketFieldListener> packetFieldListeners = new CopyOnWriteArrayList<>();

    public void addPacketFieldListener(PacketFieldListener listener) {
        packetFieldListeners.add(listener);
    }

    @Override
    public void clientRawFields(long nanos, int kind, int a, int b, int c, int d, int e) {
        for (PacketFieldListener listener : packetFieldListeners) {
            listener.onRawFields(this, kind, a, b, c, d, e, nanos);
        }
    }

    // Players the server removed from this client (S13), with the own transaction written before: once a later one
    // is answered, the client's world has no such entity (entity ids are never reused; a new spawn removes it here).
    private static final int GONE_CAPACITY = 64;
    private final int[] goneIds = new int[GONE_CAPACITY];
    private final long[] goneSeqs = new long[GONE_CAPACITY];
    private int goneCount;

    private void addGone(int id, long seq) {
        removeGone(id);
        if (goneCount == GONE_CAPACITY) {
            System.arraycopy(goneIds, 1, goneIds, 0, GONE_CAPACITY - 1);
            System.arraycopy(goneSeqs, 1, goneSeqs, 0, GONE_CAPACITY - 1);
            goneCount--;
        }
        goneIds[goneCount] = id;
        goneSeqs[goneCount] = seq;
        goneCount++;
    }

    private void removeGone(int id) {
        for (int i = 0; i < goneCount; i++) {
            if (goneIds[i] == id) {
                System.arraycopy(goneIds, i + 1, goneIds, i, goneCount - i - 1);
                System.arraycopy(goneSeqs, i + 1, goneSeqs, i, goneCount - i - 1);
                goneCount--;
                return;
            }
        }
    }

    /** True if the client has certainly removed player {@code id} from its world. */
    public boolean certainlyRemoved(int id) {
        long acked = latency.ackedSequence();
        for (int i = 0; i < goneCount; i++) {
            if (goneIds[i] == id) {
                return acked > goneSeqs[i];
            }
        }
        return false;
    }

    private void removedTarget(int id, boolean attack, long nanos) {
        if (goneCount > 0 && certainlyRemoved(id)) {
            for (PacketFieldListener listener : packetFieldListeners) {
                listener.onRemovedTarget(this, id, attack, nanos);
            }
        }
    }

    @Override
    public void clientInteractEntity(long nanos, int entityId, boolean at, float x, float y, float z) {
        clientPackets++;
        orderAction(ORDER_INTERACT);
        if (deadActionThisTick < 0 && certainlyDead()) {
            deadActionThisTick = WORLD_INTERACT;
        }
        for (InteractListener listener : interactListeners) {
            listener.onInteract(this, nanos, entityId, at, x, y, z);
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
    }

    public void addVehicleListener(VehicleListener listener) {
        vehicleListeners.add(listener);
    }

    @Override
    public void clientRidingJump(long nanos, int boost) {
        clientPackets++;
        for (VehicleListener listener : vehicleListeners) {
            listener.onRidingJump(this, nanos, boost);
        }
    }

    @Override
    public void clientSteerVehicle(long nanos, float strafe, float forward, boolean jump, boolean unmount) {
        clientPackets++;
        for (VehicleListener listener : vehicleListeners) {
            listener.onSteerVehicle(this, nanos, strafe, forward, jump, unmount);
        }
    }

    @Override
    public void serverHealth(long nanos, float health, int food) {
        for (HealthListener listener : healthListeners) {
            listener.onHealth(this, health, food, nanos);
        }
    }

    public void addMotionListener(MotionListener listener) {
        motionListeners.add(listener);
    }

    public void addAttackListener(AttackListener listener) {
        attackListeners.add(listener);
    }

    public void addTickListener(TickListener listener) {
        tickListeners.add(listener);
    }

    /**
     * Adds {@code listener} to the list of every listener interface it implements, so a check is wired by what it
     * declares. Each list keeps the order of these calls (a check registered later hears an event later).
     */
    public void addListeners(Object listener) {
        if (listener instanceof AttackListener) {
            attackListeners.add((AttackListener) listener);
        }
        if (listener instanceof TickListener) {
            tickListeners.add((TickListener) listener);
        }
        if (listener instanceof TransactionListener) {
            transactionListeners.add((TransactionListener) listener);
        }
        if (listener instanceof KeepAliveListener) {
            keepAliveListeners.add((KeepAliveListener) listener);
        }
        if (listener instanceof MotionListener) {
            motionListeners.add((MotionListener) listener);
        }
        if (listener instanceof FlagListener) {
            flagListeners.add((FlagListener) listener);
        }
        if (listener instanceof ItemUseListener) {
            itemUseListeners.add((ItemUseListener) listener);
        }
        if (listener instanceof DigListener) {
            digListeners.add((DigListener) listener);
        }
        if (listener instanceof PlaceListener) {
            placeListeners.add((PlaceListener) listener);
        }
        if (listener instanceof FishListener) {
            fishListeners.add((FishListener) listener);
        }
        if (listener instanceof WindowListener) {
            windowListeners.add((WindowListener) listener);
        }
        if (listener instanceof HealthListener) {
            healthListeners.add((HealthListener) listener);
        }
        if (listener instanceof DeathListener) {
            deathListeners.add((DeathListener) listener);
        }
        if (listener instanceof TeleportAnswerListener) {
            teleportAnswerListeners.add((TeleportAnswerListener) listener);
        }
        if (listener instanceof StatusListener) {
            statusListeners.add((StatusListener) listener);
        }
        if (listener instanceof InteractListener) {
            interactListeners.add((InteractListener) listener);
        }
        if (listener instanceof PacketFieldListener) {
            packetFieldListeners.add((PacketFieldListener) listener);
        }
        if (listener instanceof VehicleListener) {
            vehicleListeners.add((VehicleListener) listener);
        }
    }

    // ---- inbound -----------------------------------------------------------------------------------------------

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z,
                             boolean hasLook, float yaw, float pitch, boolean onGround) {
        clientPackets++;
        boolean teleportAnswer = false;
        if (answeredSeq >= 0 && hasPos && hasLook && !onGround && lateAnswer(x, y, z, yaw, pitch)) {
            teleportAnswer = true;
            answeredSeq = -1;
        } else if (teleportCount > 0 && hasPos && hasLook && !onGround) {
            // The client answers a processed teleport immediately from the packet handler with a C06 at exactly the
            // teleport position and onGround=false (NetHandlerPlayClient.handlePlayerPosLook). It can only do so after
            // processing the transaction written before the teleport; the one written after it is answered later.
            if (latency.ackedSequence() >= teleportSeqs[0]
                    && x == teleportX[0] && y == teleportY[0] && z == teleportZ[0]) {
                if (self.hasPosition() && self.x() == x && self.y() == y && self.z() == z
                        && !teleportRotationMatches(yaw, pitch)) {
                    // The client already stood at the teleport position: a tick with no movement and no ground
                    // (the first tick after its chunk loads at join) sends this same C06 in its current rotation,
                    // between the frame that processed the transaction before the S08 and the frame that processes
                    // the S08. The answer follows; judge this one only if none does before the next transaction.
                    if (!teleportAnswerDeferred) {
                        teleportAnswerDeferred = true;
                        deferredAnswerNanos = nanos;
                        deferredAnswerYaw = yaw;
                        deferredAnswerPitch = pitch;
                    }
                } else {
                    teleportAnswer = true;
                }
            }
            if (teleportAnswer) {
                teleportAnswerDeferred = false;
                answerRotation(nanos, yaw, pitch);
                if (teleportRepeats[0] > 0) {
                    teleportRepeats[0]--;
                } else {
                    answeredSeq = teleportSeqs[0];
                    answeredX = x;
                    answeredY = y;
                    answeredZ = z;
                    answeredYaw = yaw;
                    answeredPitch = pitch;
                    removeFirstTeleport();
                }
            }
        }

        if (teleportAnswer) {
            teleportAnswers++;
            teleportAnswerX = x;
            teleportAnswerY = y;
            teleportAnswerZ = z;
        } else {
            // The flying packet proves the camera is back on the player; the span since the previous one may have
            // been spent looking through another entity if such a camera packet was not certainly processed then.
            cameraAwayThisTick = cameraAwaySeq != Long.MIN_VALUE && cameraAwaySeq >= ackedAtLastTick;
            tickHadLook = hasLook;
            resolveAttacks(hasLook ? yaw : self.yaw(), hasLook ? pitch : self.pitch());
            entities.tick(latency.ackedSequence());
        }
        // A teleport answer is sent from the packet handler, not from a tick, so it does not end a tick.
        self.onFlying(nanos, hasPos, x, y, z, hasLook, yaw, pitch, onGround, teleportAnswer);
        swingArmed = false;
        if (!teleportAnswer) {
            swungInTick = swungThisTick;
        }
        swungThisTick = false;
        if (!teleportAnswer) {
            // A transaction or teleport answer after an action of this span: the client handles server packets only
            // at the start of a frame, before its ticks, so the action came after the previous tick's flying packet.
            postActionThisTick = orderKind >= 0
                    && (latency.ackedSequence() != orderAcked || teleportAnswers != orderAnswers) ? orderKind : -1;
            orderKind = -1;
            self.endTick();
            entityActionThisTick = false;
            updateForcedRotation();
            java.util.concurrent.ConcurrentHashMap<Class<?>, java.util.concurrent.atomic.LongAdder[]> perf =
                    Perf.detail();
            if (perf == null) {
                for (TickListener listener : tickListeners) {
                    listener.onClientTick(this, nanos);
                }
            } else {
                // /ac perf detail: each check's share of the tick (only while the breakdown runs).
                for (TickListener listener : tickListeners) {
                    long t0 = System.nanoTime();
                    listener.onClientTick(this, nanos);
                    Perf.detail(perf, listener.getClass(), System.nanoTime() - t0);
                }
            }
            clicksThisTick = 0;
            attacksThisTick = 0;
            hiddenAttacksThisTick = 0;
            placeSwingPending = false;
            if (ticksSinceDig < Integer.MAX_VALUE) {
                ticksSinceDig++;
            }
            windowClicksThisTick = 0;
            postActionThisTick = -1;
            deadActionThisTick = -1;
            illegalAbilitiesThisTick = -1;
            windowWorldActionsThisTick = 0;
            windowProofsThisTick = 0;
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
        if (orderKind < 0) {
            orderKind = kind;
            orderAcked = latency.ackedSequence();
            orderAnswers = teleportAnswers;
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

    /** The window is proven open on the client by a proof sent after it processed the last server close. */
    public boolean windowCertainlyOpen() {
        return openWindow >= 0 && windowProven && windowProofAcked > serverWindowCloseSeq;
    }

    private void worldAction(int kind) {
        if (deadActionThisTick < 0 && certainlyDead()) {
            deadActionThisTick = kind;
        }
        if (windowCertainlyOpen()) {
            windowWorldActionsThisTick++;
            windowWorldAction = kind;
        }
    }

    @Override
    public void clientHiddenAttack(long nanos, int entityId) {
        hiddenAttacksThisTick++;
    }

    @Override
    public void clientAttack(long nanos, int entityId) {
        clientPackets++;
        attackSerial++;
        calmJitter.onAttack(nanos);
        removedTarget(entityId, true, nanos);
        lastAttackPointExcess = pointExcessNow(entityId);
        worldAction(WORLD_ATTACK);
        boolean swung = swingArmed;
        swingArmed = false;
        attacksThisTick++;
        flagPacket(FlagCause.ATTACK, entityId);
        if (!swung) {
            // 1.8.9 clickMouse() sends C0A directly before every C02. Recorded as a fact for KillAura checks.
            attacksWithoutSwing++;
        }
        if (pendingCount == MAX_PENDING_ATTACKS) {
            droppedAttacks++;
            return;
        }
        pendingTargets[pendingCount] = entityId;
        pendingNanos[pendingCount] = nanos;
        pendingSwung[pendingCount] = swung;
        pendingAfterAction[pendingCount] = entityActionThisTick;
        pendingAcked[pendingCount] = latency.ackedSequence();
        pendingAnswers[pendingCount] = teleportAnswers;
        pendingSerials[pendingCount] = attackSerial;
        pendingStalled[pendingCount] = answersStalled(nanos);
        freshView(nanos, entityId, pendingCount);
        pendingCount++;
    }

    /**
     * Records how far the client's view was held back when attack {@code slot} arrived, and where a client with the
     * connection's floor round trip would have shown the target (see {@link AttackResult#freshRayDistance}).
     */
    private void freshView(long nanos, int entityId, int slot) {
        pendingFreshCount[slot] = 0;
        pendingWindow[slot] = -1;
        long floor = latency.floorNanos(nanos);
        pendingFloor[slot] = floor;
        if (floor < 0) {
            pendingHeld[slot] = -1;
            return;
        }
        pendingHeld[slot] = Math.max(0L, latency.oldestPendingAgeNanos(nanos) - floor - TICK_NANOS);
        TrackedPlayer target = entities.get(entityId);
        if (target == null || target.degraded()) {
            return;
        }
        long calm = calmJitter.allowanceNanos(nanos, floor);
        boolean slowLine = floor > highFloorNanos;
        if (slowLine && calm < 0) {
            return;
        }
        long window = Math.max(freshToleranceNanos, calm < 0 ? unknownWindowNanos : Math.min(maxCalmAllowanceNanos, calm));
        if (slowLine) {
            window = Math.max(window, (long) (floor * highFloorWindowPerFloor));
        }
        long cutoff = nanos - floor - window;
        long acked = latency.ackedSequence();
        long freshSeq = latency.sequenceSentBy(cutoff);
        if (freshSeq <= acked) {
            return;
        }
        long oldSeq = latency.sequenceSentBy(cutoff - interpolationNanos);
        int n = target.freshView(freshSeq, oldSeq, oldSeq <= acked, pendingFresh,
                slot * MAX_FRESH_POINTS * 4, MAX_FRESH_POINTS);
        pendingFreshCount[slot] = n;
        pendingWindow[slot] = window;
    }

    @Override
    public void clientSwing(long nanos) {
        clientPackets++;
        orderAction(ORDER_SWING);
        swingArmed = true;
        swungThisTick = true;
        worldAction(WORLD_SWING);
        if (placeSwingPending) {
            // rightClickMouse() swings right after a successful C08 placement.
            placeSwingPending = false;
        } else if (!digging && ticksSinceDig > DIG_SWING_TICKS) {
            clicksThisTick++;
        }
    }

    @Override
    public void clientDigging(long nanos, int action) {
        clientPackets++;
        orderAction(ORDER_DIG);
        // Holding the button on a block swings every tick (sendClickBlockToController), also through the 5-tick
        // blockHitDelay after a break and when instant-breaking a block per tick (a new START each tick).
        ticksSinceDig = 0;
        if (action == DIG_START) {
            digging = true;
            worldAction(WORLD_DIG);
        } else if (action == DIG_ABORT || action == DIG_FINISH) {
            digging = false;
        } else if (action == DIG_RELEASE_USE_ITEM) {
            flagPacket(FlagCause.RELEASE_ITEM, -1);
            itemUseEnd(false);
        }
        // A drop (Q) does not end the use on the client: EntityPlayerSP.dropOneItem only sends the C07. The use ends
        // when the server's S2F replaces the stack in hand (EntityPlayer.onUpdate: itemInUse != current item), which
        // serverSetSlot reports as a server end. Eat + jump + drop is legit full speed only from that tick on.
        for (DigListener listener : digListeners) {
            listener.onDig(this, action, nanos);
        }
    }

    @Override
    public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
        for (DigListener listener : digListeners) {
            listener.onDigTarget(this, x, y, z, blockId, itemId, efficiency);
        }
    }

    @Override
    public void placeTarget(long nanos, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        for (PlaceListener listener : placeListeners) {
            listener.onPlaceTarget(this, x, y, z, cursorX, cursorY, cursorZ);
        }
    }

    @Override
    public void clientBlockPlace(long nanos, int face) {
        clientPackets++;
        orderAction(ORDER_PLACE);
        worldAction(WORLD_USE);
        if (face != USE_ITEM_FACE) {
            placeSwingPending = true;
            for (PlaceListener listener : placeListeners) {
                listener.onBlockPlace(this, face, nanos);
            }
        } else {
            int kind = nextUseKind;
            nextUseKind = USE_UNKNOWN;
            flagPacket(FlagCause.USE_ITEM, -1);
            for (ItemUseListener listener : itemUseListeners) {
                listener.onItemUse(this, kind);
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
        if (action == ACTION_OPEN_HORSE_INVENTORY) {
            for (VehicleListener listener : vehicleListeners) {
                listener.onHorseInventory(this, nanos);
            }
        }
        if (action == ACTION_START_SPRINTING) {
            flagPacket(FlagCause.START_SPRINTING, -1);
        } else if (action == ACTION_STOP_SPRINTING) {
            flagPacket(FlagCause.STOP_SPRINTING, -1);
        } else if (action == ACTION_START_SNEAKING || action == ACTION_STOP_SNEAKING) {
            flagPacket(FlagCause.SNEAKING, -1);
        }
    }

    @Override
    public void clientTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        clientPackets++;
        if (!accepted) {
            impossibleAnswer(ANSWER_NOT_ACCEPTED, windowId, actionId, nanos);
        }
        if (LatencyTracker.isOwnTransaction(windowId, actionId, accepted)) {
            if (takeCanary(actionId)) {
                impossibleAnswer(ANSWER_CANARY, windowId, actionId, nanos);
                return;
            }
            long ackedBefore = latency.ackedSequence();
            int anomaly = latency.onTransactionAck(actionId, nanos);
            if (anomaly != 0) {
                for (TransactionListener listener : transactionListeners) {
                    listener.onTransactionAnomaly(this, anomaly, actionId, nanos);
                }
            }
            if (latency.ackedSequence() != ackedBefore) {
                calmJitter.onAnswer(latency.lastRttNanos(), nanos);
                for (TransactionListener listener : transactionListeners) {
                    listener.onTransactionAck(this, latency.ackedSequence(), latency.lastRttNanos(), nanos);
                }
            }
            gameMode.onAcked(latency.ackedSequence());
            if (answeredSeq >= 0 && latency.ackedSequence() > answeredSeq) {
                answeredSeq = -1;
            }
            // A transaction written after a teleport is answered after the teleport answer (TCP keeps the order).
            // If that answer never matched, the client did not answer as vanilla does; stop waiting for it.
            while (teleportCount > 0 && latency.ackedSequence() > teleportSeqs[0]) {
                if (teleportAnswerDeferred) {
                    // No answer in the teleport's rotation followed: that C06 was the answer, in the client's own.
                    answerRotation(deferredAnswerNanos, deferredAnswerYaw, deferredAnswerPitch);
                    unansweredTeleports += teleportRepeats[0];
                } else {
                    unansweredTeleports += 1 + teleportRepeats[0];
                }
                removeFirstTeleport();
            }
        } else {
            foreignAnswers++;
            if (!takeAsked(windowId, actionId) && accepted && !askedOverflowed && latency.ackedSequence() > 0) {
                // Before the first own answer, the S32 it answers may predate tracking (a trace started mid-session).
                impossibleAnswer(ANSWER_UNASKED, windowId, actionId, nanos);
            }
        }
    }

    private void impossibleAnswer(int kind, int windowId, short actionId, long nanos) {
        for (TransactionListener listener : transactionListeners) {
            listener.onImpossibleAnswer(this, kind, windowId, actionId, nanos);
        }
    }

    /** Removes canaries the client has certainly read past; returns true (and removes it) if {@code id} is one. */
    private boolean takeCanary(short id) {
        long acked = latency.ackedSequence();
        int n = 0;
        boolean found = false;
        for (int i = 0; i < canaryCount; i++) {
            if (!found && canaryIds[i] == id) {
                found = true;
                continue;
            }
            if (canarySeqs[i] < acked) {
                continue;
            }
            canaryIds[n] = canaryIds[i];
            canarySeqs[n] = canarySeqs[i];
            n++;
        }
        canaryCount = n;
        return found;
    }

    /** Matches an answer to a pending rejected-click {@code S32}; drops the ones the client has read past. */
    private boolean takeAsked(int windowId, short id) {
        long acked = latency.ackedSequence();
        int n = 0;
        boolean found = false;
        for (int i = 0; i < askedCount; i++) {
            if (!found && askedWindows[i] == windowId && askedIds[i] == id) {
                found = true;
                continue;
            }
            if (askedSeqs[i] < acked) {
                continue;
            }
            askedWindows[n] = askedWindows[i];
            askedIds[n] = askedIds[i];
            askedSeqs[n] = askedSeqs[i];
            n++;
        }
        askedCount = n;
        return found;
    }

    @Override
    public void clientKeepAlive(long nanos, long id) {
        long rtt = latency.onKeepAliveAck(id, nanos);
        if (rtt >= 0) {
            for (KeepAliveListener listener : keepAliveListeners) {
                listener.onKeepAliveAck(this, rtt, nanos);
            }
        } else {
            for (KeepAliveListener listener : keepAliveListeners) {
                listener.onUnknownKeepAlive(this, id, nanos);
            }
        }
    }

    // ---- outbound ----------------------------------------------------------------------------------------------

    @Override
    public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
        if (LatencyTracker.isOwnTransaction(windowId, actionId, accepted)) {
            if (accepted) {
                // An own canary: the client never answers an accepted S32, so it is not a pending ping.
                if (canaryCount == CANARY_CAPACITY) {
                    System.arraycopy(canaryIds, 1, canaryIds, 0, CANARY_CAPACITY - 1);
                    System.arraycopy(canarySeqs, 1, canarySeqs, 0, CANARY_CAPACITY - 1);
                    canaryCount--;
                }
                canaryIds[canaryCount] = actionId;
                canarySeqs[canaryCount] = latency.sentSequence();
                canaryCount++;
                canariesSent++;
                return;
            }
            latency.onTransactionSent(actionId, nanos);
        } else if (!accepted) {
            if (askedCount == ASKED_CAPACITY) {
                takeAsked(Integer.MIN_VALUE, (short) 0);
                if (askedCount == ASKED_CAPACITY) {
                    // Sixteen rejected clicks unanswered within one round trip: stop judging unasked answers.
                    askedOverflowed = true;
                    return;
                }
            }
            askedWindows[askedCount] = windowId;
            askedIds[askedCount] = actionId;
            askedSeqs[askedCount] = latency.sentSequence();
            askedCount++;
        }
    }

    /** Own canary transactions written to the client ({@code S32} with accepted = true). */
    public long canariesSent() {
        return canariesSent;
    }

    /** Answers to transactions that are not the anti-cheat's own (rejected window clicks, or impossible ones). */
    public long foreignAnswers() {
        return foreignAnswers;
    }

    @Override
    public void serverKeepAlive(long nanos, long id) {
        latency.onKeepAliveSent(id, nanos);
    }

    @Override
    public void serverSpawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
        if (goneCount > 0) {
            removeGone(entityId);
        }
        entities.onSpawn(entityId, fixedX, fixedY, fixedZ, latency.sentSequence());
    }

    @Override
    public void serverEntityRelativeMove(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        entities.onRelativeMove(entityId, deltaX, deltaY, deltaZ, latency.sentSequence());
    }

    @Override
    public void serverEntityTeleport(long nanos, int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround) {
        entities.onTeleport(entityId, fixedX, fixedY, fixedZ, latency.sentSequence());
    }

    @Override
    public void serverDestroyEntities(long nanos, int[] entityIds) {
        long seq = latency.sentSequence();
        for (int id : entityIds) {
            if (entities.get(id) != null) {
                addGone(id, seq);
            }
            entities.onDestroy(id, seq);
        }
    }

    @Override
    public void serverPlayerPosLook(long nanos, double x, double y, double z, float yaw, float pitch, int relativeFlags) {
        serverMotionSeq = latency.sentSequence();
        // Every S08 sets the client's rotation (relative flags add to it, and setRotation wraps yaw to +-360).
        recordServerRotation();
        if ((relativeFlags & RELATIVE_POSITION_FLAGS) != 0) {
            // Relative positions cannot be matched to an exact answer; treat the attacker state as unknown until the
            // next full position. Relative rotation flags do not matter: the position is still absolute.
            self.reset();
            return;
        }
        int last = teleportCount - 1;
        if (last >= 0 && teleportSeqs[last] == latency.sentSequence()
                && teleportX[last] == x && teleportY[last] == y && teleportZ[last] == z) {
            // A plugin that keeps setting the player back can send dozens in one burst (a player stuck in a block);
            // the client answers every one, and none of those answers may count as a tick.
            teleportRepeats[last]++;
            addTeleportRotation(last, yaw, pitch, relativeFlags);
            return;
        }
        if (teleportCount == TELEPORT_CAPACITY) {
            removeFirstTeleport();
        }
        teleportRepeats[teleportCount] = 0;
        teleportRotations[teleportCount] = 0;
        teleportRotationFlags[teleportCount] = relativeFlags & (RELATIVE_YAW | RELATIVE_PITCH);
        addTeleportRotation(teleportCount, yaw, pitch, relativeFlags);
        teleportSeqs[teleportCount] = latency.sentSequence();
        teleportX[teleportCount] = x;
        teleportY[teleportCount] = y;
        teleportZ[teleportCount] = z;
        teleportCount++;
    }

    @Override
    public void serverSelfDeath(long nanos) {
        // The first death packet counts (S19 or S1C, then S06); onDeath sets the motion.
        serverMotionSeq = latency.sentSequence();
        if (deathSeq == -1 || deathRespawnSeq != -1) {
            deathSeq = latency.sentSequence();
            deathRespawnSeq = -1;
        }
        for (DeathListener listener : deathListeners) {
            listener.onSelfDeath(this, nanos);
        }
    }

    @Override
    public void serverFishBite(long nanos) {
        for (FishListener listener : fishListeners) {
            listener.onFishBite(this, nanos);
        }
    }

    /** Respawns and join games written so far (each gives the client a new player entity). Network thread. */
    private int respawns;
    /** {@code S07} respawns only (not joins), and the own transaction written before the last one. */
    private int respawnsOnly;
    private long lastRespawnSeq = -1;

    /** Respawns and join games written so far; a change means the client gets a new player (fresh food, 20). */
    /** {@code S07} respawns (a new player entity), not counting joins. */
    public int respawnsOnly() {
        return respawnsOnly;
    }

    /** The own transaction written right before the last {@code S07}: answered after it once acknowledged past it. */
    public long lastRespawnSeq() {
        return lastRespawnSeq;
    }

    public int respawns() {
        return respawns;
    }

    /** The own transaction written right before the last {@code S01} or {@code S07}; -1 before the first. */
    private long newEntitySeq = -1;

    /**
     * The own transaction written right before the last join or respawn. Until the client answers a later one, its
     * packets may still come from the player entity before it (a proxy server switch, a respawn in flight).
     */
    public long newEntitySeq() {
        return newEntitySeq;
    }

    @Override
    public void serverRespawn(long nanos) {
        respawns++;
        respawnsOnly++;
        lastRespawnSeq = latency.sentSequence();
        newEntitySeq = lastRespawnSeq;
        if (deathSeq != -1 && deathRespawnSeq == -1) {
            deathRespawnSeq = latency.sentSequence();
        }
        openWindow = -1;
        windowProven = false;
        serverWindowCloseSeq = latency.sentSequence();
        serverMotionSeq = latency.sentSequence();
        entities.clear();
        riding.clear();
        ridingResetSeq = latency.sentSequence();
        self.reset();
        pendingCount = 0;
        attacksSettledThrough = attackSerial;
        recordServerRotation();
        // Respawning gives the client a new player entity, which becomes the camera.
        cameraEntityId = -1;
        itemUseEnd(true);
    }

    @Override
    public void serverCamera(long nanos, int entityId) {
        cameraEntityId = entityId;
        if (selfEntityId == -1 || entityId != selfEntityId) {
            cameraAwaySeq = latency.sentSequence();
        }
    }

    @Override
    public void traceSelfState(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        self.restore(x, y, z, yaw, pitch, onGround);
    }

    @Override
    public void serverJoinGame(long nanos, int entityId) {
        respawns++;
        newEntitySeq = latency.sentSequence();
        selfEntityId = entityId;
        // handleJoinGame makes a new PlayerControllerMP (currentPlayerItem 0), but traces and late registrations see a
        // join written mid-session: the controller's slot is unknown until the next C09.
        lastSlotPacket = -1;
        deathSeq = -1;
        deathRespawnSeq = -1;
        cameraEntityId = -1;
    }

    @Override
    public void serverAttachEntity(long nanos, int entityId, int vehicleId) {
        riding.onAttach(entityId, vehicleId != -1, latency.sentSequence());
    }

    @Override
    public void serverGameMode(long nanos, int mode) {
        gameMode.onServerGameMode(mode, latency.sentSequence());
    }

    @Override
    public void serverEntityVelocity(long nanos, int entityId, int velX, int velY, int velZ) {
        if (selfEntityId == -1 || entityId != selfEntityId) {
            return;
        }
        serverMotionSeq = latency.sentSequence();
        // NetHandlerPlayClient.handleEntityVelocity: setVelocity(vel / 8000.0D).
        for (MotionListener listener : motionListeners) {
            listener.onServerVelocity(this, velX / 8000.0D, velY / 8000.0D, velZ / 8000.0D);
        }
    }

    @Override
    public void serverExplosion(long nanos, float motionX, float motionY, float motionZ) {
        serverMotionSeq = latency.sentSequence();
        for (MotionListener listener : motionListeners) {
            listener.onServerExplosion(this, motionX, motionY, motionZ);
        }
    }

    @Override
    public void serverEntityEffect(long nanos, int entityId, int effectId, int amplifier) {
        if (selfEntityId != -1 && entityId == selfEntityId) {
            for (MotionListener listener : motionListeners) {
                listener.onServerEffect(this, effectId, amplifier);
            }
        }
    }

    @Override
    public void serverMovementSpeed(long nanos, double base, long[] uuidMost, long[] uuidLeast, double[] amounts,
                                    int[] operations) {
        for (MotionListener listener : motionListeners) {
            listener.onServerMovementSpeed(this, base, uuidMost, uuidLeast, amounts, operations);
        }
    }

    @Override
    public void serverRemoveEntityEffect(long nanos, int entityId, int effectId) {
        if (selfEntityId != -1 && entityId == selfEntityId) {
            for (MotionListener listener : motionListeners) {
                listener.onServerEffect(this, effectId, -1);
            }
        }
    }

    // ---- attack resolution -------------------------------------------------------------------------------------

    private void resolveAttacks(float curYaw, float curPitch) {
        for (int i = 0; i < pendingCount; i++) {
            AttackResult r = attackResult;
            // 1.8.9 getMouseOver: 6.0 in creative (PlayerControllerMP.extendedReach), otherwise 3.0.
            double reachLimit = gameMode.possibly(GameModeTracker.CREATIVE)
                    ? AttackResult.CREATIVE_REACH : AttackResult.SURVIVAL_REACH;
            r.targetId = pendingTargets[i];
            r.serial = pendingSerials[i];
            r.arrivalNanos = pendingNanos[i];
            r.clientTick = self.tick();
            TrackedPlayer target = entities.get(pendingTargets[i]);
            if (target == null) {
                r.status = AttackResult.Status.UNKNOWN_TARGET;
            } else if (!target.spawnedOnClient(latency.ackedSequence())) {
                r.status = AttackResult.Status.NOT_ON_CLIENT;
            } else if (!self.hasPosition() || !self.hasLook() || teleportCount > 0) {
                r.status = AttackResult.Status.NO_ATTACKER_STATE;
            } else if (target.degraded()) {
                r.status = AttackResult.Status.DEGRADED;
            } else if (anyRiding(pendingTargets[i])) {
                r.status = AttackResult.Status.VEHICLE;
            } else if (cameraAwayThisTick) {
                r.status = AttackResult.Status.CAMERA;
            } else {
                geometry.evaluate(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(),
                        self.sneaking(), self.sneakChangedWithin(1),
                        self.yaw(), self.pitch(), curYaw, curPitch, self.tickYaw(), self.tickPitch(), target, reachLimit, r);
                r.targetId = pendingTargets[i];
                r.serial = pendingSerials[i];
                r.arrivalNanos = pendingNanos[i];
                r.clientTick = self.tick();
            }
            r.reachLimit = reachLimit;
            r.spectatorPossible = gameMode.possibly(GameModeTracker.SPECTATOR);
            r.swung = pendingSwung[i];
            r.afterEntityAction = pendingAfterAction[i];
            r.ackedSequenceAtArrival = pendingAcked[i];
            r.teleportAnswersAtArrival = pendingAnswers[i];
            r.heldNanos = pendingHeld[i];
            r.answersStalled = pendingStalled[i];
            r.floorNanos = pendingFloor[i];
            r.windowNanos = pendingWindow[i];
            r.freshRayDistance = Double.NaN;
            r.freshPointDistance = Double.NaN;
            int fresh = pendingFreshCount[i];
            if (fresh > 0 && r.status == AttackResult.Status.OK) {
                int offset = i * MAX_FRESH_POINTS * 4;
                r.freshRayDistance = geometry.rayDistanceToPoints(self.x(), self.y(), self.z(), self.positionExact(),
                        self.sneaking(), self.sneakChangedWithin(1),
                        self.yaw(), self.pitch(), curYaw, curPitch, self.tickYaw(), self.tickPitch(),
                        pendingFresh, offset, fresh);
                r.freshPointDistance = geometry.pointDistanceToPoints(self.x(), self.y(), self.z(),
                        self.positionExact(), pendingFresh, offset, fresh);
            }
            java.util.concurrent.ConcurrentHashMap<Class<?>, java.util.concurrent.atomic.LongAdder[]> perf =
                    Perf.detail();
            if (perf == null) {
                for (AttackListener listener : attackListeners) {
                    listener.onAttack(this, r);
                }
            } else {
                for (AttackListener listener : attackListeners) {
                    long t0 = System.nanoTime();
                    listener.onAttack(this, r);
                    Perf.detail(perf, listener.getClass(), System.nanoTime() - t0);
                }
            }
        }
        pendingCount = 0;
        attacksSettledThrough = attackSerial;
    }

    /** Attacks seen so far; the latest attack has this number ({@link AttackResult#serial}). */
    public long attackSerial() {
        return attackSerial;
    }

    /**
     * Every attack up to this {@link #attackSerial()} has been resolved (its {@link AttackListener}s have run) or
     * discarded (respawn, or more than {@value #MAX_PENDING_ATTACKS} in one tick).
     */
    public long attacksSettledThrough() {
        return attacksSettledThrough;
    }

    /**
     * True if the client certainly rides nothing now: its own entity is known, every respawn and every attach or
     * dismount written for it has been processed (a transaction written after it was answered), and none left it
     * riding. The client only mounts when an {@code S1B} names it, so its riding is a subset of the server's.
     */
    public boolean selfCertainlyNotRiding() {
        long acked = latency.ackedSequence();
        return selfEntityId != -1 && acked > ridingResetSeq && !riding.possiblyRiding(selfEntityId, acked);
    }

    /** True if the player may ride an entity on the client now (its eye is then not at its reported position). */
    public boolean selfPossiblyRiding() {
        return selfEntityId != -1 && riding.possiblyRiding(selfEntityId, latency.ackedSequence());
    }

    private boolean anyRiding(int targetId) {
        long acked = latency.ackedSequence();
        return riding.possiblyRiding(targetId, acked) || (selfEntityId != -1 && riding.possiblyRiding(selfEntityId, acked));
    }

    /**
     * How far the target is beyond reach from the attacker's eye in any direction, judged when the attack arrives,
     * or NaN when that cannot be judged. Uses only state that is final at arrival (the eye of the previous tick, the
     * client's view of the target before this tick), both eye heights and the most lenient game mode, so a positive
     * value is impossible for a legitimate client. This is what lets an impossible hit be cancelled before the
     * server processes it.
     */
    private double pointExcessNow(int entityId) {
        TrackedPlayer target = entities.get(entityId);
        long acked = latency.ackedSequence();
        if (target == null || !target.spawnedOnClient(acked) || !self.hasPosition() || teleportCount > 0
                || target.degraded() || anyRiding(entityId) || gameMode.possibly(GameModeTracker.SPECTATOR)) {
            return Double.NaN;
        }
        double limit = gameMode.possibly(GameModeTracker.CREATIVE)
                ? AttackResult.CREATIVE_REACH : AttackResult.SURVIVAL_REACH;
        return geometry.minPointDistance(self.baseX(), self.baseY(), self.baseZ(), self.positionExact(), target)
                - limit;
    }

    // ---- server-set rotations ----------------------------------------------------------------------------------

    private void recordServerRotation() {
        if (rotationCount == ROTATION_CAPACITY) {
            // The client is far behind; treat every tick as forced until it has caught up.
            rotationOverflow = true;
            System.arraycopy(rotationSeqs, 1, rotationSeqs, 0, rotationCount - 1);
            rotationCount--;
        }
        rotationSeqs[rotationCount++] = latency.sentSequence();
    }

    /**
     * A rotation written after transaction s is certainly applied once a later transaction is acknowledged and
     * certainly not applied while s is not, so it may have been applied between two tick-ending flying packets exactly
     * when s lies between the acknowledged sequences at those two packets (inclusive).
     */
    private void updateForcedRotation() {
        long acked = latency.ackedSequence();
        boolean forced = rotationOverflow;
        int keep = 0;
        for (int i = 0; i < rotationCount; i++) {
            long s = rotationSeqs[i];
            if (s >= ackedAtLastTick && s <= acked) {
                forced = true;
            }
            if (s >= acked) {
                rotationSeqs[keep++] = s;
            }
        }
        rotationCount = keep;
        if (rotationCount == 0) {
            rotationOverflow = false;
        }
        ackedAtLastTick = acked;
        rotationForcedThisTick = forced;
    }

    private void removeFirstTeleport() {
        teleportAnswerDeferred = false;
        System.arraycopy(teleportSeqs, 1, teleportSeqs, 0, teleportCount - 1);
        System.arraycopy(teleportX, 1, teleportX, 0, teleportCount - 1);
        System.arraycopy(teleportY, 1, teleportY, 0, teleportCount - 1);
        System.arraycopy(teleportZ, 1, teleportZ, 0, teleportCount - 1);
        System.arraycopy(teleportRepeats, 1, teleportRepeats, 0, teleportCount - 1);
        System.arraycopy(teleportRotations, 1, teleportRotations, 0, teleportCount - 1);
        System.arraycopy(teleportRotationFlags, 1, teleportRotationFlags, 0, teleportCount - 1);
        System.arraycopy(teleportYaws, TELEPORT_ROTATIONS, teleportYaws, 0, (teleportCount - 1) * TELEPORT_ROTATIONS);
        System.arraycopy(teleportPitches, TELEPORT_ROTATIONS, teleportPitches, 0,
                (teleportCount - 1) * TELEPORT_ROTATIONS);
        teleportCount--;
    }

    /**
     * Records the rotation the client will hold after this S08: {@code Entity.setPositionAndRotation} stores
     * {@code yaw % 360} and {@code pitch % 360} (absolute axes; a relative axis adds the client's own rotation, which
     * the server cannot know to the bit).
     */
    private void addTeleportRotation(int index, float yaw, float pitch, int relativeFlags) {
        int n = teleportRotations[index];
        if (n < 0) {
            return;
        }
        if ((relativeFlags & (RELATIVE_YAW | RELATIVE_PITCH)) != teleportRotationFlags[index]) {
            teleportRotations[index] = -1;
            return;
        }
        float y = yaw % 360.0F;
        float p = pitch % 360.0F;
        int base = index * TELEPORT_ROTATIONS;
        for (int i = 0; i < n; i++) {
            if (teleportYaws[base + i] == y && teleportPitches[base + i] == p) {
                return;
            }
        }
        if (n == TELEPORT_ROTATIONS) {
            teleportRotations[index] = -1;
            return;
        }
        teleportYaws[base + n] = y;
        teleportPitches[base + n] = p;
        teleportRotations[index] = n + 1;
    }

    /** True if the first pending teleport cannot be judged by rotation, or this rotation is one it set. */
    /**
     * A C06 at the last answered teleport's position, in its rotation, after the client moved away from it, before the
     * transaction written after that teleport: the real answer to it, late. The C06 matched before was the client's
     * first tick after the answer to an earlier teleport to the same place (the S08 zeroed the motion, so that tick
     * does not move, and the handler's C06 left lastReportedPos behind, so it is sent; replay #26 on mc-test).
     */
    private boolean lateAnswer(double x, double y, double z, float yaw, float pitch) {
        return x == answeredX && y == answeredY && z == answeredZ && yaw == answeredYaw && pitch == answeredPitch
                && latency.ackedSequence() <= answeredSeq
                && self.hasPosition() && (self.x() != x || self.y() != y || self.z() != z);
    }

    private boolean teleportRotationMatches(float yaw, float pitch) {
        int n = teleportRotations[0];
        int flags = teleportRotationFlags[0];
        boolean matched = n <= 0 || flags == (RELATIVE_YAW | RELATIVE_PITCH);
        for (int i = 0; i < n && !matched; i++) {
            matched = ((flags & RELATIVE_YAW) != 0 || teleportYaws[i] == yaw)
                    && ((flags & RELATIVE_PITCH) != 0 || teleportPitches[i] == pitch);
        }
        return matched;
    }

    /** The first pending teleport is answered with this rotation: tells the listeners whether it is one it set. */
    private void answerRotation(long nanos, float yaw, float pitch) {
        if (teleportAnswerListeners.isEmpty()) {
            return;
        }
        int n = teleportRotations[0];
        int flags = teleportRotationFlags[0];
        boolean judged = n > 0 && flags != (RELATIVE_YAW | RELATIVE_PITCH);
        boolean matched = teleportRotationMatches(yaw, pitch);
        float expectedYaw = n > 0 ? teleportYaws[0] : Float.NaN;
        float expectedPitch = n > 0 ? teleportPitches[0] : Float.NaN;
        for (TeleportAnswerListener listener : teleportAnswerListeners) {
            listener.onTeleportAnswer(this, nanos, judged, matched, yaw, pitch, expectedYaw, expectedPitch, flags);
        }
    }

    // ---- accessors ---------------------------------------------------------------------------------------------

    @Override
    public void clientHeldItemChange(long nanos, int slot) {
        clientPackets++;
        orderAction(ORDER_HELD_ITEM);
        // The same slot again keeps the stack in hand, and with it the server's item use.
        boolean changed = heldSlot < 0 || slot != heldSlot;
        // syncCurrentPlayItem sends C09 only when the slot differs from the last one it sent.
        slotRepeated = lastSlotPacket >= 0 && slot == lastSlotPacket;
        slotPacket = slot;
        lastSlotPacket = slot;
        if (slot >= 0 && slot <= 8) {
            heldSlot = slot;
        }
        // Switching items stops an item use on the server.
        flagPacket(FlagCause.HELD_ITEM, -1);
        if (changed) {
            itemUseEnd(false);
        }
    }

    /** {@link #clickedItem()} when the click carried no item record (traces before 2026-11-23). */
    public static final int NO_ITEM = Integer.MIN_VALUE;

    @Override
    public void clientClickedItem(long nanos, int itemId) {
        clickedItem = itemId;
    }

    /** {@link #clickAction()} when the click carried no action record (traces before 2026-11-23). */
    public static final int NO_ACTION = Integer.MIN_VALUE;
    private int clickAction = NO_ACTION;

    @Override
    public void clientClickAction(long nanos, int actionNumber) {
        clickAction = (short) actionNumber;
    }

    /**
     * The action number of the {@code C0E} being dispatched, or {@link #NO_ACTION}; only valid inside
     * {@link WindowListener#onWindowClick}.
     */
    public int clickAction() {
        return clickAction;
    }

    /**
     * The 1.8 item id the {@code C0E} being dispatched carries (-1 for an empty slot), or {@link #NO_ITEM}; only valid
     * inside {@link WindowListener#onWindowClick}.
     */
    public int clickedItem() {
        return clickedItem;
    }

    @Override
    public void clientWindowClick(long nanos, int windowId, int slot, int button, int mode) {
        clientPackets++;
        orderAction(ORDER_WINDOW_CLICK);
        if (windowId != openWindow) {
            // A click proves the window is open on the client, also when the server never opened it (own inventory
            // without C16) or the S2D was not seen.
            openWindow = windowId;
        }
        windowProven = true;
        windowProofAcked = latency.ackedSequence();
        windowProofsThisTick++;
        windowClicksThisTick++;
        for (WindowListener listener : windowListeners) {
            listener.onWindowClick(this, windowId, slot, button, mode, nanos);
        }
        clickedItem = NO_ITEM;
        clickAction = NO_ACTION;
    }

    @Override
    public void clientCloseWindow(long nanos, int windowId) {
        clientPackets++;
        openWindow = -1;
        windowProven = false;
        for (WindowListener listener : windowListeners) {
            listener.onWindowClose(this, false);
        }
    }

    @Override
    public void clientStatus(long nanos, int action) {
        clientPackets++;
        if (action == STATUS_OPEN_INVENTORY) {
            // Minecraft.runTick sends C16 right before displayGuiScreen(new GuiInventory).
            openWindow = 0;
            windowProven = true;
            windowProofAcked = latency.ackedSequence();
            windowProofsThisTick++;
            for (WindowListener listener : windowListeners) {
                listener.onOpenInventory(this, nanos);
            }
        }
        for (StatusListener listener : statusListeners) {
            listener.onClientStatus(this, nanos, action);
        }
    }

    @Override
    public void serverOpenWindow(long nanos, int windowId) {
        // Open on the client only once it processed the packet: proven by the first click.
        openWindow = windowId;
        windowProven = false;
        for (WindowListener listener : windowListeners) {
            listener.onServerOpenWindow(this, windowId, nanos);
        }
    }

    @Override
    public void serverCloseWindow(long nanos, int windowId) {
        openWindow = -1;
        windowProven = false;
        serverWindowCloseSeq = latency.sentSequence();
        for (WindowListener listener : windowListeners) {
            listener.onWindowClose(this, true);
        }
    }

    @Override
    public void serverHeldItemChange(long nanos, int slot) {
        if (slot >= 0 && slot <= 8) {
            heldSlot = slot;
        }
        itemUseEnd(true);
    }

    @Override
    public void traceItemUse(long nanos, int kind) {
        nextUseKind = kind;
    }

    @Override
    public void serverSetSlot(long nanos, int windowId, int slot) {
        if (windowId == -1) {
            // The stack on the cursor.
            return;
        }
        // Another window holds the hotbar at other indices: any change may replace the stack in hand.
        boolean hand = windowId != 0 || (heldSlot < 0
                ? slot >= HOTBAR_FIRST_SLOT && slot <= HOTBAR_LAST_SLOT : slot == HOTBAR_FIRST_SLOT + heldSlot);
        if (hand) {
            itemUseEnd(true);
        }
    }

    @Override
    public void serverWindowItems(long nanos, int windowId) {
        itemUseEnd(true);
    }

    /**
     * True if a {@code C0A} arrived since the previous flying packet. {@code clickMouse} swings before its
     * {@code C02} or {@code C07} START; holding the button swings after the START it sends.
     */
    public boolean swungThisTick() {
        return swungThisTick;
    }

    /** Valid during {@link TickListener} callbacks: a {@code C0A} arrived in the tick that just ended. */
    public boolean swungInTick() {
        return swungInTick;
    }

    /** The hotbar slot (0-8) the client holds in wire order, or -1 before the first slot change was seen. */
    public int heldSlot() {
        return heldSlot;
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

    public UUID uuid() {
        return uuid;
    }

    public String name() {
        return name;
    }

    /** Measurements of the combat checks for the combined combat score (ClosetA). */
    public CombatEvidence evidence() {
        return evidence;
    }

    public LatencyTracker latency() {
        return latency;
    }

    public SelfState self() {
        return self;
    }

    public EntityTracker entities() {
        return entities;
    }

    public GameModeTracker gameMode() {
        return gameMode;
    }

    /** Window the client claims to have open (0 = its own inventory), or -1 when none is. */
    public int openWindow() {
        return openWindow;
    }

    /** True when the open window is certainly open on the client (it sent C16 for it, or clicked in it). */
    public boolean windowProven() {
        return openWindow >= 0 && windowProven;
    }

    /** Valid during {@link TickListener} callbacks: C0E clicks of this tick. */
    /**
     * World actions (attack, arm swing, dig start, block or item click) that arrived this tick while a window was
     * certainly open on the client. {@code displayGuiScreen} releases every key binding and mouse input goes to the
     * screen, so a 1.8.9 client sends none of them until it closed the window (C0D) or the server closed it.
     */
    public int windowWorldActionsThisTick() {
        return windowWorldActionsThisTick;
    }

    /** The last of {@link #windowWorldActionsThisTick()}: {@link #WORLD_ATTACK} ... {@link #WORLD_USE}. */
    public int windowWorldAction() {
        return windowWorldAction;
    }

    /** C16 and window clicks that arrived this tick. */
    public int windowProofsThisTick() {
        return windowProofsThisTick;
    }

    public int windowClicksThisTick() {
        return windowClicksThisTick;
    }

    /**
     * Sequence written before the last packet with which the server moved this player (velocity, explosion, teleport,
     * respawn); the client has applied it once {@code latency().ackedSequence()} reached it.
     */
    public long serverMotionSeq() {
        return serverMotionSeq;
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
        long acked = latency.ackedSequence();
        return deathSeq != -1 && acked > deathSeq && (deathRespawnSeq == -1 || acked < deathRespawnSeq);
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
        if (deathSeq == -1 || acked < deathSeq) {
            return false;
        }
        if (deathRespawnSeq != -1 && acked > deathRespawnSeq) {
            deathSeq = -1;
            deathRespawnSeq = -1;
            return false;
        }
        return true;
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
     * For the attack just received ({@link #clientAttack}): blocks by which even the nearest point of the target's
     * hitbox is beyond reach, or NaN if it cannot be judged. Positive means no legitimate client could have hit.
     */
    public double lastAttackPointExcess() {
        return lastAttackPointExcess;
    }

    /** Attacks dropped because more than {@value #MAX_PENDING_ATTACKS} arrived in one client tick. */
    public long droppedAttacks() {
        return droppedAttacks;
    }

    /**
     * Attacks that arrived without an arm swing directly before them (a {@code C0A} with no flying packet, sneak/sprint
     * action or other attack in between).
     */
    public long attacksWithoutSwing() {
        return attacksWithoutSwing;
    }

    /** Teleport answers matched so far: each is a frame-start packet, sent from the client's packet handler. */
    public long teleportAnswers() {
        return teleportAnswers;
    }

    /** x of the last teleport answer; see {@link #teleportAnswers()}. */
    public double teleportAnswerX() {
        return teleportAnswerX;
    }

    public double teleportAnswerY() {
        return teleportAnswerY;
    }

    public double teleportAnswerZ() {
        return teleportAnswerZ;
    }

    /**
     * Valid during {@link TickListener} callbacks: true if the client may have applied a server-set rotation (an S08
     * of any kind, or a respawn) since the previous tick-ending flying packet, so this tick's rotation change need not
     * come from the mouse.
     */
    public boolean rotationForcedThisTick() {
        return rotationForcedThisTick;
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
        for (MotionListener listener : motionListeners) {
            listener.onClientAbilities(this, flags);
        }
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
        for (MotionListener listener : motionListeners) {
            listener.onServerAbilities(this, flags, flySpeed);
        }
    }

    public boolean cameraAwayThisTick() {
        return cameraAwayThisTick;
    }

    /** Valid during {@link TickListener} callbacks: left clicks of this tick, without digging and placing swings. */
    public int clicksThisTick() {
        return clicksThisTick;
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
        return unansweredTeleports;
    }

    /** Teleports sent but not yet answered by the client. */
    public int pendingTeleports() {
        return teleportCount;
    }
}
