package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.UsableItems;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.wtap.SprintEchoes;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.criticals.CriticalsHop;
import com.rajozost.anticheat.core.check.noslow.SureUse;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.movement.ClientFlight;
import com.rajozost.anticheat.core.movement.ClientJumpBoost;
import com.rajozost.anticheat.core.movement.ClientSpeed;
import com.rajozost.anticheat.core.movement.LegacyBlocks;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.MoveFixTracker;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.movement.SpecialState;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * PredictionA for one player: every client tick is run through the 1.8.9 movement code ({@link MovementPredictor}) with
 * every input the client could have had, and the position it sent must be one of the results. See
 * {@code docs/checks/prediction.md}.
 *
 * <h2>Threads</h2>
 * The network thread writes each tick's facts (position, look, keys it sent, hits, item use, effects, the movement
 * speed attribute, teleports) into a fixed ring, and velocities into a second one. {@link #drain} runs them on the main
 * thread against the server's blocks, {@link #LOOKAHEAD} ticks behind the newest, so an effect that the client may have
 * let run out a tick before the server's {@code S1E} arrived is seen in time. No allocation per tick.
 *
 * <h2>Velocity</h2>
 * {@code S12} and {@code S27} are tied to the transaction written before them: the client may have applied one in a tick
 * whose flying packet came after it answered that transaction, and certainly had once it answered the next one. The
 * predictor tries the velocity in every tick it may have arrived in, and must apply it in the first tick it certainly
 * had; a velocity the prediction used is dropped.
 */
public final class PredictionChecks implements PlayerContext.TickListener, PlayerContext.MotionListener,
        PlayerContext.ItemUseListener, PlayerContext.HealthListener, PlayerContext.FlagListener {

    static final int MAX_QUEUED = 256;
    static final int LOOKAHEAD = 3;
    static final int MAX_VELOCITIES = 16;
    /** Buffer added per failure: 1 plus up to 1 more at {@link #FULL_WEIGHT_AT}. */
    static final double FULL_WEIGHT_AT = 0.1D;
    /** 1.8.9 {@code EntityLivingBase.jumpTicks}: a held jump key jumps again this many ticks after the last jump. */
    static final int JUMP_DELAY = 10;
    /**
     * JumpA: the longest jump-to-jump cycle it counts. Under a 2-block ceiling the next jump can come 3 ticks after the
     * last, so a re-press needs the key up in one of the 2 ticks between: a hand mashing space misses some. From 4
     * ticks up (higher ceilings, a block up) a hand re-presses at ease, so those jumps tell nothing.
     */
    static final int JUMP_CYCLE = 3;
    /**
     * JumpA: such jumps in a row that pass. A player tapping space under a 2-block ceiling made at most 16 in a row
     * (legit-jumpspam trace, 2026-11-17); NoJumpDelay made 82. Strict: exactly the legit maximum.
     */
    static final int JUMP_STREAK = 16;
    /**
     * JumpA: ticks after the last short jump in which the run still continues (1.5 s). One open-ground jump between
     * head-hitters (3 + 13 + 3 ticks from short jump to short jump) keeps it; a longer pause ends it, as a hand that
     * stopped mashing starts a new run.
     */
    static final int JUMP_RUN_GAP = 30;
    /** {@link #groundSpoof}: the client's on-ground is the prediction's (or not judged). */
    public static final int GROUND_OK = 0;
    /** {@link #groundSpoof}: on-ground reported, the position is in the air (GroundSpoofA). */
    public static final int GROUND_CLAIMED = 1;
    /** {@link #groundSpoof}: in the air reported, the position landed (GroundSpoofB). */
    public static final int AIR_CLAIMED = 2;
    private static final long NO_JUMP = Long.MIN_VALUE / 2;

    private static final int JUMP_BOOST = 8;
    private static final int HASTE = 3;
    private static final int BLINDNESS = 15;

    // Tick flags.
    private static final int UNKNOWN = 1;
    private static final int RESET = 1 << 1;
    private static final int EXACT = 1 << 2;
    private static final int GROUND = 1 << 3;
    private static final int SPRINT = 1 << 4;
    private static final int SNEAK = 1 << 5;
    /** The client may or may not have processed a change of its movement speed attribute or Jump Boost. */
    private static final int EFFECT_UNSURE = 1 << 8;
    private static final int SPEED_EITHER = 1 << 9;
    /** The client certainly has food 6 or less (SprintA): it cannot sprint. */
    private static final int HUNGRY = 1 << 10;
    /** SprintB: the sprint started in this tick while the client certainly had Blindness (it cannot start then). */
    private static final int BLIND_START = 1 << 11;
    /** The client may fly in this tick and may hold either of two fly speeds (an S39 maybe processed). */
    private static final int FLY_SPEED_UNSURE = 1 << 12;
    /** One other attribute or Jump Boost may hold in this tick: both are tried (MovementPredictor.Tick#effectAlt). */
    private static final int EFFECT_ALT = 1 << 13;
    /** {@link MovementPredictor.Tick#maybeAnswer}. */
    private static final int MAYBE_ANSWER = 1 << 21;
    /** {@link MovementPredictor.Tick#resetDoubt}, two bits. */
    private static final int RESET_DOUBT = 22;
    /** With EFFECT_ALT: the attribute and Jump Boost are each unsure, the 4 combinations are tried (Tick#effectMix). */
    private static final int EFFECT_MIX = 1 << 18;
    /** {@link MovementPredictor.Tick#pending}. */
    private static final int TELEPORT_PENDING = 1 << 19;
    /** What was known of the client before this tick is void: a new player entity, a teleport without its answer. */
    private static final int FORGET = 1 << 20;
    /** NoSlowB: the client surely uses its item in this tick (see {@link #surelyUsing}). */
    private static final int ITEM_SURE = 1 << 14;
    /** InventoryWalkC: a proven window was on the client's screen for the whole tick (as InventoryWalkB decides it). */
    private static final int WINDOW_SURE = 1 << 15;
    /** KillAuraH: the player attacked within the last {@link #FIGHT_TICKS} client ticks (a silent aura rotates then). */
    private static final int FIGHT = 1 << 16;
    /**
     * WTapC: the client sent {@code STOP_SPRINTING} in this tick and nothing outside the move explains it: no hit (its
     * own {@code attackTargetEntityWithCurrentItem} stops the sprint), food certainly above 6, no echo of the server's
     * flags maybe processed, the sprint younger than {@link #SPRINT_TICKS}, a native 1.8 client, the player entity known.
     */
    private static final int STOP_FREE = 1 << 17;
    /**
     * 1.8.9 {@code EntityPlayerSP.sprintingTicksLeft}: {@code setSprinting(true)} sets 600 and the sprint stops 600 ticks
     * later (a player not holding the sprint key then sends the stop). {@link #sinceStart} reads 599 in that tick.
     */
    static final int SPRINT_TICKS = 599;
    /** A modern server: the client may glide, if it wears something to glide with ({@link PredictionWorld#glider}). */
    private static final int GLIDE = 1 << 24;
    /** A modern server: the client let go of an item in this tick, maybe a Riptide trident. */
    private static final int RELEASED = 1 << 25;
    /** A modern server: an entity may have pushed the client's player in this tick, or stood in its way. */
    private static final int PUSHED = 1 << 26;
    /** {@link MovementPredictor.Tick#sprintTold} and {@link MovementPredictor.Tick#swimTold}. */
    private static final int SPRINT_TOLD = 1 << 27;
    private static final int SWIM_TOLD = 1 << 28;
    /** Ticks a Riptide throw is followed without a rule for it: {@code TridentItem.releaseUsing} spins for 20. */
    private static final int SPIN_TICKS = 22;
    /** WTapC is enabled: {@link #load} only asks the prediction for stops then (main thread). */
    private boolean stopOn;
    /**
     * KillAuraH judges key changes only this many ticks after an attack: a silent aura's rotations differ from the
     * camera only while it has a target, and outside fights a legit client's W+strafe to W while turning toward the
     * walk fits now and then (simulated legit client, 1 in 80 runs of 6000 ticks).
     */
    static final int FIGHT_TICKS = 40;
    private int ticksSinceAttack = Integer.MAX_VALUE;
    /** 1.8.9 {@code EntityPlayerSP.onLivingUpdate}: sprinting needs food above 6 (or being allowed to fly). */
    static final int SPRINT_FOOD = 6;

    // SprintA food (network thread): the food the client certainly has, and S06 sent it may not have processed yet.
    // The client only lowers its food itself (exhaustion), never raises it, so it has at most the confirmed level.
    private int foodConfirmed = 20;
    private int foodPending;
    private int foodPendingMax;
    private long foodSeq = -1;
    // SprintB Blindness (network thread): certainly blind, and a change sent the client may not have processed yet.
    private boolean blindConfirmed;
    private boolean blindPending;
    private long blindSeq = -1;
    /**
     * After the client stopped sprinting, the server may still echo its earlier sprint state back in the player's own
     * metadata ({@code S1C}), which sets the client's flag again without the start rules. Where the trace has no such
     * flags ({@link PlayerContext#selfFlagsReported}): judged once the client answered a transaction written after the
     * server processed the stop.
     */
    private long sprintStopSeq = -1;
    /** The shift key of the tick before (1.14+: this tick's crouching pose). */
    private boolean lastSneak;
    // WTapC (network thread).
    private final SprintEchoes echoes = new SprintEchoes();
    /** Client ticks since the last {@code START_SPRINTING}; {@link Integer#MAX_VALUE} before the first. */
    private int sinceStart = Integer.MAX_VALUE;
    private long prevTickAcked = -1;
    private int foodPendingMin;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // ---- network thread ---------------------------------------------------------------------------------------------
    private long lastTeleportAnswers;
    private int lastNewEntities;
    private long lastLostTeleports;
    /** The client's movement speed attribute (S20 snapshots, new entities, its own sprint modifier). */
    private final ClientSpeed speed = new ClientSpeed();
    /** The client's {@code isFlying} and fly speed (S39, C13, new entities). */
    private final ClientFlight flight = new ClientFlight();
    /** The client's Jump Boost (S1D, S1E, new entities). */
    private final ClientJumpBoost jump = new ClientJumpBoost();
    /** What a modern server gives the client that the movement code has no rule for: ticks with it are not judged. */
    private final SpecialState special = new SpecialState();
    private final SyncedValue spin = new SyncedValue(0.0D);
    private boolean released;
    private boolean lastSprint;
    private boolean itemPossible;
    /** NoSlowB (network thread): the use the client surely holds, as in NoSlowA. */
    private final SureUse use;
    /** Slot held when the last tick was queued: a C09 to another one before the next tick ended the use before it. */
    private int sureSlot = -2;

    // ---- ring (guarded by lock) -------------------------------------------------------------------------------------
    private final Object lock = new Object();
    private final int[] qFlags = new int[MAX_QUEUED];
    private final double[] qX = new double[MAX_QUEUED];
    private final double[] qY = new double[MAX_QUEUED];
    private final double[] qZ = new double[MAX_QUEUED];
    private final double[] qRX = new double[MAX_QUEUED];
    private final double[] qRY = new double[MAX_QUEUED];
    private final double[] qRZ = new double[MAX_QUEUED];
    private final double[] qRSX = new double[MAX_QUEUED];
    private final double[] qRSY = new double[MAX_QUEUED];
    private final double[] qRSZ = new double[MAX_QUEUED];
    /** {@link MovementPredictor.Tick#resetKeeps} of a tick after a teleport answer. */
    private final int[] qKeeps = new int[MAX_QUEUED];
    /**
     * Of a tick after a teleport answer: the serial ({@link #vSerial}) of the first velocity written after the teleport,
     * and per axis of the first one whose motion no answered teleport has cleared.
     */
    private final long[] qHandled = new long[MAX_QUEUED];
    /** The serial of the first velocity written after an S08 the client has not answered: not handled in the tick. */
    private final long[] qLater = new long[MAX_QUEUED];
    private final long[] qClearedX = new long[MAX_QUEUED];
    private final long[] qClearedY = new long[MAX_QUEUED];
    private final long[] qClearedZ = new long[MAX_QUEUED];
    private final float[] qYaw = new float[MAX_QUEUED];
    private final float[] qPitch = new float[MAX_QUEUED];
    private final long[] qAcked = new long[MAX_QUEUED];
    private final long[] qNanos = new long[MAX_QUEUED];
    private final int[] qItem = new int[MAX_QUEUED];
    private final int[] qAttacks = new int[MAX_QUEUED];
    private final float[] qWalk = new float[MAX_QUEUED];
    private final float[] qSprint = new float[MAX_QUEUED];
    private final int[] qJump = new int[MAX_QUEUED];
    private final float[] qAltWalk = new float[MAX_QUEUED];
    private final float[] qAltSprint = new float[MAX_QUEUED];
    private final int[] qAltJump = new int[MAX_QUEUED];
    private final int[] qFly = new int[MAX_QUEUED];
    private final float[] qFlySpeed = new float[MAX_QUEUED];
    private final int[] qFlyToggle = new int[MAX_QUEUED];
    /** The highest Haste level (amplifier + 1, 0 none) the client may hold in the tick. */
    private final int[] qHaste = new int[MAX_QUEUED];
    /** A modern server's attributes: {@link MovementPredictor.Tick#sneakSpeed}, {@code efficiency}, {@code striders}. */
    private final float[] qSneakSpeed = new float[MAX_QUEUED];
    private final float[] qEfficiency = new float[MAX_QUEUED];
    /** 0 on a 1.8.8 server, where the armor is read ({@link PredictionWorld#depthStrider}). */
    private final int[] qStriders = new int[MAX_QUEUED];
    /** {@link MovementPredictor.Tick#ghosts} of each queued tick. */
    private final int[] qGhosts = new int[MAX_QUEUED];
    // Haste (network thread): the level the client certainly has, and one sent it may not have processed yet.
    private int hasteLevel;
    private int hastePending;
    private long hasteSeq = -1;
    /** Ticks written so far (the index the next one gets). */
    private long written;
    private long read;
    /** What the client had answered in the tick read last. */
    private long lastAcked;
    private final long[] vTick = new long[MAX_VELOCITIES];
    private final long[] vSeq = new long[MAX_VELOCITIES];
    /** The transaction a legit client most likely answered in the frame it got the velocity ({@link #SAME_FRAME_NANOS}). */
    private final long[] vArrive = new long[MAX_VELOCITIES];
    /** When each velocity was written ({@link #projectByClock}). */
    private final long[] vNanos = new long[MAX_VELOCITIES];
    private final double[] vX = new double[MAX_VELOCITIES];
    private final double[] vY = new double[MAX_VELOCITIES];
    private final double[] vZ = new double[MAX_VELOCITIES];
    private final boolean[] vAdds = new boolean[MAX_VELOCITIES];
    /** Push order of each velocity ({@link #velocitiesPushed} at its push), to void those a teleport cleared. */
    private final long[] vSerial = new long[MAX_VELOCITIES];
    private int vHead;
    private int vSize;
    private long velocitiesPushed;

    // ---- main thread ------------------------------------------------------------------------------------------------
    private final MovementPredictor predictor = new MovementPredictor();
    /** A 1.7 client (ViaRewind): ticks are predicted in {@link #legacyWorld}, the blocks and moves 1.7.10 has. */
    private volatile boolean legacy;
    /** The connection's latency tracker, for {@link LatencyTracker#sentSequence} on the main thread. */
    private volatile LatencyTracker latency;
    private final LegacyBlocks legacyWorld = new LegacyBlocks();
    /**
     * The client's protocol. A 1.9+ client (ViaVersion) is predicted by its release's movement code
     * ({@link PlayerPhysics} version branches) in {@link #modernWorld}; PredictionA and the movement checks with
     * a version branch judge it (see {@link #drain}).
     */
    private volatile int protocol = Protocols.V1_8;
    private final ModernBlocks modernWorld = new ModernBlocks();
    /** What is known of the ViaVersion that translates for a 1.9+ client ({@link ModernBlocks#VIA_JOINS}, ...). */
    private volatile int via;
    /** A check that does not run (the 1.8.9-only checks for a 1.9+ client). */
    private static final CheckSettings OFF = new CheckSettings(false, false, 10.0D, 0.0D, 0.0D);
    /** Network thread: translator idle packets since the last tick of a client that skips idle ticks. */
    private int fillers;
    private int lastSneakChanges;
    private int lastSprintChanges;
    /** {@link #qGhosts}: the ticks that may have been skipped, and these flags. */
    private static final int GHOST_SNEAK_EITHER = 1 << 8;
    private static final int GHOST_SPRINT_EITHER = 1 << 9;
    private final MovementPredictor.Tick tick = new MovementPredictor.Tick();
    private final long[] pSeq = new long[MAX_VELOCITIES];
    private final long[] pArrive = new long[MAX_VELOCITIES];
    private final double[] pX = new double[MAX_VELOCITIES];
    private final double[] pY = new double[MAX_VELOCITIES];
    private final double[] pZ = new double[MAX_VELOCITIES];
    private final boolean[] pAdds = new boolean[MAX_VELOCITIES];
    private final long[] pSerial = new long[MAX_VELOCITIES];
    /** {@link #vTick} of each pending velocity: when the client gets it ({@link #project}). */
    private final long[] pTick = new long[MAX_VELOCITIES];
    private final long[] pNanos = new long[MAX_VELOCITIES];
    private int pSize;
    /** The serial of the first velocity written after the last setback was taken (its own S12, if one was sent). */
    private long sbNext = -1;
    private volatile UUID uuid;
    private volatile String name;
    private volatile long pingNanos;
    private final SubCheck predictionA = new SubCheck(CheckType.PREDICTION_A);
    /** The check that names a move PredictionA also fails (Phase); null: none. Main thread. */
    private MoveOwner moveOwner;

    /**
     * A check that reports some moves under its own, more exact name (Phase: into or through a block). PredictionA
     * fails such a move quietly ({@link SubCheck#failQuietly}): one cheat, one alert; the owner's setback stands.
     */
    public interface MoveOwner {
        /** Main thread: true if the owner failed the sent position {@code x, y, z} (already judged). */
        boolean owns(double x, double y, double z);
    }

    /**
     * Any thread: what is known of the ViaVersion that translates for this client, if it is 1.9+
     * ({@link ModernBlocks#of(PredictionWorld, int, int)} flags; 0, the default, knows nothing).
     */
    public void setVia(int flags) {
        this.via = flags;
    }

    /** Main thread (or before the first drain): see {@link MoveOwner}. */
    public void setMoveOwner(MoveOwner owner) {
        this.moveOwner = owner;
    }
    private long judged;
    private double maxOffset;
    private double maxPassed;
    /**
     * The drained tick may have moved flying ({@link ClientFlight#mayFly}, the client's own {@code isFlying}): the fall,
     * CriticalsE and KillAuraH skip it. Being allowed to fly is no exemption (a double-jump hub walks like any other
     * place); the checks that read the prediction judge flying ticks with the flight physics.
     */
    private boolean mayFly;
    /** The last sent position drained (NaN none): the start of the box {@link PredictionWorld#alone} is asked for. */
    private double aloneX = Double.NaN;
    private double aloneY;
    private double aloneZ;
    /** Network thread: where the last tick left the player (NaN none), for {@link #pushed}. */
    private double metX = Double.NaN;
    private double metY;
    private double metZ;
    /** The first tick after a Riptide throw. */
    private long spinEnd;
    // JumpA (main thread)
    /**
     * Client ticks drained: one per flying packet, plus for a client that skips idle ticks the most it may have run
     * without one before it ({@link MovementPredictor#idleBound}: the timing bound unless the search proved no idle tick
     * ends there; 0 for 1.8). Counting every one that may have run only makes the gap between two jumps longer.
     */
    private long drained;
    private long lastJump = NO_JUMP;
    private long landed = NO_JUMP;
    private boolean groundBefore;
    private int jumpStreak;
    private long lastShortJump = NO_JUMP;
    private int longestJumpStreak;
    private long groundJumps;
    private long shortJumps;
    private long waitedJumps;
    private final SubCheck jumpA = new SubCheck(CheckType.JUMP_A);

    // FastLadderA (drain thread)
    private final LadderClimb climb = new LadderClimb();
    private final SubCheck ladder = new SubCheck(CheckType.FASTLADDER_A);
    private long ladderJudged;
    private double ladderMaxPassed;

    public PredictionChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, 0);
    }

    /** {@code swords}: the {@code SwordBlocking} feature bits of this server's ViaVersion (0 when none or unknown). */
    public PredictionChecks(Supplier<CheckConfig> config, ViolationSink sink, int swords) {
        this.config = config;
        this.sink = sink;
        this.use = new SureUse(swords);
        tick.depthStrider = -1;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.PREDICTION_A || type == CheckType.JUMP_A
                || type == CheckType.SPRINT_A
                || type == CheckType.NOSLOW_B
                || type == CheckType.INVENTORY_WALK_C
                || type == CheckType.SPRINT_B
                || type == CheckType.SPRINT_C
                || type == CheckType.KILLAURA_H
                || type == CheckType.GROUNDSPOOF_A
                || type == CheckType.GROUNDSPOOF_B
                || type == CheckType.CRITICALS_E
                || type == CheckType.FASTLADDER_A
                || type == CheckType.WTAP_C;
    }

    // ---- network thread ---------------------------------------------------------------------------------------------

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        pushVelocity(player, x, y, z, false);
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
        pushVelocity(player, x, y, z, true);
    }

    /**
     * #172: written within half a tick after a transaction, a velocity most likely reaches the client in the same
     * frame as it (the setback's S12 right after the tick's transaction); later, with the next one (an attack's
     * knockback written just before it). The prediction allows either; the setback target takes this one.
     */
    static final long SAME_FRAME_NANOS = 25_000_000L;

    private void pushVelocity(PlayerContext player, double x, double y, double z, boolean adds) {
        LatencyTracker l = player.latency();
        long seq = l.sentSequence();
        long sent = l.lastSentNanos();
        long arrive = sent != Long.MIN_VALUE && player.serverMotionNanos() - sent < SAME_FRAME_NANOS ? seq : seq + 1L;
        pushVelocity(seq, arrive, player.serverMotionNanos(), x, y, z, adds);
    }

    private void pushVelocity(long seq, long arrive, long nanos, double x, double y, double z, boolean adds) {
        synchronized (lock) {
            if (vSize == MAX_VELOCITIES) {
                vHead = (vHead + 1) % MAX_VELOCITIES;
                vSize--;
            }
            int i = (vHead + vSize) % MAX_VELOCITIES;
            vTick[i] = written;
            vSeq[i] = seq;
            vArrive[i] = arrive;
            vNanos[i] = nanos;
            vX[i] = x;
            vY[i] = y;
            vZ[i] = z;
            vAdds[i] = adds;
            vSerial[i] = velocitiesPushed++;
            vSize++;
        }
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        checkRespawn(player);
        if (effectId == BLINDNESS) {
            settleBlind(player.latency().ackedSequence());
            if (blindSeq >= 0) {
                // A change still in flight: the client may hold either, so only a run of the same keeps "certain".
                blindConfirmed = blindConfirmed && blindPending;
            }
            blindPending = amplifier >= 0;
            blindSeq = player.latency().sentSequence();
            return;
        }
        if (effectId == HASTE) {
            long acked = player.latency().ackedSequence();
            if (hasteSeq >= 0) {
                // Processed: the new level. Not yet: the client holds either, so the bound keeps the higher.
                hasteLevel = acked > hasteSeq ? hastePending : Math.max(hasteLevel, hastePending);
            }
            hastePending = Math.max(0, amplifier + 1);
            hasteSeq = player.latency().sentSequence();
            return;
        }
        special.effect(effectId, amplifier, player.latency().sentSequence(), player.latency().ackedSequence());
        // Speed and Slowness reach the client's movement only through the S20 that follows ({@link ClientSpeed}).
        if (effectId == JUMP_BOOST) {
            // -1 is also the removal (S1E): level 0 either way.
            jump.server(player.latency().ackedSequence(), amplifier + 1, player.latency().sentSequence());
        }
    }

    @Override
    public void onServerAbilities(PlayerContext player, int flags, float flySpeed) {
        checkRespawn(player);
        flight.server(player.latency().sentSequence(), flags, flySpeed);
    }

    @Override
    public void onClientAbilities(PlayerContext player, int flags) {
        flight.client(flags, player.latency().ackedSequence());
    }

    @Override
    public void onServerMovementSpeed(PlayerContext player, double base, long[] uuidMost, long[] uuidLeast,
                                      double[] amounts, int[] operations) {
        checkRespawn(player);
        speed.attributes(player.latency().sentSequence(), base, uuidMost, uuidLeast, amounts, operations);
    }

    @Override
    public void onHealth(PlayerContext player, float health, int food, long nanos) {
        checkRespawn(player);
        settleFood(player.latency().ackedSequence());
        foodPendingMax = foodSeq >= 0 ? Math.max(foodPendingMax, food) : food;
        foodPendingMin = foodSeq >= 0 ? Math.min(foodPendingMin, food) : food;
        foodPending = food;
        foodSeq = player.latency().sentSequence();
    }

    /**
     * A new player entity starts with 20 food and no effects; the server's S06/S1D for it follow (checked as soon as
     * the next of them or a tick comes, so an S06/S1D sent right after the respawn counts for the new entity).
     */
    private void checkRespawn(PlayerContext player) {
        if (speed.respawns(player.respawns(), player.respawnsOnly(), player.lastRespawnSeq(),
                player.latency().sentSequence())) {
            // The new entity has no effects: Jump Boost comes back only with a new S1D.
            jump.server(player.latency().ackedSequence(), 0, speed.newEntitySeq());
            flight.newEntity(speed.newEntitySeq());
            special.newEntity(speed.newEntitySeq(), player.latency().ackedSequence());
            foodConfirmed = 20;
            foodSeq = -1;
            blindConfirmed = false;
            blindPending = false;
            blindSeq = -1;
        }
    }

    private void settleBlind(long acked) {
        if (blindSeq >= 0 && acked > blindSeq) {
            blindConfirmed = blindPending;
            blindSeq = -1;
        }
    }

    private void settleFood(long acked) {
        if (foodSeq >= 0 && acked > foodSeq) {
            foodConfirmed = foodPending;
            foodSeq = -1;
        }
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        if (!use.start(player, kind)) {
            // Sent before the client processed a server end (the durability S2F after a hit): it may stop at once.
            kind = ConnectionEvents.USE_UNCLEAR;
        }
        onItemUsePossible(player, kind);
    }

    @Override
    public void onServerUseFlag(PlayerContext player, boolean using) {
        // Only the sure use: whether a 1.9+ client uses anything is always open (both are tried).
        use.flag(player, using);
    }

    @Override
    public void onOwnStackChange(PlayerContext player) {
        use.end(player, false);
    }

    /** NoSlowB: the client surely uses its item in the tick that just ended. */
    private boolean surelyUsing(PlayerContext player, long acked) {
        return use.surely(player, acked) && player.openWindow() == -1;
    }

    @Override
    public void onServerSelfFlags(PlayerContext player, int flags) {
        echoes.onSelfFlags(flags, player.latency().sentSequence());
        if (player.modernSelf() != null) {
            special.serverFlags(flags, player.latency().sentSequence(), player.latency().ackedSequence());
        }
    }

    @Override
    public void onServerSelfUse(PlayerContext player, int flags) {
        spin.set((flags & ConnectionEvents.USE_FLAG_SPIN) != 0 ? 1.0D : 0.0D, player.latency().sentSequence());
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        echoes.onFlagPacket(cause, target, player.latency().sentSequence());
        if (cause != PlayerContext.FlagCause.HELD_ITEM || player.reportedSlot() == sureSlot) {
            return;
        }
        // A number key or the wheel stopped the use before the last tick's move; its C09 follows that flying packet.
        boolean before = use.switchedBeforeMove(player);
        use.end(player, false);
        if (!before) {
            return;
        }
        synchronized (lock) {
            if (written > read) {
                qFlags[(int) ((written - 1) % MAX_QUEUED)] &= ~ITEM_SURE;
            }
        }
    }

    /**
     * WTapC, network thread: this tick's {@code STOP_SPRINTING} has none of the client's reasons the packets show (see
     * {@link #STOP_FREE}); the move decides the rest (forward key, sneaking, item, wall). A 1.9+ client stops for the
     * same ones ({@code LocalPlayer.aiStep}), 1.21.4 also for the crouching pose (the shift key of the tick before) or
     * an item in use, 1.21.9+ also for blindness; and not after a tick it may have run without a packet, whose move may
     * have hit a wall.
     */
    private boolean stopUnexplained(PlayerContext player, long acked, boolean idleBefore) {
        if (Protocols.newerThan18(protocol) && (idleBefore || itemPossible || lastSneak
                || Protocols.blindnessStopsSprint(protocol) && (blindConfirmed || blindPending || blindSeq >= 0))) {
            return false;
        }
        if (player.legacyClient() || acked <= player.newEntitySeq() || player.movementAttacksThisTick() > 0
                || sinceStart >= SPRINT_TICKS) {
            return false;
        }
        if (foodConfirmed <= SPRINT_FOOD || foodSeq >= 0 && foodPendingMin <= SPRINT_FOOD) {
            return false;
        }
        return !echoes.possible(player.selfFlagsReported(), acked, prevTickAcked);
    }

    private void onItemUsePossible(PlayerContext player, int kind) {
        settleFood(player.latency().ackedSequence());
        // NONE can be food the server just filled to 20: after a Q-drop the server eats its first use on (the drop
        // split the same stack) and finishes it while the client already eats again. Until the client has processed
        // that finish (S19 + S2F, a server end in flight) or the S06 (sent from the next flying packet), it eats at
        // its old food level. Or the server's hand is another item, or empty, and the client does not know it yet.
        if (kind != ConnectionEvents.USE_NONE || foodSeq >= 0 || player.handMayDiffer()
                || UsableItems.dependsOnClient(player.usedItemId())) {
            // A use after an end starts again; a server end still in flight may or may not cancel it (the client
            // may have processed it before the click): kept possible either way.
            itemPossible = true;
            itemEnded = false;
            itemEndSeq = -1;
        }
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        use.end(player, fromServer);
        if (fromServer) {
            // The client stops when it processes the packet: possible until it answered the next transaction.
            itemEndSeq = Math.max(itemEndSeq, player.latency().sentSequence());
        } else {
            // The client stopped before it sent this: possible for the tick of the end, then cleared.
            released = true;
            itemEnded = true;
        }
    }

    @Override
    public void onItemUseMayEnd(PlayerContext player) {
        // Not sure any more, but still possible: with the item's slowdown or without, both are tried.
        use.end(player, true);
    }

    @Override
    public void onItemUseMayGoOn(PlayerContext player) {
        itemPossible = true;
        itemEnded = false;
        itemEndSeq = -1;
    }

    @Override
    public void onServerSlot(PlayerContext player) {
        use.slotSet();
    }

    private boolean itemEnded;
    private long itemEndSeq = -1;
    /** The position last reported in a tick. */
    private double reportedX = Double.NaN;
    private double reportedY = Double.NaN;
    private double reportedZ = Double.NaN;

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        legacy = player.legacyClient();
        protocol = player.protocol();
        skips = player.skipsTicks();
        int ghosts = 0;
        if (player.skipsTicks()) {
            if (player.tickStatusOnly()) {
                // The translator's idle packet (ViaVersion on a proxy, or with nms-player-ticking off), not a tick of
                // the client: it may have run an idle tick then, which the next tick tries (MovementPredictor ghosts).
                fillers = Math.min(fillers + 1, MovementPredictor.MAX_GHOSTS);
                return;
            }
            ghosts = Math.min(fillers + player.skippedBeforeTick(), MovementPredictor.MAX_GHOSTS);
            fillers = 0;
            // The client sends its sneak and sprint changes in the ticks it skips too: two or more since the last
            // flying packet passed through the other state, which a skipped tick may have run with.
            SelfState s = player.self();
            if (s.sneakChanges() - lastSneakChanges >= 2) {
                ghosts |= GHOST_SNEAK_EITHER;
            }
            if (s.sprintChanges() - lastSprintChanges >= 2) {
                ghosts |= GHOST_SPRINT_EITHER;
            }
            lastSneakChanges = s.sneakChanges();
            lastSprintChanges = s.sprintChanges();
        }
        latency = player.latency();
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        if (uuid == null) {
            uuid = player.uuid();
            name = player.name();
        }
        pingNanos = player.latency().medianRttNanos();
        int flags = 0;
        boolean teleported = player.teleportAnswers() != lastTeleportAnswers;
        lastTeleportAnswers = player.teleportAnswers();
        boolean usable = self.hasPosition() && self.hasLook() && player.selfEntityId() != -1
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !player.riding().possiblyRiding(player.selfEntityId(), acked)
                && !player.possiblyDead(acked) && !player.loadingWorld();
        ModernSelf modernSelf = player.modernSelf();
        if (!usable || modernSelf != null && !walksPlainly(player, modernSelf, acked)) {
            flags |= UNKNOWN;
        }
        if (modernSelf != null) {
            if (special.high(SpecialState.GLIDING, acked) > 0) {
                flags |= UNKNOWN; // the server says so, whatever the player wears
            } else if (modernSelf.glideAsked(player.latency().sentSequence())) {
                flags |= GLIDE;
            }
            if (released) {
                flags |= RELEASED;
            }
            if (pushed(player, self, teleported)) {
                flags |= PUSHED;
            }
        }
        released = false;
        if (teleported) {
            flags |= RESET | player.teleportAnswerDoubt() << RESET_DOUBT;
            if (player.answersHideTicks()) {
                ghosts = 1;
            }
        }
        if (player.maybeTeleportAnswer()) {
            flags |= MAYBE_ANSWER;
        }
        if (player.pendingTeleports() > 0) {
            flags |= TELEPORT_PENDING;
        }
        if (player.newEntities() != lastNewEntities || player.lostTeleports() != lastLostTeleports) {
            lastNewEntities = player.newEntities();
            lastLostTeleports = player.lostTeleports();
            flags |= FORGET;
        }
        if (teleported && player.teleportMotionUnknown()) {
            flags |= FORGET;
        }
        if (self.positionExact()) {
            flags |= EXACT;
        }
        if (self.onGround()) {
            flags |= GROUND;
        }
        boolean sprint = self.sprinting();
        if (sprint) {
            flags |= SPRINT;
        }
        if (self.sneaking()) {
            flags |= SNEAK;
        }
        if (player.attacksThisTick() > 0) {
            ticksSinceAttack = 0;
        } else if (ticksSinceAttack < Integer.MAX_VALUE) {
            ticksSinceAttack++;
        }
        if (ticksSinceAttack <= FIGHT_TICKS) {
            flags |= FIGHT;
        }
        // No crowding test: the 1.8.9 client never pushes its own player away from other players or mobs
        // (EntityLivingBase.collideWithNearbyEntities runs only on the server, which sends no velocity for it), so a
        // fight at close range moves the client exactly as alone. Ticks there are judged.
        checkRespawn(player);
        jump.tick(acked);
        boolean effectUnsure = jump.levels() > 1;
        // A stop may be the server's sprint-off echo, which leaves the sprint modifier on, and a start its sprint-on
        // echo, which leaves it off (ClientSpeed, SprintEchoes).
        boolean startEcho = !lastSprint && sprint
                && echoes.possibleStart(player.selfFlagsReported(), acked, prevTickAcked);
        speed.tick(acked, sprint, lastSprint && !sprint
                && echoes.possible(player.selfFlagsReported(), acked, prevTickAcked), startEcho);
        flight.tick(acked);
        if (flight.speedUnsure() && (flight.mask() & ClientFlight.FLYING) != 0) {
            flags |= FLY_SPEED_UNSURE;
        }
        boolean speedUnsure = speed.unsure();
        float altWalk = speed.walk();
        float altSprint = speed.sprint();
        if (speedUnsure) {
            altWalk = speed.unsureValue(false);
            altSprint = speed.unsureValue(true);
        }
        if (jump.levels() > 2 || speed.frozen() || speedUnsure && (Float.isNaN(altWalk) || Float.isNaN(altSprint))) {
            // Several attribute snapshots or Jump Boosts may each be the last handled: followed, not judged.
            flags |= EFFECT_UNSURE;
        } else if (effectUnsure && speedUnsure) {
            // An S20 and an S1D both maybe handled (in either order, so each alone too): every combination.
            flags |= EFFECT_ALT | EFFECT_MIX;
        } else if (effectUnsure || speedUnsure) {
            flags |= EFFECT_ALT;
        }
        if (self.keysUnsure()) {
            flags |= EFFECT_UNSURE;
        }
        // After an S20 or a new entity the client holds that sprint modifier until it sets its own sprint state.
        if (speed.sprintEither(sprint)) {
            flags |= SPEED_EITHER;
        }
        if (lastSprint && !sprint) {
            sprintStopSeq = player.latency().sentSequence();
        }
        settleBlind(acked);
        if (sprint && !lastSprint && blindConfirmed && (blindSeq < 0 || blindPending) && !startEcho
                && (player.selfFlagsReported() || sprintStopSeq < 0 || acked > sprintStopSeq)) {
            flags |= BLIND_START;
        }
        settleFood(acked);
        if (lastSprint && !sprint && stopUnexplained(player, acked, ghosts != 0)) {
            flags |= STOP_FREE;
        }
        if (player.selfFlagsReported() && Protocols.modernCollision(protocol)) {
            if (lastSprint ? echoes.possible(true, acked, prevTickAcked)
                    : echoes.possibleStart(true, acked, prevTickAcked)) {
                flags |= SPRINT_TOLD;
            }
            if (echoes.possibleSwim(acked, prevTickAcked)) {
                flags |= SWIM_TOLD;
            }
        }
        echoes.tickEnd(sprint, acked);
        prevTickAcked = acked;
        if (sprint && !lastSprint) {
            sinceStart = 0;
        } else if (sinceStart < Integer.MAX_VALUE) {
            sinceStart++;
        }
        lastSprint = sprint;
        lastSneak = self.sneaking();
        if (foodConfirmed <= SPRINT_FOOD && (foodSeq < 0 || foodPendingMax <= SPRINT_FOOD) && !flight.mayAllow()) {
            // EntityPlayerSP.onLivingUpdate: food > 6 || capabilities.allowFlying (the client's, from S39).
            flags |= HUNGRY;
        }
        // InventoryWalkC: open at the end of the last tick and of this one, proven (C16 or a click) since it opened; or
        // proven in this tick and not closed: runTick opens and clicks screens before the move, with the keys released.
        boolean windowOpen = player.windowCertainlyOpen();
        boolean windowProof = player.windowProofsThisTick() > 0;
        if (windowProof) {
            windowArmed = true;
        }
        if (windowOpen && (windowOpenLast && windowArmed || windowProof)) {
            flags |= WINDOW_SURE;
        }
        if (!windowOpen) {
            windowArmed = false;
        }
        windowOpenLast = windowOpen;
        // 1.9+: an item may be in use the server does not see (the off hand, a shield the translator shows): both.
        boolean modern = Protocols.newerThan18(protocol);
        int item = itemPossible || modern ? 2 : 0;
        if ((itemPossible && !modern || modern && ghosts == 0) && surelyUsing(player, acked)) {
            flags |= ITEM_SURE;
        }
        sureSlot = player.reportedSlot();
        if (itemEndSeq >= 0 && acked > itemEndSeq) {
            itemEndSeq = -1;
            itemEnded = true;
        }
        if (itemEnded && itemEndSeq < 0) {
            itemPossible = false;
            itemEnded = false;
        }
        synchronized (lock) {
            if (written - read == MAX_QUEUED) {
                // The main thread fell behind: the oldest tick is lost and the prediction starts over there.
                read++;
                qFlags[(int) (read % MAX_QUEUED)] |= UNKNOWN;
            }
            int i = (int) (written % MAX_QUEUED);
            qFlags[i] = flags;
            // The context counts the velocities from the join, this check from where it was registered.
            long unseen = player.serverMotions() - velocitiesPushed;
            long later = player.pendingTeleportMotions();
            qLater[i] = later == Long.MAX_VALUE ? later : later - unseen;
            if (teleported) {
                // The client answered a teleport before this tick: it moved from there.
                qRX[i] = player.teleportAnswerX();
                qRY[i] = player.teleportAnswerY();
                qRZ[i] = player.teleportAnswerZ();
                // Omitted after the answer, a position is within 0.03 of the last one reported in a tick (SelfState);
                // so is every idle tick's before one with a position.
                boolean omitted = !self.positionExact();
                qRSX[i] = omitted ? self.baseX() : reportedX;
                qRSY[i] = omitted ? self.baseY() : reportedY;
                qRSZ[i] = omitted ? self.baseZ() : reportedZ;
                qKeeps[i] = player.teleportMotionUnknown() ? PlayerContext.RELATIVE_POSITION
                        : player.teleportAnswerKeeps();
                qHandled[i] = player.teleportAnswerMotions() - unseen;
                qClearedX[i] = player.teleportClearedX() - unseen;
                qClearedY[i] = player.teleportClearedY() - unseen;
                qClearedZ[i] = player.teleportClearedZ() - unseen;
            }
            qX[i] = self.x();
            qY[i] = self.y();
            qZ[i] = self.z();
            qYaw[i] = self.yaw();
            qPitch[i] = self.pitch();
            qAcked[i] = acked;
            qNanos[i] = nanos;
            qItem[i] = item;
            qAttacks[i] = player.movementAttacksThisTick();
            qWalk[i] = speed.walk();
            qSprint[i] = speed.sprint();
            qJump[i] = jump.level();
            qAltWalk[i] = altWalk;
            qAltSprint[i] = altSprint;
            qAltJump[i] = jump.alt();
            qFly[i] = flight.mask();
            qFlySpeed[i] = flight.speed();
            qFlyToggle[i] = flight.toggle();
            if (hasteSeq >= 0 && acked > hasteSeq) {
                hasteLevel = hastePending;
                hasteSeq = -1;
            }
            qHaste[i] = hasteSeq >= 0 ? Math.max(hasteLevel, hastePending) : hasteLevel;
            qGhosts[i] = ghosts;
            if (modernSelf != null) {
                qSneakSpeed[i] = modernSelf.sneakingSpeed();
                qEfficiency[i] = modernSelf.movementEfficiency();
                qStriders[i] = modernSelf.striders();
            }
            written++;
        }
        reportedX = self.baseX();
        reportedY = self.baseY();
        reportedZ = self.baseZ();
    }

    /**
     * On a modern server: whether another entity may have met the player on its way through this tick: from where it stood,
     * or a teleport put it, to where it says it is, and within a left-out position's distance of that.
     */
    private boolean pushed(PlayerContext player, SelfState self, boolean teleported) {
        double x = self.x();
        double y = self.y();
        double z = self.z();
        double fromX = teleported ? player.teleportAnswerX() : metX;
        double fromY = teleported ? player.teleportAnswerY() : metY;
        double fromZ = teleported ? player.teleportAnswerZ() : metZ;
        metX = x;
        metY = y;
        metZ = z;
        if (Double.isNaN(fromX)) {
            return true;
        }
        double v = Protocols.movementThreshold(player.protocol());
        double h = PlayerPhysics.HALF_WIDTH + v;
        return !player.bodies().free(Math.min(fromX, x) - h, Math.min(fromY, y) - v, Math.min(fromZ, z) - h,
                Math.max(fromX, x) + h, Math.max(fromY, y) + PlayerPhysics.HEIGHT + v, Math.max(fromZ, z) + h,
                player.latency().sentSequence());
    }

    /**
     * On a modern server: nothing the client may have in this tick moves it in a way the prediction has no rule for:
     * attributes, effects, a bed, a Riptide throw. Gliding depends on what it wears ({@link #GLIDE}).
     */
    private boolean walksPlainly(PlayerContext player, ModernSelf self, long acked) {
        spin.onAcked(acked);
        return spin.high() == 0.0D && self.movesPlainly() && self.striders() != 0 && !self.tinyPossible()
                && !special.effectPossible(acked);
    }


    // ---- main thread ------------------------------------------------------------------------------------------------

    public boolean hasQueued() {
        synchronized (lock) {
            return written - read > LOOKAHEAD;
        }
    }

    /**
     * Main thread: what the client had answered in the tick before the first that {@link #drain} has still to read, as far
     * back as it asks the world for a block. {@code Long.MAX_VALUE} before the first tick.
     */
    public long answeredBefore() {
        synchronized (lock) {
            return read > 0L ? lastAcked : written > 0L ? qAcked[0] : Long.MAX_VALUE;
        }
    }

    /** As {@link #drain(PredictionWorld, long)} at the newest queued tick. */
    public void drain(PredictionWorld serverWorld) {
        long newest;
        synchronized (lock) {
            newest = written == 0L ? 0L : qNanos[(int) ((written - 1L) % MAX_QUEUED)];
        }
        drain(serverWorld, newest);
    }

    /** Main thread, at {@code now}: predicts every queued tick but the newest {@link #LOOKAHEAD} against {@code world}. */
    public void drain(PredictionWorld serverWorld, long now) {
        drainNanos = now;
        int version = protocol;
        boolean modern = Protocols.newerThan18(version);
        PredictionWorld world = legacy ? legacyWorld.of(serverWorld)
                : modern && serverWorld.table() == null ? modernWorld.of(serverWorld, version, via) : serverWorld;
        CheckSettings s = config.get().get(CheckType.PREDICTION_A);
        CheckSettings jumpSettings = config.get().get(CheckType.JUMP_A);
        boolean jumps = jumpSettings.enabled;
        CheckSettings groundA = config.get().get(CheckType.GROUNDSPOOF_A);
        CheckSettings groundB = config.get().get(CheckType.GROUNDSPOOF_B);
        boolean ground = groundA.enabled || groundB.enabled;
        CheckSettings sprintSettings = config.get().get(CheckType.SPRINT_A);
        CheckSettings sprintB = config.get().get(CheckType.SPRINT_B);
        CheckSettings sprintC = config.get().get(CheckType.SPRINT_C);
        CheckSettings fix = config.get().get(CheckType.KILLAURA_H);
        CheckSettings critE = config.get().get(CheckType.CRITICALS_E);
        CheckSettings noSlowB = config.get().get(CheckType.NOSLOW_B);
        CheckSettings invWalk = config.get().get(CheckType.INVENTORY_WALK_C);
        CheckSettings fastLadder = config.get().get(CheckType.FASTLADDER_A);
        CheckSettings wtapC = config.get().get(CheckType.WTAP_C);
        if (modern) {
            // 1.9+: PredictionA, JumpA, GroundSpoofA/B, SprintA-C, WTapC, FastLadderA, CriticalsE and NoSlowB,
            // each with the release's rule (the ticks a skipping client may have run without a packet, the sprint rules
            // of its aiStep, the flag byte that ends an item use). The rest read 1.8.9 rules the version branches do
            // not have yet (the window proofs, the fight's move fix).
            fix = OFF;
            invWalk = OFF;
        }
        stopOn = wtapC.enabled;
        if (sbHeld && !sbTaken) {
            // Ticks that arrived since the last drain move the target on before this drain's ticks take their
            // velocities off the queue (a burst): the ghost applies each one when the client got it.
            project(world);
        }
        while (true) {
            synchronized (lock) {
                if (written - read <= LOOKAHEAD) {
                    break;
                }
                load(world);
                read++;
            }
            holdTick();
            ladderTick(world, fastLadder);
            if (!s.enabled && !jumps && !ground && !sprintSettings.enabled
                    && !sprintB.enabled && !sprintC.enabled && !fix.enabled && !critE.enabled && !noSlowB.enabled
                    && !invWalk.enabled && !wtapC.enabled) {
                predictor.forget();
                continue;
            }
            long sims = predictor.simulations();
            predictor.tick(world, tick);
            sims = predictor.simulations() - sims;
            if (sims > maxSimulations) {
                maxSimulations = sims;
            }
            consumeVelocity();
            recordState();
            if (jumps) {
                jumpTick(jumpSettings);
            }
            if (sprintSettings.enabled) {
                sprintTick(sprintSettings);
            }
            if (sprintB.enabled) {
                sprintBTick(sprintB);
            }
            if (sprintC.enabled) {
                sprintCTick(sprintC);
            }
            if (fix.enabled) {
                moveFixTick(fix);
            }
            // NoSlowB and InventoryWalkC: MovementPredictor tries their slowdown only in ticks that walked.
            if (noSlowB.enabled) {
                noSlowTick(noSlowB);
            }
            if (invWalk.enabled) {
                invWalkTick(invWalk);
            }
            if (wtapC.enabled) {
                stopTick(wtapC);
            }
            if (ground) {
                groundTick(world, groundA, groundB);
            }
            if (mayFly) {
                hop.reset();
            } else if (critE.enabled) {
                hop.tick(predictor, tick, critE, sink, uuid, name, pingNanos);
            }
            // Flight is predicted (ClientFlight): PredictionA judges while the player may fly.
            if (!s.enabled || !predictor.judged()) {
                continue;
            }
            judged++;
            double excess = predictor.offset() - predictor.tolerance();
            if (excess <= 0.0D) {
                maxPassed = Math.max(maxPassed, predictor.offset());
                predictionA.pass(s);
                continue;
            }
            if (excess <= s.margin) {
                continue;
            }
            fail(s, excess);
        }
        if (sbHeld && !sbTaken) {
            project(world);
        }
    }

    /** The predicted end of the tick just drained ({@link #replayFrom}); a tick the model does not know is none. */
    private void recordState() {
        long j = read - 1;
        int i = (int) (j % STATES);
        MovementPredictor p = predictor;
        if (tick.unknown || tick.pending) {
            stTick[i] = -1L;
            return;
        }
        stTick[i] = j;
        stX[i] = p.predictedX();
        stY[i] = p.predictedY();
        stZ[i] = p.predictedZ();
        stMX[i] = p.predictedMotionX();
        stMY[i] = p.predictedMotionY();
        stMZ[i] = p.predictedMotionZ();
        stGround[i] = p.predictedOnGround();
    }

    /** FastLadderA: see {@link LadderClimb}. */
    private void ladderTick(PredictionWorld w, CheckSettings s) {
        if (!s.enabled) {
            climb.forget();
            return;
        }
        double excess = climb.tick(w, tick, mayFly);
        if (Double.isNaN(excess)) {
            return;
        }
        ladderJudged++;
        if (excess > s.margin) {
            ladder.failWeighted(uuid, name, pingNanos, s, sink, 1.0D + Math.min(1.0D, excess / 0.25D), excess,
                    climb.detail());
        } else {
            ladderMaxPassed = Math.max(ladderMaxPassed, climb.lastRise());
            ladder.pass(s);
        }
    }

    public long ladderJudged() {
        return ladderJudged;
    }

    public double ladderMaxPassed() {
        return ladderMaxPassed;
    }

    public long ladderFailures() {
        return ladder.failures();
    }

    public int ladderViolations() {
        return ladder.violations();
    }

    /**
     * JumpA, per drained tick. 1.8.9's {@code jumpTicks} lets a held key jump again only {@link #JUMP_DELAY} ticks
     * after the last jump and is cleared with the key up, which is not sent; so a jump sooner proves a re-press, not a
     * cheat. Only jumps the prediction proved count (no input without the jump key ends there), so slime bounces,
     * knockback and steps never do.
     */
    private void jumpTick(CheckSettings s) {
        drained += 1 + predictor.idleBound();
        MovementPredictor.Tick t = tick;
        if (t.unknown || t.pending || t.reset) {
            lastJump = NO_JUMP;
            jumpStreak = 0;
        } else {
            if (groundBefore && lastJump != NO_JUMP && landed == NO_JUMP) {
                landed = drained;
            }
            if (predictor.groundJump()) {
                groundJumps++;
                judgeJump(s);
                lastJump = drained;
                landed = NO_JUMP;
            }
        }
        groundBefore = t.onGround;
    }

    /**
     * JumpA, at a proven ground jump with {@link #lastJump} known. A jump {@link #JUMP_CYCLE} or fewer ticks after it
     * needed the key up in a tick between and down again (a re-press in 2 ticks or less): the run grows, and past
     * {@link #JUMP_STREAK} it fails. A jump that came a tick or more after the first tick it stood on the ground within
     * the delay (a held key, a late press) ends the run. A jump the delay never touched (it landed after the delay ran
     * out: open ground) or one 4-9 ticks after the last right at landing (a re-press a hand makes at ease) says nothing
     * and leaves the run as it is, so one open-ground jump between head-hitters does not reset NoJumpDelay's run. A
     * pause of more than {@link #JUMP_RUN_GAP} ticks after the last short jump, a teleport or an unknown tick ends it.
     */
    private void judgeJump(CheckSettings s) {
        if (lastJump == NO_JUMP) {
            return;
        }
        long since = drained - lastJump;
        if (since <= JUMP_CYCLE) {
            shortJumps++;
            if (drained - lastShortJump > JUMP_RUN_GAP) {
                jumpStreak = 0;
            }
            lastShortJump = drained;
            jumpStreak++;
            longestJumpStreak = Math.max(longestJumpStreak, jumpStreak);
            if (jumpStreak > JUMP_STREAK + (int) s.margin) {
                String detail = String.format("%d jumps in a row %d or fewer ticks after the last (this one %d), every "
                        + "time the delay mattered; a held key waits %d", jumpStreak, JUMP_CYCLE, since, JUMP_DELAY);
                jumpA.failWeighted(uuid, name, pingNanos, s, sink, 1.0D, jumpStreak - JUMP_STREAK, detail);
            }
        } else if (landed != NO_JUMP && landed < drained && landed < lastJump + JUMP_DELAY) {
            waitedJumps++;
            jumpStreak = 0;
            jumpA.pass(s);
        }
    }

    /**
     * GroundSpoof: a strictly judged tick (state known, tolerance 1E-5) whose sent position the prediction reached, but
     * every tick that ends there with the client's on-ground is farther than the tolerance (+ {@code margin}). 1.8.9
     * sets on-ground from the same move ({@code isCollidedVertically && motionY < 0}), so a legit client never differs.
     */
    public static int groundSpoof(MovementPredictor p, MovementPredictor.Tick t, double margin) {
        if (!p.judged() || !p.strict() || !t.exact || !p.groundMismatch() || p.offset() > p.tolerance()
                || p.groundOffset() <= p.tolerance() + margin) {
            return GROUND_OK;
        }
        return t.onGround ? GROUND_CLAIMED : AIR_CLAIMED;
    }

    private void groundTick(PredictionWorld world, CheckSettings a, CheckSettings b) {
        MovementPredictor.Tick t = tick;
        fallTick(world, t);
        if (!t.exact && t.onGround && predictor.judged() && predictor.offset() > predictor.tolerance()
                && !predictor.predictedOnGround()) {
            // On-ground with the position left out, in a fall that moved beyond the 0.03 (PredictionA's miss): the
            // server cleared its fall distance there, so the fall is owed at the landing as after a GroundSpoofA.
            spoofedFall = true;
        }
        if (!predictor.judged() || !predictor.strict() || !t.exact || predictor.offset() > predictor.tolerance()) {
            return;
        }
        groundJudged++;
        boolean claimed = t.onGround;
        CheckSettings s = claimed ? a : b;
        int verdict = s.enabled ? groundSpoof(predictor, t, s.margin) : GROUND_OK;
        if (verdict == GROUND_OK) {
            groundA.pass(a);
            groundB.pass(b);
            return;
        }
        double fall = trueFall;
        boolean typeA = verdict == GROUND_CLAIMED;
        if (typeA) {
            spoofedFall = true;
        }
        double gap = predictor.groundOffset() == Double.MAX_VALUE ? -1.0D : predictor.groundOffset();
        String detail = String.format("reported %s at %.4f %.4f %.4f, the 1.8.9 move there ends %s (motionY %.4f, "
                        + "fallen %.2f)%s", claimed ? "on ground" : "in the air", t.x, t.y, t.z,
                claimed ? "in the air" : "on the ground", predictor.predictedMotionY(), fall,
                gap < 0.0D ? "; no input ends there with the reported ground"
                        : String.format("; closest input with the reported ground ends %.5f away", gap));
        (typeA ? groundA : groundB).failWeighted(uuid, name, pingNanos, s, sink,
                typeA ? GROUND_WEIGHT_A : GROUND_WEIGHT, gap < 0.0D ? 1.0D : gap, detail);
    }

    private boolean hungry;
    /** KillAuraH: this tick is within {@link #FIGHT_TICKS} of an attack. */
    private boolean fight;
    private boolean blindStart;
    private final SubCheck sprintA = new SubCheck(CheckType.SPRINT_A);

    /**
     * SprintA: {@code EntityPlayerSP.onLivingUpdate} stops the sprint before the move when {@code moveForward < 0.8}
     * or the food is 6 or less (and never starts it then), and sends the stop before the tick's flying packet. So a
     * tick the client reported sprinting had the forward key down (the prediction proves no forward input ends there
     * otherwise) and food above 6 (the client answered a transaction written after an S06 with 6 or less, and no
     * S06 with more is in flight).
     */
    private void sprintTick(CheckSettings s) {
        MovementPredictor.Tick t = tick;
        if (t.unknown || t.pending) {
            return;
        }
        String detail;
        double amount;
        if (hungry && t.sprinting) {
            detail = String.format("sprinting with food %d or less (1.8.9 stops the sprint at 6)", SPRINT_FOOD);
            amount = 1.0D;
        } else if (predictor.omniSprint()) {
            detail = String.format("sprinting with keys %d/%d at %.4f %.4f %.4f; the closest move with the forward key "
                            + "ends %.5f away (tolerance %.5f)", predictor.forward(), predictor.strafe(), t.x, t.y, t.z,
                    predictor.sprintOffset(), predictor.tolerance());
            amount = predictor.sprintOffset();
        } else {
            if (t.sprinting && predictor.judged()) {
                sprintA.pass(s);
            }
            return;
        }
        if (amount <= predictor.tolerance() + s.margin && !hungry) {
            return;
        }
        sprintA.failWeighted(uuid, name, pingNanos, s, sink, 1.0D, amount, detail);
    }

    private final SubCheck wtapC = new SubCheck(CheckType.WTAP_C);
    private long stopsJudged;

    /**
     * WTapC (NoStop sprint reset): {@code EntityPlayerSP.onLivingUpdate} stops the sprint before the move only when
     * {@code moveForward < 0.8} (no forward key, sneaking, an item in use), the last move hit a wall, or the food is 6
     * or less; the client's own hit and the server's echo of its flags stop it too, and so does
     * {@code sprintingTicksLeft} after 600 ticks. A stop with none of them (the packets rule out the hit, food, echo
     * and age; the prediction proves the forward key and a wall-free move before) is a module that turns the sprint
     * off while the player keeps running (Slinky Sprint Reset "NoStop", LiquidBounce SuperKnockback "SprintTap"), so
     * the server gives the next hit sprint knockback again. Exact: each one fails. 1.9+ clients by their release's
     * reasons ({@link #stopUnexplained}).
     */
    private void stopTick(CheckSettings s) {
        if (!predictor.stopChecked()) {
            return;
        }
        stopsJudged++;
        MovementPredictor.Tick t = tick;
        if (!predictor.forwardStop() || predictor.forwardStopOffset() <= predictor.tolerance() + s.margin) {
            wtapC.pass(s);
            return;
        }
        String detail = String.format("NoStop: stopped sprinting at %.4f %.4f %.4f with the forward key down (the "
                        + "closest move without it ends %.5f away, tolerance %.5f) and no hit, wall, sneak, item, "
                        + "hunger or server echo", t.x, t.y, t.z, predictor.forwardStopOffset(),
                predictor.tolerance());
        wtapC.failWeighted(uuid, name, pingNanos, s, sink, 1.0D, predictor.forwardStopOffset(), detail);
    }

    public long stopFailures() {
        return wtapC.failures();
    }

    public int stopViolations() {
        return wtapC.violations();
    }

    public double stopBuffer() {
        return wtapC.buffer();
    }

    /** WTapC: stops with no reason in the packets that the prediction could judge. */
    public long stopsJudged() {
        return stopsJudged;
    }

    private final SubCheck invWalkC = new SubCheck(CheckType.INVENTORY_WALK_C);
    private long invWalkJudged;
    // Network thread: InventoryWalkC's window proof (see WINDOW_SURE).
    private boolean windowOpenLast;
    private boolean windowArmed;

    /**
     * InventoryWalkC: a tick a proven window was on screen for (the client reads no movement key and no jump then)
     * that the prediction reached only with keys or a jump. Every start, velocity, block, liquid and attack the
     * prediction knows is tried without input, so coasting, knockback, ice and water pass.
     */
    private void invWalkTick(CheckSettings s) {
        MovementPredictor.Tick t = tick;
        if (t.unknown || !t.windowSure || !predictor.judged() || !predictor.strict() || !t.exact
                || predictor.offset() > predictor.tolerance()) {
            return;
        }
        invWalkJudged++;
        if (!predictor.invWalk() || predictor.invWalkOffset() <= predictor.tolerance() + s.margin) {
            invWalkC.pass(s);
            return;
        }
        double amount = predictor.invWalkOffset();
        double weight = 1.0D + Math.min(1.0D, amount / NOSLOW_FULL_WEIGHT_AT);
        String detail = String.format("moved with keys %d/%d%s at %.4f %.4f %.4f with a window open; the closest move "
                        + "without keys ends %.5f away (tolerance %.5f)", predictor.forward(), predictor.strafe(),
                predictor.jumped() ? " and a jump" : "", t.x, t.y, t.z, amount, predictor.tolerance());
        invWalkC.failWeighted(uuid, name, pingNanos, s, sink, weight, amount, detail);
    }

    public long invWalkFailures() {
        return invWalkC.failures();
    }

    public int invWalkViolations() {
        return invWalkC.violations();
    }

    public double invWalkBuffer() {
        return invWalkC.buffer();
    }

    /** InventoryWalkC: ticks judged (a window on screen the whole tick, the move explained strictly). */
    public long invWalkJudged() {
        return invWalkJudged;
    }

    private final SubCheck noSlowB = new SubCheck(CheckType.NOSLOW_B);
    private long noSlowJudged;
    private double noSlowMax;

    /**
     * NoSlowB: a tick the client surely used its item in (sword block, drawn bow, food, drink; as NoSlowA decides it)
     * that the prediction reached only without the item's 0.2 input. Every start, velocity, block, liquid and attack the
     * prediction knows is tried with the slowdown, so walls, ice, water and knockback that NoSlowA skips are judged.
     */
    private void noSlowTick(CheckSettings s) {
        MovementPredictor.Tick t = tick;
        if (t.unknown || !t.itemSure || !predictor.judged() || !predictor.strict() || !t.exact
                || predictor.offset() > predictor.tolerance()) {
            return;
        }
        noSlowJudged++;
        if (!predictor.noSlow() || predictor.noSlowOffset() <= predictor.tolerance() + s.margin) {
            noSlowB.pass(s);
            return;
        }
        double amount = predictor.noSlowOffset();
        noSlowMax = Math.max(noSlowMax, amount);
        double weight = 1.0D + Math.min(1.0D, amount / NOSLOW_FULL_WEIGHT_AT);
        String detail = String.format("moved with keys %d/%d at %.4f %.4f %.4f while using an item; the closest move "
                        + "with the item's slowdown ends %.5f away (tolerance %.5f)", predictor.forward(),
                predictor.strafe(), t.x, t.y, t.z, amount, predictor.tolerance());
        noSlowB.failWeighted(uuid, name, pingNanos, s, sink, weight, amount, detail);
    }

    /** NoSlowB: offset (blocks) at which a failure gets the full weight of 2. */
    static final double NOSLOW_FULL_WEIGHT_AT = 0.05D;

    public long noSlowFailures() {
        return noSlowB.failures();
    }

    public int noSlowViolations() {
        return noSlowB.violations();
    }

    public double noSlowBuffer() {
        return noSlowB.buffer();
    }

    /** Ticks surely in use that the prediction judged strictly and reached (passed or failed). */
    public long noSlowJudged() {
        return noSlowJudged;
    }

    /** Largest offset of a failed tick (0 without failures). */
    public double noSlowMax() {
        return noSlowMax;
    }

    private final MoveFixTracker moveFix = new MoveFixTracker();
    /** CriticalsE (main thread): critical hits after hops the prediction proves no 1.8.9 input makes. */
    private final CriticalsHop hop = new CriticalsHop();
    private final SubCheck killAuraH = new SubCheck(CheckType.KILLAURA_H);

    /** KillAuraH: Movement fix, keys turned against the sent yaw's every turn ({@link MoveFixTracker}). */
    private void moveFixTick(CheckSettings s) {
        MovementPredictor.Tick t = tick;
        if (t.reset) {
            moveFix.reset();
        }
        int keys = t.unknown || t.pending || mayFly || !t.exact || !fight ? -1 : predictor.certainKeys();
        int r = moveFix.tick(t.yaw, keys, predictor.forward(), predictor.strafe());
        if (r == MoveFixTracker.OTHER) {
            killAuraH.pass(s);
            return;
        }
        if (r != MoveFixTracker.FAIL) {
            return;
        }
        killAuraH.failWeighted(uuid, name, pingNanos, s, sink, 1.0D, moveFix.lastWindow(), String.format(
                "%d of the last %d key changes turned the keys back by the sent yaw's turn (Movement fix: the walk "
                        + "follows a camera the rotations do not show)", moveFix.lastWindow(), MoveFixTracker.WINDOW));
    }

    public long moveFixFailures() {
        return killAuraH.failures();
    }

    public int moveFixViolations() {
        return killAuraH.violations();
    }

    public double moveFixBuffer() {
        return killAuraH.buffer();
    }

    /** KillAuraH: most fitting key changes among any 16 in a row so far, and fitting/all key changes. */
    public MoveFixTracker moveFix() {
        return moveFix;
    }

    public CriticalsHop criticalsHop() {
        return hop;
    }

    private final SubCheck sprintB = new SubCheck(CheckType.SPRINT_B);

    /**
     * SprintB: {@code EntityPlayerSP.onLivingUpdate} stops the sprint when the last move hit a wall
     * ({@code isCollidedHorizontally}, checked after any start), and never starts it while the player has Blindness.
     * So a tick reported sprinting right after a move a wall certainly clipped, or a sprint start while the client
     * certainly had Blindness, is not a 1.8.9 client.
     */
    private void sprintBTick(CheckSettings s) {
        MovementPredictor.Tick t = tick;
        if (t.unknown) {
            return;
        }
        String detail;
        double amount;
        if (blindStart) {
            detail = "started sprinting with Blindness (1.8.9 cannot start a sprint while blind)";
            amount = 1.0D;
        } else if (predictor.wallSprint()) {
            detail = String.format("still sprinting at %.4f %.4f %.4f after a wall took %.4f of the last move (1.8.9 "
                    + "stops the sprint after any wall hit)", t.x, t.y, t.z, predictor.wallClip());
            amount = predictor.wallClip();
        } else {
            if (t.sprinting && predictor.judged()) {
                sprintB.pass(s);
            }
            return;
        }
        sprintB.failWeighted(uuid, name, pingNanos, s, sink, 1.0D, amount, detail);
    }

    private final SubCheck sprintC = new SubCheck(CheckType.SPRINT_C);
    private long sneakSprintJudged;
    /** SprintC (main thread): the sneak and sprint the client sent with the last drained tick (1.14+ pose rules). */
    private boolean lastTickSneaking;
    private boolean lastTickSprinting;

    /**
     * SprintC: {@code MovementInputFromOptions} scales a sneaking player's input by 0.3, so {@code moveForward < 0.8}
     * and {@code EntityPlayerSP.onLivingUpdate} stops the sprint before the move (and cannot start it), sending the
     * stop ahead of the tick's flying packet. A tick reported sprinting and sneaking that only the sprint explains
     * (the prediction proves no input at walk speed ends there) is not a 1.8.9 client. 1.9-1.13.2 the same; 1.14+ by
     * the crouching pose ({@link Protocols#sneakStopsSprint}): see the method.
     */
    private void sprintCTick(CheckSettings s) {
        MovementPredictor.Tick t = tick;
        boolean sneakBefore = lastTickSneaking;
        boolean sprintBefore = lastTickSprinting;
        lastTickSneaking = !t.unknown && t.sneaking;
        lastTickSprinting = !t.unknown && t.sprinting;
        // Only a tick the search ran on in this very tick and that stayed judged: the predictor clears the result
        // first in every tick, so a tick that relearns the state (after an unknown tick, a new start) judges nothing.
        if (t.unknown || !predictor.sneakSprintChecked() || !predictor.judged()) {
            return;
        }
        if (Protocols.sneakSlowsByPose(t.protocol)) {
            // 1.14+: the slowdown and the sprint rules follow the crouching pose, which is the shift key the client
            // sent with the tick before (it reads the key before this tick's input, LocalPlayer.aiStep). So only a tick
            // right after one that sent the sneak (no idle tick between) is crouched for certain. 1.21.4 stops the
            // sprint then (shouldStopSprinting); the other releases keep a running sprint and only never start one
            // crouched (canStartSprinting, forwardImpulse >= 0.8 after the 0.3).
            boolean stops = Protocols.sneakStopsSprint(t.protocol);
            if (t.ghosts > 0 || !sneakBefore || !stops && sprintBefore) {
                return;
            }
        }
        sneakSprintJudged++;
        double amount = predictor.sneakSprintOffset();
        if (!predictor.sneakSprint() || amount <= predictor.tolerance() + s.margin) {
            sprintC.pass(s);
            return;
        }
        String detail = String.format("sprinting while sneaking at %.4f %.4f %.4f; the closest move without the sprint "
                + "ends %.5f away (tolerance %.5f)", t.x, t.y, t.z, amount, predictor.tolerance());
        sprintC.failWeighted(uuid, name, pingNanos, s, sink, 1.0D, amount, detail);
    }

    /** SprintC: ticks the search judged (reported sprinting and sneaking, strict, the speed attribute known). */
    public long sprintCJudged() {
        return sneakSprintJudged;
    }

    public long sprintCFailures() {
        return sprintC.failures();
    }

    public int sprintCViolations() {
        return sprintC.violations();
    }

    public double sprintCBuffer() {
        return sprintC.buffer();
    }

    public long sprintBFailures() {
        return sprintB.failures();
    }

    public int sprintBViolations() {
        return sprintB.violations();
    }

    public double sprintBBuffer() {
        return sprintB.buffer();
    }

    public long sprintFailures() {
        return sprintA.failures();
    }

    public int sprintViolations() {
        return sprintA.violations();
    }

    public double sprintBuffer() {
        return sprintA.buffer();
    }

    /** Fills {@link #tick} from the ring entry at {@link #read} (lock held). */
    private void load(PredictionWorld world) {
        int i = (int) (read % MAX_QUEUED);
        int flags = qFlags[i];
        MovementPredictor.Tick t = tick;
        long acked = qAcked[i];
        lastAcked = acked;
        world.clientHaste(qHaste[i] - 1);
        world.at(acked, qNanos[i]);
        if ((flags & RELEASED) != 0 && world.riptide()) {
            spinEnd = read + SPIN_TICKS;
        }
        t.unknown = (flags & UNKNOWN) != 0 || world.flying() || read < spinEnd || (flags & GLIDE) != 0 && world.glider();
        t.pending = (flags & TELEPORT_PENDING) != 0;
        if ((flags & FORGET) != 0) {
            predictor.forget();
        }
        t.protocol = world.protocol();
        t.ghosts = qGhosts[i] & 0xFF;
        t.ghostSneakEither = (qGhosts[i] & GHOST_SNEAK_EITHER) != 0;
        t.ghostSprintEither = (qGhosts[i] & GHOST_SPRINT_EITHER) != 0;
        hungry = (flags & HUNGRY) != 0;
        fight = (flags & FIGHT) != 0;
        blindStart = (flags & BLIND_START) != 0;
        t.reset = (flags & RESET) != 0;
        t.resetKeeps = qKeeps[i];
        t.resetDoubt = flags >> RESET_DOUBT & 3;
        t.maybeAnswer = (flags & MAYBE_ANSWER) != 0;
        t.resetX = qRX[i];
        t.resetY = qRY[i];
        t.resetZ = qRZ[i];
        t.resetSentX = qRSX[i];
        t.resetSentY = qRSY[i];
        t.resetSentZ = qRSZ[i];
        t.exact = (flags & EXACT) != 0;
        t.x = qX[i];
        t.y = qY[i];
        t.z = qZ[i];
        t.yaw = qYaw[i];
        t.pitch = qPitch[i];
        t.onGround = (flags & GROUND) != 0;
        t.sprinting = (flags & SPRINT) != 0;
        t.sneaking = (flags & SNEAK) != 0;
        t.sprintTold = (flags & SPRINT_TOLD) != 0;
        t.swimTold = (flags & SWIM_TOLD) != 0;
        t.itemUse = qItem[i];
        t.itemSure = (flags & ITEM_SURE) != 0;
        t.windowSure = (flags & WINDOW_SURE) != 0;
        t.stopJudged = stopOn && (flags & STOP_FREE) != 0;
        // The next tick is always queued here (drain keeps LOOKAHEAD ticks back).
        t.nextStop = stopOn && (qFlags[(int) ((read + 1) % MAX_QUEUED)] & STOP_FREE) != 0;
        t.attacks = qAttacks[i];
        if (t.attacks > 0) {
            // Every attack of the tick slows only with a Knockback item; else the first (which stops the sprint).
            // Seen on the hotbar at any attack, it counts for KNOCKBACK_SETTLE ticks (the client may have dropped or
            // moved it after the attack, before the server read its hotbar).
            if (world.knockbackItem()) {
                knockbackSeen = read;
            }
            if (t.attacks > 1 && read - knockbackSeen >= KNOCKBACK_SETTLE) {
                t.attacks = 1;
            }
        }
        t.walkSpeed = qWalk[i];
        t.sprintSpeed = qSprint[i];
        t.speedEither = (flags & SPEED_EITHER) != 0;
        t.jumpBoost = qJump[i];
        t.effectAlt = (flags & EFFECT_ALT) != 0;
        t.effectMix = (flags & EFFECT_MIX) != 0;
        t.altWalkSpeed = qAltWalk[i];
        t.altSprintSpeed = qAltSprint[i];
        t.altJumpBoost = qAltJump[i];
        t.fly = qFly[i];
        t.flySpeed = qFlySpeed[i];
        t.flyToggle = qFlyToggle[i];
        mayFly = ClientFlight.mayFly(t.fly);
        // The server's armor now; the client's changes at its own time (an equip it did itself, an S2F it processes):
        // every level is tried for a while after a change.
        // A change the client made itself (an equip) it had before the server read it; one the server made reaches it
        // with the packets written before the next transaction: so not known until the client answered past the one
        // written after the change was seen (+1: the tick's transaction may still be on its way to the network
        // thread), and at most STRIDER_SETTLE ticks.
        int strider = world.depthStrider();
        if (strider != lastStrider) {
            striderChanged = lastStrider >= 0 ? read : Long.MIN_VALUE / 2;
            LatencyTracker l = latency;
            striderSeq = l == null ? Long.MAX_VALUE : l.sentSequence() + 1;
            lastStrider = strider;
        }
        striderWorn |= 1 << Math.max(0, Math.min(3, strider));
        // 1.21+ has it as an attribute, which ViaVersion sends only with some packets that carry the boots: after boots
        // with it, the client may have it or not whatever it wears now.
        boolean attribute = t.protocol >= Protocols.V1_21;
        t.striders = attribute ? striderWorn : 0xF;
        t.depthStrider = read - striderChanged < STRIDER_SETTLE && qAcked[i] <= striderSeq
                || attribute && striderWorn != 1 ? -1 : strider;
        if (qStriders[i] != 0) {
            // A modern server tells the client the attribute, and the client uses nothing else.
            t.striders = qStriders[i];
            t.depthStrider = Integer.bitCount(t.striders) == 1 ? Integer.numberOfTrailingZeros(t.striders) : -1;
            t.sneakSpeed = qSneakSpeed[i];
            t.efficiency = qEfficiency[i];
        }
        // The answer to this check's own setback is judged: the client stands at the target with the motion the S12
        // after it set (a velocity the client must take). Its on-ground flag is its own (a teleport keeps it): on a
        // target on the ground both are tried; in the air the start is in the air, so a setback never lends a jump.
        boolean answer = t.reset && sbSent && qRX[i] == sbSentX && qRY[i] == sbSentY && qRZ[i] == sbSentZ;
        if (t.reset) {
            sbSent = false;
            if (!answer) {
                // Another teleport: a legit client hit the same way would have been moved too, so no chain goes on
                // from the last target's exact state (replayFrom).
                sentExactTick = -1L;
            }
        }
        if (answer) {
            answeredAt = read;
        }
        t.setbackGround = !answer ? 0 : sbSentGround ? MovementPredictor.SETBACK_GROUND : MovementPredictor.SETBACK_AIR;
        t.noJudge = (flags & (EFFECT_UNSURE | FLY_SPEED_UNSURE | PUSHED)) != 0;
        if (!t.unknown && t.exact && world.table() == null) {
            // A boat or minecart the move may have touched: the box swept from the last sent position to this one
            // (the platform grows each entity's box by how far the client's copy of it may be). Its box only matters
            // where the player's box meets it, and its push (EntityLivingBase.collideWithNearbyEntities) within 0.2
            // sideways of it; plus the 0.03 a left-out position may have strayed.
            double h = PlayerPhysics.HALF_WIDTH + VEHICLE_REACH;
            double v = VEHICLE_CONTACT;
            double px = Double.isNaN(aloneX) ? t.x : aloneX;
            double py = Double.isNaN(aloneX) ? t.y : aloneY;
            double pz = Double.isNaN(aloneX) ? t.z : aloneZ;
            if (!world.alone(Math.min(px, t.x) - h, Math.min(py, t.y) - v, Math.min(pz, t.z) - h,
                    Math.max(px, t.x) + h, Math.max(py, t.y) + PlayerPhysics.HEIGHT + v, Math.max(pz, t.z) + h)) {
                t.noJudge = true;
            }
            // 1.9+ pushes itself away from the players and mobs its box meets (LivingEntity.pushEntities), within
            // the threshold a left-out position may have strayed by.
            double m = PlayerPhysics.HALF_WIDTH + Protocols.movementThreshold(t.protocol);
            if (Protocols.newerThan18(t.protocol) && !world.pushFree(Math.min(px, t.x) - m, Math.min(py, t.y) - m,
                    Math.min(pz, t.z) - m, Math.max(px, t.x) + m, Math.max(py, t.y) + PlayerPhysics.HEIGHT + m,
                    Math.max(pz, t.z) + m)) {
                t.noJudge = true;
            }
        }
        if (t.exact) {
            aloneX = t.x;
            aloneY = t.y;
            aloneZ = t.z;
        } else if (t.unknown) {
            aloneX = Double.NaN;
        }
        // Velocities sent before this tick's flying packet arrived.
        while (vSize > 0 && vTick[vHead] <= read) {
            if (pSize == MAX_VELOCITIES) {
                System.arraycopy(pSeq, 1, pSeq, 0, pSize - 1);
                System.arraycopy(pArrive, 1, pArrive, 0, pSize - 1);
                System.arraycopy(pX, 1, pX, 0, pSize - 1);
                System.arraycopy(pY, 1, pY, 0, pSize - 1);
                System.arraycopy(pZ, 1, pZ, 0, pSize - 1);
                System.arraycopy(pAdds, 1, pAdds, 0, pSize - 1);
                System.arraycopy(pSerial, 1, pSerial, 0, pSize - 1);
                System.arraycopy(pTick, 1, pTick, 0, pSize - 1);
                System.arraycopy(pNanos, 1, pNanos, 0, pSize - 1);
                pSize--;
                velOptional = Math.max(0, velOptional - 1);
            }
            pSeq[pSize] = vSeq[vHead];
            pArrive[pSize] = vArrive[vHead];
            pX[pSize] = vX[vHead];
            pY[pSize] = vY[vHead];
            pZ[pSize] = vZ[vHead];
            pAdds[pSize] = vAdds[vHead];
            pSerial[pSize] = vSerial[vHead];
            pTick[pSize] = vTick[vHead];
            pNanos[pSize] = vNanos[vHead];
            pSize++;
            vHead = (vHead + 1) % MAX_VELOCITIES;
            vSize--;
        }
        if (t.reset) {
            clearVelocities(i, answer);
        }
        offerVelocities(t, acked, qLater[i]);
    }

    /**
     * The teleport answered before tick {@code i} of the ring: the client handled every velocity written before it, and
     * its S08 cleared the motion of its absolute axes ({@code handlePlayerPosLook}), so nothing of them is owed there.
     * That goes for this check's setback too ({@code setback}): the S12 after its S08 carries them.
     */
    private void clearVelocities(int i, boolean setback) {
        int keep = 0;
        for (int k = 0; k < pSize; k++) {
            long serial = pSerial[k];
            boolean cx = serial < qClearedX[i];
            boolean cy = serial < qClearedY[i];
            boolean cz = serial < qClearedZ[i];
            if (cx && cy && cz) {
                if (setback) {
                    // Kept for the ghost (project, replayFrom): a legit client hit the same way, never set back, took
                    // it when it arrived (before the S08). Its tick is before the answer, so a replay from the answer
                    // does not take it again (the S12 after the S08 carries it).
                    int r = (takenHead + takenSize) % MAX_TAKEN;
                    if (takenSize == MAX_TAKEN) {
                        takenHead = (takenHead + 1) % MAX_TAKEN;
                    } else {
                        takenSize++;
                    }
                    takenSerial[r] = pSerial[k];
                    takenArrive[r] = pArrive[k];
                    takenNanos[r] = pNanos[k];
                    takenX[r] = pX[k];
                    takenY[r] = pY[k];
                    takenZ[r] = pZ[k];
                    takenAdds[r] = pAdds[k];
                    takenTick[r] = read - 1;
                }
                continue;
            }
            pSeq[keep] = serial < qHandled[i] ? Long.MIN_VALUE : pSeq[k];
            pArrive[keep] = pArrive[k];
            pX[keep] = cx ? 0.0D : pX[k];
            pY[keep] = cy ? 0.0D : pY[k];
            pZ[keep] = cz ? 0.0D : pZ[k];
            pAdds[keep] = pAdds[k];
            pSerial[keep] = serial;
            pTick[keep] = pTick[k];
            pNanos[keep] = pNanos[k];
            keep++;
        }
        // Written in order, so the cleared ones were the oldest: the optional prefix shrinks by as many.
        velOptional = Math.max(0, velOptional - (pSize - keep));
        pSize = keep;
    }

    /**
     * The velocities this tick may have applied. The client handles the pending ones in write order before its move
     * (an {@code S12} sets the motion, an {@code S27} adds to it), each from the tick it answered the transaction
     * written before it ({@code seq <= acked}: maybe) and certainly once it answered a later one ({@code seq < acked}).
     * One written after a teleport ({@code later} and on) it handles after its answer to that.
     * So it applied a prefix of them in this tick: none (only while nothing beyond {@link #velOptional} is certain),
     * or through any index from the newest certain one to the newest eligible one. Each prefix's motion is a
     * candidate; prefixes that leave the same motion are one (two identical knockbacks: either taken). A prefix also
     * counts without the ones at its head an earlier tick may have taken ({@link #velOptional}). The newest is
     * {@code Tick.vel*}, older ones {@code Tick.alt*}; more than {@link MovementPredictor#MAX_VELOCITY_ALTS} + 1
     * distinct ones are followed (the newest ones) but not judged.
     */
    private void offerVelocities(MovementPredictor.Tick t, long acked, long later) {
        t.velocity = 0;
        t.velAlts = 0;
        int eligible = -1;
        int forced = -1;
        for (int k = 0; k < pSize && pSerial[k] < later; k++) {
            if (pSeq[k] <= acked) {
                eligible = k;
                if (pSeq[k] < acked) {
                    forced = k;
                }
            }
        }
        velocityEligible = eligible;
        velocityForced = forced;
        velocityChoices = 1;
        noneThrough = forced;
        if (eligible < 0) {
            return;
        }
        // Nothing owed beyond what an earlier tick may have taken already (it ended alike with and without).
        boolean none = forced < velOptional;
        int from = Math.max(forced, 0);
        boolean overflow = false;
        int count = 0;
        // Those at the head an earlier tick may have taken are in its motion then: an explosion after them adds its push
        // alone. Every number of them left out, down to none.
        for (int skip = 0; skip <= Math.min(velOptional, eligible); skip++) {
            boolean adds = true;
            double x = 0.0D;
            double y = 0.0D;
            double z = 0.0D;
            for (int b = skip; b <= eligible; b++) {
                if (pAdds[b]) {
                    x += pX[b];
                    y += pY[b];
                    z += pZ[b];
                } else {
                    adds = false;
                    x = pX[b];
                    y = pY[b];
                    z = pZ[b];
                }
                cAdds[b] = adds;
                cX[b] = x;
                cY[b] = y;
                cZ[b] = z;
            }
            for (int b = eligible; b >= Math.max(from, skip); b--) {
                if (cAdds[b] && cX[b] == 0.0D && cY[b] == 0.0D && cZ[b] == 0.0D) {
                    // Explosions that push nothing: the same as none.
                    none = true;
                    noneThrough = Math.max(noneThrough, b);
                    continue;
                }
                int same = -1;
                for (int c = 0; c < count && same < 0; c++) {
                    boolean a = c == 0 ? t.velocityAdds : t.altAdds[c - 1];
                    if (a == cAdds[b] && (c == 0 ? t.velX : t.altX[c - 1]) == cX[b]
                            && (c == 0 ? t.velY : t.altY[c - 1]) == cY[b]
                            && (c == 0 ? t.velZ : t.altZ[c - 1]) == cZ[b]) {
                        same = c;
                    }
                }
                if (same >= 0) {
                    choiceLo[same + 1] = Math.min(choiceLo[same + 1], b);
                    choiceHi[same + 1] = Math.max(choiceHi[same + 1], b);
                    continue;
                }
                if (count > MovementPredictor.MAX_VELOCITY_ALTS) {
                    overflow = true;
                    continue;
                }
                choiceLo[count + 1] = b;
                choiceHi[count + 1] = b;
                if (count == 0) {
                    t.velocityAdds = cAdds[b];
                    t.velX = cX[b];
                    t.velY = cY[b];
                    t.velZ = cZ[b];
                } else {
                    t.altAdds[count - 1] = cAdds[b];
                    t.altX[count - 1] = cX[b];
                    t.altY[count - 1] = cY[b];
                    t.altZ[count - 1] = cZ[b];
                }
                count++;
            }
        }
        velocityChoices = count + 1;
        if (count == 0) {
            return;
        }
        t.velocity = none ? 1 : 2;
        t.velAlts = count - 1;
        if (overflow) {
            // More distinct prefixes than are tried: followed, not judged.
            t.noJudge = true;
        }
    }

    /** Sideways reach of a boat or minecart: its push (0.2) plus a left-out position's 0.03 and rounding. */
    static final double VEHICLE_REACH = 0.25D;
    /** Above and below: standing on one or hitting it from below (a left-out position's 0.03 and rounding). */
    static final double VEHICLE_CONTACT = 0.05D;

    /** Ticks after a Depth Strider change on the server in which the client may still have the other armor. */
    static final int STRIDER_SETTLE = 40;
    /** Ticks a Knockback item seen on the hotbar still allows every attack of a tick to slow the player. */
    static final int KNOCKBACK_SETTLE = 200;
    /** The tick a Knockback item was last seen (from the start: as if just seen). */
    private long knockbackSeen;
    /** Most one-tick simulations one predicted tick took. */
    private long maxSimulations;
    private int lastStrider = -1;
    /** The Depth Strider levels worn in this session, one bit each; none always. */
    private int striderWorn = 1;
    private long striderChanged = Long.MIN_VALUE / 2;
    /** The transaction the client must have answered past to hold the server's Depth Strider level. */
    private long striderSeq;
    /** The newest pending velocity the tick may have applied, and the newest it certainly had (or -1). */
    private int velocityEligible = -1;
    private int velocityForced = -1;
    /**
     * Pending velocities at the head the client may have taken in an earlier tick already (that tick ended alike with
     * and without them, or one of several identical ones was taken): not owed; dropped once it certainly had them and
     * did not take them now.
     */
    private int velOptional;
    /** The tick's velocity choices: 1 (none) + the candidates offered ({@code Tick.vel*}, {@code Tick.alt*}). */
    private int velocityChoices = 1;
    /** Choosing none drops the pending velocities through this index (owed ones taken earlier, pushes of nothing). */
    private int noneThrough = -1;
    /** Per candidate (1 the newest, from 2 the alternatives): the first and last prefix that leaves its motion. */
    private final int[] choiceLo = new int[MovementPredictor.MAX_VELOCITY_ALTS + 2];
    private final int[] choiceHi = new int[MovementPredictor.MAX_VELOCITY_ALTS + 2];
    /** Scratch: the motion each prefix of the pending velocities leaves (from the one not left out). */
    private final boolean[] cAdds = new boolean[MAX_VELOCITIES];
    private final double[] cX = new double[MAX_VELOCITIES];
    private final double[] cY = new double[MAX_VELOCITIES];
    private final double[] cZ = new double[MAX_VELOCITIES];

    // ---- GroundSpoof (main thread) ----------------------------------------------------------------------------------
    /** Buffer added per GroundSpoofB failure: the second one within the decay confirms. */
    static final double GROUND_WEIGHT = 2.0D;
    /**
     * Buffer added per GroundSpoofA failure: the threshold, so one confirms. A NoFall that claims the ground once per
     * fall spaces its failures by the falls, and at one fall over 3 blocks in 40 s the decay emptied a weight of 2
     * before the next one; the rule is exact (a 1.8.9 client never differs), so one failure is proof.
     */
    static final double GROUND_WEIGHT_A = 2.5D;
    private long groundJudged;
    private final SubCheck groundA = new SubCheck(CheckType.GROUNDSPOOF_A);
    private final SubCheck groundB = new SubCheck(CheckType.GROUNDSPOOF_B);
    /** Fall distance as 1.8.9 counts it from the prediction's on-ground (the truth). */
    private float trueFall;
    /** Fall distance as the server counts it from the client's on-ground. */
    private float serverFall;
    /** Fall damage the server dealt during this fall (at the client's on-ground claims). */
    private int serverDealt;
    /** GroundSpoofA failed during this fall: the landing owes the damage the claims hid. */
    private boolean spoofedFall;
    private double fallY = Double.NaN;
    private volatile FallDebt fallDebt;

    /**
     * Receives the fall damage a NoFall hid (main thread, at the predicted landing): {@code damage} hearts x2 as 1.8.9
     * computes it from the real fall, minus what the server dealt at the client's false claims.
     */
    public interface FallDebt {
        void owe(int damage, float fallen, int jumpBoost);
    }

    public void setFallDebt(FallDebt debt) {
        this.fallDebt = debt;
    }

    /** 1.8.9 {@code EntityLivingBase.fall}: {@code ceil(distance - 3 - jump boost level)}. */
    static int fallDamage(float distance, int jumpBoost) {
        return Math.max(0, (int) Math.ceil(distance - 3.0F - (float) jumpBoost));
    }

    private void resetFall() {
        trueFall = 0.0F;
        serverFall = 0.0F;
        serverDealt = 0;
        spoofedFall = false;
        fallY = Double.NaN;
    }

    /**
     * Follows the fall twice: as the server counts it (the client's on-ground: a claim deals {@link #fallDamage} and
     * clears it, a move down adds) and as it really is (the prediction's on-ground). At the predicted landing of a
     * fall with a GroundSpoofA failure, the difference is owed ({@link FallDebt}). Slime without sneaking cancels it as
     * in 1.8.9 {@code BlockSlime.onFallenUpon}; water, lava, cobweb and ladders clear the fall on both sides.
     */
    private void fallTick(PredictionWorld world, MovementPredictor.Tick t) {
        if (t.unknown || t.pending || t.reset || !predictor.followed() || mayFly) {
            // Flying: the client is let fly only while the server lets it (EntityPlayer.fall deals nothing while
            // capabilities.allowFlying), so a fall is only counted from where the flight ended.
            resetFall();
            return;
        }
        double y = t.exact ? t.y : predictor.predictedY();
        float dy = Double.isNaN(fallY) ? 0.0F : (float) (y - fallY);
        fallY = y;
        if (t.onGround) {
            serverDealt += fallDamage(serverFall, t.jumpBoost);
            serverFall = 0.0F;
        } else if (dy < 0.0F) {
            serverFall -= dy;
        }
        if (predictor.predictedFallReset()) {
            trueFall = 0.0F;
            serverFall = 0.0F;
            serverDealt = 0;
            spoofedFall = false;
            return;
        }
        if (!predictor.predictedOnGround()) {
            if (dy < 0.0F) {
                trueFall -= dy;
            }
            return;
        }
        if (spoofedFall) {
            int owed = fallDamage(trueFall, t.jumpBoost) - serverDealt;
            double x = t.exact ? t.x : predictor.predictedX();
            double z = t.exact ? t.z : predictor.predictedZ();
            int under = world.state((int) Math.floor(x), (int) Math.floor(y - 0.2D), (int) Math.floor(z));
            BlockTable table = world.table();
            if ((table == null ? (under >>> 4) == SLIME_BLOCK : table.is(under, BlockTable.SLIME)) && !t.sneaking) {
                owed = 0;
            }
            FallDebt debt = fallDebt;
            if (owed > 0) {
                owedDamage += owed;
                if (debt != null) {
                    debt.owe(owed, trueFall, t.jumpBoost);
                }
            }
        }
        trueFall = 0.0F;
        serverDealt = 0;
        spoofedFall = false;
    }

    private static final int SLIME_BLOCK = 165;
    private long owedDamage;

    /** Fall damage (half hearts) GroundSpoofA landings owed in total. */
    public long owedDamage() {
        return owedDamage;
    }

    /**
     * Drops the velocities the tick took. Of the choices that ended where the chosen one did, the client certainly
     * applied what all of them applied: dropped. What only some applied stays, not owed ({@link #velOptional}): the
     * next ticks may take it or not, and once it is certain and not taken it was taken here.
     */
    private void consumeVelocity() {
        if (velocityEligible < 0) {
            return;
        }
        MovementPredictor p = predictor;
        if (p.usedVelocity()) {
            int v = p.usedCandidate() + 1;
            if (v < velocityChoices) {
                // The oldest prefix that leaves the motion the tick took: what the client had at the least.
                usedSeq = pArrive[choiceLo[v]];
                usedAt = read - 1;
            }
        }
        int through;
        int optional;
        if (p.knockbackFound() && p.knockbackIgnored()) {
            // A miss that ignored every velocity: the owed ones are gone.
            through = velocityForced;
            optional = velocityForced;
        } else {
            int mask = p.velocityTies();
            if (mask == 0) {
                mask = p.usedVelocity() ? 1 << (p.usedCandidate() + 1) : 1;
            }
            through = Integer.MAX_VALUE;
            optional = -1;
            for (int v = 0; v < velocityChoices; v++) {
                if ((mask & 1 << v) == 0) {
                    continue;
                }
                through = Math.min(through, v == 0 ? noneThrough : choiceLo[v]);
                optional = Math.max(optional, v == 0 ? noneThrough : choiceHi[v]);
            }
            if (optional < 0) {
                through = -1;
            }
        }
        int n = through + 1;
        int keep = Math.max(velOptional, optional + 1) - Math.max(n, 0);
        velOptional = Math.max(0, Math.min(keep, pSize - Math.max(n, 0)));
        if (n <= 0) {
            return;
        }
        for (int k = 0; k < n; k++) {
            if (!ownS12(pSerial[k])) {
                knockbackTaken = read - 1;
            }
            // Kept for the ghost (project): it may still have to apply it after the queue let it go.
            int r = (takenHead + takenSize) % MAX_TAKEN;
            if (takenSize == MAX_TAKEN) {
                takenHead = (takenHead + 1) % MAX_TAKEN;
            } else {
                takenSize++;
            }
            takenSerial[r] = pSerial[k];
            takenArrive[r] = pArrive[k];
            takenNanos[r] = pNanos[k];
            takenX[r] = pX[k];
            takenY[r] = pY[k];
            takenZ[r] = pZ[k];
            takenAdds[r] = pAdds[k];
            takenTick[r] = read - 1;
        }
        System.arraycopy(pSeq, n, pSeq, 0, pSize - n);
        System.arraycopy(pArrive, n, pArrive, 0, pSize - n);
        System.arraycopy(pX, n, pX, 0, pSize - n);
        System.arraycopy(pY, n, pY, 0, pSize - n);
        System.arraycopy(pZ, n, pZ, 0, pSize - n);
        System.arraycopy(pAdds, n, pAdds, 0, pSize - n);
        System.arraycopy(pSerial, n, pSerial, 0, pSize - n);
        System.arraycopy(pTick, n, pTick, 0, pSize - n);
        System.arraycopy(pNanos, n, pNanos, 0, pSize - n);
        pSize -= n;
    }

    /** How a failed tick that a share of the knockback explains took it ({@link MovementPredictor#knockbackFound}). */
    private static String knockbackShare(MovementPredictor p) {
        String what = p.knockbackExplosion() ? "explosion push" : "knockback";
        return p.knockbackIgnored() ? "; ignored the " + what
                : String.format("; took %.0f%% horizontal / %.0f%% vertical %s%s", p.knockbackH() * 100.0D,
                        p.knockbackV() * 100.0D, what,
                        p.knockbackTick() > 0 ? ", cut " + p.knockbackTick() + " ticks after" : "");
    }

    private void fail(CheckSettings s, double excess) {
        hold();
        maxOffset = Math.max(maxOffset, predictor.offset());
        double weight = 1.0D + Math.min(1.0D, excess / FULL_WEIGHT_AT);
        MovementPredictor.Tick t = tick;
        String detail = String.format("%s, off %.5f (tolerance %.5f): sent %.4f %.4f %.4f, predicted %.4f %.4f %.4f "
                        + "(keys %d/%d%s%s%s)", t.exact ? predictor.missKind(t) : "Movement", predictor.offset(), predictor.tolerance(), t.x, t.y, t.z,
                predictor.predictedX(), predictor.predictedY(), predictor.predictedZ(), predictor.forward(),
                predictor.strafe(), predictor.jumped() ? ", jump" : "", predictor.usedVelocity() ? ", velocity" : "",
                predictor.groundMismatch() ? ", ground differs" : "");
        if (predictor.knockbackFound()) {
            detail += knockbackShare(predictor);
        }
        if (t.exact && moveOwner != null && moveOwner.owns(t.x, t.y, t.z)) {
            predictionA.failQuietly(s, weight);
            return;
        }
        predictionA.failWeighted(uuid, name, pingNanos, s, sink, weight, excess, detail);
    }

    // ---- setback target (main thread) -------------------------------------------------------------------------------

    /**
     * Ticks a held target waits for the client's teleport answer before it lets go (the setback was off, cancelled by
     * another plugin, or the answer is slower than 2 s): then the next failure may set a new one.
     */
    static final int SETBACK_HOLD_TICKS = 40;
    /** Velocity components below this are zeroed by the client at the start of its tick (1.8.9: 0.005). */
    private static final double MOTION_FLOOR = 0.005D;
    private boolean sbHeld;
    private boolean sbTaken;
    /** The failed tick that fixed the held target ({@link #sbTick} moves with a target run on). */
    private long sbHeldAt;
    /** Ticks written when the client last processed a teleport (guarded by {@link #lock}). */
    private long teleportedAt;
    private int sbAge;
    private double sbX;
    private double sbY;
    private double sbZ;
    private double sbMX;
    private double sbMY;
    private double sbMZ;
    private long sbTargets;
    /** The target taken for the setback in flight (its answer is judged, see {@link #load}). */
    private boolean sbSent;
    /**
     * #172: for a sent target that followed a knockback, the ghost at the newest tick that had arrived when it was run
     * on (every velocity before it in the tick the client got it), that tick and its {@link #ghostNext}; -1 none
     * ({@link #replayFrom}).
     */
    private final PlayerPhysics sentExact = new PlayerPhysics();
    private long sentExactTick = -1L;
    private long sentExactNext;
    private double sbSentX;
    private double sbSentY;
    private double sbSentZ;
    private boolean sbSentGround;
    private boolean sbGround;
    /** #172: the held target follows a refused knockback ({@link #project}). */
    private boolean sbProject;
    /** The failed tick that fixed the held target. */
    private long sbTick;
    /** The target as a legit client without keys: the failed tick's end, run on to {@link #ghostTick}. */
    private final PlayerPhysics ghost = new PlayerPhysics();
    private final PlayerPhysics ghostStep = new PlayerPhysics();
    private long ghostTick;
    /** The ghost at the newest tick that had arrived when {@link #project} ran it past it, its tick (-1 none), next. */
    private final PlayerPhysics ghostExact = new PlayerPhysics();
    private long ghostExactTick = -1L;
    private long ghostExactNext;
    /** {@link #drain(PredictionWorld, long)}'s time. */
    private long drainNanos;
    /**
     * The client skips idle ticks (1.9+ without the tick-end packet): its packets do not count its ticks, so the target
     * is run on by the clock ({@link #projectByClock}). Written on the network thread.
     */
    private volatile boolean skips;
    /** By the clock: when the packet of the ghost's last tick arrives; {@link #ghostExact}'s and {@link #sentExact}'s. */
    private long ghostNanos;
    private long ghostExactNanos;
    private long sentExactNanos;
    /**
     * The ghost goes on from a sent target's exact state ({@link #replayFrom}): the S12s sent after our setbacks
     * ({@link #setbackS12}) are not velocities a legit client hit the same way got, as it was never set back.
     */
    private boolean ghostContinued;
    /** Serials of the S12s sent after the last setbacks (whatever they carried), the newest before setbackS12Next. */
    private final long[] setbackS12 = {-1L, -1L, -1L, -1L};
    private int setbackS12Next;

    private boolean setbackS12(long serial) {
        long[] own = setbackS12;
        for (int k = 0; k < own.length; k++) {
            if (own[k] == serial) {
                return true;
            }
        }
        return false;
    }
    private long sbProjected;
    /** Serial of the first velocity the target's motion does not hold ({@link #velocitiesPushed} order). */
    private long ghostNext;
    /** Serial of the first velocity a target that was not run on folds into its S12: every queued one. */
    private long sbFoldFrom;
    /**
     * Serials of the S12s the last setbacks sent with only their target's own motion (not a knockback), newest at
     * {@link #ownNext} - 1; -1 none. A setback may follow one whose S12 the client has not taken yet.
     */
    private final long[] ownSerials = {-1L, -1L, -1L, -1L};
    private int ownNext;

    private boolean ownS12(long serial) {
        long[] own = ownSerials;
        for (int k = 0; k < own.length; k++) {
            if (own[k] == serial) {
                return true;
            }
        }
        return false;
    }
    /** The last tick a server velocity left the queue (taken, refused, or taken in an earlier tick). */
    private long knockbackTaken = Long.MIN_VALUE / 2;
    /**
     * The transaction a legit client most likely got the velocity with that the last tick that took one took
     * ({@link #vArrive}, {@link #consumeVelocity}), and that tick.
     */
    private long usedSeq;
    private long usedAt = Long.MIN_VALUE;
    /** The last tick that answered this check's setback (at {@link #sbSentX}...). */
    private long answeredAt = Long.MIN_VALUE / 2;
    /** A failure at most this many ticks after the answer to a setback replays the ticks since from its target. */
    static final long MAX_REPLAYED = 3L;
    /** The last velocities taken off the queue, in order, with the tick that took them ({@link #project}). */
    static final int MAX_TAKEN = 8;
    private int takenHead;
    private int takenSize;
    private final long[] takenSerial = new long[MAX_TAKEN];
    private final long[] takenArrive = new long[MAX_TAKEN];
    private final long[] takenNanos = new long[MAX_TAKEN];
    private final double[] takenX = new double[MAX_TAKEN];
    private final double[] takenY = new double[MAX_TAKEN];
    private final double[] takenZ = new double[MAX_TAKEN];
    private final boolean[] takenAdds = new boolean[MAX_TAKEN];
    private final long[] takenTick = new long[MAX_TAKEN];
    /** The predicted end of the last drained ticks, by tick (a replay starts from one, see {@link #hold}). */
    private static final int STATES = 4;
    private final long[] stTick = {-1L, -1L, -1L, -1L};
    private final double[] stX = new double[STATES];
    private final double[] stY = new double[STATES];
    private final double[] stZ = new double[STATES];
    private final double[] stMX = new double[STATES];
    private final double[] stMY = new double[STATES];
    private final double[] stMZ = new double[STATES];
    private final boolean[] stGround = new boolean[STATES];
    /** Most ticks a target is moved back for a velocity the client may have had before the failed tick. */
    static final long MAX_TAKEN_LATE = 3L;
    /** Most ticks a target is run on past its failed tick (2 s): a knockback is spent long before. */
    static final int MAX_PROJECTED = 40;
    /** Most ticks a target is run on by the clock (5 s): a client that stands still is judged four packets late. */
    static final int MAX_CLOCKED = 100;
    /** Most ticks of round trip the target runs on for (1.5 s). */
    static final long MAX_IN_FLIGHT = 30L;
    private static final long TICK_NANOS = 50_000_000L;

    /**
     * The first failure since the last teleport answer fixes the setback target: where the closest 1.8.9 input ends
     * this tick and the motion it leaves. A legit client with the same keys would stand there, so a setback there takes
     * away exactly what the cheat gained, and the velocity sent after the teleport gives back the motion a teleport
     * clears (falls go on falling, knockback the cheat refused is taken). The ticks after are predicted from the
     * client's cheated state, so the target holds until the answer to the setback restarts the prediction. A refused
     * knockback, or one that reaches the client before the setback, runs the target on to where the client gets it
     * ({@link #project}, #172).
     */
    private void hold() {
        if (sbHeld) {
            return;
        }
        MovementPredictor p = predictor;
        sbHeld = true;
        sbTaken = false;
        sbHeldAt = read - 1;
        sbAge = 0;
        sbX = p.predictedX();
        sbY = p.predictedY();
        sbZ = p.predictedZ();
        sbMX = p.predictedMotionX();
        sbMY = p.predictedMotionY();
        sbMZ = p.predictedMotionZ();
        sbGround = p.predictedOnGround();
        sbTargets++;
        // #172: a server velocity that left the queue within KNOCKBACK_TICKS (refused, cut or taken; the setback's own
        // S12 only when it carries a knockback) goes on after this tick: the target follows it over the ticks until the
        // client gets the setback (replayFrom, project).
        sbProject = read - 1 - knockbackTaken <= MovementPredictor.KNOCKBACK_TICKS;
        if (sbProject) {
            sbProjected++;
        }
        p.copyPredicted(ghost);
        ghost.corrX = 0.0D;
        ghost.corrY = 0.0D;
        ghost.corrZ = 0.0D;
        sbTick = read - 1;
        ghostContinued = false;
        ghostExactTick = -1L;
        long queued;
        synchronized (lock) {
            queued = vSize > 0 ? vSerial[vHead] : velocitiesPushed;
        }
        sbFoldFrom = pSize > 0 ? pSerial[0] : queued;
        ghostNanos = arrival(sbTick);
        if (sbProject && replayFrom(sbTick - answeredAt <= MAX_REPLAYED ? answeredAt
                : usedAt == sbTick ? sbTick - takenLate() : sbTick)) {
            return;
        }
        if (sbProject && usedAt == sbTick) {
            // No state to replay from: the failed tick's end stands for the tick a legit client took it.
            sbTick -= takenLate();
        }
        ghostTick = sbTick;
        // The ghost is the failed tick's end. Velocities still queued are not in its motion, but those at the head the
        // client may have taken in an earlier tick (velOptional: the target's motion has them). The ghost applies the
        // others when the client got them; the S12 after the S08 carries the rest (takeSetbackTarget). A target that
        // is not run on folds every queued one into that S12, as before #172.
        ghostNext = velOptional < pSize ? pSerial[velOptional] : queued;
    }

    /**
     * #172: the ghost replays the ticks from {@code from} on as a legit client without keys plays them, taking every
     * velocity the queue let go of since in the first tick it may have had it ({@link #applyGhostVelocities}). From
     * the answer to the last setback it starts at its target (the S08 cleared the motion; the on-ground flag is the
     * target's); else from the predicted end of the tick before. The client's own ticks may differ from a legit
     * client's there: it started the answer tick from its own on-ground flag (a teleport keeps it) and without the S12
     * it ignored, and the prediction takes a velocity it may have had in the last tick it may still have got it (the
     * client that refused it jumped or fell meanwhile). Either puts the failed tick's end behind or ahead of a legit
     * client, in the air where it stood (more push), or still in the air when the next knockback lands. False if
     * there is nothing to replay ({@code from} is the failed tick and no answer) or the state or a velocity is gone.
     */
    private boolean replayFrom(long from) {
        boolean answered = from == answeredAt;
        // By the clock, a client that stood still when it refused the velocity may have got it any time since the packet
        // before: that tick is replayed too, with the velocity when it arrived.
        if (from >= sbTick && !answered && !(skips && usedAt == sbTick) || sbTick - from > MAX_TAKEN_LATE) {
            return false;
        }
        long next = sbFoldFrom;
        boolean gone = takenSize == MAX_TAKEN;
        for (int k = takenSize - 1; k >= 0; k--) {
            int r = (takenHead + k) % MAX_TAKEN;
            if (takenTick[r] < from) {
                gone = false;
                break;
            }
            next = takenSerial[r];
        }
        if (gone) {
            return false;
        }
        PlayerPhysics g = ghost;
        if (answered && sentExactTick >= 0L && takenCovers(sentExactNext)
                && (skips ? arrival(sbTick) - sentExactNanos <= MAX_CLOCKED * TICK_NANOS
                : sbTick - sentExactTick <= MAX_PROJECTED)) {
            // The last target followed a knockback. A legit client hit the same way was never set back: it took
            // every velocity in the tick it got it and played on. The replay goes on from the last state of that
            // client the server knew exactly (the newest tick that had arrived when the target was run on), now with
            // the ticks it guessed then known; the S12s sent after our setbacks are not its velocities. From the
            // answer, each target's guesses (and how late or early its S08 came) would shift every arc after it: a
            // late S08 left the next hit landing higher on the way down (set back above a legit client) (#172).
            // At most MAX_PROJECTED ticks back (a round trip of up to 1.5 s and the answer), so a target runs at most
            // 80 ghost ticks.
            g.copyFrom(sentExact);
            ghostTick = sentExactTick;
            ghostNanos = sentExactNanos;
            ghostNext = sentExactNext;
            ghostContinued = true;
            return true;
        }
        if (answered) {
            g.x = sbSentX;
            g.y = sbSentY;
            g.z = sbSentZ;
            g.motionX = 0.0D;
            g.motionY = 0.0D;
            g.motionZ = 0.0D;
            g.onGround = sbSentGround;
            g.placed();
        } else {
            int i = (int) ((from - 1L) % STATES);
            if (from < 1L || stTick[i] != from - 1L) {
                return false;
            }
            g.x = stX[i];
            g.y = stY[i];
            g.z = stZ[i];
            g.motionX = stMX[i];
            g.motionY = stMY[i];
            g.motionZ = stMZ[i];
            g.onGround = stGround[i];
        }
        ghostTick = from - 1L;
        ghostNanos = answered ? arrival(from) : arrival(from - 1L);
        ghostNext = next;
        return true;
    }

    /** When tick {@code j}'s packet arrived. */
    private long arrival(long j) {
        synchronized (lock) {
            return j < 0L || written - j > MAX_QUEUED ? drainNanos : qNanos[(int) (j % MAX_QUEUED)];
        }
    }

    /** The taken velocities still hold every one from {@code serial} on (none fell out of {@link #MAX_TAKEN}). */
    private boolean takenCovers(long serial) {
        return takenSize < MAX_TAKEN || takenSerial[takenHead] <= serial;
    }

    /**
     * #172: the ticks before this one in which a legit client most likely had the velocity this tick took already (it
     * answered the transaction it came with, {@link #vArrive}). The prediction takes a velocity it may have had in the
     * last tick it may still have got it, so the client that refused it is behind by as many ticks: the target replays
     * from there ({@link #replayFrom}). Not before a teleport answer; at most {@link #MAX_TAKEN_LATE}. Under the lock.
     */
    private long takenLate() {
        long late = 0L;
        synchronized (lock) {
            long oldest = Math.max(written - MAX_QUEUED + 1L, 0L);
            for (long j = read - 2; j >= oldest && late < MAX_TAKEN_LATE; j--) {
                // Not before a teleport answer: the S08 zeroed the motion (what came before it is in the S12 after).
                if ((qFlags[(int) ((j + 1L) % MAX_QUEUED)] & RESET) != 0 || qAcked[(int) (j % MAX_QUEUED)] < usedSeq) {
                    break;
                }
                late++;
            }
        }
        return late;
    }

    /**
     * #172: the ticks a legit client spends between the failed tick and the setback. It plays on until the {@code S08}
     * reaches it: the ticks it already sent ({@code written - 1} is the newest), and as many again as the round trip
     * takes (a packet written now arrives when the client has played about one round trip of ticks past the newest
     * one the server has). The {@code S12} of a velocity written when {@code w} ticks had arrived reaches it in the
     * same way: before tick {@code w + inFlight}.
     */
    private long inFlightTicks() {
        long ping = pingNanos;
        if (ping <= 0L) {
            return 0L;
        }
        return Math.min(MAX_IN_FLIGHT, (ping + TICK_NANOS / 2L) / TICK_NANOS);
    }

    /**
     * #172: runs the held target on as a legit client without keys that took the knockback would move, tick by tick
     * through the world, up to the tick before the client gets the setback ({@link #inFlightTicks}), applying each
     * velocity in the tick the client most likely got it ({@link #applyGhostVelocities}), from where {@link #hold}
     * started it. Before, the target was the failed tick's end: a client that refused the knockback was pulled one
     * tick of it per round trip, and a knockback taken during that chain started from a target still on the way up
     * (set back above where a legit client stands). The ticks the client already sent are its own (cheated) ones and
     * move nothing; only their count and transaction answers are taken. Stops at a tick the model does not know (an
     * unknown block) and after {@link #MAX_PROJECTED} ticks. Called at the end of a drain, and at the
     * start of the next while the target is still held (ticks that arrived since run it on before the drain's ticks
     * take their velocities off the queue). Main thread, no allocation.
     */
    private void project(PredictionWorld world) {
        if (world.table() != null) {
            return; // a modern server sets nobody back yet, and its cells may be one of two states
        }
        if (!sbProject) {
            // Another cheat fixed the target: it stays the failed tick's end (running it on would hand a movement
            // cheat the ticks of a round trip it may have stretched), unless a velocity reaches the client before the
            // setback. Applied late in the S12 after it, a knockback would start from where the target stopped (on
            // the way up from the last one, or before a fall), not from where a legit client took it.
            if (!velocityQueued()) {
                return;
            }
            sbProject = true;
            sbProjected++;
        }
        if (skips) {
            projectByClock(world);
            return;
        }
        long inFlight = inFlightTicks();
        long newest;
        long acked;
        long nanos;
        long ackedNewest;
        synchronized (lock) {
            newest = written - 1;
            int last = (int) ((read - 1) % MAX_QUEUED);
            acked = qAcked[last];
            nanos = qNanos[last];
            ackedNewest = qAcked[(int) (newest % MAX_QUEUED)];
        }
        long until = Math.min(sbTick + MAX_PROJECTED, newest + inFlight);
        if (ghostTick >= until) {
            return;
        }
        // The world as the client saw it in the last drained tick (the lane's world serves other players too).
        world.at(acked, nanos);
        if (ghostTick == newest) {
            snapshotExact();
        }
        while (ghostTick < until) {
            long j = ghostTick + 1;
            ghostStep.copyFrom(ghost);
            applyGhostVelocities(ghostStep, j, newest, ackedNewest, inFlight);
            ghostStep.tick(world, 0, 0, false, false);
            if (ghostStep.uncertain) {
                break;
            }
            ghost.copyFrom(ghostStep);
            ghostTick = j;
            ghostNext = ghostStepNext;
            if (j == newest) {
                snapshotExact();
            }
        }
        setTargetFromGhost();
        if (ghostTick == until && ghostContinued) {
            // The S08 may as well reach the client a tick later: of the two, the lower state (later on the way down,
            // earlier on the way up), unless that tick takes a velocity. Each chain replays from the exact state, so
            // this guess goes no further than this target (#172).
            ghostStep.copyFrom(ghost);
            applyGhostVelocities(ghostStep, until + 1L, newest, ackedNewest, inFlight);
            if (ghostStepNext == ghostNext) {
                ghostStep.tick(world, 0, 0, false, false);
                if (!ghostStep.uncertain && ghostStep.y < ghost.y) {
                    sbX = ghostStep.x;
                    sbY = ghostStep.y;
                    sbZ = ghostStep.z;
                    sbMX = ghostStep.motionX;
                    sbMY = ghostStep.motionY;
                    sbMZ = ghostStep.motionZ;
                    sbGround = ghostStep.onGround;
                }
            }
        }
    }

    /**
     * {@link #project} for a client that skips idle ticks. Its packets do not tell how many ticks it played (an
     * anti-knockback client that stands still sends one a second), so a target run on by packets stayed in the air while
     * a legit client landed, and the next knockback lifted it from there. A legit client ticks every 50 ms whatever it
     * sends: the ghost does too, up to the tick whose packet would arrive a round trip from now (the last before the
     * {@code S08}), and takes a velocity in the first tick whose packet would arrive a round trip after it was written.
     * Main thread, no allocation.
     */
    private void projectByClock(PredictionWorld world) {
        long ping = Math.max(0L, pingNanos);
        long acked;
        long nanos;
        synchronized (lock) {
            int last = (int) ((read - 1) % MAX_QUEUED);
            acked = qAcked[last];
            nanos = qNanos[last];
        }
        world.at(acked, nanos);
        long until = drainNanos + Math.min(ping, MAX_IN_FLIGHT * TICK_NANOS);
        if (ghostNanos <= drainNanos) {
            snapshotExact();
        }
        for (int k = 0; k < MAX_CLOCKED && ghostNanos + TICK_NANOS <= until; k++) {
            long at = ghostNanos + TICK_NANOS;
            ghostStep.copyFrom(ghost);
            applyArrivedBy(ghostStep, at - ping);
            ghostStep.tick(world, 0, 0, false, false);
            if (ghostStep.uncertain) {
                break;
            }
            ghost.copyFrom(ghostStep);
            ghostNanos = at;
            ghostNext = ghostStepNext;
            if (at <= drainNanos) {
                snapshotExact();
            }
        }
        setTargetFromGhost();
    }

    /** {@link #applyGhostVelocities} by the clock: every velocity from {@link #ghostNext} on written by {@code nanos}. */
    private void applyArrivedBy(PlayerPhysics g, long nanos) {
        long next = ghostNext;
        boolean skip = ghostContinued;
        for (int k = 0; k < takenSize; k++) {
            int r = (takenHead + k) % MAX_TAKEN;
            if (takenSerial[r] < next) {
                continue;
            }
            if (takenNanos[r] > nanos) {
                ghostStepNext = next;
                return;
            }
            if (!skip || !setbackS12(takenSerial[r])) {
                applyVelocity(g, takenX[r], takenY[r], takenZ[r], takenAdds[r]);
            }
            next = takenSerial[r] + 1;
        }
        for (int k = 0; k < pSize; k++) {
            if (pSerial[k] < next) {
                continue;
            }
            if (pNanos[k] > nanos) {
                ghostStepNext = next;
                return;
            }
            if (!skip || !setbackS12(pSerial[k])) {
                applyVelocity(g, pX[k], pY[k], pZ[k], pAdds[k]);
            }
            next = pSerial[k] + 1;
        }
        synchronized (lock) {
            for (int k = 0; k < vSize; k++) {
                int i = (vHead + k) % MAX_VELOCITIES;
                if (vSerial[i] < next) {
                    continue;
                }
                if (vNanos[i] > nanos) {
                    break;
                }
                if (!skip || !setbackS12(vSerial[i])) {
                    applyVelocity(g, vX[i], vY[i], vZ[i], vAdds[i]);
                }
                next = vSerial[i] + 1;
            }
        }
        ghostStepNext = next;
    }

    /** The ghost at the newest tick that arrived: every velocity before it in the tick the client got it. */
    private void snapshotExact() {
        ghostExact.copyFrom(ghost);
        ghostExactTick = ghostTick;
        ghostExactNanos = ghostNanos;
        ghostExactNext = ghostNext;
    }

    private void setTargetFromGhost() {
        sbX = ghost.x;
        sbY = ghost.y;
        sbZ = ghost.z;
        sbMX = ghost.motionX;
        sbMY = ghost.motionY;
        sbMZ = ghost.motionZ;
        sbGround = ghost.onGround;
    }

    /**
     * A server velocity from {@link #ghostNext} on is queued (pending, or written since the last drained tick). The
     * last setback's own {@code S12} is not one: it only gives back the target's motion.
     */
    private boolean velocityQueued() {
        for (int k = pSize - 1; k >= 0 && pSerial[k] >= ghostNext; k--) {
            if (!ownS12(pSerial[k])) {
                return true;
            }
        }
        synchronized (lock) {
            for (int k = 0; k < vSize; k++) {
                long serial = vSerial[(vHead + k) % MAX_VELOCITIES];
                if (serial >= ghostNext && !ownS12(serial)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Serial of the first velocity not applied after {@link #applyGhostVelocities} (kept if the tick is dropped). */
    private long ghostStepNext;

    /**
     * Applies to {@code g}, in order, the velocities from {@link #ghostNext} on the client got before tick {@code j}:
     * those the queue let go of already (by the tick that did at the latest), then the queued ones. Up to the newest
     * tick that arrived ({@code newest}) the first tick it may have had one is known: it answered the transaction it
     * most likely came with ({@link #vArrive}). After it, one the newest tick may have had, or one written when
     * {@code w} ticks had arrived by tick {@code w + inFlight}. {@code S12} sets the motion, {@code S27} adds to it.
     */
    private void applyGhostVelocities(PlayerPhysics g, long j, long newest, long ackedNewest, long inFlight) {
        long tickAcked = ackedNewest;
        if (j <= newest) {
            synchronized (lock) {
                tickAcked = written - j < MAX_QUEUED ? qAcked[(int) (j % MAX_QUEUED)] : ackedNewest;
            }
        }
        long next = ghostNext;
        boolean skip = ghostContinued;
        for (int k = 0; k < takenSize; k++) {
            int r = (takenHead + k) % MAX_TAKEN;
            if (takenSerial[r] < next) {
                continue;
            }
            if (takenArrive[r] > tickAcked && takenTick[r] > j) {
                ghostStepNext = next;
                return;
            }
            if (!skip || !setbackS12(takenSerial[r])) {
                applyVelocity(g, takenX[r], takenY[r], takenZ[r], takenAdds[r]);
            }
            next = takenSerial[r] + 1;
        }
        // Not arrived yet: written when w ticks had arrived, by tick w + inFlight. In a continued chain, on the way
        // down a tick later (the lower point, and only this target guesses it: the next replays from the exact state).
        long arrivedBy = j <= newest ? Long.MIN_VALUE
                : j - inFlight - (ghostContinued && g.motionY < 0.0D && !g.onGround ? 1L : 0L);
        for (int k = 0; k < pSize; k++) {
            if (pSerial[k] < next) {
                continue;
            }
            if (pArrive[k] > tickAcked && pTick[k] > arrivedBy) {
                ghostStepNext = next;
                return;
            }
            if (!skip || !setbackS12(pSerial[k])) {
                applyVelocity(g, pX[k], pY[k], pZ[k], pAdds[k]);
            }
            next = pSerial[k] + 1;
        }
        synchronized (lock) {
            for (int k = 0; k < vSize; k++) {
                int i = (vHead + k) % MAX_VELOCITIES;
                if (vSerial[i] < next) {
                    continue;
                }
                if (vArrive[i] > tickAcked && vTick[i] > arrivedBy) {
                    break;
                }
                if (!skip || !setbackS12(vSerial[i])) {
                    applyVelocity(g, vX[i], vY[i], vZ[i], vAdds[i]);
                }
                next = vSerial[i] + 1;
            }
        }
        ghostStepNext = next;
    }

    private static void applyVelocity(PlayerPhysics g, double x, double y, double z, boolean adds) {
        if (adds) {
            g.motionX += x;
            g.motionY += y;
            g.motionZ += z;
        } else {
            g.motionX = x;
            g.motionY = y;
            g.motionZ = z;
        }
    }

    /** Per drained tick: a teleport answer (the setback's, or any other) lets the target go, and so does time. */
    private void holdTick() {
        if (!sbHeld) {
            return;
        }
        if (tick.reset || ++sbAge > SETBACK_HOLD_TICKS) {
            sbHeld = false;
            sbProject = false;
        }
    }

    /** Main thread: a setback target is held (a failure since the last teleport answer). */
    public boolean holdsSetback() {
        return sbHeld;
    }

    /** Network thread: the client processed a teleport (answered it, or moved on past the transaction after it). */
    public void teleportProcessed() {
        synchronized (lock) {
            teleportedAt = written;
        }
    }

    /**
     * Main thread: the held target, not sent yet, comes from a tick before the last teleport the client processed. The
     * ticks are judged {@value #LOOKAHEAD} late, so the answer that lets the target go is drained up to that much after
     * the client stands at the teleport: a target sent in between would put it back where it cheated, on the ground as
     * far as it knows ({@code onGround} survives an {@code S08}), and it jumps from there (#340). Once every tick from
     * before the teleport is drained, a target no answer let go (the client skipped it) is let go here.
     */
    public boolean setbackStale() {
        if (!sbHeld || sbTaken) {
            return false;
        }
        long at;
        synchronized (lock) {
            at = teleportedAt;
        }
        if (sbHeldAt >= at) {
            return false;
        }
        if (read > at) {
            sbHeld = false;
            sbProject = false;
        }
        return true;
    }

    /**
     * Main thread: the held target, once ({@code out}: x, y, z, then the motion to send after the teleport, components
     * the client would zero already 0). False if none is held or it was taken: the setback is on its way.
     */
    public boolean takeSetbackTarget(double[] out) {
        if (!sbHeld || sbTaken) {
            return false;
        }
        sbTaken = true;
        sbSent = true;
        sbSentX = sbX;
        sbSentY = sbY;
        sbSentZ = sbZ;
        sbSentGround = sbGround;
        out[0] = sbX;
        out[1] = sbY;
        out[2] = sbZ;
        double mx = sbMX;
        double my = sbMY;
        double mz = sbMZ;
        // Velocities the prediction has not seen the client take (still pending, or written after the last drained
        // tick) reach the client before the S08, which then zeroes them: sent again after it, in order (S12 sets the
        // motion, S27 adds to it), so a setback never cancels knockback. Otherwise a chain of setbacks (each the next
        // one's cause, as an anti-knockback client ignores the S12 after each) wiped every knockback written while one
        // was in flight (#78). Legit clients are never set back, so they never get a velocity twice.
        boolean projected = sbProject;
        long from = projected ? ghostNext : sbFoldFrom;
        sbProject = false;
        boolean folded = false;
        boolean skip = projected && ghostContinued;
        for (int k = 0; k < pSize; k++) {
            if (pSerial[k] < from || skip && setbackS12(pSerial[k])) {
                // In the target's motion already (project): the client got it before the S08. Or the S12 after an
                // earlier setback, when the target is a legit client's that was never set back.
                continue;
            }
            folded |= !ownS12(pSerial[k]);
            if (pAdds[k]) {
                mx += pX[k];
                my += pY[k];
                mz += pZ[k];
            } else {
                mx = pX[k];
                my = pY[k];
                mz = pZ[k];
            }
        }
        synchronized (lock) {
            sbNext = velocitiesPushed;
            for (int k = 0; k < vSize; k++) {
                int i = (vHead + k) % MAX_VELOCITIES;
                if (vSerial[i] < from || skip && setbackS12(vSerial[i])) {
                    continue;
                }
                folded |= !ownS12(vSerial[i]);
                if (vAdds[i]) {
                    mx += vX[i];
                    my += vY[i];
                    mz += vZ[i];
                } else {
                    mx = vX[i];
                    my = vY[i];
                    mz = vZ[i];
                }
            }
        }
        out[3] = Math.abs(mx) < MOTION_FLOOR ? 0.0D : mx;
        out[4] = Math.abs(my) < MOTION_FLOOR ? 0.0D : my;
        out[5] = Math.abs(mz) < MOTION_FLOOR ? 0.0D : mz;
        if (projected && ghostExactTick >= 0L) {
            sentExact.copyFrom(ghostExact);
            sentExactTick = ghostExactTick;
            sentExactNanos = ghostExactNanos;
            sentExactNext = ghostExactNext;
        } else {
            sentExactTick = -1L;
        }
        if (out[3] != 0.0D || out[4] != 0.0D || out[5] != 0.0D) {
            // The S12 sent after the S08 is the next velocity written.
            setbackS12[setbackS12Next] = sbNext;
            setbackS12Next = (setbackS12Next + 1) % setbackS12.length;
        }
        // The S12 sent after the S08 is the next velocity written: the target's own motion, not a knockback, unless it
        // carries one (written before it, or the motion of a target run on along one): refused, it runs the next
        // target on too.
        if (!projected && !folded && (out[3] != 0.0D || out[4] != 0.0D || out[5] != 0.0D)) {
            ownSerials[ownNext] = sbNext;
            ownNext = (ownNext + 1) % ownSerials.length;
        }
        return true;
    }

    /**
     * Main thread: the target just taken ({@link #takeSetbackTarget}) was not sent (no S08, no S12 after it): its S12
     * serial is some later velocity's, and no answer will continue its chain.
     */
    public void setbackNotSent() {
        sentExactTick = -1L;
        int last = (setbackS12Next + setbackS12.length - 1) % setbackS12.length;
        if (setbackS12[last] == sbNext) {
            setbackS12[last] = -1L;
        }
        int own = (ownNext + ownSerials.length - 1) % ownSerials.length;
        if (ownSerials[own] == sbNext) {
            ownSerials[own] = -1L;
        }
    }

    /** Setback targets that followed a refused knockback ({@link #project}; diagnostics). */
    public long projectedTargets() {
        return sbProjected;
    }

    /** Setback targets fixed so far (diagnostics). */
    public long setbackTargets() {
        return sbTargets;
    }

    // ---- diagnostics ------------------------------------------------------------------------------------------------

    public double buffer() {
        return predictionA.buffer();
    }

    public int violations() {
        return predictionA.violations();
    }

    public long failures() {
        return predictionA.failures();
    }

    /** Ticks that were judged from the end of idle ticks the client may have skipped (1.9+). */
    public long ghostTicks() {
        return predictor.ghostTicks();
    }

    public long judged() {
        return judged;
    }

    /** Ticks judged with the state fully known (the strict tolerance). */
    public long strict() {
        return predictor.strictTicks();
    }

    /** Largest offset of a failed tick. */
    public double maxOffset() {
        return maxOffset;
    }

    /** Largest offset of a passed tick. */
    public double maxPassed() {
        return maxPassed;
    }

    /** Average one-tick simulations per predicted tick (cost). */
    /** One-tick simulations run so far (cost; deterministic for a given trace). */
    public long simulations() {
        return predictor.simulations();
    }

    /** Most one-tick simulations a single predicted tick took (worst case). */
    public long maxSimulations() {
        return maxSimulations;
    }

    public double simulationsPerTick() {
        long n = read;
        return n == 0 ? 0.0D : (double) predictor.simulations() / (double) n;
    }

    /** Ticks GroundSpoof judged: strict, sent position reached. */
    public long groundJudged() {
        return groundJudged;
    }

    public long groundFailures(CheckType type) {
        return (type == CheckType.GROUNDSPOOF_A ? groundA : groundB).failures();
    }

    public int groundViolations(CheckType type) {
        return (type == CheckType.GROUNDSPOOF_A ? groundA : groundB).violations();
    }

    public double groundBuffer(CheckType type) {
        return (type == CheckType.GROUNDSPOOF_A ? groundA : groundB).buffer();
    }

    public double jumpBuffer() {
        return jumpA.buffer();
    }

    public int jumpViolations() {
        return jumpA.violations();
    }

    public long jumpFailures() {
        return jumpA.failures();
    }

    /** JumpA: most jumps in a row {@link #JUMP_CYCLE} or fewer ticks after the last. */
    public int longestJumpStreak() {
        return longestJumpStreak;
    }

    /** Jumps off the ground the prediction proved. */
    public long groundJumps() {
        return groundJumps;
    }

    /** JumpA: proven jumps {@link #JUMP_CYCLE} or fewer ticks after the last. */
    public long shortJumps() {
        return shortJumps;
    }

    /** JumpA: proven jumps that waited on the ground within the delay (end the run). */
    public long waitedJumps() {
        return waitedJumps;
    }

    /** The sine table the client's ticks show: a {@code PlayerPhysics.TRIG_*} value. */
    public int trig() {
        return predictor.trig();
    }
}
