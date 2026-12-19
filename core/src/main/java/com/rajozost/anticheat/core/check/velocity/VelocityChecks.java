package com.rajozost.anticheat.core.check.velocity;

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
 * <h2>Blocks</h2>
 * {@code Entity.moveEntity} moves y, then x, then z, each clipped on its own. So each axis is judged against its own
 * space: y against the column above the player, x against the space the box could sweep along x after the y move,
 * and z after the x move. The sweep only covers the side the client's intended motion can point to (knockback plus
 * every input it may have added), so a wall behind a player knocked away from it does not hide the knockback. When
 * one horizontal axis may have hit a block, the other is still judged alone.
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
 * <h2>VelocityF: a cut hidden behind an input no key gives</h2>
 * VelocityB accepts one input of any length up to the strongest key, so a cut of a few percent passes as "half a W".
 * The client's input has only a few lengths ({@link #magnitudes}: keys, sneak, item, sprint, straight or diagonal), so
 * each knockback in the air or on a plain floor is judged again with only those; {@link #MIN_CUTS} cut ones among the
 * last {@link #CUT_WINDOW} fail.
 *
 * <h2>Threads</h2>
 * Judgements are made on the network thread and queued; {@link #drain} runs them through the {@link MotionView} and
 * the buffers on the main thread, in order.
 */
public final class VelocityChecks implements PlayerContext.TickListener, PlayerContext.MotionListener,
        AttackListener, PlayerContext.ItemUseListener {

    /** Velocities smaller than this (blocks per tick) are not judged on that axis. */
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
    /** Shrinks the player's own box so blocks it only touches are not counted. */
    static final double INSET = 0.001D;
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
    static final int MIN_CUTS = 5;
    /**
     * VelocityH: blocks an air tick after a knockback may be off the exact 1.8.9 move (friction, attack slowdowns and one
     * key input of a length the keys give) with all three positions sent. Client float error is under 1e-6 and a
     * Fast Math sine table moves the input under 5e-5.
     */
    static final double AFTER_EPSILON = 1.0e-4D;
    /** Most distinct input lengths per key class ({@link #magnitudes}). */
    static final int MAX_MAGNITUDES = 24;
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

    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private final ArrayDeque<Judgement> queue = new ArrayDeque<>();
    /** The client's movement speed attribute: Speed, Slowness and plugin walk speeds arrive with the S20. */
    private final ClientSpeed clientSpeed = new ClientSpeed();
    private final Effect jump = new Effect();
    private long explosionSeq = -1;
    /** Velocities dropped from a full {@link #pending}: from the first to the last one's transaction. */
    private long lostFrom = -1;
    private long lostTo = -1;

    private boolean hasPrev;
    private double prevX;
    private double prevY;
    private double prevZ;
    private boolean prevExact;
    private boolean prevOnGround;
    private boolean prevSneaking;
    private long prevTeleportAnswers;
    private int attacksThisTick;
    // VelocityC: the tick before the previous one and the previous displacement.
    private boolean prevUsable;
    private double ppX;
    private double ppY;
    private double ppZ;
    private boolean ppExact;
    private boolean ppOnGround = true;
    private int afterKnockback;
    // VelocityE (network thread): knockbacks waiting for their tick, the outcomes of the last ones, jump ticks.
    private final long[] resetSeq = new long[MAX_PENDING];
    private final long[] resetTick = new long[MAX_PENDING];
    private final boolean[] resetUnclear = new boolean[MAX_PENDING];
    private final byte[] resetOutcome = new byte[MAX_PENDING];
    private int resetPending;
    private final byte[] outcomes = new byte[RESET_HISTORY];
    private int outcomeCount;
    private int outcomeNext;
    private long tickNo;
    private long lastJumpTick = Long.MIN_VALUE / 2;
    private long jumpResets;
    private long earlyJumps;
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
            new Buffer(CheckType.VELOCITY_H)};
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
        if (pending.size() == MAX_PENDING) {
            // FFA: more velocities in flight than kept. The dropped one still moves the client: the ticks it may
            // arrive in are not judged and nothing is followed across them.
            Pending lost = pending.removeFirst();
            if (lostTo < 0) {
                lostFrom = lost.seq;
            }
            lostTo = lost.seq;
        }
        pending.addLast(new Pending(player.latency().sentSequence(), x, zeroSmall(y), z));
        // VelocityE: knockbacks only, and none a jump could be mistaken for.
        if (x * x + z * z >= MIN_HORIZONTAL * MIN_HORIZONTAL && !jumpReplaced(y, 0.01D, JUMP_BOOST_LEVELS)) {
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
        explosionSeq = player.latency().sentSequence();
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

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        attacksThisTick++;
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
    public void onClientTick(PlayerContext player, long nanos) {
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
                && player.pendingTeleports() == 0 && player.teleportAnswers() == prevTeleportAnswers
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !(player.selfEntityId() != -1 && player.riding().possiblyRiding(player.selfEntityId(), acked))
                && !player.possiblyDead(acked)
                && !(explosionSeq >= 0 && explosionSeq <= acked)
                && !(lostTo >= 0 && lostFrom <= acked);
        if (explosionSeq >= 0 && explosionSeq < acked) {
            explosionSeq = -1;
        }
        if (lostTo >= 0 && lostTo < acked) {
            lostTo = -1;
        }
        boolean applicable = !pending.isEmpty() && pending.peekFirst().seq <= acked;
        // moveEntityWithHeading picks friction and input from onGround before the move: the previous tick's move
        // used the state reported the tick before it, this tick's input the previous state.
        if (usable && !applicable && afterKnockback > 0 && prevUsable && !ppOnGround && !prevOnGround) {
            follow(player, self, acked, attacks);
        }
        if (afterKnockback > 0) {
            afterKnockback--;
        }
        if (!pending.isEmpty()) {
            if (usable) {
                judge(player, self, acked, attacks);
            } else {
                // Cannot tell what moved the client: forget every velocity it may have applied.
                while (!pending.isEmpty() && pending.peekFirst().seq <= acked) {
                    pending.removeFirst();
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
        prevOnGround = self.onGround();
        prevSneaking = self.sneaking();
        prevTeleportAnswers = player.teleportAnswers();
    }

    /** VelocityC: this airborne tick's displacement must follow from the previous one. */
    private void follow(PlayerContext player, SelfState self, long acked, int attacks) {
        double px = prevX - ppX;
        double pz = prevZ - ppZ;
        if (Math.sqrt(px * px + pz * pz) * AIR_FRICTION < MIN_HORIZONTAL) {
            return;
        }
        double unreported = (ppExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + 2.0D * (prevExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS);
        double dx = self.x() - prevX;
        double dz = self.z() - prevZ;
        double best = Double.MAX_VALUE;
        double scale = AIR_FRICTION;
        for (int k = 0; k <= Math.min(attacks, MAX_ATTACK_SLOWDOWNS); k++, scale *= 0.6D) {
            double rx = dx - zeroSmall(px * scale);
            double rz = dz - zeroSmall(pz * scale);
            best = Math.min(best, Math.sqrt(rx * rx + rz * rz));
        }
        double miss = best - AIR_ACCEL - unreported - EPSILON;
        double expected = Math.sqrt(px * px + pz * pz) * AIR_FRICTION;
        double kept = Math.sqrt(dx * dx + dz * dz);
        double margin = HALF_WIDTH + 0.05D;
        double[] box = {
                Math.min(ppX, Math.min(prevX, self.x())) - margin, Math.min(ppY, Math.min(prevY, self.y())) + INSET,
                Math.min(ppZ, Math.min(prevZ, self.z())) - margin,
                Math.max(ppX, Math.max(prevX, self.x())) + margin,
                Math.max(ppY, Math.max(prevY, self.y())) + PLAYER_HEIGHT + 0.05D,
                Math.max(ppZ, Math.max(prevZ, self.z())) + margin};
        int ticksAfter = AFTER_TICKS - afterKnockback + 1;
        enqueue(player, CheckType.VELOCITY_C, miss, () -> String.format(
                "moved %.3f in the air where %.3f follows (%.0f%%, %d ticks after knockback, %d attacks)", kept,
                expected, 100.0D * kept / expected, ticksAfter, attacks), box, acked, null);
        if (unreported > 0.0D) {
            return;
        }
        // VelocityH: the same tick with only the air input lengths the keys give, all three positions sent.
        magnitudes(false, self.sneaking() || prevSneaking);
        float yawRad = self.yaw() * (float) Math.PI / 180.0F;
        float sin = VanillaMath.sin(yawRad);
        float cos = VanillaMath.cos(yawRad);
        double exact = Double.MAX_VALUE;
        scale = AIR_FRICTION;
        for (int k = 0; k <= Math.min(attacks, MAX_ATTACK_SLOWDOWNS); k++, scale *= 0.6D) {
            exact = Math.min(exact, inputMiss(dx - zeroSmall(px * scale), dz - zeroSmall(pz * scale), sin, cos,
                    magnitudes, magnitudeCount));
        }
        double off = exact - AFTER_EPSILON;
        double offInput = exact;
        enqueue(player, CheckType.VELOCITY_H, off, () -> String.format(
                "moved %.4f in the air where %.4f follows, %.4f off every key input (%d ticks after knockback, %d "
                        + "attacks)", kept, expected, offInput, ticksAfter, attacks), box, acked, null, knockbackNo);
    }

    /**
     * VelocityH: distance from the residual move {@code rx, rz} (the move minus the motion carried over) to no input or
     * to one key input of a length in {@code mags}, along one of the eight key directions turned by the yaw
     * ({@code Entity.moveFlying}).
     */
    static double inputMiss(double rx, double rz, float sin, float cos, double[][] mags, int[] magCount) {
        double best = Math.sqrt(rx * rx + rz * rz);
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
                    best = Math.min(best, Math.sqrt(ex * ex + ez * ez));
                }
            }
        }
        return best;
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
        if (usable && prevOnGround) {
            double slack = (prevExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                    + (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + EPSILON;
            double dy = self.y() - prevY;
            jumped = jumpReplaced(dy, slack, jump.max());
            exactJump = jumped && prevExact && self.positionExact();
        }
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
                if (resetTick[i] == tickNo && !resetUnclear[i] && resetOutcome[i] >= 0) {
                    settleReset(player, resetOutcome[i]);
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

    private void settleReset(PlayerContext player, byte outcome) {
        if (outcomeCount == RESET_HISTORY) {
            outcomeCount--;
        }
        outcomes[outcomeNext] = outcome;
        outcomeNext = (outcomeNext + 1) % RESET_HISTORY;
        outcomeCount++;
        if (outcome == OUTCOME_RESET) {
            jumpResets++;
        } else if (outcome == OUTCOME_EARLY) {
            earlyJumps++;
        }
        int resets = 0;
        int early = 0;
        for (int k = 0; k < outcomeCount; k++) {
            byte o = outcomes[(outcomeNext - 1 - k + RESET_HISTORY) % RESET_HISTORY];
            if (o == OUTCOME_RESET) {
                resets++;
            } else if (o == OUTCOME_EARLY) {
                early++;
            }
        }
        double allowed = config.get().get(CheckType.VELOCITY_E).margin * resets;
        boolean failed = outcome == OUTCOME_RESET && resets >= MIN_RESETS && early <= allowed;
        String detail = failed ? String.format("jump reset in %d of the last %d knockbacks on the ground, %d jumps "
                + "early", resets, outcomeCount, early) : null;
        Judgement j = new Judgement(CheckType.VELOCITY_E, !failed, (double) resets / outcomeCount,
                detail == null ? null : () -> detail, null, 0L,
                player.uuid(), player.name(), player.latency().medianRttNanos());
        synchronized (queue) {
            if (queue.size() == MAX_QUEUED) {
                queue.removeFirst();
            }
            queue.addLast(j);
        }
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
        double slack = (prevExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + EPSILON;
        double dx = self.x() - prevX;
        double dy = self.y() - prevY;
        double dz = self.z() - prevZ;
        boolean jumped = prevOnGround && dy >= JUMP_MOTION - slack;
        double accel = prevOnGround ? GROUND_ACCEL * ((double) clientSpeed.maxSprint() / SPRINT_ATTRIBUTE) : AIR_ACCEL;
        double jumpTop = JUMP_MOTION + 0.1D * jump.max();
        float yawRad = self.yaw() * (float) Math.PI / 180.0F;
        float sin = VanillaMath.sin(yawRad);
        float cos = VanillaMath.cos(yawRad);
        boolean edgeSneak = prevOnGround && (prevSneaking || self.sneaking());
        boolean exactInput = magnitudes(prevOnGround, self.sneaking() || prevSneaking);

        Pending last = null;
        for (Pending p : pending) {
            if (p.seq > acked) {
                break;
            }
            last = p;
            // Each tick in the window may be the first one with this velocity; keep the closest.
            double[] box = column(p, jumpTop, prevOnGround ? accel + SPRINT_JUMP_BOOST + 0.05D : -1.0D);
            if (p.vertical()) {
                double miss = p.vy - slack - dy;
                if (Math.abs(dy - p.vy) <= slack) {
                    p.verticalExact = true;
                }
                if (prevOnGround && jumpReplaced(dy, slack, jump.max())) {
                    // EntityLivingBase.jump sets motionY, so a jump in this tick replaces any knockback.
                    p.verticalExact = true;
                    miss = Math.min(miss, -slack);
                }
                if (miss < p.verticalMiss) {
                    p.verticalMiss = miss;
                    p.verticalBox = box;
                    p.verticalDy = dy;
                }
            }
            if (p.horizontal()) {
                if (edgeSneak) {
                    // Sneaking on the ground stops at edges (Entity.moveEntity): cannot be judged.
                    p.horizontalUnknown = true;
                } else {
                    double miss = horizontalMiss(p, dx, dz, slack, jumped, accel, sin, cos, attacks, true, true,
                            null, null);
                    double missX = horizontalMiss(p, dx, dz, slack, jumped, accel, sin, cos, attacks, true, false,
                            null, null);
                    double missZ = horizontalMiss(p, dx, dz, slack, jumped, accel, sin, cos, attacks, false, true,
                            null, null);
                    // VelocityF: the same with only the input lengths the keys, sneak, item and sprint allow (NaN
                    // when the attribute is not known).
                    double exact = Double.NaN;
                    double exactX = Double.NaN;
                    double exactZ = Double.NaN;
                    if (exactInput) {
                        exact = horizontalMiss(p, dx, dz, slack, jumped, accel, sin, cos, attacks, true, true,
                                magnitudes, magnitudeCount);
                        exactX = horizontalMiss(p, dx, dz, slack, jumped, accel, sin, cos, attacks, true, false,
                                magnitudes, magnitudeCount);
                        exactZ = horizontalMiss(p, dx, dz, slack, jumped, accel, sin, cos, attacks, false, true,
                                magnitudes, magnitudeCount);
                    }
                    // Every tick in the window is kept: in the tick the client applied it a wall may have blocked one
                    // axis, so the closest tick on both axes need not be the one to judge.
                    {
                        double h = Math.sqrt(p.vx * p.vx + p.vz * p.vz);
                        double taken = (dx * p.vx + dz * p.vz) / h;
                        double r = accel + (jumped ? SPRINT_JUMP_BOOST : 0.0D) + slack;
                        double[] x = sweep(p.vx, attacks, r);
                        double[] z = sweep(p.vz, attacks, r);
                        // The y and x moves already happened: their observed size, plus what may be unreported.
                        double unreported = slack - EPSILON;
                        double y0 = prevY + Math.min(0.0D, dy) + INSET;
                        // On the ground a blocked axis may step up and redo the move half a block higher.
                        double y1 = prevY + PLAYER_HEIGHT + Math.max(0.0D, dy) + unreported
                                + (prevOnGround ? STEP_HEIGHT : 0.0D);
                        double[] boxX = {prevX - HALF_WIDTH + Math.min(0.0D, x[0]) + INSET, y0,
                                prevZ - HALF_WIDTH + INSET, prevX + HALF_WIDTH + Math.max(0.0D, x[1]) - INSET, y1,
                                prevZ + HALF_WIDTH - INSET};
                        double[] boxZ = {prevX - HALF_WIDTH + Math.min(0.0D, dx) - unreported + INSET, y0,
                                prevZ - HALF_WIDTH + Math.min(0.0D, z[0]) + INSET,
                                prevX + HALF_WIDTH + Math.max(0.0D, dx) + unreported - INSET, y1,
                                prevZ + HALF_WIDTH + Math.max(0.0D, z[1]) - INSET};
                        if (miss < p.horizontalMiss) {
                            p.horizontalMiss = miss;
                            p.taken = taken / h;
                            p.horizontalTaken = taken;
                            p.horizontalH = h;
                            p.horizontalAttacks = attacks;
                        }
                        p.candidate(miss, missX, missZ, exact, exactX, exactZ, boxX, boxZ, prevOnGround, prevX,
                                prevY, prevZ);
                    }
                }
            }
        }
        if (last == null) {
            return;
        }
        // Velocities the client has certainly applied by now are settled: passed, replaced or failed.
        while (!pending.isEmpty() && pending.peekFirst().seq < acked) {
            Pending p = pending.removeFirst();
            // Proof that this velocity moved the client: every judged axis matched (one axis alone may be the next
            // velocity's, and a higher climb may be the next one's too).
            boolean matched = (!p.vertical() || p.verticalExact)
                    && (!p.horizontal() || p.horizontalUnknown || p.horizontalMiss <= 0.0D);
            if (p != last && !matched) {
                // A later velocity may have replaced this one before any tick ran.
                continue;
            }
            if (p.vertical()) {
                enqueue(player, CheckType.VELOCITY_A, p.verticalMiss, p::verticalDetail, p.verticalBox, acked, null);
            }
            if (p.horizontal() && !p.horizontalUnknown) {
                if (!Double.isNaN(p.taken)) {
                    knockbacks++;
                    knockbackTaken += Math.max(0.0D, Math.min(MAX_TAKEN, p.taken));
                }
                enqueue(player, CheckType.VELOCITY_B, p.horizontalMiss, p::horizontalDetail, null, acked, p);
            }
        }
    }


    /**
     * Distance from the displacement to the nearest one a vanilla client could have made with this velocity, minus
     * the slack: positive means no input explains it.
     */
    static double horizontalMiss(Pending p, double dx, double dz, double slack, boolean jumped, double accel,
                                 float sin, float cos, int attacks, boolean useX, boolean useZ, double[][] mags,
                                 int[] magCount) {
        double wx = useX ? 1.0D : 0.0D;
        double wz = useZ ? 1.0D : 0.0D;
        double best = Double.MAX_VALUE;
        double scale = 1.0D;
        for (int k = 0; k <= Math.min(attacks, MAX_ATTACK_SLOWDOWNS); k++, scale *= 0.6D) {
            for (int j = 0; j < (jumped ? 2 : 1); j++) {
                // EntityLivingBase.jump while sprinting: motionX -= sin * 0.2, motionZ += cos * 0.2.
                // Attacks slow x/z before onLivingUpdate zeroes small components (V3, V5).
                double rx = dx - zeroSmall(p.vx * scale) + (j == 1 ? sin * SPRINT_JUMP_BOOST : 0.0D);
                double rz = dz - zeroSmall(p.vz * scale) - (j == 1 ? cos * SPRINT_JUMP_BOOST : 0.0D);
                best = Math.min(best, Math.sqrt(wx * rx * rx + wz * rz * rz));
                for (int strafe = -1; strafe <= 1; strafe++) {
                    for (int forward = -1; forward <= 1; forward++) {
                        if (strafe == 0 && forward == 0) {
                            continue;
                        }
                        // Entity.moveFlying: the direction of (strafe, forward) turned by the yaw.
                        double ux = strafe * cos - forward * sin;
                        double uz = forward * cos + strafe * sin;
                        double len = Math.sqrt(ux * ux + uz * uz);
                        ux /= len;
                        uz /= len;
                        // The input length that best explains the judged axes (both: the projection).
                        double norm = wx * ux * ux + wz * uz * uz;
                        if (norm < 1.0e-9D) {
                            continue;
                        }
                        if (mags != null) {
                            int cls = (strafe != 0 && forward != 0 ? 1 : 0) | (forward == 1 ? 2 : 0);
                            double[] m = mags[cls];
                            for (int q = 0; q < magCount[cls]; q++) {
                                double ex = rx - m[q] * ux;
                                double ez = rz - m[q] * uz;
                                best = Math.min(best, Math.sqrt(wx * ex * ex + wz * ez * ez));
                            }
                            continue;
                        }
                        double t = Math.max(0.0D, Math.min(accel, (wx * rx * ux + wz * rz * uz) / norm));
                        double ex = rx - t * ux;
                        double ez = rz - t * uz;
                        best = Math.min(best, Math.sqrt(wx * ex * ex + wz * ez * ez));
                    }
                }
            }
        }
        return best - slack;
    }

    /**
     * The input lengths {@code Entity.moveFlying} can add in this tick, per key class (bit 0: diagonal, bit 1: forward
     * held), computed in the client's float arithmetic: keys x0.3 sneaking ({@code MovementInputFromOptions}), x0.2
     * with an item in use ({@code EntityPlayerSP}), x0.98 ({@code EntityLivingBase.onLivingUpdate}), normalised to at
     * least 1 and scaled by the friction: on the ground the movement speed attribute x {@link #PLAIN_FLOOR_FACTOR}
     * (only the attributes the client may hold; the sprint modifier only with forward held, since sprinting stops
     * without it, unless the server's modifier is still on), in the air {@link #AIR_FACTOR} or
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
                    // Sprinting needs forward held without sneak or item (EntityPlayerSP.onLivingUpdate).
                    boolean sprint = (forward && mi == 0) || serverSprint;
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

    /**
     * The space the y move may have swept: in the air the column above the player (y moves before x and z), on the
     * ground also every horizontal sweep, since stepping up a block there changes y ({@code reach} &lt; 0: in the air).
     */
    private double[] column(Pending p, double jumpTop, double reach) {
        double up = Math.max(Math.max(p.vy, 0.0D), jumpTop) + 0.05D;
        if (reach < 0.0D) {
            return new double[]{prevX - HALF_WIDTH + INSET, prevY + INSET, prevZ - HALF_WIDTH + INSET,
                    prevX + HALF_WIDTH - INSET, prevY + PLAYER_HEIGHT + up, prevZ + HALF_WIDTH - INSET};
        }
        return new double[]{
                prevX - HALF_WIDTH + Math.min(0.0D, p.vx) - reach, prevY + INSET,
                prevZ - HALF_WIDTH + Math.min(0.0D, p.vz) - reach,
                prevX + HALF_WIDTH + Math.max(0.0D, p.vx) + reach, prevY + PLAYER_HEIGHT + up,
                prevZ + HALF_WIDTH + Math.max(0.0D, p.vz) + reach};
    }

    /**
     * Lowest and highest motion the client may have intended on one axis: the knockback after 0 to {@code attacks}
     * attack slowdowns, plus up to {@code r} of input and sprint jump in either direction.
     */
    static double[] sweep(double v, int attacks, double r) {
        double lo = zeroSmall(v);
        double hi = lo;
        double scale = 1.0D;
        for (int k = 1; k <= Math.min(attacks, MAX_ATTACK_SLOWDOWNS); k++) {
            scale *= 0.6D;
            double s = zeroSmall(v * scale);
            lo = Math.min(lo, s);
            hi = Math.max(hi, s);
        }
        return new double[]{lo - r, hi + r};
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

    /** {@code axes}: for VelocityB, the pending velocity whose per-axis misses and sweeps are judged. */
    private void enqueue(PlayerContext player, CheckType type, double miss, Supplier<String> detail, double[] box,
                         long acked, Pending axes) {
        enqueue(player, type, miss, detail, box, acked, axes, -1L);
    }

    private void enqueue(PlayerContext player, CheckType type, double miss, Supplier<String> detail, double[] box,
                         long acked, Pending axes, long knockback) {
        Judgement j = new Judgement(type, miss <= 0.0D, Math.max(0.0D, miss), detail, box, acked, player.uuid(), player.name(),
                player.latency().medianRttNanos());
        if (axes != null) {
            j.axes = axes;
        }
        j.knockback = knockback;
        synchronized (queue) {
            if (queue.size() == MAX_QUEUED) {
                queue.removeFirst();
            }
            queue.addLast(j);
        }
    }

    private static double zeroSmall(double v) {
        // EntityLivingBase.onLivingUpdate zeroes motion components under 0.005 before moving.
        return Math.abs(v) < 0.005D ? 0.0D : v;
    }

    // ---- main thread -------------------------------------------------------------------------------------------

    /** Judges the queued velocities against the blocks around the player. Main thread (or the replay thread). */
    public void drain(MotionView view) {
        CheckConfig cfg = config.get();
        while (true) {
            Judgement j;
            synchronized (queue) {
                j = queue.pollFirst();
            }
            if (j == null) {
                return;
            }
            CheckSettings s = cfg.get(j.type);
            Buffer b = buffers[index(j.type)];
            if (j.axes != null) {
                // VelocityF first: a cut VelocityB's bound lets pass is what it looks for.
                cuts(view, j, cfg);
            }
            if (!s.enabled) {
                continue;
            }
            judged++;
            if (j.type == CheckType.VELOCITY_H) {
                afterCut(view, j, s);
                continue;
            }
            if (j.type == CheckType.VELOCITY_E) {
                // Decided on the network thread; needs no blocks.
                if (j.passed) {
                    b.pass(s);
                } else {
                    b.fail(j, 0.0D, s, sink);
                }
                continue;
            }
            if (j.passed || j.magnitude <= s.margin) {
                b.pass(s);
                continue;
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
                    continue;
                }
                miss = m;
            } else if (!clear(view, j.box, j.acked)) {
                // A block may explain it: neither pass nor fail.
                continue;
            }
            if (miss <= s.margin) {
                b.pass(s);
            } else {
                b.fail(j, miss, s, sink);
            }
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
        for (int i = 0; i < p.candidates; i++) {
            boolean x = clear(view, p.candBoxes[i * 2], j.acked);
            boolean z = clear(view, p.candBoxes[i * 2 + 1], j.acked);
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
            if (Double.isNaN(ex) || (p.candGround[i] && !view.plainFloor(p.candFloor[i * 3], p.candFloor[i * 3 + 1],
                    p.candFloor[i * 3 + 2], j.acked))) {
                known = false;
            } else {
                e = Math.min(e, Math.max(0.0D, ex));
            }
        }
        CheckSettings fs = cfg.get(CheckType.VELOCITY_F);
        if (!known || !fs.enabled) {
            return;
        }
        cutJudged++;
        boolean cut = e > fs.margin;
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
                    p.horizontalDetail(), cutRecent, cutCount, e);
            b.fail(new Judgement(CheckType.VELOCITY_F, false, e, () -> detail, null, j.acked, j.player, j.name,
                    j.pingNanos), e, fs, sink);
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
        if (afterKbDone || !clear(view, j.box, j.acked)
                || !view.alone(j.box[0], j.box[1], j.box[2], j.box[3], j.box[4], j.box[5])) {
            return;
        }
        afterKbJudged = true;
        if (!j.passed && j.magnitude > s.margin) {
            afterKbDone = true;
            recordAfter(true, j, j.magnitude, s);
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
            String inner = j.detail.get();
            String detail = String.format("%s; %d of the last %d knockbacks cut in the air", inner, afterRecent,
                    afterCount);
            b.fail(new Judgement(CheckType.VELOCITY_H, false, off, () -> detail, null, j.acked, j.player, j.name,
                    j.pingNanos), off, s, sink);
        }
    }

    private static boolean clear(MotionView view, double[] box, long acked) {
        return view.clear(box[0], box[1], box[2], box[3], box[4], box[5], acked);
    }

    public boolean hasQueued() {
        synchronized (queue) {
            return !queue.isEmpty();
        }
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

    /** VelocityA, B, C, E and F (VelocityD is the movement engine's: PredictionChecks). */
    public static boolean judges(CheckType type) {
        return type == CheckType.VELOCITY_A || type == CheckType.VELOCITY_B || type == CheckType.VELOCITY_C
                || type == CheckType.VELOCITY_E || type == CheckType.VELOCITY_F || type == CheckType.VELOCITY_H;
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
        throw new IllegalArgumentException(type.id() + " is not a velocity check");
    }

    // ---- state -------------------------------------------------------------------------------------------------

    static final class Pending {
        final long seq;
        final double vx;
        final double vy;
        final double vz;
        double verticalMiss = Double.MAX_VALUE;
        boolean verticalExact;
        double[] verticalBox;
        /** The details' numbers (NaN: none yet); formatted only for a violation. */
        double verticalDy = Double.NaN;
        double horizontalMiss = Double.MAX_VALUE;
        double horizontalTaken = Double.NaN;
        double horizontalH;
        int horizontalAttacks;

        String verticalDetail() {
            return Double.isNaN(verticalDy) ? null : String.format("moved %.3f up of %.3f velocity (%.0f%%)",
                    verticalDy, vy, 100.0D * verticalDy / vy);
        }

        String horizontalDetail() {
            return Double.isNaN(horizontalTaken) ? null : String.format(
                    "moved %.3f along %.3f velocity (%.0f%%, %d attacks)", horizontalTaken, horizontalH,
                    100.0D * horizontalTaken / horizontalH, horizontalAttacks);
        }
        /** Every tick the velocity may have arrived in: miss on both axes, on x, on z, and the two sweeps. */
        int candidates;
        /** Per candidate: miss on both axes, x, z (any input up to the bound), then the exact ones (VelocityF). */
        final double[] candMiss = new double[MAX_CANDIDATES * CAND_VALUES];
        final double[][] candBoxes = new double[MAX_CANDIDATES * 2][];
        /** The candidate started on the ground, standing at the floor position (the exact input needs its block). */
        final boolean[] candGround = new boolean[MAX_CANDIDATES];
        final double[] candFloor = new double[MAX_CANDIDATES * 3];
        /** Main thread: whether each candidate's x and z sweeps were clear. */
        final boolean[] clearX = new boolean[MAX_CANDIDATES];
        final boolean[] clearZ = new boolean[MAX_CANDIDATES];
        boolean horizontalUnknown;

        void candidate(double both, double x, double z, double exactBoth, double exactX, double exactZ,
                       double[] boxX, double[] boxZ, boolean ground, double fx, double fy, double fz) {
            int i = candidates;
            if (i == MAX_CANDIDATES) {
                // Keep the closest ones on both axes.
                int worst = 0;
                for (int k = 1; k < MAX_CANDIDATES; k++) {
                    if (candMiss[k * CAND_VALUES] > candMiss[worst * CAND_VALUES]) {
                        worst = k;
                    }
                }
                if (candMiss[worst * CAND_VALUES] <= both) {
                    return;
                }
                i = worst;
            } else {
                candidates++;
            }
            int k = i * CAND_VALUES;
            candMiss[k] = both;
            candMiss[k + 1] = x;
            candMiss[k + 2] = z;
            candMiss[k + 3] = exactBoth;
            candMiss[k + 4] = exactX;
            candMiss[k + 5] = exactZ;
            candBoxes[i * 2] = boxX;
            candBoxes[i * 2 + 1] = boxZ;
            candGround[i] = ground;
            candFloor[i * 3] = fx;
            candFloor[i * 3 + 1] = fy;
            candFloor[i * 3 + 2] = fz;
        }
        /** Share of the horizontal knockback the best-fitting tick moved along it (NaN before one). */
        double taken = Double.NaN;

        Pending(long seq, double vx, double vy, double vz) {
            this.seq = seq;
            this.vx = vx;
            this.vy = vy;
            this.vz = vz;
        }

        boolean vertical() {
            return vy >= MIN_VERTICAL;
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

    private static final class Judgement {
        final CheckType type;
        final boolean passed;
        final double magnitude;
        /** Formatted only when the judgement becomes a violation. */
        final Supplier<String> detail;
        final double[] box;
        final long acked;
        final UUID player;
        final String name;
        final long pingNanos;
        // VelocityB only; set before the judgement is queued.
        Pending axes;
        /** VelocityH: the knockback whose ticks after this one belongs to. */
        long knockback;

        Judgement(CheckType type, boolean passed, double magnitude, Supplier<String> detail, double[] box, long acked,
                  UUID player, String name, long pingNanos) {
            this.type = type;
            this.passed = passed;
            this.magnitude = magnitude;
            this.detail = detail;
            this.box = box;
            this.acked = acked;
            this.player = player;
            this.name = name;
            this.pingNanos = pingNanos;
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
            double weight = 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT);
            check.failWeighted(j.player, j.name, j.pingNanos, s, sink, weight, magnitude,
                    j.detail == null ? null : j.detail.get());
        }
    }
}
