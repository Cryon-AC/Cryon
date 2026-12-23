package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.ClientSpeed;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.util.SpscRing;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.TickGaps;
import com.rajozost.anticheat.geometry.VanillaMath;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * VelocityA (vertical) and VelocityB (horizontal) for one player: the client must move by the velocity the server set
 * ({@code S12}) in the first tick after it applied it. See {@code docs/checks/velocity.md} and client reference V1-V8.
 *
 * <h2>The first tick</h2>
 * The client replaces its motion when it handles {@code S12} at the start of a frame (V1). In the next tick its
 * displacement is exactly that motion (components under 0.005 zeroed), times 0.6 on x/z for every attack it made in
 * that tick while it could knock back (V5), plus at most a jump (0.42 up and, sprinting, 0.2 along its yaw) and one
 * input acceleration along one of the eight directions its keys allow (V3, V4). Friction and gravity only apply after
 * the move, so nothing else changes the first tick in open air. A jump in that tick replaces the vertical motion with
 * the jump motion (0.42 plus jump boost), also when the knockback was higher. Walls, ceilings, liquids, cobwebs,
 * ladders and edge sneaking do; those ticks are only judged when the platform's {@link MotionView} proves the space
 * was clear.
 *
 * <p>VelocityA judges a vertical velocity of at least {@link #MIN_VERTICAL} either way. Up, a move short of it fails
 * (a jump or a step only adds). Down (a hit on a falling player: the server halves its own fall motion and adds 0.4;
 * a plugin's velocity), a move off it either way fails: no jump, step or gravity adds to the first tick's fall in
 * open air. A fall is only judged when every tick it may have come in started and ended in the air, the column below
 * it was clear down to its depth (a floor would have stopped it) and no boat or minecart was near.
 *
 * <h2>Blocks</h2>
 * {@code Entity.moveEntity} moves y, then x, then z, each clipped on its own. So each axis is judged against its own
 * space: y against the column above the player (and below it for a velocity down), x against the space the box could
 * sweep along x after the y move, and z after the x move. The sweep only covers the side the client's intended motion
 * can point to (knockback plus every input it may have added), so a wall behind a player knocked away from it does not
 * hide the knockback. When one horizontal axis may have hit a block, the other is still judged alone.
 *
 * <h2>Timing</h2>
 * A velocity written after transaction s is applied at the earliest once s is acknowledged and certainly once a later
 * one is. Every tick in that window is tried; the first match passes. If none matched by the first tick at which it
 * was certainly applied, it fails, unless a later velocity may have replaced it before any tick ran.
 *
 * <h2>VelocityC: the ticks after</h2>
 * A move that started in the air multiplies the horizontal motion by 0.91 afterwards (the friction is chosen from
 * onGround before the move), the next tick by 0.6 per sprinting attack and adds at most one air input of 0.026, so
 * each displacement follows from the one before. For {@link #AFTER_TICKS} ticks after a
 * knockback, an airborne tick whose displacement does not follow fails VelocityC: a client that keeps the first tick
 * and drops the knockback a few ticks later (a velocity "delay") is caught there. Judged only when no block could
 * have touched the player in the two ticks and no other velocity may have arrived.
 *
 * <h2>VelocityE: jump resets that only the packet explains</h2>
 * A jump in the tick the client applies a knockback replaces its vertical motion ({@code EntityLivingBase.jump}), a
 * vanilla move ("jump reset") that A-D accept. A human can only hit that tick by anticipating the hit, so the
 * misses fall on both sides: some jumps come 1-3 ticks early (the knockback then lands in the air), others too late
 * (no jump). A module that jumps in response to the {@code S12} hits the tick and never jumps early. Over the last
 * {@link #RESET_HISTORY} knockbacks on the ground, {@link #MIN_RESETS}+ exact jump resets with at most
 * {@code margin} early jumps per reset fail.
 *
 * <h2>VelocityI: a jump in the knockback tick far more often than in the tick before</h2>
 * VelocityE is silenced by a single early jump in its window, so a module that also jumps at random in fights passes
 * it at any reset rate. A human's jump in the knockback tick is anticipation, which misses by a tick as often as it
 * hits; a module adds a spike in exactly that tick. Over the last {@link #I_WINDOW} placed knockbacks, the share of
 * ground ticks with a jump in the knockback tick is compared with the share in the tick before it, raised by
 * {@link #I_PEAK} (the sharpest anticipation allowed) and two standard errors; a reset fails when the binomial tail is
 * below {@code 10^-margin}.
 *
 * <h2>VelocityF: a cut hidden behind an input no key gives</h2>
 * VelocityB accepts one input of any length up to the strongest key, so a cut of a few percent passes as "half a W".
 * The client's input has only a few lengths ({@link #magnitudes}: keys, sneak, item, sprint, straight or diagonal), so
 * each knockback in the air or on a plain floor is judged again with only those; {@link #MIN_CUTS} cut ones among the
 * last {@link #CUT_WINDOW} fail.
 *
 * <h2>1.9+ clients (ViaVersion): version branches</h2>
 * The same rules with the client release's own facts ({@link Protocols}, {@code docs/CLIENT-1.9.md}): motion under
 * 0.003 is zeroed from 1.9 (0.005 before), from 1.21.5 the horizontal motion as a whole by its length; from 1.14 z
 * may move before x (the larger first), so x is judged over the z the tick may already have moved; from 1.16.2 a
 * sneaking player is held at edges also in the air near the ground, so a sneaking air tick is judged only in height.
 * Clients that skip idle ticks ({@link PlayerContext#skipsTicks}) send nothing in a tick that moved them at most the
 * move threshold: the tick before a packet may then be any number of ticks back ({@link TickGaps}). A knockback tick is
 * judged from a start up to the threshold away unless the fall proves no tick was skipped; a knockback the client may
 * have taken in a skipped tick (every judged axis small enough after input, a jump and the attacks to stay under the
 * threshold) is neither passed nor failed; the ticks after (VelocityC, H, J) are followed only where the motion before
 * them proves the packet came in the next tick.
 *
 * <h2>Threads</h2>
 * Judgements are made on the network thread and queued; {@link #drain} runs them through the {@link MotionView} and
 * the buffers on the main thread, in order. The verdicts and velocities are pooled: they go to the main thread and
 * back through two lock-free rings, so a knockback allocates nothing once the pool holds what was in flight at once.
 */
public final class VelocityChecks implements PlayerContext.TickListener, PlayerContext.MotionListener,
        AttackListener, PlayerContext.ItemUseListener {

    /** Velocities smaller than this (blocks per tick, up or down) are not judged on that axis. */
    static final double MIN_VERTICAL = 0.1D;
    static final double MIN_HORIZONTAL = 0.1D;
    /** Float arithmetic in the client's movement code. */
    static final double EPSILON = 0.002D;
    /** {@code EntityLivingBase.getJumpUpwardsMotion()}. */
    static final double JUMP_MOTION = (double) 0.42F;
    static final double SPRINT_JUMP_BOOST = (double) 0.2F;
    /** Ground acceleration while sprinting at friction 0.6: 0.1 * 1.3 * 0.16277136 / (0.6 * 0.91)^3. */
    static final double GROUND_ACCEL = 0.13D * 1.0001D;
    /** The movement speed attribute GROUND_ACCEL is for: 0.1 with the sprint modifier, as the client's float. */
    static final double SPRINT_ATTRIBUTE = (double) (float) (ClientSpeed.DEFAULT_BASE * (1.0D + 0.30000001192092896D));
    /** {@code EntityPlayer.speedInAir} * 1.3 for sprinting. */
    static final double AIR_ACCEL = (double) 0.026F;
    /** Velocities in flight kept (FFA: several attackers, rods and arrows within one ping). */
    static final int MAX_PENDING = 16;
    static final int MAX_QUEUED = 256;
    static final int MAX_ATTACK_SLOWDOWNS = 4;
    static final int SPEED = 1;
    static final int JUMP_BOOST = 8;
    /** Jump boost levels a knockback's vertical motion is compared with (VelocityE skips one that equals a jump). */
    static final int JUMP_BOOST_LEVELS = 2;
    static final double HALF_WIDTH = 0.3D;
    /** Ticks a velocity may have arrived in that VelocityB keeps for the main thread (the window is the ping). */
    static final int MAX_CANDIDATES = 8;
    static final int CAND_VALUES = 6;
    static final double PLAYER_HEIGHT = 1.8D;
    static final double STEP_HEIGHT = 0.5D;
    /** Ticks after a knockback in which VelocityC follows the air motion. */
    static final int AFTER_TICKS = 10;
    /** {@code Entity.moveEntityWithHeading}: air friction applied after every airborne move. */
    static final double AIR_FRICTION = (double) 0.91F;
    /** Magnitude (blocks) at which a failure gets the full weight of 2. */
    static final double FULL_WEIGHT_AT = 0.2D;
    /** VelocityE: knockbacks on the ground remembered, and the exact jump resets among them that are judged. */
    static final int RESET_HISTORY = 50;
    static final int MIN_RESETS = 18;
    /** VelocityE: a jump this many ticks before the knockback tick counts as an early (anticipated) jump. */
    static final int EARLY_TICKS = 3;
    static final byte OUTCOME_NONE = 0;
    static final byte OUTCOME_RESET = 1;
    static final byte OUTCOME_EARLY = 2;
    /** VelocityF: knockbacks remembered, and how many of them must be cut beyond the keys to fail. */
    static final int CUT_WINDOW = 20;
    /** VelocityI: placed knockbacks kept, ground ticks needed in the knockback tick and in the tick before. */
    static final int I_WINDOW = 100;
    static final int I_MIN_TICKS = 20;
    static final int I_MIN_BEFORE = 10;
    /**
     * VelocityI: how much more often a human may jump in the knockback tick than in the tick before. A very good
     * jump-resetter (60 % in the tick, 20 % one tick early, 20 % late: {@code JumpTimingTest}) has 3.75; 4 is the
     * smallest whole step above it.
     */
    static final double I_PEAK = 4.0D;
    static final int MIN_CUTS = 5;
    /**
     * VelocityH: blocks an air tick after a knockback may be off the exact 1.8.9 move (friction, attack slowdowns and one
     * key input of a length the keys give) with all three positions sent. Client float error is under 1e-6 and a
     * Fast Math sine table moves the input under 5e-5.
     */
    static final double AFTER_EPSILON = 1.0e-4D;
    /** Most distinct input lengths per key class ({@link #magnitudes}). */
    static final int MAX_MAGNITUDES = 24;
    /**
     * {@code EntityLivingBase.moveEntityWithHeading} on a plain floor: {@code slipperiness * 0.91F} as a float, applied
     * after a move that started on the ground (VelocityJ, VelocityH).
     */
    static final double GROUND_FRICTION = (double) (0.6F * 0.91F);
    /** {@code moveEntityWithHeading}: {@code motionY -= 0.08D; motionY *= 0.9800000190734863D} after every move. */
    static final double GRAVITY = 0.08D;
    static final double DRAG = (double) 0.98F;
    /**
     * VelocityJ: blocks a vertical move in the air may be off the client's own gravity with all three positions sent
     * (double arithmetic on both sides; 1.3e-14 measured on every trace).
     */
    static final double VERTICAL_EPSILON = 1.0e-6D;
    /**
     * In a chunk the client has not loaded the motion is -0.1 before the drag ({@code moveEntityWithHeading}): accepted
     * for this many ticks after a teleport or respawn.
     */
    static final double UNLOADED_MOTION = -0.1D * DRAG;
    static final int UNLOADED_TICKS = 200;
    /** {@code EntityLivingBase.moveEntityWithHeading}: 0.16277136 / (0.6 * 0.91)^3 on a plain floor, as floats. */
    static final float PLAIN_FLOOR_FACTOR;

    static {
        float f4 = 0.6F * 0.91F;
        PLAIN_FLOOR_FACTOR = 0.16277136F / (f4 * f4 * f4);
    }

    /** {@code EntityLivingBase.jumpMovementFactor}: speedInAir, and speedInAir * 1.3 after a sprinting tick. */
    static final float AIR_FACTOR = 0.02F;
    static final float AIR_FACTOR_SPRINT = (float) ((double) 0.02F + (double) 0.02F * 0.3D);

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    /** Velocities in flight, oldest first (network thread). */
    private final Pending[] pending = new Pending[MAX_PENDING];
    private int pendingHead;
    private int pendingSize;
    /** Verdicts to the main thread, and back to the network thread once judged (with their velocity). */
    private final SpscRing<Judgement> queue = new SpscRing<>(MAX_QUEUED);
    private final SpscRing<Judgement> returned = new SpscRing<>(2 * MAX_QUEUED);
    /** Network thread: verdicts and velocities to reuse. */
    private final ArrayDeque<Judgement> freeJudgements = new ArrayDeque<>();
    private final ArrayDeque<Pending> freePending = new ArrayDeque<>();
    /** Network thread scratch: a candidate tick's x and z sweeps, and the box of the ticks after a knockback. */
    /** This tick's key directions ({@link #directions}) and the misses of one velocity (network thread). */
    private final double[] dirX = new double[8];
    private final double[] dirZ = new double[8];
    private final int[] dirClass = new int[8];
    private final double[] boundMisses = new double[3];
    private final double[] exactMisses = new double[3];
    private final double[] sweepBoxX = new double[6];
    private final double[] sweepBoxZ = new double[6];
    private final double[] afterBox = new double[6];
    /** Main thread: the last box {@link #clearBox} asked the view about in this drain, and its answer. */
    private final double[] clearBox = new double[6];
    private MotionView clearView;
    private long clearAcked;
    private boolean clearCached;
    private boolean clearResult;
    /** The client's movement speed attribute: Speed, Slowness and plugin walk speeds arrive with the S20. */
    private final ClientSpeed clientSpeed = new ClientSpeed();
    private final Effect jump = new Effect();
    /**
     * Explosions that may not have been applied yet: from the first one's transaction to the last one's. A second
     * explosion before the first was answered (two TNT in a tick) keeps the first's start: the client may take them in
     * different ticks.
     */
    private long explosionFrom = -1;
    private long explosionTo = -1;
    /** Velocities dropped from a full {@link #pending}: from the first to the last one's transaction. */
    private long lostFrom = -1;
    private long lostTo = -1;

    private boolean hasPrev;
    private double prevX;
    private double prevY;
    private double prevZ;
    private boolean prevExact;
    /**
     * The last position sent was on the ground, and so was every tick since: the height is exact, also after ticks that
     * left the position out (no two floors are that close to each other).
     */
    private boolean standing;
    private boolean prevOnGround;
    private boolean prevSneaking;
    private long prevTeleportAnswers;
    private long prevPlacements;
    private int attacksThisTick;
    // VelocityC: the tick before the previous one and the previous displacement.
    private boolean prevUsable;
    private double ppX;
    private double ppY;
    private double ppZ;
    private boolean ppExact;
    private boolean ppOnGround = true;
    /** The height and exactness one tick before {@code pp} (VelocityJ: did that move go up?). */
    private double pppY;
    private boolean pppExact;
    /** Ticks since the last teleport answer or respawn (VelocityJ: an unloaded chunk). */
    private int sinceReset;
    private int lastRespawns = -1;
    private int afterKnockback;
    // The client's release (PlayerContext.protocol), read once per tick: motion cutoff, axis order, edge rule, skips.
    private int protocol = Protocols.V1_8;
    private double cutoff = 0.005D;
    private boolean cutByLength;
    private boolean axesByMagnitude;
    private boolean sneakInAir;
    private boolean skips;
    private double threshold = SelfState.OMITTED_POSITION_RADIUS;
    /** Skipped ticks: whether this packet came right after the previous one, and whether the previous one did. */
    private final TickGaps gaps = new TickGaps();
    private boolean prevAdjacentOpen = true;
    /**
     * VelocityJ: motionY of the last velocity the client applied (network thread). The tick it applied in moves up by
     * exactly this unless something stopped or raised it (a ceiling, a step up onto a slab or stair).
     */
    private double launchY = Double.NaN;
    /** The space one tick's y move may have swept (network thread scratch). */
    private final double[] columnBox = new double[6];
    /** VelocityJ: the last height judged and the one the client's gravity gives (network thread scratch). */
    private double verticalDy;
    private double verticalExpected;
    /** VelocityJ: ticks followed vertically, and first air ticks after a ground knockback followed horizontally. */
    private long verticalJudged;
    private long groundAfterJudged;
    /** VelocityJ on the main thread: the knockback being judged, whether any tick of it was, and whether it failed. */
    private long jKb = -1;
    private boolean jKbJudged;
    private boolean jKbDone;
    private long jCuts;
    // VelocityE (network thread): knockbacks waiting for their tick, the outcomes of the last ones, jump ticks.
    private final long[] resetSeq = new long[MAX_PENDING];
    private final long[] resetTick = new long[MAX_PENDING];
    private final boolean[] resetUnclear = new boolean[MAX_PENDING];
    private final byte[] resetOutcome = new byte[MAX_PENDING];
    private int resetPending;
    private final byte[] outcomes = new byte[RESET_HISTORY];
    private int outcomeCount;
    private int outcomeNext;
    /** Exact jump resets and early jumps among {@link #outcomes}, kept as they enter and leave. */
    private int windowResets;
    private int windowEarly;
    private long tickNo;
    private long lastJumpTick = Long.MIN_VALUE / 2;
    private long jumpResets;
    private long earlyJumps;
    /**
     * VelocityI: this tick and the one before, each -1 (not usable, not standing on the ground for the two moves before
     * it or the height not known), 0 (standing, no jump) or 1 (an exact jump from standing); and per placed knockback
     * both.
     */
    private byte jumpObsNow = -1;
    private byte jumpObsBefore = -1;
    private final byte[] iBefore = new byte[I_WINDOW];
    private final byte[] iTick = new byte[I_WINDOW];
    private int iCount;
    private int iNext;
    private int iTicks;
    private int iTickJumps;
    private int iBefores;
    private int iBeforeJumps;
    /** Lowest log10 chance seen (0 before one), for diagnostics. */
    private double iLowestLog;
    // VelocityB's exact input: an item that may be in use (block hit, eating, bow) and the input lengths of this tick
    // per key class (bit 0: diagonal, bit 1: forward held).
    private boolean itemPossible;
    private boolean itemEnded;
    private long itemEndSeq = -1;
    private boolean itemThisTick;
    private final double[][] magnitudes = new double[4][MAX_MAGNITUDES];
    private final int[] magnitudeCount = new int[4];
    // VelocityF (main thread): the last judged knockbacks, whether each was cut beyond the keys.
    private final boolean[] cutRing = new boolean[CUT_WINDOW];
    private int cutNext;
    private int cutCount;
    private int cutRecent;
    private long cutJudged;
    private long cutsTotal;

    // Main thread.
    // VelocityH (main thread): knockbacks whose ticks after were judged, whether each had a cut tick.
    private final boolean[] afterRing = new boolean[CUT_WINDOW];
    private int afterNext;
    private int afterCount;
    private int afterRecent;
    private long afterKb = -1;
    private boolean afterKbJudged;
    private boolean afterKbDone;
    private long afterJudged;
    private long afterCuts;
    /** VelocityH (network thread): knockbacks followed into the air so far, the id of the one being followed. */
    private long knockbackNo;
    private final Buffer[] buffers = {new Buffer(CheckType.VELOCITY_A), new Buffer(CheckType.VELOCITY_B),
            new Buffer(CheckType.VELOCITY_C), new Buffer(CheckType.VELOCITY_E), new Buffer(CheckType.VELOCITY_F),
            new Buffer(CheckType.VELOCITY_H), new Buffer(CheckType.VELOCITY_I), new Buffer(CheckType.VELOCITY_J)};
    private long judged;
    // /ac profile: settled horizontal knockbacks and the summed share of each the client moved.
    private long knockbacks;
    private double knockbackTaken;
    public static final double MAX_TAKEN = 1.5D;

    public VelocityChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    // ---- network thread ----------------------------------------------------------------------------------------

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        if (pendingSize == MAX_PENDING) {
            // FFA: more velocities in flight than kept. The dropped one still moves the client: the ticks it may
            // arrive in are not judged and nothing is followed across them.
            Pending lost = pollPending();
            if (lostTo < 0) {
                lostFrom = lost.seq;
            }
            lostTo = lost.seq;
            freePending.addLast(lost);
        }
        Pending p = obtainPending();
        version(player);
        p.reset(player.latency().sentSequence(), x, cut(y), z);
        pending[(pendingHead + pendingSize) % MAX_PENDING] = p;
        pendingSize++;
        // VelocityE: knockbacks only, and none a jump could be mistaken for.
        if (x * x + z * z >= MIN_HORIZONTAL * MIN_HORIZONTAL
                && !jumpReplaced(y, 0.01D, Math.max(JUMP_BOOST_LEVELS, jump.max()))) {
            if (resetPending == MAX_PENDING) {
                removeReset(0);
            }
            resetSeq[resetPending] = player.latency().sentSequence();
            resetTick[resetPending] = -1;
            resetUnclear[resetPending] = false;
            resetPending++;
        }
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
        // Added to a motion this check does not know exactly: velocities around it are not judged.
        long seq = player.latency().sentSequence();
        if (explosionTo < 0) {
            explosionFrom = seq;
        }
        explosionTo = seq;
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        long seq = player.latency().sentSequence();
        if (effectId == JUMP_BOOST) {
            jump.set(amplifier + 1, seq);
        } else if (effectId == SPEED) {
            clientSpeed.speedEffect(seq, amplifier + 1);
        }
    }

    @Override
    public void onServerMovementSpeed(PlayerContext player, double base, long[] uuidMost, long[] uuidLeast,
                                      double[] amounts, int[] operations) {
        respawned(player);
        clientSpeed.attributes(player.latency().sentSequence(), base, uuidMost, uuidLeast, amounts, operations);
    }

    private void respawned(PlayerContext player) {
        clientSpeed.respawns(player.respawns(), player.respawnsOnly(), player.lastRespawnSeq(),
                player.latency().sentSequence());
    }

    /**
     * Only a hit on a player slows the attacker: {@code EntityOtherPlayerMP.attackEntityFrom} returns true, a mob's
     * returns false on the client, and an id the server never spawned for it cannot be attacked at all. Each such C02
     * allowed one more x0.6, so four on an unknown id hid 87 % of a knockback (review 2026-12-20). Boats and minecarts
     * also slow the client but are not tracked: they count 0, as in VelocityHitChecks and KeepSprintChecks.
     */
    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        if (player.entities().get(attack.targetId) != null) {
            attacksThisTick++;
        }
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        // Kept possible until the client certainly stopped (as PredictionChecks): the input is then x0.2.
        itemPossible = true;
        itemEnded = false;
        itemEndSeq = -1;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        if (fromServer) {
            itemEndSeq = Math.max(itemEndSeq, player.latency().sentSequence());
        } else {
            itemEnded = true;
        }
    }

    @Override
    public void onServerUseFlag(PlayerContext player, boolean using) {
        // The byte starts a use on the client without a C08 (after a tap shorter than the round trip), or ends one.
        if (using) {
            onItemUse(player, ConnectionEvents.USE_UNCLEAR);
        } else {
            onItemUseEnd(player, true);
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // A translator's packet for a tick the client skipped (it moved nothing): the next packet is the tick.
            return;
        }
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        itemThisTick = itemPossible;
        if (itemEndSeq >= 0 && acked > itemEndSeq) {
            itemEndSeq = -1;
            itemEnded = true;
        }
        if (itemEnded && itemEndSeq < 0) {
            itemPossible = false;
            itemEnded = false;
        }
        respawned(player);
        clientSpeed.tick(acked, self.sprinting());
        int attacks = attacksThisTick;
        attacksThisTick = 0;
        boolean usable = hasPrev && self.hasPosition() && self.hasLook()
                && player.pendingTeleports() == 0 && player.placements() == prevPlacements
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !(player.selfEntityId() != -1 && player.riding().possiblyRiding(player.selfEntityId(), acked))
                && !player.possiblyDead(acked) && !player.loadingWorld()
                && !(explosionTo >= 0 && explosionFrom <= acked)
                && !(lostTo >= 0 && lostFrom <= acked);
        if (explosionTo >= 0 && explosionTo < acked) {
            explosionTo = -1;
        }
        if (lostTo >= 0 && lostTo < acked) {
            lostTo = -1;
        }
        version(player);
        // Skipped ticks: whether this packet came in the tick right after the previous one (TickGaps).
        gaps.onTick(skips, protocol, self, attacks, !usable || !prevUsable);
        boolean applicable = pendingSize > 0 && pending[pendingHead].seq <= acked;
        if (player.teleportAnswers() != prevTeleportAnswers || player.respawns() != lastRespawns) {
            sinceReset = 0;
            lastRespawns = player.respawns();
        } else if (sinceReset < UNLOADED_TICKS) {
            sinceReset++;
        }
        // moveEntityWithHeading picks friction and input from onGround before the move: the previous tick's move
        // used the state reported the tick before it, this tick's input the previous state.
        // A client that skips idle ticks: only a packet its motion proves came in the next tick is followed.
        if (usable && !applicable && afterKnockback > 0 && prevUsable && (!skips || gaps.adjacentInOpenAir())) {
            if (!ppOnGround && !prevOnGround) {
                follow(player, self, acked, attacks);
            } else {
                followAfterGround(player, self, acked, attacks);
            }
        }
        if (afterKnockback > 0) {
            afterKnockback--;
        }
        if (pendingSize > 0) {
            if (usable) {
                judge(player, self, acked, attacks);
            } else {
                // Cannot tell what moved the client: forget every velocity it may have applied.
                while (pendingSize > 0 && pending[pendingHead].seq <= acked) {
                    freePending.addLast(pollPending());
                }
            }
        }
        if (!usable || applicable) {
            // Another velocity may have set the motion: the next tick cannot follow from this one.
            afterKnockback = applicable && usable ? AFTER_TICKS : 0;
            if (afterKnockback > 0) {
                knockbackNo++;
            }
        }
        jumpResets(player, self, acked, usable);
        prevUsable = usable;
        pppY = ppY;
        pppExact = ppExact;
        ppX = prevX;
        ppY = prevY;
        ppZ = prevZ;
        ppExact = prevExact;
        ppOnGround = prevOnGround;
        jump.settle(acked);
        hasPrev = self.hasPosition();
        prevX = self.x();
        prevY = self.y();
        prevZ = self.z();
        prevExact = self.positionExact();
        standing = self.onGround() && usable && (prevExact || standing);
        prevOnGround = self.onGround();
        prevSneaking = self.sneaking();
        prevTeleportAnswers = player.teleportAnswers();
        prevPlacements = player.placements();
        prevAdjacentOpen = gaps.adjacentInOpenAir();
    }

    /** Reads the client's release (it may change once, when a proxy names it) and the facts that follow from it. */
    private void version(PlayerContext player) {
        int now = player.protocol();
        skips = player.skipsTicks();
        if (now == protocol) {
            return;
        }
        protocol = now;
        cutoff = Protocols.motionCutoff(now);
        cutByLength = Protocols.horizontalCutoffByLength(now);
        axesByMagnitude = Protocols.collisionAxesByMagnitude(now);
        sneakInAir = Protocols.sneakEdgeInAir(now);
        threshold = Protocols.movementThreshold(now);
    }

    /**
     * What the move into the previous packet may differ from its own tick's motion by: the drift of ticks a client
     * that skips idle ticks may have left out before it (each within the move threshold of the last sent position).
     */
    private double prevDrift() {
        return skips && !prevAdjacentOpen ? threshold : 0.0D;
    }

    /** 1.16.2+ holds a sneaking player at an edge also in the air near the ground (MC-2404): x/z then tell nothing. */
    private boolean airSneak(SelfState self) {
        return sneakInAir && (prevSneaking || self.sneaking());
    }

    /**
     * VelocityC and VelocityH: this airborne tick's displacement must follow from the previous one; VelocityJ: so must
     * its height.
     */
    private void follow(PlayerContext player, SelfState self, long acked, int attacks) {
        double[] box = afterBox(self);
        int ticksAfter = AFTER_TICKS - afterKnockback + 1;
        double dyPrev = prevY - ppY;
        // The knockback tick's height is its motion unless a ceiling stopped it short of the velocity (VelocityA's to
        // judge, and the box is not clear). In the air nothing steps up, so a higher move is followed as it is.
        if (ticksAfter > 1 || dyPrev >= launchY - EPSILON) {
            offerVertical(player, self, acked, dyPrev, box, ticksAfter);
        }
        double px = prevX - ppX;
        double pz = prevZ - ppZ;
        if (Math.sqrt(px * px + pz * pz) * AIR_FRICTION < MIN_HORIZONTAL || airSneak(self)) {
            return;
        }
        double unreported = (ppExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + 2.0D * (prevExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + prevDrift();
        double dx = self.x() - prevX;
        double dz = self.z() - prevZ;
        double best = Double.MAX_VALUE;
        double scale = AIR_FRICTION;
        for (int k = 0; k <= Math.min(attacks, MAX_ATTACK_SLOWDOWNS); k++, scale *= 0.6D) {
            double rx = dx - cutH(px * scale, pz * scale);
            double rz = dz - cutH(pz * scale, px * scale);
            best = Math.min(best, Math.sqrt(rx * rx + rz * rz));
        }
        double miss = best - AIR_ACCEL - unreported - EPSILON;
        double expected = Math.sqrt(px * px + pz * pz) * AIR_FRICTION;
        double kept = Math.sqrt(dx * dx + dz * dz);
        Judgement c = judgement(player, CheckType.VELOCITY_C, miss, acked);
        c.box(box);
        c.d0 = kept;
        c.d1 = expected;
        c.i0 = ticksAfter;
        c.i1 = attacks;
        carriedFrom(c);
        offer(c);
        if (unreported > 0.0D) {
            return;
        }
        offerExact(player, self, acked, attacks, AIR_FRICTION, box, ticksAfter, false);
    }

    /**
     * VelocityJ and VelocityH: an air tick whose previous move started on the ground (the first one after a knockback
     * that found the player standing, or after a jump in the ticks after). That move's motion was multiplied by the
     * floor's friction (0.546 on a plain floor, {@code moveEntityWithHeading} picks it from onGround before the move),
     * not the air's 0.91, so VelocityC leaves the tick out; and every tick after it follows from it, so a cut in exactly
     * this tick (a velocity "delay" of one tick on a ground hit) was seen by no Velocity check before 2026-12-21.
     * Also the vertical move of a tick VelocityC leaves out because the packet claimed the ground after a move up.
     */
    private void followAfterGround(PlayerContext player, SelfState self, long acked, int attacks) {
        double dyPrev = prevY - ppY;
        int ticksAfter = AFTER_TICKS - afterKnockback + 1;
        // A move up that started on the ground is a known motion when it is a launch: the knockback in its own tick or
        // a jump. Anything else up to 0.6 may be a step up onto a slab or stair (Entity.moveEntity then zeroes
        // motionY), and a step up from a walk keeps onGround (it asked for a move down).
        boolean launched = prevExact && ppExact && dyPrev > 0.0D && launched(dyPrev, ticksAfter);
        // Any other rise from the ground is followed only where the blocks prove nothing was there to step onto: the
        // box clear and the floor under it full cubes (a trace without blocks proves nothing).
        boolean stepRise = !launched && !prevOnGround && ppOnGround && dyPrev > 0.0D;
        // onGround needs a move that asked to go down (Entity.moveEntity: isCollidedVertically && y < 0), so after a
        // launch the packet's ground is not the client's.
        boolean prevAir = !prevOnGround || launched;
        if (!prevAir) {
            return;
        }
        double[] box = afterBox(self);
        // The previous move's height is its motion only if nothing stopped or raised it.
        double vMiss = launched || stepRise ? verticalMiss(self, dyPrev) : Double.NaN;
        // The previous move started on the ground only if the move into it did not go up (a spoofed onGround).
        boolean ppGround = ppOnGround && !(ppExact && pppExact && ppY - pppY > 0.0D);
        double px = prevX - ppX;
        double pz = prevZ - ppZ;
        double h = Math.sqrt(px * px + pz * pz);
        if (!ppGround || h * GROUND_FRICTION < MIN_HORIZONTAL || airSneak(self)) {
            if (!Double.isNaN(vMiss)) {
                offerJ(player, acked, Double.NaN, vMiss, box, ticksAfter, attacks, false, Double.NaN, Double.NaN,
                        stepRise);
            }
            return;
        }
        double unreported = (ppExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + 2.0D * (prevExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + prevDrift();
        double dx = self.x() - prevX;
        double dz = self.z() - prevZ;
        double best = Double.MAX_VALUE;
        double scale = GROUND_FRICTION;
        for (int k = 0; k <= Math.min(attacks, MAX_ATTACK_SLOWDOWNS); k++, scale *= 0.6D) {
            double rx = dx - cutH(px * scale, pz * scale);
            double rz = dz - cutH(pz * scale, px * scale);
            best = Math.min(best, Math.sqrt(rx * rx + rz * rz));
        }
        double hMiss = best - AIR_ACCEL - unreported - EPSILON;
        offerJ(player, acked, hMiss, vMiss, box, ticksAfter, attacks, true, Math.sqrt(dx * dx + dz * dz),
                h * GROUND_FRICTION, stepRise);
        if (unreported > 0.0D) {
            return;
        }
        offerExact(player, self, acked, attacks, GROUND_FRICTION, box, ticksAfter, true);
    }

    /**
     * The previous move started on the ground at {@code pp}: the floor there gives the friction (plain), and a sneaking
     * move may have been stopped at an edge with its motion kept ({@code Entity.moveEntity} clamps x/z, not the
     * motion), so then the layer under the feet must be full wherever the box went (no edge).
     */
    private void groundFloor(Judgement j, double[] box) {
        j.floor(ppX, ppY, ppZ, (ppExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + prevDrift());
        j.sneakFloor = prevSneaking;
        if (prevSneaking) {
            j.sneakMinX = box[0];
            j.sneakMinZ = box[2];
            j.sneakMaxX = box[3];
            j.sneakMaxZ = box[5];
        }
    }

    /** The space the player swept in the last two moves, for the ticks after a knockback. */
    private double[] afterBox(SelfState self) {
        double margin = HALF_WIDTH + 0.05D;
        double[] box = afterBox;
        box[0] = Math.min(ppX, Math.min(prevX, self.x())) - margin;
        box[1] = Math.min(ppY, Math.min(prevY, self.y())) + MotionView.INSET;
        box[2] = Math.min(ppZ, Math.min(prevZ, self.z())) - margin;
        box[3] = Math.max(ppX, Math.max(prevX, self.x())) + margin;
        box[4] = Math.max(ppY, Math.max(prevY, self.y())) + PLAYER_HEIGHT + 0.05D;
        box[5] = Math.max(ppZ, Math.max(prevZ, self.z())) + margin;
        self.addWebReach(protocol, box, margin, 0.0D, PLAYER_HEIGHT);
        return box;
    }

    /**
     * VelocityH: the tick with only the air input lengths the keys give, all three positions sent; {@code friction}
     * is the one the previous move used ({@code ground}: a plain floor, checked on the main thread).
     */
    private void offerExact(PlayerContext player, SelfState self, long acked, int attacks, double friction,
                            double[] box, int ticksAfter, boolean ground) {
        double px = prevX - ppX;
        double pz = prevZ - ppZ;
        double dx = self.x() - prevX;
        double dz = self.z() - prevZ;
        magnitudes(false, self.sneaking() || prevSneaking);
        float yawRad = self.yaw() * (float) Math.PI / 180.0F;
        float sin = VanillaMath.sin(yawRad);
        float cos = VanillaMath.cos(yawRad);
        double exact = Double.MAX_VALUE;
        double scale = friction;
        for (int k = 0; k <= Math.min(attacks, MAX_ATTACK_SLOWDOWNS); k++, scale *= 0.6D) {
            exact = Math.min(exact, inputMiss(dx - cutH(px * scale, pz * scale), dz - cutH(pz * scale, px * scale), sin, cos,
                    magnitudes, magnitudeCount));
        }
        Judgement h = judgement(player, CheckType.VELOCITY_H, exact - AFTER_EPSILON, acked);
        h.box(box);
        if (ground) {
            groundFloor(h, box);
        }
        h.knockback = knockbackNo;
        h.d0 = Math.sqrt(dx * dx + dz * dz);
        h.d1 = Math.sqrt(px * px + pz * pz) * friction;
        h.d2 = exact;
        h.i0 = ticksAfter;
        h.i1 = attacks;
        carriedFrom(h);
        offer(h);
    }

    /** 1.15+: the motion this tick carries was slowed by soul sand under the last sent position, if any was there. */
    private void carriedFrom(Judgement j) {
        if (protocol >= Protocols.V1_15) {
            j.carriedX = prevX;
            j.carriedY = prevY;
            j.carriedZ = prevZ;
        }
    }

    /**
     * VelocityJ: {@code dy} is exactly a launch, the motion a move up from the ground asked for: the velocity in its
     * own tick ({@code ticksAfter == 1}) or a jump of a level the client may have.
     */
    private boolean launched(double dy, int ticksAfter) {
        if (ticksAfter == 1) {
            // What VelocityA lets pass in the knockback tick, short of a rise above the velocity (a step up): a move
            // shaved inside its slack must not take the next ticks out of the check.
            return (dy >= launchY - EPSILON && dy <= launchY + VERTICAL_EPSILON)
                    || jumpReplaced(dy, EPSILON, jump.max());
        }
        // Later a jump is the only launch (the knockback's lift ended at the landing).
        return jumpReplaced(dy, VERTICAL_EPSILON, jump.max());
    }

    /** VelocityJ for a tick VelocityC follows: its height alone. */
    private void offerVertical(PlayerContext player, SelfState self, long acked, double dyPrev, double[] box,
                               int ticksAfter) {
        double vMiss = verticalMiss(self, dyPrev);
        if (!Double.isNaN(vMiss)) {
            offerJ(player, acked, Double.NaN, vMiss, box, ticksAfter, 0, false, Double.NaN, Double.NaN, false);
        }
    }

    /**
     * VelocityJ: how far this tick's height is from the client's own gravity after the previous move, which started
     * in the air or went up (NaN with a position left out). In the air the motion is {@code (dy - 0.08) * 0.98},
     * zeroed under 0.005, and moves the player by exactly that while nothing stops it; a floor only stops a move down
     * (landing short of it is fine, below it is not).
     */
    private double verticalMiss(SelfState self, double dyPrev) {
        if (!prevExact || !ppExact || !self.positionExact()) {
            return Double.NaN;
        }
        double dy = self.y() - prevY;
        double expected = cut((dyPrev - GRAVITY) * DRAG);
        // Ticks skipped before the previous packet: its move may be off its motion by the drift (times the drag).
        double miss = heightMiss(dy, expected, self.onGround()) - prevDrift() * DRAG;
        if (sinceReset < UNLOADED_TICKS) {
            miss = Math.min(miss, heightMiss(dy, UNLOADED_MOTION, self.onGround()));
        }
        verticalDy = dy;
        verticalExpected = expected;
        return miss;
    }

    private static double heightMiss(double dy, double expected, boolean landed) {
        return (landed ? expected - dy : Math.abs(dy - expected)) - VERTICAL_EPSILON;
    }

    /**
     * Queues a VelocityJ verdict: {@code hMiss} (the first air tick after a ground start, needing a plain floor where
     * the last move began; {@code kept} of {@code expected}) and {@code vMiss} (the height), NaN when not judged.
     */
    private void offerJ(PlayerContext player, long acked, double hMiss, double vMiss, double[] box, int ticksAfter,
                        int attacks, boolean ground, double kept, double expected, boolean stepRise) {
        Judgement j = judgement(player, CheckType.VELOCITY_J,
                Math.max(Double.isNaN(hMiss) ? -1.0D : hMiss, Double.isNaN(vMiss) ? -1.0D : vMiss), acked);
        j.box(box);
        if (ground) {
            groundFloor(j, box);
        }
        j.knockback = knockbackNo;
        j.hMiss = hMiss;
        j.vMiss = vMiss;
        if (stepRise) {
            j.stepFloor = true;
            j.floorY = ppY;
            j.sneakMinX = box[0];
            j.sneakMinZ = box[2];
            j.sneakMaxX = box[3];
            j.sneakMaxZ = box[5];
        }
        j.d0 = kept;
        j.d1 = expected;
        if (!Double.isNaN(vMiss)) {
            j.d2 = verticalDy;
            j.d3 = verticalExpected;
        }
        j.i0 = ticksAfter;
        j.i1 = attacks;
        carriedFrom(j);
        offer(j);
    }

    /**
     * VelocityH: distance from the residual move {@code rx, rz} (the move minus the motion carried over) to no input or
     * to one key input of a length in {@code mags}, along one of the eight key directions turned by the yaw
     * ({@code Entity.moveFlying}).
     */
    static double inputMiss(double rx, double rz, float sin, float cos, double[][] mags, int[] magCount) {
        // Squared distances, one root at the end.
        double best = rx * rx + rz * rz;
        for (int strafe = -1; strafe <= 1; strafe++) {
            for (int forward = -1; forward <= 1; forward++) {
                if (strafe == 0 && forward == 0) {
                    continue;
                }
                double ux = strafe * cos - forward * sin;
                double uz = forward * cos + strafe * sin;
                double len = Math.sqrt(ux * ux + uz * uz);
                ux /= len;
                uz /= len;
                int cls = (strafe != 0 && forward != 0 ? 1 : 0) | (forward == 1 ? 2 : 0);
                double[] m = mags[cls];
                for (int q = 0; q < magCount[cls]; q++) {
                    double ex = rx - m[q] * ux;
                    double ez = rz - m[q] * uz;
                    best = Math.min(best, ex * ex + ez * ez);
                }
            }
        }
        return Math.sqrt(best);
    }

    /**
     * VelocityE: places each knockback in the tick the client applied it (only when that is one certain tick) and
     * records whether the client jumped in it from the ground, jumped up to {@link #EARLY_TICKS} ticks before it, or
     * neither while on the ground.
     */
    private void jumpResets(PlayerContext player, SelfState self, long acked, boolean usable) {
        tickNo++;
        boolean jumped = false;
        boolean exactJump = false;
        // A tick that leaves the position out after a known height moved less than a jump does.
        boolean known = standing || prevExact && self.positionExact();
        if (usable && prevOnGround) {
            double slack = (prevExact || standing ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                    + (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + EPSILON;
            double dy = self.y() - prevY;
            jumped = jumpReplaced(dy, slack, jump.max());
            exactJump = jumped && known;
        }
        jumpObsBefore = jumpObsNow;
        // Standing: on the ground after the last two moves. A held jump key leaves the ground the tick after landing,
        // so bunny hops never count and cannot raise the share before the knockback tick.
        jumpObsNow = usable && prevUsable && ppOnGround && prevOnGround && known
                ? (byte) (exactJump ? 1 : 0) : (byte) -1;
        for (int i = 0; i < resetPending; ) {
            if (!usable) {
                resetUnclear[i] = true;
            }
            if (resetTick[i] < 0 && acked >= resetSeq[i]) {
                // The first tick that may hold the knockback.
                resetTick[i] = tickNo;
                boolean early = tickNo - lastJumpTick <= EARLY_TICKS;
                resetOutcome[i] = prevOnGround && exactJump ? OUTCOME_RESET
                        : early ? OUTCOME_EARLY : prevOnGround && !jumped ? OUTCOME_NONE : -1;
            }
            if (resetTick[i] >= 0 && acked > resetSeq[i]) {
                // Certainly applied by now: only a knockback that may have come in this tick alone is placed.
                if (resetTick[i] == tickNo && !resetUnclear[i]) {
                    if (resetOutcome[i] >= 0) {
                        settleReset(player, resetOutcome[i], acked);
                    }
                    jumpTiming(player, acked);
                }
                removeReset(i);
                continue;
            }
            i++;
        }
        if (jumped) {
            lastJumpTick = tickNo;
        }
    }

    private void settleReset(PlayerContext player, byte outcome, long acked) {
        if (outcomeCount == RESET_HISTORY) {
            // Full: the oldest outcome (at outcomeNext) leaves the window.
            countOutcome(outcomes[outcomeNext], -1);
            outcomeCount--;
        }
        outcomes[outcomeNext] = outcome;
        outcomeNext = (outcomeNext + 1) % RESET_HISTORY;
        outcomeCount++;
        countOutcome(outcome, 1);
        if (outcome == OUTCOME_RESET) {
            jumpResets++;
        } else if (outcome == OUTCOME_EARLY) {
            earlyJumps++;
        }
        int resets = windowResets;
        int early = windowEarly;
        double allowed = config.get().get(CheckType.VELOCITY_E).margin * resets;
        boolean significant = resets >= MIN_RESETS && early <= allowed;
        if (significant && outcome != OUTCOME_RESET) {
            // No pass while the window fails: a module that resets a share of the knockbacks only cannot pay its
            // failures back with the others.
            return;
        }
        // Weight 1 (magnitude 0): each failure is one more reset in a window that is already significant, and the
        // detail carries the counts. The tick's acked sequence goes with it like every other verdict's.
        Judgement j = judgement(player, CheckType.VELOCITY_E, 0.0D, acked);
        j.passed = !significant;
        j.i0 = resets;
        j.i1 = outcomeCount;
        j.i2 = early;
        offer(j);
    }

    private void countOutcome(byte outcome, int delta) {
        if (outcome == OUTCOME_RESET) {
            windowResets += delta;
        } else if (outcome == OUTCOME_EARLY) {
            windowEarly += delta;
        }
    }

    /**
     * VelocityI: records the knockback tick and the tick before it (whether the client jumped from the ground in them)
     * and judges a jump in the knockback tick against the rate in the tick before.
     */
    private void jumpTiming(PlayerContext player, long acked) {
        byte now = jumpObsNow;
        byte before = jumpObsBefore;
        if (now < 0 && before < 0) {
            return;
        }
        if (iCount == I_WINDOW) {
            forget(iBefore[iNext], iTick[iNext]);
        } else {
            iCount++;
        }
        iBefore[iNext] = before;
        iTick[iNext] = now;
        iNext = (iNext + 1) % I_WINDOW;
        if (now >= 0) {
            iTicks++;
            iTickJumps += now;
        }
        if (before >= 0) {
            iBefores++;
            iBeforeJumps += before;
        }
        if (now < 0 || iTicks < I_MIN_TICKS || iBefores < I_MIN_BEFORE) {
            return;
        }
        double log = VelocityHitChecks.log10Tail(iTicks, iTickJumps, jumpAllowance(iBeforeJumps, iBefores));
        iLowestLog = Math.min(iLowestLog, log);
        boolean significant = log < -config.get().get(CheckType.VELOCITY_I).margin;
        boolean failed = now == 1 && significant;
        if (now == 1 ? !failed : significant) {
            // A jump explained by the tick before: neither pass nor fail. A knockback without a jump while the
            // window is still significant: no pass either, so a module that resets a share of the knockbacks only
            // cannot pay its failures back with the others.
            return;
        }
        // Weight 1 (magnitude 0), as VelocityE: the tail is in the detail (d1).
        Judgement j = judgement(player, CheckType.VELOCITY_I, 0.0D, acked);
        j.passed = !failed;
        j.i0 = iTickJumps;
        j.i1 = iTicks;
        j.i2 = iBeforeJumps;
        j.d0 = iBefores;
        j.d1 = -log;
        offer(j);
    }

    private void forget(byte before, byte now) {
        if (now >= 0) {
            iTicks--;
            iTickJumps -= now;
        }
        if (before >= 0) {
            iBefores--;
            iBeforeJumps -= before;
        }
    }

    /**
     * VelocityI: the highest jump rate a human's anticipation allows in the knockback tick: the rate in the tick before
     * (with one jump and one miss added, so that a short count of either is not certainty), raised by two standard
     * errors, times {@link #I_PEAK}.
     */
    static double jumpAllowance(int jumpsBefore, int ticksBefore) {
        double p = (jumpsBefore + 1.0D) / (ticksBefore + 2.0D);
        return Math.min(1.0D, I_PEAK * (p + 2.0D * Math.sqrt(p * (1.0D - p) / (ticksBefore + 2.0D))));
    }

    private void removeReset(int i) {
        resetPending--;
        for (int k = i; k < resetPending; k++) {
            resetSeq[k] = resetSeq[k + 1];
            resetTick[k] = resetTick[k + 1];
            resetUnclear[k] = resetUnclear[k + 1];
            resetOutcome[k] = resetOutcome[k + 1];
        }
    }

    private void judge(PlayerContext player, SelfState self, long acked, int attacks) {
        // Displacement of this tick, with the 0.03 the client may have left unreported at either end (M2).
        // A client that skips idle ticks may have drifted up to the move threshold from the previous packet in ticks it
        // did not send, unless the fall proves this packet came in the next tick.
        boolean gap = skips && !gaps.adjacent();
        double slack = (prevExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + EPSILON
                + (gap ? threshold : 0.0D);
        // How far the tick's start may be from the last sent position (the start's part of the slack).
        double startUnreported = (prevExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + (gap ? threshold : 0.0D);
        double dx = self.x() - prevX;
        double dy = self.y() - prevY;
        double dz = self.z() - prevZ;
        boolean jumped = prevOnGround && dy >= JUMP_MOTION - slack;
        // Beside the edge of a ceiling (or of a low block) the step gets farther than the jump, and the client ends at the
        // step's height: the floor's before 1.14, under the ceiling before 1.21, the lowest that gets it farther from
        // then. Off the ground all the same, with the sprint jump's push.
        boolean lostJump = !jumped && prevOnGround && !self.onGround() && dy >= -slack;
        boolean jumpExact = prevOnGround && jumpReplaced(dy, slack, jump.max());
        double accel = prevOnGround ? GROUND_ACCEL * ((double) clientSpeed.maxSprint() / SPRINT_ATTRIBUTE) : AIR_ACCEL;
        double jumpTop = JUMP_MOTION + 0.1D * jump.max();
        boolean jumpTooHigh = dy > jumpTop + slack;
        // 1.21.2+ LivingEntity.jumpFromGround: the higher of the jump motion and the motion it has, so a jump may hide
        // under a higher knockback; a sprint jump's push along the yaw comes all the same.
        boolean jumpKeepsHigher = jumped && protocol >= Protocols.V1_21_2;
        float yawRad = self.yaw() * (float) Math.PI / 180.0F;
        float sin = VanillaMath.sin(yawRad);
        float cos = VanillaMath.cos(yawRad);
        directions(sin, cos);
        // Sneaking on the ground stops at edges (Entity.moveEntity): judged only where the floor proves there is none.
        // 1.16.2+ also in the air near the ground, where no floor under the feet proves anything.
        boolean edgeSneak = (prevOnGround || sneakInAir) && (prevSneaking || self.sneaking());
        // ... and only between two sent positions: a left-out one may hide where the edge stopped it.
        boolean sneakJudgeable = edgeSneak && prevOnGround && prevExact && self.positionExact();
        boolean exactInput = magnitudes(prevOnGround, self.sneaking() || prevSneaking);

        Pending last = null;
        for (int n = 0; n < pendingSize; n++) {
            Pending p = pending[(pendingHead + n) % MAX_PENDING];
            if (p.seq > acked) {
                break;
            }
            last = p;
            // Each tick in the window may be the first one with this velocity; keep the closest.
            if (p.vertical()) {
                // Up: a move short of the velocity (a jump or a step may add to it). Down: any move off it, since
                // in open air nothing adds to a fall in the first tick (gravity comes after the move). A fall from
                // the ground or onto it was stopped by what the player stands on, and that tick may be the one that
                // applied it: then no tick of the window tells. In the air a floor (or a boat) the fall reached is in
                // the column below (see column).
                if (p.vy < 0.0D && (prevOnGround || self.onGround())) {
                    p.verticalUnknown = true;
                }
                double miss = p.vy > 0.0D ? p.vy - slack - dy : Math.abs(dy - p.vy) - slack;
                if (Math.abs(dy - p.vy) <= slack) {
                    p.verticalExact = true;
                }
                if (prevOnGround && jumpReplaced(dy, slack, jump.max())) {
                    // EntityLivingBase.jump sets motionY, so a jump in this tick replaces any knockback.
                    p.verticalExact = true;
                    miss = Math.min(miss, -slack);
                }
                boolean first = p.verticalMiss == Double.MAX_VALUE;
                boolean closest = miss < p.verticalMiss;
                if (closest) {
                    p.verticalMiss = miss;
                    p.verticalDy = dy;
                }
                // The tick that applied it need not be the closest one: a ceiling may have stopped it there, so the
                // space of every tick that may be it has to be clear (a ceiling never makes a move up go down).
                if (closest || p.vy < 0.0D || dy >= -slack) {
                    double[] box = first ? p.verticalBox : columnBox;
                    column(p, jumpTop, prevOnGround ? accel + SPRINT_JUMP_BOOST + 0.05D : -1.0D, slack,
                            startUnreported, box);
                    if (!first) {
                        union(p.verticalBox, box);
                    }
                }
            }
            if (p.horizontal()) {
                // With both axes clear nothing stepped up, so the height is the plain move: a jump only when it is
                // the jump motion (or under it: a ceiling), never the knockback's own height above it (a sprint hit
                // or a custom knockback sends 0.43-0.5 up) before 1.21.2 (jumpKeepsHigher).
                // One axis alone may have stepped and hide the jump.
                boolean jumpBoth = jumpExact || (jumped && !jumpTooHigh && Math.abs(dy - p.vy) > slack)
                        || (jumpKeepsHigher && Math.abs(dy - p.vy) <= slack);
                // At the knockback's own height there was no jump to lose.
                boolean jumpPush = jumped || lostJump && Math.abs(dy - p.vy) > slack;
                double[] bound = boundMisses;
                horizontalMisses(p, dx, dz, slack, jumpBoth, jumpPush, accel, sin, cos, attacks, null, null, bound);
                double miss = bound[0];
                double missX = bound[1];
                double missZ = bound[2];
                // VelocityF: the same with only the input lengths the keys, sneak, item and sprint allow (NaN
                // when the attribute is not known).
                double exact = Double.NaN;
                double exactX = Double.NaN;
                double exactZ = Double.NaN;
                if (exactInput) {
                    double[] keys = exactMisses;
                    horizontalMisses(p, dx, dz, slack, jumpBoth, jumpPush, accel, sin, cos, attacks, magnitudes,
                            magnitudeCount, keys);
                    exact = keys[0];
                    exactX = keys[1];
                    exactZ = keys[2];
                }
                // Every tick in the window is kept: in the tick the client applied it a wall may have blocked one
                // axis, so the closest tick on both axes need not be the one to judge.
                double h = Math.sqrt(p.vx * p.vx + p.vz * p.vz);
                double taken = (dx * p.vx + dz * p.vz) / h;
                // On the ground a height that is neither the jump nor the knockback's own was cut by a ceiling, which a
                // sprint jump may only have reached with its boost (the step then ducks under it).
                boolean cutJump = prevOnGround && !jumped && dy >= -slack
                        && Math.abs(dy - Math.max(0.0D, p.vy)) > slack;
                double r = accel + (jumpPush || cutJump ? SPRINT_JUMP_BOOST : 0.0D) + slack;
                // The y and x moves already happened: their observed size, plus what may be unreported.
                double unreported = slack - EPSILON;
                double y0 = prevY + Math.min(0.0D, dy) + MotionView.INSET;
                // On the ground a blocked axis may step up and redo the move half a block higher.
                double y1 = prevY + PLAYER_HEIGHT + Math.max(0.0D, dy) + unreported
                        + (prevOnGround ? STEP_HEIGHT : 0.0D);
                double[] boxX = sweepBoxX;
                boxX[0] = prevX - HALF_WIDTH + Math.min(0.0D, sweepLow(p.vx, attacks) - r) + MotionView.INSET;
                boxX[1] = y0;
                // 1.14+ moves the larger of x and z first: x may then sweep over the z already moved. Before, x sweeps
                // at the start's z, which may be off the last sent one by what the client left unreported there (a
                // block beside the sent box stopped x while the x axis counted as clear, packet fuzzer, #252).
                boxX[2] = prevZ - HALF_WIDTH + (axesByMagnitude ? Math.min(0.0D, dz) - unreported : -startUnreported)
                        + MotionView.INSET;
                boxX[3] = prevX + HALF_WIDTH + Math.max(0.0D, sweepHigh(p.vx, attacks) + r) - MotionView.INSET;
                boxX[4] = y1;
                boxX[5] = prevZ + HALF_WIDTH + (axesByMagnitude ? Math.max(0.0D, dz) + unreported : startUnreported)
                        - MotionView.INSET;
                double[] boxZ = sweepBoxZ;
                boxZ[0] = prevX - HALF_WIDTH + Math.min(0.0D, dx) - unreported + MotionView.INSET;
                boxZ[1] = y0;
                boxZ[2] = prevZ - HALF_WIDTH + Math.min(0.0D, sweepLow(p.vz, attacks) - r) + MotionView.INSET;
                boxZ[3] = prevX + HALF_WIDTH + Math.max(0.0D, dx) + unreported - MotionView.INSET;
                boxZ[4] = y1;
                boxZ[5] = prevZ + HALF_WIDTH + Math.max(0.0D, sweepHigh(p.vz, attacks) + r) - MotionView.INSET;
                if (miss < p.horizontalMiss) {
                    p.horizontalMiss = miss;
                    p.taken = taken / h;
                    p.horizontalTaken = taken;
                    p.horizontalH = h;
                    p.horizontalAttacks = attacks;
                }
                // A client that skips idle ticks may have applied it in a tick it did not send: an axis tells only if,
                // clear, it must have moved the client past the threshold whatever the input, jump and attacks did.
                boolean idleX = false;
                boolean idleZ = false;
                if (gap) {
                    double off = accel + (prevOnGround ? SPRINT_JUMP_BOOST : 0.0D);
                    double needed = 2.0D * threshold + EPSILON;
                    idleX = Math.abs(p.vx) * slowest(attacks) - off <= needed;
                    idleZ = Math.abs(p.vz) * slowest(attacks) - off <= needed;
                }
                p.candidate(miss, missX, missZ, exact, exactX, exactZ, boxX, boxZ, prevOnGround, prevX,
                        prevY, prevZ, edgeSneak, sneakJudgeable, idleX, idleZ);
            }
        }
        if (last == null) {
            return;
        }
        launchY = last.vy;
        // Velocities the client has certainly applied by now are settled: passed, replaced or failed.
        while (pendingSize > 0 && pending[pendingHead].seq < acked) {
            Pending p = pollPending();
            // Proof that this velocity moved the client: every judged axis matched (one axis alone may be the next
            // velocity's, and a higher climb may be the next one's too).
            boolean matched = (p.vy < MIN_VERTICAL || p.verticalExact)
                    && (!p.horizontal() || p.horizontalMiss <= 0.0D);
            if (p != last && !matched) {
                // A later velocity may have replaced this one before any tick ran.
                freePending.addLast(p);
                continue;
            }
            // A velocity down is judged against the ticks it may have been the first of only when no later one may
            // have replaced it: a later one up would look like a fall cut short. The proof above is the one from before
            // 2026-12-21 (a velocity up or none, a horizontal match), so VelocityB judges as it did.
            if (p.vertical() && !(p.vy < 0.0D && p.verticalUnknown) && (p == last || p.vy > 0.0D || p.verticalExact)) {
                Judgement a = judgement(player, CheckType.VELOCITY_A, p.verticalMiss, acked);
                a.box(p.verticalBox);
                a.d0 = p.verticalDy;
                a.d1 = p.vy;
                offer(a);
            }
            if (p.horizontal()) {
                if (!Double.isNaN(p.taken) && !p.anySneak) {
                    knockbacks++;
                    knockbackTaken += Math.max(0.0D, Math.min(MAX_TAKEN, p.taken));
                }
                Judgement b = judgement(player, CheckType.VELOCITY_B, p.horizontalMiss, acked);
                b.d0 = p.horizontalTaken;
                b.d1 = p.horizontalH;
                b.i0 = p.horizontalAttacks;
                // The velocity goes with it (its candidates and sweeps) and comes back with it.
                b.axes = p;
                offer(b);
            } else {
                freePending.addLast(p);
            }
        }
    }


    /** The eight key directions of this tick's yaw ({@code Entity.moveFlying}), unit length, and their key class. */
    private void directions(float sin, float cos) {
        int d = 0;
        for (int strafe = -1; strafe <= 1; strafe++) {
            for (int forward = -1; forward <= 1; forward++) {
                if (strafe == 0 && forward == 0) {
                    continue;
                }
                // Entity.moveFlying: the direction of (strafe, forward) turned by the yaw.
                double ux = strafe * cos - forward * sin;
                double uz = forward * cos + strafe * sin;
                double len = Math.sqrt(ux * ux + uz * uz);
                dirX[d] = ux / len;
                dirZ[d] = uz / len;
                dirClass[d] = (strafe != 0 && forward != 0 ? 1 : 0) | (forward == 1 ? 2 : 0);
                d++;
            }
        }
    }

    /**
     * Distance from the displacement to the nearest one a vanilla client could have made with this velocity, minus
     * the slack, on both axes ({@code out[0]}) and on x or z alone ({@code out[1]}, {@code out[2]}: the other axis may
     * have hit a block): positive means no input explains it. A sprint jump counts on both axes only with
     * {@code jumpBoth} and on one axis with {@code jumpAxis}. {@code mags}: only these input lengths (VelocityF),
     * otherwise any up to {@code accel}. Uses this tick's {@link #directions}; squared distances, one root per result.
     */
    private void horizontalMisses(Pending p, double dx, double dz, double slack, boolean jumpBoth, boolean jumpAxis,
                                  double accel, float sin, float cos, int attacks, double[][] mags, int[] magCount,
                                  double[] out) {
        double both = Double.MAX_VALUE;
        double onX = Double.MAX_VALUE;
        double onZ = Double.MAX_VALUE;
        double scale = 1.0D;
        int slowdowns = Math.min(attacks, MAX_ATTACK_SLOWDOWNS);
        for (int k = 0; k <= slowdowns; k++, scale *= 0.6D) {
            // Attacks slow x/z before onLivingUpdate zeroes small components (V3, V5).
            double kx = dx - cutH(p.vx * scale, p.vz * scale);
            double kz = dz - cutH(p.vz * scale, p.vx * scale);
            for (int j = 0; j < (jumpAxis ? 2 : 1); j++) {
                boolean onBoth = j == 0 || jumpBoth;
                // EntityLivingBase.jump while sprinting: motionX -= sin * 0.2, motionZ += cos * 0.2.
                double rx = kx + (j == 1 ? sin * SPRINT_JUMP_BOOST : 0.0D);
                double rz = kz - (j == 1 ? cos * SPRINT_JUMP_BOOST : 0.0D);
                double rxx = rx * rx;
                double rzz = rz * rz;
                if (onBoth) {
                    both = Math.min(both, rxx + rzz);
                }
                onX = Math.min(onX, rxx);
                onZ = Math.min(onZ, rzz);
                for (int d = 0; d < 8; d++) {
                    double ux = dirX[d];
                    double uz = dirZ[d];
                    double nx = ux * ux;
                    double nz = uz * uz;
                    boolean alongX = nx >= 1.0e-9D;
                    boolean alongZ = nz >= 1.0e-9D;
                    if (mags != null) {
                        int cls = dirClass[d];
                        double[] m = mags[cls];
                        for (int q = 0; q < magCount[cls]; q++) {
                            double ex = rx - m[q] * ux;
                            double ez = rz - m[q] * uz;
                            double exx = ex * ex;
                            double ezz = ez * ez;
                            if (onBoth) {
                                both = Math.min(both, exx + ezz);
                            }
                            if (alongX) {
                                onX = Math.min(onX, exx);
                            }
                            if (alongZ) {
                                onZ = Math.min(onZ, ezz);
                            }
                        }
                        continue;
                    }
                    // The input length that best explains the judged axes (both: the projection).
                    if (onBoth) {
                        double t = Math.max(0.0D, Math.min(accel, (rx * ux + rz * uz) / (nx + nz)));
                        double ex = rx - t * ux;
                        double ez = rz - t * uz;
                        both = Math.min(both, ex * ex + ez * ez);
                    }
                    if (alongX) {
                        double ex = rx - Math.max(0.0D, Math.min(accel, rx * ux / nx)) * ux;
                        onX = Math.min(onX, ex * ex);
                    }
                    if (alongZ) {
                        double ez = rz - Math.max(0.0D, Math.min(accel, rz * uz / nz)) * uz;
                        onZ = Math.min(onZ, ez * ez);
                    }
                }
            }
        }
        out[0] = Math.sqrt(both) - slack;
        out[1] = Math.sqrt(onX) - slack;
        out[2] = Math.sqrt(onZ) - slack;
    }

    /**
     * The input lengths {@code Entity.moveFlying} can add in this tick, per key class (bit 0: diagonal, bit 1: forward
     * held), computed in the client's float arithmetic: keys x0.3 sneaking ({@code MovementInputFromOptions}), x0.2
     * with an item in use ({@code EntityPlayerSP}), x0.98 ({@code EntityLivingBase.onLivingUpdate}), normalised to at
     * least 1 and scaled by the friction: on the ground the movement speed attribute x {@link #PLAIN_FLOOR_FACTOR}
     * (only the attributes the client may hold; the sprint modifier only with forward held, since sprinting stops
     * without it, unless the server's modifier is still on; 1.14+ also with sneak or an item), in the air {@link #AIR_FACTOR} or
     * {@link #AIR_FACTOR_SPRINT}. False when the attribute is not known (a speed snapshot that may or may not have
     * been processed): then only the bound is used.
     */
    private boolean magnitudes(boolean ground, boolean sneak) {
        if (ground && clientSpeed.unsure()) {
            return false;
        }
        for (int c = 0; c < 4; c++) {
            magnitudeCount[c] = 0;
        }
        float sneakKey = (float) (1.0F * 0.3D);
        boolean serverSprint = clientSpeed.sprintEither(false);
        for (int mi = 0; mi < 4; mi++) {
            boolean sneaking = (mi & 1) != 0;
            boolean item = (mi & 2) != 0;
            if ((sneaking && !sneak) || (item && !itemThisTick)) {
                continue;
            }
            float key = sneaking ? sneakKey : 1.0F;
            if (item) {
                key *= 0.2F;
            }
            for (int c = 0; c < 4; c++) {
                boolean diagonal = (c & 1) != 0;
                boolean forward = (c & 2) != 0;
                if (ground) {
                    // Sprinting needs forward held, up to 1.13.2 without sneak or item (EntityPlayerSP.onLivingUpdate).
                    boolean sprint = forward && !(sneaking && Protocols.sneakStopsSprint(protocol))
                            && !(item && Protocols.itemUseStopsSprint(protocol)) || serverSprint;
                    addMagnitude(c, clientSpeed.walk() * PLAIN_FLOOR_FACTOR, key, diagonal);
                    addMagnitude(c, clientSpeed.maxWalk() * PLAIN_FLOOR_FACTOR, key, diagonal);
                    if (sprint) {
                        addMagnitude(c, clientSpeed.sprint() * PLAIN_FLOOR_FACTOR, key, diagonal);
                        addMagnitude(c, clientSpeed.maxSprint() * PLAIN_FLOOR_FACTOR, key, diagonal);
                    }
                } else {
                    addMagnitude(c, AIR_FACTOR, key, diagonal);
                    addMagnitude(c, AIR_FACTOR_SPRINT, key, diagonal);
                }
            }
        }
        return true;
    }

    private void addMagnitude(int c, float friction, float key, boolean diagonal) {
        double m = inputLength(friction, key, diagonal);
        double[] list = magnitudes[c];
        int n = magnitudeCount[c];
        for (int i = 0; i < n; i++) {
            if (Math.abs(list[i] - m) < 1.0e-9D) {
                return;
            }
        }
        if (n < MAX_MAGNITUDES) {
            list[n] = m;
            magnitudeCount[c] = n + 1;
        }
    }

    /** {@code Entity.moveFlying}: the length of the input one key class adds, in float arithmetic. */
    static double inputLength(float friction, float key, boolean diagonal) {
        float s = key * 0.98F;
        float f = diagonal ? s * s + s * s : s * s;
        f = (float) Math.sqrt(f);
        if (f < 1.0F) {
            f = 1.0F;
        }
        f = friction / f;
        float c = s * f;
        return diagonal ? Math.sqrt(2.0D * (double) c * (double) c) : (double) c;
    }

    /** Grows {@code box} to hold {@code add} as well. */
    private static void union(double[] box, double[] add) {
        for (int i = 0; i < 3; i++) {
            box[i] = Math.min(box[i], add[i]);
            box[i + 3] = Math.max(box[i + 3], add[i + 3]);
        }
    }

    /**
     * The space the y move may have swept: in the air the column above the player (y moves before x and z), on the
     * ground also every horizontal sweep, since stepping up a block there changes y ({@code reach} &lt; 0: in the air).
     * A velocity down adds the column below, as deep as the fall plus the slack: a floor there may have stopped it
     * (a client that says it was or landed on the ground is not judged at all, see judge). {@code start}: how far the
     * tick's start may be from the last sent position (#252).
     */
    private void column(Pending p, double jumpTop, double reach, double slack, double start, double[] out) {
        double up = Math.max(Math.max(p.vy, 0.0D), jumpTop) + 0.05D;
        // Down: the space the fall goes through, so a floor (or the block stood on) that stopped it is in the box.
        double bottom = prevY + (p.vy < 0.0D ? p.vy - slack : MotionView.INSET);
        if (reach < 0.0D) {
            out[0] = prevX - HALF_WIDTH - start + MotionView.INSET;
            out[1] = bottom;
            out[2] = prevZ - HALF_WIDTH - start + MotionView.INSET;
            out[3] = prevX + HALF_WIDTH + start - MotionView.INSET;
            out[4] = prevY + PLAYER_HEIGHT + up;
            out[5] = prevZ + HALF_WIDTH + start - MotionView.INSET;
            return;
        }
        out[0] = prevX - HALF_WIDTH + Math.min(0.0D, p.vx) - reach - start;
        out[1] = bottom;
        out[2] = prevZ - HALF_WIDTH + Math.min(0.0D, p.vz) - reach - start;
        out[3] = prevX + HALF_WIDTH + Math.max(0.0D, p.vx) + reach + start;
        out[4] = prevY + PLAYER_HEIGHT + up;
        out[5] = prevZ + HALF_WIDTH + Math.max(0.0D, p.vz) + reach + start;
    }

    /**
     * Lowest motion on one axis after 0 to {@code attacks} attack slowdowns (before input). From 1.21.5 a small
     * component is kept or zeroed with the other axis, so both are taken.
     */
    double sweepLow(double v, int attacks) {
        double lo = cut(v);
        double scale = 1.0D;
        for (int k = 1; k <= Math.min(attacks, MAX_ATTACK_SLOWDOWNS); k++) {
            scale *= 0.6D;
            lo = Math.min(lo, cut(v * scale));
            if (cutByLength) {
                lo = Math.min(lo, v * scale);
            }
        }
        return cutByLength ? Math.min(lo, v) : lo;
    }

    /** Highest motion on one axis after 0 to {@code attacks} attack slowdowns (before input). */
    double sweepHigh(double v, int attacks) {
        double hi = cut(v);
        double scale = 1.0D;
        for (int k = 1; k <= Math.min(attacks, MAX_ATTACK_SLOWDOWNS); k++) {
            scale *= 0.6D;
            hi = Math.max(hi, cut(v * scale));
            if (cutByLength) {
                hi = Math.max(hi, v * scale);
            }
        }
        return cutByLength ? Math.max(hi, v) : hi;
    }

    /** The smallest share of the motion {@code attacks} attack slowdowns can leave (0.6 each). */
    private static double slowest(int attacks) {
        double scale = 1.0D;
        for (int k = 1; k <= Math.min(attacks, MAX_ATTACK_SLOWDOWNS); k++) {
            scale *= 0.6D;
        }
        return scale;
    }

    /** A jump of any level the client may have sets motionY to exactly this. */
    private static boolean jumpReplaced(double dy, double slack, int maxBoost) {
        for (int level = 0; level <= maxBoost; level++) {
            if (Math.abs(dy - (JUMP_MOTION + 0.1D * level)) <= slack) {
                return true;
            }
        }
        return false;
    }

    /** A verdict to fill and {@link #offer}: a recycled one when there is one. Network thread. */
    private Judgement judgement(PlayerContext player, CheckType type, double miss, long acked) {
        reclaim();
        Judgement j = freeJudgements.pollFirst();
        if (j == null) {
            j = new Judgement();
        }
        j.type = type;
        j.passed = miss <= 0.0D;
        j.magnitude = Math.max(0.0D, miss);
        j.acked = acked;
        j.protocol = protocol;
        j.player = player.uuid();
        j.name = player.name();
        j.pingNanos = player.latency().medianRttNanos();
        j.knockback = -1L;
        j.d0 = Double.NaN;
        j.d1 = Double.NaN;
        j.d2 = Double.NaN;
        j.i0 = 0;
        j.i1 = 0;
        j.i2 = 0;
        j.d3 = Double.NaN;
        j.hMiss = Double.NaN;
        j.vMiss = Double.NaN;
        j.floorX = Double.NaN;
        j.carriedX = Double.NaN;
        j.sneakFloor = false;
        j.stepFloor = false;
        return j;
    }

    /** Queues a verdict for the main thread; a full queue (no drain for a long time) drops it. Network thread. */
    private void offer(Judgement j) {
        if (!queue.offer(j)) {
            release(j);
        }
    }

    /** A velocity to fill: a recycled one when there is one. Network thread. */
    private Pending obtainPending() {
        reclaim();
        Pending p = freePending.pollFirst();
        return p != null ? p : new Pending();
    }

    /** Takes back what the main thread judged. Network thread. */
    private void reclaim() {
        Judgement j;
        while ((j = returned.poll()) != null) {
            release(j);
        }
    }

    private void release(Judgement j) {
        if (j.axes != null) {
            freePending.addLast(j.axes);
            j.axes = null;
        }
        freeJudgements.addLast(j);
    }

    private Pending pollPending() {
        Pending p = pending[pendingHead];
        pending[pendingHead] = null;
        pendingHead = (pendingHead + 1) % MAX_PENDING;
        pendingSize--;
        return p;
    }

    /**
     * {@code EntityLivingBase.onLivingUpdate} zeroes a motion component under the release's cutoff before the move:
     * 0.005 up to 1.8, 0.003 from 1.9 ({@link Protocols#motionCutoff}). Used for y, and for x/z up to 1.21.4.
     */
    private double cut(double v) {
        return Math.abs(v) < cutoff ? 0.0D : v;
    }

    /** {@link #cut} for a horizontal component {@code v} whose other component is {@code other}: 1.21.5+ by length. */
    private double cutH(double v, double other) {
        if (cutByLength) {
            return v * v + other * other < cutoff * cutoff ? 0.0D : v;
        }
        return Math.abs(v) < cutoff ? 0.0D : v;
    }

    // ---- main thread -------------------------------------------------------------------------------------------

    /** Judges the queued velocities against the blocks around the player. Main thread (or the replay thread). */
    public void drain(MotionView view) {
        CheckConfig cfg = config.get();
        clearCached = false;
        Judgement j;
        while ((j = queue.poll()) != null) {
            judgeQueued(view, cfg, j);
            // Back to the network thread for reuse (with its velocity). Never refused: the network thread empties
            // this ring before every verdict it makes, so it holds at most the queue's capacity (half its own); a
            // refused one would only be left to the garbage collector, never reused while queued.
            returned.offer(j);
        }
    }

    private void judgeQueued(MotionView view, CheckConfig cfg, Judgement j) {
        CheckSettings s = cfg.get(j.type);
        Buffer b = buffers[index(j.type)];
        if (j.axes != null) {
            // VelocityF first: a cut VelocityB's bound lets pass is what it looks for.
            cuts(view, j, cfg);
            if (j.axes.sneakUnknown) {
                // An edge may have stopped a sneaking tick: no pass either, so it cannot wear a buffer down.
                return;
            }
        }
        if (!s.enabled) {
            return;
        }
        judged++;
        if (j.type == CheckType.VELOCITY_H) {
            afterCut(view, j, s);
            return;
        }
        if (j.type == CheckType.VELOCITY_J) {
            afterJ(view, j, s, b);
            return;
        }
        if (j.type == CheckType.VELOCITY_E || j.type == CheckType.VELOCITY_I) {
            // Decided on the network thread; needs no blocks. Weight 1 per failure (settleReset, jumpTiming).
            if (j.passed) {
                b.pass(s);
            } else {
                b.fail(j, 0.0D, s, sink);
            }
            return;
        }
        if (j.passed || j.magnitude <= s.margin) {
            if (j.axes == null || !j.axes.anySneak) {
                b.pass(s);
            }
            return;
        }
        double miss = j.magnitude;
        if (j.axes != null) {
            // VelocityB: each tick the velocity may have arrived in, judged on the axes whose sweep was clear
            // (a blocked axis may have been stopped by the block); the closest tick counts, and a tick with
            // both axes blocked explains anything.
            Pending p = j.axes;
            double m = Double.MAX_VALUE;
            boolean unknown = false;
            for (int i = 0; i < p.candidates && !unknown; i++) {
                boolean x = p.clearX[i];
                boolean z = p.clearZ[i];
                if (!x && !z) {
                    unknown = true;
                } else {
                    m = Math.min(m, Math.max(0.0D, p.candMiss[i * CAND_VALUES + (x && z ? 0 : x ? 1 : 2)]));
                }
            }
            if (unknown || p.candidates == 0) {
                return;
            }
            if (m > s.margin && droppedMayExplain(view, j, p.droppedMiss, s.margin)) {
                return;
            }
            miss = m;
        } else if (!clearBox(view, j) || j.slowed(view) || j.type == CheckType.VELOCITY_A && j.d1 < 0.0D
                && !view.alone(j.box[0], j.box[1], j.box[2], j.box[3], j.box[4], j.box[5])) {
            // A block may explain it, or a boat or minecart under a fall: neither pass nor fail.
            return;
        }
        if (miss > s.margin) {
            b.fail(j, miss, s, sink);
        } else if (j.axes == null || !j.axes.anySneak) {
            // A sneaking knockback is judged only to fail: before 2026-12-20 it was not judged, and a pass would now
            // wear down what the others build up.
            b.pass(s);
        }
    }

    /**
     * VelocityF: the knockback's closest tick judged with only the input lengths the keys allow ({@link #magnitudes}),
     * on the axes whose sweep was clear, where every tick it may have arrived in started in the air or on a plain
     * floor. Records whether that left a cut; fails when {@link #MIN_CUTS} of the last {@link #CUT_WINDOW} judged
     * knockbacks were cut. Also settles the sweeps VelocityB then reads.
     */
    private void cuts(MotionView view, Judgement j, CheckConfig cfg) {
        Pending p = j.axes;
        boolean known = p.candidates > 0;
        double e = Double.MAX_VALUE;
        p.sneakUnknown = false;
        for (int i = 0; i < p.candidates; i++) {
            boolean x = clear(view, p.candBoxes, i * 12, j);
            boolean z = clear(view, p.candBoxes, i * 12 + 6, j);
            if (p.candSneak[i] && (!p.candSneakJudgeable[i] || !sneakFloor(view, p, i, j.acked))) {
                // Sneaking where an edge may have stopped it: neither axis tells.
                x = false;
                z = false;
                p.sneakUnknown = true;
            }
            if (!(x && !p.candIdleX[i]) && !(z && !p.candIdleZ[i])) {
                // A skipped tick may hold the velocity (no clear axis proves the client moved past the threshold):
                // this packet need not be the tick it was applied in.
                if (p.candIdleX[i] || p.candIdleZ[i]) {
                    x = false;
                    z = false;
                }
            }
            p.clearX[i] = x;
            p.clearZ[i] = z;
            if (!known) {
                continue;
            }
            if (!x && !z) {
                known = false;
                continue;
            }
            double ex = p.candMiss[i * CAND_VALUES + 3 + (x && z ? 0 : x ? 1 : 2)];
            // The exact lengths hold in the air and on a floor with the default slipperiness (not ice or slime).
            if (Double.isNaN(ex) || (p.candGround[i] && !view.plainFloorFor(j.protocol, p.candFloor[i * 3],
                    p.candFloor[i * 3 + 1], p.candFloor[i * 3 + 2], j.acked))) {
                known = false;
            } else {
                e = Math.min(e, Math.max(0.0D, ex));
            }
        }
        CheckSettings fs = cfg.get(CheckType.VELOCITY_F);
        if (!known || !fs.enabled) {
            return;
        }
        boolean cut = e > fs.margin;
        if (cut && droppedMayExplain(view, j, p.droppedExact, fs.margin)) {
            return;
        }
        if (!cut && p.anySneak) {
            // As VelocityB: a sneaking knockback only counts when cut.
            return;
        }
        cutJudged++;
        if (cutCount == CUT_WINDOW) {
            cutCount--;
            if (cutRing[cutNext]) {
                cutRecent--;
            }
        }
        cutRing[cutNext] = cut;
        cutNext = (cutNext + 1) % CUT_WINDOW;
        cutCount++;
        Buffer b = buffers[index(CheckType.VELOCITY_F)];
        if (!cut) {
            b.pass(fs);
            return;
        }
        cutRecent++;
        cutsTotal++;
        if (cutRecent >= MIN_CUTS) {
            String detail = String.format("%s; %d of the last %d knockbacks need an input no key gives (%.3f off)",
                    j.detail(), cutRecent, cutCount, e);
            b.fail(j.player, j.name, j.pingNanos, e, fs, sink, detail);
        }
    }

    /**
     * VelocityH: a knockback whose air ticks after it were judged counts once, cut at its first tick off every key
     * input; fails while {@link #MIN_CUTS} of the last {@link #CUT_WINDOW} such knockbacks were cut.
     */
    private void afterCut(MotionView view, Judgement j, CheckSettings s) {
        if (j.knockback != afterKb) {
            if (afterKbJudged && !afterKbDone) {
                recordAfter(false, null, 0.0D, s);
            }
            afterKb = j.knockback;
            afterKbJudged = false;
            afterKbDone = false;
        }
        if (afterKbDone || !clearBox(view, j) || j.slowed(view)
                || !view.alone(j.box[0], j.box[1], j.box[2], j.box[3], j.box[4], j.box[5]) || !j.plainFloor(view)) {
            return;
        }
        afterKbJudged = true;
        if (!j.passed && j.magnitude > s.margin) {
            afterKbDone = true;
            recordAfter(true, j, j.magnitude, s);
        }
    }

    /**
     * VelocityJ: a knockback with a tick whose height (or first air tick after the ground) does not follow fails once,
     * when no block or boat could have touched the player in the two moves (the horizontal part only on a plain floor
     * without an edge for a sneaking move); one judged without such a tick takes decay off once.
     */
    private void afterJ(MotionView view, Judgement j, CheckSettings s, Buffer b) {
        if (j.knockback != jKb) {
            if (jKbJudged && !jKbDone) {
                b.pass(s);
            }
            jKb = j.knockback;
            jKbJudged = false;
            jKbDone = false;
        }
        if (jKbDone || !clearBox(view, j)
                || !view.alone(j.box[0], j.box[1], j.box[2], j.box[3], j.box[4], j.box[5])) {
            return;
        }
        if (!Double.isNaN(j.hMiss) && (!j.plainFloor(view) || j.slowed(view))) {
            j.hMiss = Double.NaN;
        }
        if (!Double.isNaN(j.vMiss) && j.stepFloor
                && !view.solidFloor(j.sneakMinX, j.sneakMinZ, j.sneakMaxX, j.sneakMaxZ, j.floorY, j.acked)) {
            j.vMiss = Double.NaN;
        }
        if (Double.isNaN(j.hMiss) && Double.isNaN(j.vMiss)) {
            return;
        }
        if (!Double.isNaN(j.hMiss)) {
            groundAfterJudged++;
        }
        if (!Double.isNaN(j.vMiss)) {
            verticalJudged++;
        }
        double miss = Math.max(Double.isNaN(j.hMiss) ? -1.0D : j.hMiss, Double.isNaN(j.vMiss) ? -1.0D : j.vMiss);
        jKbJudged = true;
        if (miss > s.margin) {
            // Once per knockback: its other ticks would only repeat the cut (and their passes would hide it).
            jKbDone = true;
            jCuts++;
            b.fail(j, miss, s, sink);
        }
    }

    private void recordAfter(boolean cut, Judgement j, double off, CheckSettings s) {
        afterJudged++;
        if (afterCount == CUT_WINDOW) {
            afterCount--;
            if (afterRing[afterNext]) {
                afterRecent--;
            }
        }
        afterRing[afterNext] = cut;
        afterNext = (afterNext + 1) % CUT_WINDOW;
        afterCount++;
        Buffer b = buffers[index(CheckType.VELOCITY_H)];
        if (!cut) {
            b.pass(s);
            return;
        }
        afterRecent++;
        afterCuts++;
        if (afterRecent >= MIN_CUTS) {
            String detail = String.format("%s; %d of the last %d knockbacks cut in the air", j.detail(), afterRecent,
                    afterCount);
            b.fail(j.player, j.name, j.pingNanos, off, s, sink, detail);
        }
    }

    /** A sneaking candidate: the floor under both sweeps (every place the box may have ended) is full. */
    private static boolean sneakFloor(MotionView view, Pending p, int i, long acked) {
        double[] b = p.candBoxes;
        int x = i * 12;
        int z = x + 6;
        return view.solidFloor(Math.min(b[x], b[z]), Math.min(b[x + 2], b[z + 2]), Math.max(b[x + 3], b[z + 3]),
                Math.max(b[x + 5], b[z + 5]), p.candFloor[i * 3 + 1], acked);
    }

    /** Whether a tick there was no room for ({@link Pending#drop}), {@code miss} off at least, may be the one. */
    private static boolean droppedMayExplain(MotionView view, Judgement j, double miss, double margin) {
        return j.axes.dropped && (miss <= margin || !clear(view, j.axes.droppedBox, 0, j));
    }

    private static boolean clear(MotionView view, double[] box, int at, Judgement j) {
        return view.clear(box[at], box[at + 1], box[at + 2], box[at + 3], box[at + 4], box[at + 5], j.acked);
    }

    /**
     * {@link #clear} for a judgement's own box, asked once per drain: VelocityC, H and J judge the same tick with the
     * same box, and the blocks do not change while the main thread drains. Main thread.
     */
    private boolean clearBox(MotionView view, Judgement j) {
        double[] b = j.box;
        double[] c = clearBox;
        if (clearCached && view == clearView && j.acked == clearAcked && b[0] == c[0] && b[1] == c[1] && b[2] == c[2]
                && b[3] == c[3] && b[4] == c[4] && b[5] == c[5]) {
            return clearResult;
        }
        clearResult = clear(view, b, 0, j);
        System.arraycopy(b, 0, c, 0, 6);
        clearView = view;
        clearAcked = j.acked;
        clearCached = true;
        return clearResult;
    }

    public boolean hasQueued() {
        return !queue.isEmpty();
    }

    public double buffer(CheckType type) {
        return buffers[index(type)].check.buffer();
    }

    public int violations(CheckType type) {
        return buffers[index(type)].check.violations();
    }

    public long failures(CheckType type) {
        return buffers[index(type)].check.failures();
    }

    /** Settled horizontal knockbacks with a measured share ({@code /ac profile}). */
    public long knockbacks() {
        return knockbacks;
    }

    /** Sum of the shares of {@link #knockbacks()} (each 0-{@value #MAX_TAKEN}). */
    public double knockbackTaken() {
        return knockbackTaken;
    }

    /** Velocity judgements run through {@link #drain} (passed, failed or unclear). */
    public long judged() {
        return judged;
    }

    /** VelocityF: knockbacks judged with the exact input lengths, and those cut beyond them. */
    public long cutJudged() {
        return cutJudged;
    }

    public long cuts() {
        return cutsTotal;
    }

    /** VelocityH: knockbacks whose air ticks after were judged with the exact inputs, and those cut there. */
    public long afterJudged() {
        return afterJudged;
    }

    public long afterCuts() {
        return afterCuts;
    }

    /** VelocityJ: air ticks after a knockback whose height was followed, and first air ticks after a ground start. */
    public long verticalJudged() {
        return verticalJudged;
    }

    public long groundAfterJudged() {
        return groundAfterJudged;
    }

    /** VelocityJ: knockbacks with a tick that did not follow. */
    public long jCuts() {
        return jCuts;
    }

    /** The Velocity checks. */
    public static boolean judges(CheckType type) {
        return type == CheckType.VELOCITY_A || type == CheckType.VELOCITY_B || type == CheckType.VELOCITY_C
                || type == CheckType.VELOCITY_E || type == CheckType.VELOCITY_F || type == CheckType.VELOCITY_H
                || type == CheckType.VELOCITY_I || type == CheckType.VELOCITY_J;
    }

    /** VelocityI: lowest log10 chance seen (0 before one), and the ground ticks counted in its window. */
    public double jumpTimingLowestLog() {
        return iLowestLog;
    }

    public int jumpTimingTicks() {
        return iTicks;
    }

    /** VelocityE: knockbacks on the ground met with an exact jump reset, and with a jump 1-3 ticks early. */
    public long jumpResets() {
        return jumpResets;
    }

    public long earlyJumps() {
        return earlyJumps;
    }

    private static int index(CheckType type) {
        if (type == CheckType.VELOCITY_A) {
            return 0;
        }
        if (type == CheckType.VELOCITY_B) {
            return 1;
        }
        if (type == CheckType.VELOCITY_C) {
            return 2;
        }
        if (type == CheckType.VELOCITY_E) {
            return 3;
        }
        if (type == CheckType.VELOCITY_F) {
            return 4;
        }
        if (type == CheckType.VELOCITY_H) {
            return 5;
        }
        if (type == CheckType.VELOCITY_I) {
            return 6;
        }
        if (type == CheckType.VELOCITY_J) {
            return 7;
        }
        throw new IllegalArgumentException(type.id() + " is not a velocity check");
    }

    // ---- state -------------------------------------------------------------------------------------------------

    static final class Pending {
        long seq;
        double vx;
        double vy;
        double vz;
        double verticalMiss = Double.MAX_VALUE;
        boolean verticalExact;
        /** A velocity down that a tick of its window took on or onto the ground: VelocityA does not judge it. */
        boolean verticalUnknown;
        final double[] verticalBox = new double[6];
        /** The details' numbers (NaN: none yet); formatted only for a violation. */
        double verticalDy = Double.NaN;
        double horizontalMiss = Double.MAX_VALUE;
        double horizontalTaken = Double.NaN;
        double horizontalH;
        int horizontalAttacks;

        /**
         * Every tick the velocity may have arrived in: miss on both axes, on x, on z, and the two sweeps. One slot more
         * than are kept, for the one that comes when they are full.
         */
        int candidates;
        /** Per candidate: miss on both axes, x, z (any input up to the bound), then the exact ones (VelocityF). */
        final double[] candMiss = new double[(MAX_CANDIDATES + 1) * CAND_VALUES];
        /** Per candidate: the x sweep's box, then the z sweep's (6 values each). */
        final double[] candBoxes = new double[(MAX_CANDIDATES + 1) * 12];
        /** The candidate started on the ground, standing at the floor position (the exact input needs its block). */
        final boolean[] candGround = new boolean[MAX_CANDIDATES + 1];
        /** The candidate started sneaking on the ground: judged only on a full floor ({@link MotionView#solidFloor}). */
        final boolean[] candSneak = new boolean[MAX_CANDIDATES + 1];
        /** The sneaking candidate's positions were both sent. */
        final boolean[] candSneakJudgeable = new boolean[MAX_CANDIDATES + 1];
        /**
         * A client that skips idle ticks may have taken the velocity in a tick it did not send, and that axis alone
         * would not have moved it past the move threshold: it cannot prove the tick (see {@code cuts}).
         */
        final boolean[] candIdleX = new boolean[MAX_CANDIDATES + 1];
        final boolean[] candIdleZ = new boolean[MAX_CANDIDATES + 1];
        /** Network thread: a candidate started sneaking on the ground. Main thread: one of them had no full floor. */
        boolean anySneak;
        boolean sneakUnknown;
        final double[] candFloor = new double[(MAX_CANDIDATES + 1) * 3];
        /** Main thread: whether each candidate's x and z sweeps were clear. */
        final boolean[] clearX = new boolean[MAX_CANDIDATES];
        final boolean[] clearZ = new boolean[MAX_CANDIDATES];
        /**
         * Ticks that did not fit ({@link #drop}): one of them may explain the move, unless each is off on the axis the
         * velocity is larger on, with the space of all their sweeps along it clear.
         */
        boolean dropped;
        double droppedMiss;
        double droppedExact;
        final double[] droppedBox = new double[6];

        /** How far off candidate {@code i} is at least: by one axis alone, as the other may be blocked. */
        private double lowestMiss(int i) {
            return Math.max(0.0D, Math.min(candMiss[i * CAND_VALUES + 1], candMiss[i * CAND_VALUES + 2]));
        }

        /** Where the larger axis' miss is in a candidate's values: 1 for x, 2 for z. */
        private int larger() {
            return Math.abs(vx) > Math.abs(vz) ? 1 : 2;
        }

        void candidate(double both, double x, double z, double exactBoth, double exactX, double exactZ,
                       double[] boxX, double[] boxZ, boolean ground, double fx, double fy, double fz,
                       boolean sneak, boolean sneakJudgeable, boolean idleX, boolean idleZ) {
            int i = candidates;
            int k = i * CAND_VALUES;
            candMiss[k] = both;
            candMiss[k + 1] = x;
            candMiss[k + 2] = z;
            candMiss[k + 3] = exactBoth;
            candMiss[k + 4] = exactX;
            candMiss[k + 5] = exactZ;
            System.arraycopy(boxX, 0, candBoxes, i * 12, 6);
            System.arraycopy(boxZ, 0, candBoxes, i * 12 + 6, 6);
            candGround[i] = ground;
            candSneak[i] = sneak;
            candSneakJudgeable[i] = sneakJudgeable;
            candIdleX[i] = idleX;
            candIdleZ[i] = idleZ;
            anySneak |= sneak;
            candFloor[i * 3] = fx;
            candFloor[i * 3 + 1] = fy;
            candFloor[i * 3 + 2] = fz;
            if (i < MAX_CANDIDATES) {
                candidates++;
                return;
            }
            // Keep the ones that may come closest. The small axis of a velocity along the other one fits every tick, so
            // among those that fit alike the larger axis tells.
            int at = larger();
            int worst = i;
            for (int c = i - 1; c >= 0; c--) {
                double more = lowestMiss(c) - lowestMiss(worst);
                if (more > 0.0D
                        || more == 0.0D && candMiss[c * CAND_VALUES + at] > candMiss[worst * CAND_VALUES + at]) {
                    worst = c;
                }
            }
            drop(worst, at);
            if (worst != i) {
                System.arraycopy(candMiss, k, candMiss, worst * CAND_VALUES, CAND_VALUES);
                System.arraycopy(candBoxes, i * 12, candBoxes, worst * 12, 12);
                System.arraycopy(candFloor, i * 3, candFloor, worst * 3, 3);
                candGround[worst] = candGround[i];
                candSneak[worst] = candSneak[i];
                candSneakJudgeable[worst] = candSneakJudgeable[i];
                candIdleX[worst] = candIdleX[i];
                candIdleZ[worst] = candIdleZ[i];
            }
        }

        /** Leaves candidate {@code i} out, but not what it may explain. */
        private void drop(int i, int at) {
            // An edge or a tick that was not sent explains it, whatever the axis says.
            boolean open = candSneak[i] || (at == 1 ? candIdleX[i] : candIdleZ[i]);
            double miss = open ? 0.0D : candMiss[i * CAND_VALUES + at];
            // The exact lengths need the floor's block (cuts).
            double exact = open || candGround[i] ? 0.0D : candMiss[i * CAND_VALUES + at + 3];
            int box = i * 12 + (at - 1) * 6;
            if (!dropped) {
                dropped = true;
                droppedMiss = miss;
                droppedExact = Double.isNaN(exact) ? 0.0D : exact;
                System.arraycopy(candBoxes, box, droppedBox, 0, 6);
                return;
            }
            droppedMiss = Math.min(droppedMiss, miss);
            droppedExact = Double.isNaN(exact) ? 0.0D : Math.min(droppedExact, exact);
            for (int n = 0; n < 3; n++) {
                droppedBox[n] = Math.min(droppedBox[n], candBoxes[box + n]);
                droppedBox[n + 3] = Math.max(droppedBox[n + 3], candBoxes[box + n + 3]);
            }
        }
        /** Share of the horizontal knockback the best-fitting tick moved along it (NaN before one). */
        double taken = Double.NaN;

        /** Reused for a new velocity: everything judged about the last one is forgotten. */
        void reset(long seq, double vx, double vy, double vz) {
            this.seq = seq;
            this.vx = vx;
            this.vy = vy;
            this.vz = vz;
            verticalMiss = Double.MAX_VALUE;
            verticalExact = false;
            verticalUnknown = false;
            verticalDy = Double.NaN;
            horizontalMiss = Double.MAX_VALUE;
            horizontalTaken = Double.NaN;
            horizontalH = 0.0D;
            horizontalAttacks = 0;
            candidates = 0;
            dropped = false;
            anySneak = false;
            sneakUnknown = false;
            taken = Double.NaN;
        }

        /** VelocityA: up or, since 2026-12-21, down (judged in the air only, see {@code judge} and {@code column}). */
        boolean vertical() {
            return Math.abs(vy) >= MIN_VERTICAL;
        }

        boolean horizontal() {
            return vx * vx + vz * vz >= MIN_HORIZONTAL * MIN_HORIZONTAL;
        }
    }

    /** A potion level the client may have, as the highest of the old and new level until the change is acked. */
    private static final class Effect {
        private int level;
        private int previous;
        private long seq = -1;

        void set(int newLevel, long sentSeq) {
            previous = Math.max(previous, level);
            level = Math.max(0, newLevel);
            seq = sentSeq;
        }

        void settle(long acked) {
            if (seq >= 0 && acked > seq) {
                previous = 0;
                seq = -1;
            }
        }

        int max() {
            return Math.max(level, previous);
        }
    }

    /**
     * A verdict: filled on the network thread, judged on the main thread, then reused. The detail's numbers are kept
     * and formatted only when the verdict becomes a violation.
     */
    private static final class Judgement {
        CheckType type;
        boolean passed;
        double magnitude;
        final double[] box = new double[6];
        long acked;
        /** The client's release: {@link MotionView#plainFloorFor}. */
        int protocol;
        UUID player;
        String name;
        long pingNanos;
        /** VelocityB only: the velocity whose per-axis misses and sweeps are judged. */
        Pending axes;
        /** VelocityH: the knockback whose ticks after this one belongs to. */
        long knockback;
        double d0;
        double d1;
        double d2;
        double d3;
        int i0;
        int i1;
        int i2;
        /** VelocityJ: the horizontal and vertical parts (NaN: not judged). */
        double hMiss;
        double vMiss;
        /** VelocityH/J: where the floor's friction was read (NaN: the move began in the air). */
        double floorX;
        double floorY;
        double floorZ;
        /** VelocityJ: how far the real position may lie from {@code floorX, floorZ} (a left-out position). */
        double floorSlack;
        /** VelocityC/H/J on 1.15+: where the move this tick follows from ended (NaN: nothing below slows it). */
        double carriedX;
        double carriedY;
        double carriedZ;
        /** VelocityH/J: the move from the floor was sneaking, so no edge may lie under where the box went. */
        boolean sneakFloor;
        /** VelocityJ: a rise from the ground that was not a launch, followed only over a proven full floor. */
        boolean stepFloor;
        double sneakMinX;
        double sneakMinZ;
        double sneakMaxX;
        double sneakMaxZ;

        void box(double[] from) {
            System.arraycopy(from, 0, box, 0, 6);
        }

        void floor(double x, double y, double z, double slack) {
            floorX = x;
            floorY = y;
            floorZ = z;
            floorSlack = slack;
        }

        /**
         * The floor the friction came from is the plain 0.6 one, and a sneaking move from it had no edge to stop at (or
         * the move began in the air). With a left-out position every block it may have stood on must be plain.
         */
        boolean plainFloor(MotionView view) {
            if (Double.isNaN(floorX)) {
                return true;
            }
            if (!view.plainFloorFor(protocol, floorX - floorSlack, floorY, floorZ - floorSlack, acked)
                    || floorSlack > 0.0D
                    && (!view.plainFloorFor(protocol, floorX + floorSlack, floorY, floorZ - floorSlack, acked)
                    || !view.plainFloorFor(protocol, floorX - floorSlack, floorY, floorZ + floorSlack, acked)
                    || !view.plainFloorFor(protocol, floorX + floorSlack, floorY, floorZ + floorSlack, acked))) {
                return false;
            }
            return !sneakFloor || view.solidFloor(sneakMinX, sneakMinZ, sneakMaxX, sneakMaxZ, floorY, acked);
        }

        /** Soul sand below the end of the move before may have slowed the motion this tick carries (1.15+). */
        boolean slowed(MotionView view) {
            return !Double.isNaN(carriedX) && view.soulSandUnder(carriedX, carriedY, carriedZ, acked);
        }

        String detail() {
            if (type == CheckType.VELOCITY_A) {
                if (Double.isNaN(d0)) {
                    return null;
                }
                return d1 < 0.0D ? String.format("moved %.3f down of %.3f velocity down (%.0f%%)", -d0, -d1,
                        100.0D * d0 / d1) : String.format("moved %.3f up of %.3f velocity (%.0f%%)", d0, d1,
                        100.0D * d0 / d1);
            }
            if (type == CheckType.VELOCITY_B) {
                return Double.isNaN(d0) ? null : String.format("moved %.3f along %.3f velocity (%.0f%%, %d attacks)",
                        d0, d1, 100.0D * d0 / d1, i0);
            }
            if (type == CheckType.VELOCITY_C) {
                return String.format("moved %.3f in the air where %.3f follows (%.0f%%, %d ticks after knockback, "
                        + "%d attacks)", d0, d1, 100.0D * d0 / d1, i0, i1);
            }
            if (type == CheckType.VELOCITY_H) {
                return String.format("moved %.4f in the air where %.4f follows, %.4f off every key input (%d ticks "
                        + "after knockback, %d attacks)", d0, d1, d2, i0, i1);
            }
            if (type == CheckType.VELOCITY_J) {
                if (!Double.isNaN(vMiss) && (Double.isNaN(hMiss) || vMiss >= hMiss)) {
                    return String.format("moved %+.4f up in the air where its gravity gives %+.4f (%d ticks after "
                            + "knockback)", d2, d3, i0);
                }
                return String.format("moved %.3f in the first air tick where %.3f follows from the ground (%.0f%%, %d "
                        + "ticks after knockback, %d attacks)", d0, d1, 100.0D * d0 / d1, i0, i1);
            }
            if (type == CheckType.VELOCITY_E) {
                return passed ? null : String.format("jump reset in %d of the last %d knockbacks on the ground, %d "
                        + "jumps early", i0, i1, i2);
            }
            if (type == CheckType.VELOCITY_I) {
                return passed ? null : String.format("jumped in the knockback tick %d of %d times on the ground, in "
                        + "the tick before %d of %.0f (1 in 10^%.1f for anticipation)", i0, i1, i2, d0, d1);
            }
            return null;
        }
    }

    /** Buffer rules of {@link CheckSettings}. Main thread only. */
    private static final class Buffer {
        final SubCheck check;

        Buffer(CheckType type) {
            check = new SubCheck(type);
        }

        void pass(CheckSettings s) {
            check.pass(s);
        }

        void fail(Judgement j, double magnitude, CheckSettings s, ViolationSink sink) {
            fail(j.player, j.name, j.pingNanos, magnitude, s, sink, j.detail());
        }

        void fail(UUID player, String name, long pingNanos, double magnitude, CheckSettings s, ViolationSink sink,
                  String detail) {
            double weight = 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT);
            check.failWeighted(player, name, pingNanos, s, sink, weight, magnitude, detail);
        }
    }
}
