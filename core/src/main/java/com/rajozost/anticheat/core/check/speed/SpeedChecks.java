package com.rajozost.anticheat.core.check.speed;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.wtap.SprintEchoes;
import com.rajozost.anticheat.core.movement.ClientSpeed;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.geometry.VanillaMath;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * SpeedA and SpeedB for one player: the horizontal part of each client tick's move, checked against what the 1.8.9
 * movement code can produce. See {@code docs/checks/speed.md}.
 *
 * <h2>The model</h2>
 * {@code EntityLivingBase.moveEntityWithHeading} moves by the motion it starts the tick with plus the input
 * ({@code moveFlying}), then multiplies the motion by the friction chosen before the move: 0.6 x 0.91 on a plain floor,
 * 0.91 in the air. So without anything else acting on the player, a tick's displacement is the last displacement
 * times the friction picked from the {@code onGround} reported two packets ago (components under 0.005 zeroed by
 * {@code onLivingUpdate}), plus an input of at most the acceleration picked from the {@code onGround} reported in the
 * last packet: the movement speed attribute times {@code 0.16277136 / (0.6 x 0.91)^3} on the ground (0.13 sprinting,
 * times 1.2 per Speed level), {@code jumpMovementFactor} in the air (0.026 sprinting). {@code moveFlying} scales the
 * keys so that a diagonal never exceeds that length. A sprinting jump ({@code EntityLivingBase.jump}) adds 0.2 along
 * the yaw on top, in the tick that leaves the ground. The rest of the tick's displacement is the residual input.
 *
 * <h2>SpeedA</h2>
 * The residual input is longer than the largest vanilla input. Speed, Bhop, LowHop, Strafe with speed and OnGround
 * speed all add motion every tick; a block can only take some away. A collision clips a component towards zero, so a
 * component that moved less far than its motion in the same direction (or not at all) is not counted: SpeedA judges
 * only what moved further than vanilla, which also lets it judge next to walls.
 *
 * <h2>Sneaking on the ground</h2>
 * {@code Entity.moveEntity} stops a sneaking player at a block edge by shortening the move itself, so the motion is not
 * zeroed: a sneak-clipped tick moves less than its motion and the next tick carries the whole motion. After a move that
 * may have been clipped this way the carried motion is not the displacement times the friction but anything from it
 * up to a bound on the unclipped motion: the bound of the move before it times its friction plus the largest input
 * (0.3 x 0.98 per key while sneaking, at most {@code SNEAK_INPUT} of the walk-or-sprint input), kept per axis.
 *
 * <h2>SpeedB</h2>
 * The residual input points in a direction no keys give. {@code moveFlying} rotates the strafe and forward inputs by
 * the yaw of the same tick, and every vanilla modifier (0.98, sneaking x0.3, an item in use x0.2, the diagonal
 * normalisation) scales both keys alike, so the input lies along one of eight directions 45 degrees apart from the yaw,
 * computed with the client's sine table. Strafe, which turns the motion towards the keys without the friction, and
 * every speed that sets the motion instead of adding to it, leaves the residual off those directions. Judged only
 * where nothing can have clipped the move ({@link MotionView#clear}) and the residual is long enough for its
 * direction to be measured.
 *
 * <h2>What is not judged</h2>
 * Velocity and explosions in the tick they arrive and the next, teleports, riding, creative and spectator, flight,
 * pushes from a player within reach of the boxes, liquids, ice and slime under the feet, a block the client may push
 * the player out of ({@link MotionView#stuck}), positions the client did not send (it moved less than 0.03). Speed effects are taken from the server's {@code S1D}/{@code S1E}; a raised walk
 * speed from a plugin is not known.
 *
 * <h2>Threads</h2>
 * Judgements are made on the network thread and queued; {@link #drain} runs them through the {@link MotionView} and
 * the buffers on the main thread, in order.
 */
public final class SpeedChecks implements PlayerContext.TickListener, PlayerContext.MotionListener {

    /** Rounding in the client's float movement code and the position written as a double. */
    static final double EPSILON = 1.0E-4D;
    /** {@code 0.16277136F / (f4 * f4 * f4)} with {@code f4 = 0.6F * 0.91F}, in float as the client does. */
    static final double GROUND_MULTIPLIER = (double) (0.16277136F / (0.6F * 0.91F * (0.6F * 0.91F) * (0.6F * 0.91F)));
    /** Movement speed attribute while sprinting: 0.1 x (1 + 0.3), as the float the client passes to moveFlying. */
    static final double SPRINT_SPEED = (double) (float) (0.1D * (1.0D + (double) 0.3F));
    /** {@code jumpMovementFactor} while sprinting: 0.02 + 0.02 x 0.3. */
    static final double SPRINT_AIR_ACCEL = (double) (0.02F + 0.02F * 0.3F);
    /** Movement speed attribute while walking, as the float the client passes to moveFlying. */
    static final double WALK_SPEED = (double) 0.1F;
    /** {@code jumpMovementFactor} while not sprinting. */
    static final double WALK_AIR_ACCEL = (double) 0.02F;
    static final double AIR_FRICTION = (double) 0.91F;
    static final double GROUND_FRICTION = (double) (0.6F * 0.91F);
    /** Added along the yaw by a sprinting jump. */
    static final double JUMP_BOOST = (double) 0.2F;
    /**
     * OptiFine's Fast Math sine table (also in Lunar and Badlion): 4096 entries indexed by a truncated cast, so for a
     * negative yaw the angle is off by up to a whole step, 2 pi / 4096 = 1.53e-3 rad, for the jump boost and the eight
     * input directions alike. 2e-3 covers that with float rounding to spare; Strafe is off by whole degrees.
     */
    static final double FAST_MATH_RAD = 2.0E-3D;
    /**
     * SpeedB's angular tolerance for the residual input: Fast Math (above) plus float rounding of the friction and the
     * position. Measured legit residuals stay under 0.1 degrees in the simulator; live servers flagged legit players
     * past the Fast Math bound, so B allows a whole degree. Strafe and Bhop leave the key directions by 10-45 degrees.
     */
    static final double B_TOLERANCE_RAD = Math.toRadians(1.0D);
    /**
     * Ticks not judged after a teleport answer: the client keeps the motion it had before the teleport (an ender pearl
     * thrown while jumping) and may stand partly inside the block it landed against.
     */
    static final int TELEPORT_HOLD = 3;
    /** A sprinting hit multiplies the attacker's motion by 0.6 (see KeepSprintA); a 2nd one only with Knockback. */
    static final double HIT_SLOWDOWN = 0.6D;
    static final int MAX_SLOWDOWNS = 4;
    /** Shortest residual input whose direction SpeedB judges (the slowest vanilla input is about 0.006). */
    static final double MIN_DIRECTED = 0.01D;
    static final int MAX_PENDING = 8;
    static final int MAX_QUEUED = 256;
    static final int SPEED = 1;
    static final double HALF_WIDTH = 0.3D;
    static final double PLAYER_HEIGHT = 1.8D;
    static final double INSET = 0.001D;
    /** Longest input while sneaking, relative to the unsneaked one: 0.3 x 0.98 on both keys, diagonal, not normalised. */
    static final double SNEAK_INPUT = (double) (0.3F * 0.98F) * Math.sqrt(2.0D);
    /** Bound on a motion component the check cannot know (velocity, teleport): more than any vanilla knockback. */
    static final double UNKNOWN_MOTION = 4.0D;
    /** Largest per-tick move along an axis ending at an omitted position (both ends within 0.03 of the last sent). */
    static final double OMITTED_MOVE = 2.0D * SelfState.OMITTED_POSITION_RADIUS;
    /** Excess (blocks) at which a failure gets the full weight of 2. */
    static final double FULL_WEIGHT_AT = 0.05D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Network thread.
    /** Sequences of the unacked velocities and explosions (both change the motion), oldest first; a ring. */
    private final long[] motionSeqs = new long[MAX_PENDING];
    private int motionHead;
    private int motionCount;
    /**
     * Newest sequence that did not fit ({@link #MAX_PENDING} unacked): until it is acked every tick may carry a motion
     * the check cannot place, so none is judged. -1: none.
     */
    private long motionOverflowSeq = -1;
    private int motionHold;
    private int teleportHold;
    /** The client's movement speed attribute: Speed, Slowness and plugin walk speeds arrive with the S20. */
    private final ClientSpeed clientSpeed = new ClientSpeed();
    /**
     * The server's reported echoes of the own flag byte: they set the sprint flag without the modifier (ClientSpeed).
     * Not guessed where the stream does not report them (old traces).
     */
    private final SprintEchoes echoes = new SprintEchoes();
    private boolean lastSprint;
    private long prevTickAcked = -1;

    private boolean hasPrev;
    private double prevX;
    private double prevY;
    private double prevZ;
    private boolean prevExact;
    private boolean prevOnGround;
    private boolean prevUsable;
    private long prevTeleportAnswers;
    private double ppX;
    private double ppZ;
    private double ppY;
    private boolean ppExact;
    private boolean ppOnGround;
    /** The move ending at the previous tick may have been shortened by a sneak at a block edge. */
    private boolean prevSneakClip;
    /** Upper bound per axis on the unclipped motion of the move ending at the previous tick. */
    private double prevBoundX;
    private double prevBoundZ;


    // Main thread.
    private final ArrayDeque<Judgement> queue = new ArrayDeque<>();
    /** Drained judgements for reuse (guarded by {@link #queue}); never more than were once queued at a time. */
    private final ArrayDeque<Judgement> free = new ArrayDeque<>();
    private final Buffer a = new Buffer(CheckType.SPEED_A);
    private final Buffer b = new Buffer(CheckType.SPEED_B);
    private final Buffer c = new Buffer(CheckType.SPEED_C);
    private long judged;
    private long directed;
    private long walked;
    /** The client reported not sprinting at the end of the previous tick. */
    private boolean prevWalking;

    public SpeedChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.SPEED_A || type == CheckType.SPEED_B || type == CheckType.SPEED_C;
    }

    // ---- network thread ----------------------------------------------------------------------------------------

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        pushMotion(player.latency().sentSequence());
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
        // Queued like a velocity: a second explosion within one round trip must not replace the first one's tick.
        pushMotion(player.latency().sentSequence());
    }

    private void pushMotion(long seq) {
        if (motionCount == MAX_PENDING) {
            motionOverflowSeq = seq;
            return;
        }
        motionSeqs[(motionHead + motionCount) % MAX_PENDING] = seq;
        motionCount++;
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        // Speed and Slowness move the 1.8.9 client only through the S20 that follows (ClientSpeed).
        if (effectId == 1) {
            clientSpeed.speedEffect(player.latency().sentSequence(), amplifier + 1);
        }
    }

    @Override
    public void onServerMovementSpeed(PlayerContext player, double base, long[] uuidMost, long[] uuidLeast,
                                      double[] amounts, int[] operations) {
        respawned(player);
        clientSpeed.attributes(player.latency().sentSequence(), base, uuidMost, uuidLeast, amounts, operations);
    }

    @Override
    public void onServerSelfFlags(PlayerContext player, int flags) {
        echoes.onSelfFlags(flags, player.latency().sentSequence());
    }

    private void respawned(PlayerContext player) {
        clientSpeed.respawns(player.respawns(), player.respawnsOnly(), player.lastRespawnSeq(),
                player.latency().sentSequence());
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        respawned(player);
        boolean sprint = self.sprinting();
        boolean reported = player.selfFlagsReported();
        // A stop may be the server's sprint-off echo, which leaves the sprint modifier on, and a start its sprint-on
        // echo, which leaves it off.
        clientSpeed.tick(acked, sprint,
                reported && lastSprint && !sprint && echoes.possible(true, acked, prevTickAcked),
                reported && !lastSprint && sprint && echoes.possibleStart(true, acked, prevTickAcked));
        echoes.tickEnd(sprint, acked);
        lastSprint = sprint;
        prevTickAcked = acked;

        // A velocity or explosion the client may have applied sets the motion of this tick and the next.
        boolean motion = false;
        while (motionCount > 0 && motionSeqs[motionHead] <= acked) {
            motion = true;
            if (motionSeqs[motionHead] < acked) {
                motionHead = (motionHead + 1) % MAX_PENDING;
                motionCount--;
            } else {
                break;
            }
        }
        if (motionOverflowSeq >= 0) {
            motion = true;
            if (motionOverflowSeq < acked) {
                motionOverflowSeq = -1;
            }
        }
        if (motion) {
            motionHold = 2;
        }
        if (player.pendingTeleports() != 0 || player.teleportAnswers() != prevTeleportAnswers) {
            teleportHold = TELEPORT_HOLD;
        }
        // Without the own entity id the player's velocity packets are not known (older traces).
        boolean usable = hasPrev && self.hasPosition() && self.hasLook() && player.selfEntityId() != -1
                && player.pendingTeleports() == 0 && player.teleportAnswers() == prevTeleportAnswers
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !player.riding().possiblyRiding(player.selfEntityId(), acked)
                && !player.possiblyDead(acked)
                && motionHold == 0 && teleportHold == 0;
        if (motionHold > 0) {
            motionHold--;
        }
        if (teleportHold > 0) {
            teleportHold--;
        }

        if (usable && prevUsable && ppExact && prevExact && self.positionExact()) {
            judge(player, self, acked);
        }
        updateBound(self, usable);

        prevUsable = usable;
        ppX = prevX;
        ppY = prevY;
        ppZ = prevZ;
        ppExact = prevExact;
        ppOnGround = prevOnGround;
        hasPrev = self.hasPosition();
        prevX = self.x();
        prevY = self.y();
        prevZ = self.z();
        prevExact = self.positionExact();
        prevOnGround = self.onGround();
        prevTeleportAnswers = player.teleportAnswers();
        prevWalking = self.sprintKnown() && !self.sprinting();
    }

    /**
     * Bounds the unclipped motion of the move ending now. Exact when nothing may have shortened it (a collision zeroes
     * the motion it clips, so the displacement still bounds what is carried); after a possible sneak clip the bound
     * of the move before, times its friction, plus the largest input.
     */
    private void updateBound(SelfState self, boolean usable) {
        boolean clip = hasPrev && prevOnGround && (self.sneaking() || self.sneakChangedWithin(2));
        // An omitted position lies within 0.03 of the last sent one, which SelfState keeps.
        double slack = !hasPrev || !self.positionExact() ? OMITTED_MOVE
                : prevExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS;
        double ax = slack == OMITTED_MOVE ? slack : Math.abs(self.x() - prevX) + slack;
        double az = slack == OMITTED_MOVE ? slack : Math.abs(self.z() - prevZ) + slack;
        if (!clip) {
            prevBoundX = ax;
            prevBoundZ = az;
        } else if (!usable || !prevUsable) {
            prevBoundX = UNKNOWN_MOTION;
            prevBoundZ = UNKNOWN_MOTION;
        } else {
            // Steady sneaking also stops sprinting before the jump (moveForward < 0.8): no jump boost.
            boolean steady = self.sneaking() && !self.sneakChangedWithin(2);
            double input = (double) clientSpeed.maxSprint() * GROUND_MULTIPLIER * (steady ? SNEAK_INPUT : 1.0D)
                    + (steady || !jumped(self) ? 0.0D : JUMP_BOOST);
            double friction = ppOnGround ? GROUND_FRICTION : AIR_FRICTION;
            prevBoundX = Math.max(ax, Math.min(UNKNOWN_MOTION, prevBoundX * friction + input));
            prevBoundZ = Math.max(az, Math.min(UNKNOWN_MOTION, prevBoundZ * friction + input));
        }
        prevSneakClip = clip;
    }

    /**
     * The move may be a jump: it started on the ground and rose, or a block above the head stopped the 0.42 at once
     * ({@code Entity.moveEntity} clips it to 0 and reports not on ground: collided upwards, not downwards; without a
     * jump the -0.0784 of gravity either lands on the floor or falls). The jump boost is added all the same.
     */
    private boolean jumped(SelfState self) {
        return prevOnGround && (self.y() > prevY || (self.y() == prevY && !self.onGround()));
    }


    private void judge(PlayerContext player, SelfState self, long acked) {
        // moveEntityWithHeading picks friction and input from onGround before the move: the previous move's
        // friction from the state reported two ticks ago, this move's input from the previous state.
        double friction = ppOnGround ? GROUND_FRICTION : AIR_FRICTION;
        double fx = (prevX - ppX) * friction;
        double fz = (prevZ - ppZ) * friction;
        // After a possible sneak clip the carried motion lies between the displacement's and the bound's, same sign.
        double loX = fx;
        double hiX = fx;
        double loZ = fz;
        double hiZ = fz;
        if (prevSneakClip) {
            double bx = Math.max(Math.abs(fx), prevBoundX * friction);
            double bz = Math.max(Math.abs(fz), prevBoundZ * friction);
            loX = fx > 0.0D ? fx : -bx;
            hiX = fx < 0.0D ? fx : bx;
            loZ = fz > 0.0D ? fz : -bz;
            hiZ = fz < 0.0D ? fz : bz;
        }
        double dx = self.x() - prevX;
        double dz = self.z() - prevZ;
        double accel = prevOnGround ? (double) clientSpeed.maxSprint() * GROUND_MULTIPLIER : SPRINT_AIR_ACCEL;

        // A jump leaves the ground in this move: only then may a sprinting jump add its boost along the yaw. The
        // sprint flag is not trusted for it: unknown when a trace starts mid-session, and the server's S1C can set it.
        boolean mayBoost = jumped(self);
        float yawRad = self.yaw() * 0.017453292F;
        double jx = -(double) (VanillaMath.sin(yawRad) * 0.2F);
        double jz = (double) (VanillaMath.cos(yawRad) * 0.2F);

        // A vanilla client may hit before it moves (Minecraft.runTick handles the attack key first): a sprinting hit
        // slows the motion before the move. Not knowing whether it was sprinting, the smallest explanation is taken.
        double bestA = Double.MAX_VALUE;
        // SpeedC: without the sprint jump boost, which needs isSprinting() in the jump tick.
        double bestWalk = Double.MAX_VALUE;
        double bestB = Double.MAX_VALUE;
        double bestR = 0.0D;
        double bestExcessB = Double.MAX_VALUE;
        double mx = 0.0D;
        double mz = 0.0D;
        boolean boosted = false;
        double scale = 1.0D;
        for (int k = 0; k <= Math.min(player.movementAttacksThisTick(), MAX_SLOWDOWNS); k++) {
            // zeroSmall maps the range onto one holding every zeroed motion in it.
            double sLoX = zeroSmall(loX * scale);
            double sHiX = zeroSmall(hiX * scale);
            double sLoZ = zeroSmall(loZ * scale);
            double sHiZ = zeroSmall(hiZ * scale);
            for (int boost = 0; boost <= (mayBoost ? 1 : 0); boost++) {
                double bx = boost == 1 ? jx : 0.0D;
                double bz = boost == 1 ? jz : 0.0D;
                // The carried motion in its range nearest to what the move needs.
                double ex = clamp(dx - bx, sLoX, sHiX) + bx;
                double ez = clamp(dz - bz, sLoZ, sHiZ) + bz;
                double rx = dx - ex;
                double rz = dz - ez;
                // SpeedA: a collision clips a component towards zero, and zeroes its motion for the next tick.
                double cx = beyond(dx, ex, boost == 1 ? jx : 0.0D);
                double cz = beyond(dz, ez, boost == 1 ? jz : 0.0D);
                double lengthA = Math.sqrt(cx * cx + cz * cz);
                if (boost == 0) {
                    bestWalk = Math.min(bestWalk, lengthA);
                }
                if (lengthA < bestA) {
                    bestA = lengthA;
                    mx = ex;
                    mz = ez;
                    boosted = boost == 1;
                }
                // SpeedB: the input may be turned by B_TOLERANCE_RAD, the jump boost by Fast Math's FAST_MATH_RAD.
                double r = Math.sqrt(rx * rx + rz * rz);
                double off = offDirection(rx, rz, r, yawRad);
                double excess = off - r * B_TOLERANCE_RAD - (boost == 1 ? JUMP_BOOST * FAST_MATH_RAD : 0.0D);
                if (excess < bestExcessB) {
                    bestExcessB = excess;
                    bestB = off;
                    bestR = r;
                }
            }
            scale *= HIT_SLOWDOWN;
        }
        double excessA = bestA - accel - (boosted ? JUMP_BOOST * FAST_MATH_RAD : 0.0D) - EPSILON;
        // Sneaking on the ground stops the move at a block edge without a block in the box (Entity.moveEntity tests
        // the space one block down) and leaves the motion unclipped: SpeedB cannot tell that from Strafe.
        boolean edgeSneak = prevOnGround && (self.sneaking() || self.sneakChangedWithin(2));
        double excessB = bestR < MIN_DIRECTED || edgeSneak || prevSneakClip ? Double.NaN : bestExcessB - EPSILON;

        double margin = HALF_WIDTH + 0.05D;
        double boxMinX = Math.min(ppX, Math.min(prevX, self.x())) - margin;
        double boxMinY = Math.min(ppY, Math.min(prevY, self.y())) + INSET;
        double boxMinZ = Math.min(ppZ, Math.min(prevZ, self.z())) - margin;
        double boxMaxX = Math.max(ppX, Math.max(prevX, self.x())) + margin;
        double boxMaxY = Math.max(ppY, Math.max(prevY, self.y())) + PLAYER_HEIGHT + 0.05D;
        double boxMaxZ = Math.max(ppZ, Math.max(prevZ, self.z())) + margin;
        // SpeedC: the client said it is not sprinting, so it moved with the walking speed (NoStop/WTap modules send
        // STOP_SPRINTING and keep the sprint motion). EntityPlayerSP.onLivingUpdate sets the sprint state (and with it
        // the speed attribute) before the move and onUpdateWalkingPlayer reports it after, so on the ground the
        // tick's actions show the state the move used. In the air the input is jumpMovementFactor, which
        // EntityPlayer.onLivingUpdate sets after the move: the state the previous tick reported.
        boolean walking = prevOnGround ? self.sprintKnown() && !self.sprinting() : prevWalking;
        // The client may still hold the server's sprint modifier (an S20 or a new entity replaced its own).
        double walkSpeed = clientSpeed.sprintEither(false) ? clientSpeed.maxSprint() : clientSpeed.maxWalk();
        double walkAccel = prevOnGround ? walkSpeed * GROUND_MULTIPLIER : WALK_AIR_ACCEL;
        double excessC = walking ? bestWalk - walkAccel - EPSILON : Double.NaN;
        String detailC = !(excessC > 0.0D) ? null : String.format("moved with input %.4f = x%.2f of walking (%s) "
                + "while not sprinting", bestWalk, bestWalk / walkAccel, prevOnGround ? "ground" : "air");
        String detailA = excessA <= 0.0D ? null : String.format("moved %.3f, vanilla at most %.3f + %.4f input "
                        + "(%s%s, input %.4f = x%.2f)", Math.sqrt(dx * dx + dz * dz), Math.sqrt(mx * mx + mz * mz),
                accel, prevOnGround ? "ground" : "air", boosted ? ", sprint jump" : "", bestA, bestA / accel);
        String detailB = !(excessB > 0.0D) ? null : String.format("input %.4f points %.4f off every key direction "
                + "(%s)", bestR, bestB, prevOnGround ? "ground" : "air");
        Judgement j = obtain();
        double[] box = j.box;
        box[0] = boxMinX;
        box[1] = boxMinY;
        box[2] = boxMinZ;
        box[3] = boxMaxX;
        box[4] = boxMaxY;
        box[5] = boxMaxZ;
        j.set(excessA, excessB, excessC, detailA, detailB, detailC, ppOnGround, prevOnGround, ppX, ppY, ppZ, prevX,
                prevY, prevZ, acked, player.uuid(), player.name(), player.latency().medianRttNanos());
        enqueue(j);
    }

    /**
     * The input along one axis that moving {@code moved} needs beyond what a collision can explain: none if the move
     * may have been clipped towards zero this tick, otherwise the smaller of the input with the expected motion and
     * with the motion a collision in the last tick left ({@code Entity.moveEntity} zeroes it; the jump boost is added
     * after that).
     */
    private static double beyond(double moved, double motion, double boost) {
        if (clipped(moved, motion) || clipped(moved, boost)) {
            return 0.0D;
        }
        double a = moved - motion;
        double b = moved - boost;
        return Math.abs(a) < Math.abs(b) ? a : b;
    }

    /** True if moving {@code moved} instead of {@code motion} along an axis can be a collision's clip. */
    private static boolean clipped(double moved, double motion) {
        return moved == 0.0D || (moved > 0.0D && motion > moved) || (moved < 0.0D && motion < moved);
    }

    /**
     * Distance (blocks) from the residual input to the nearest of the eight key directions of {@code moveFlying} at
     * this yaw; the residual's own length when it points against all of them (never: one is always within 22.5°).
     */
    static double offDirection(double rx, double rz, double length, float yawRad) {
        if (length == 0.0D) {
            return 0.0D;
        }
        float sin = VanillaMath.sin(yawRad);
        float cos = VanillaMath.cos(yawRad);
        double best = length;
        for (int strafe = -1; strafe <= 1; strafe++) {
            for (int forward = -1; forward <= 1; forward++) {
                if (strafe == 0 && forward == 0) {
                    continue;
                }
                double ix = (double) (strafe * cos - forward * sin);
                double iz = (double) (forward * cos + strafe * sin);
                double n = Math.sqrt(ix * ix + iz * iz);
                ix /= n;
                iz /= n;
                double along = rx * ix + rz * iz;
                if (along <= 0.0D) {
                    continue;
                }
                best = Math.min(best, Math.abs(rx * iz - rz * ix));
            }
        }
        return best;
    }

    /** A judgement to fill: a drained one when there is one, so steady movement allocates none. */
    private Judgement obtain() {
        synchronized (queue) {
            Judgement j = free.pollFirst();
            return j != null ? j : new Judgement();
        }
    }

    private void enqueue(Judgement j) {
        synchronized (queue) {
            if (queue.size() == MAX_QUEUED) {
                free.addLast(queue.removeFirst());
            }
            queue.addLast(j);
        }
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    private static double zeroSmall(double v) {
        // EntityLivingBase.onLivingUpdate zeroes motion components under 0.005 before moving.
        return Math.abs(v) < 0.005D ? 0.0D : v;
    }

    // ---- main thread -------------------------------------------------------------------------------------------

    /** Judges the queued ticks against the blocks around the player. Main thread (or the replay thread). */
    public void drain(MotionView view) {
        CheckConfig cfg = config.get();
        CheckSettings sa = cfg.get(CheckType.SPEED_A);
        CheckSettings sb = cfg.get(CheckType.SPEED_B);
        CheckSettings sc = cfg.get(CheckType.SPEED_C);
        Judgement j = null;
        while (true) {
            synchronized (queue) {
                if (j != null) {
                    // Judged: back to the pool (nothing keeps it; a violation copies what it needs).
                    free.addLast(j);
                }
                j = queue.pollFirst();
            }
            if (j == null) {
                return;
            }
            if (!sa.enabled && !sb.enabled && !sc.enabled) {
                continue;
            }
            if (!view.calm(j.box[0], j.box[1], j.box[2], j.box[3], j.box[4], j.box[5], j.acked)
                    || !view.alone(j.box[0], j.box[1], j.box[2], j.box[3], j.box[4], j.box[5])
                    || (j.groundFriction && !view.plainFloor(j.floorX, j.floorY, j.floorZ, j.acked))
                    // Slime scales the motion of a move that ends on it (BlockSlime.onEntityCollidedWithBlock).
                    || (j.onGroundAtStart && !view.plainFloor(j.startX, j.startY, j.startZ, j.acked))
                    || view.stuck(j.startX, j.startY, j.startZ, j.acked)) {
                // Liquid, flight, a slippery floor or a push out of a block may explain it: neither pass nor fail.
                continue;
            }
            judged++;
            if (sa.enabled) {
                a.judge(sa, j.excessA, j.detailA, j);
            }
            if (sc.enabled && !Double.isNaN(j.excessC)) {
                walked++;
                c.judge(sc, j.excessC, j.detailC, j);
            }
            if (sb.enabled && !Double.isNaN(j.excessB)
                    && view.clear(j.box[0], j.box[1], j.box[2], j.box[3], j.box[4], j.box[5], j.acked)) {
                directed++;
                b.judge(sb, j.excessB, j.detailB, j);
            }
        }
    }

    public boolean hasQueued() {
        synchronized (queue) {
            return !queue.isEmpty();
        }
    }

    public double buffer(CheckType type) {
        return buf(type).check.buffer();
    }

    public int violations(CheckType type) {
        return buf(type).check.violations();
    }

    public long failures(CheckType type) {
        return buf(type).check.failures();
    }

    public long passes(CheckType type) {
        return buf(type).passes;
    }

    /** Largest excess of a failed tick (0 without failures). */
    public double maxExcess(CheckType type) {
        return buf(type).maxExcess;
    }

    /** Largest excess of any judged tick, failed or not (negative: always below the limit). */
    public double maxSeen(CheckType type) {
        return buf(type).maxSeen;
    }

    /** Ticks run through {@link #drain} on calm ground (SpeedA). */
    public long judged() {
        return judged;
    }

    /** Ticks SpeedC judged: calm ticks the client moved without sprinting. */
    public long walked() {
        return walked;
    }

    /** Ticks whose direction SpeedB judged. */
    public long directed() {
        return directed;
    }

    private Buffer buf(CheckType type) {
        return type == CheckType.SPEED_B ? b : type == CheckType.SPEED_C ? c : a;
    }

    // ---- state -------------------------------------------------------------------------------------------------

    private final class Buffer {
        final SubCheck check;
        long passes;
        double maxExcess;
        double maxSeen = Double.NEGATIVE_INFINITY;

        Buffer(CheckType type) {
            check = new SubCheck(type);
        }

        void judge(CheckSettings s, double excess, String detail, Judgement j) {
            maxSeen = Math.max(maxSeen, excess);
            if (excess <= 0.0D) {
                passes++;
                check.pass(s);
                return;
            }
            if (excess <= s.margin) {
                // Within the margin: too close to the vanilla limit to tell.
                return;
            }
            maxExcess = Math.max(maxExcess, excess);
            double weight = 1.0D + Math.min(1.0D, excess / FULL_WEIGHT_AT);
            check.failWeighted(j.player, j.name, j.pingNanos, s, sink, weight, excess, detail);
        }
    }

    /** Mutable and pooled: filled on the network thread, judged on the main thread, then reused. */
    private static final class Judgement {
        /** SpeedA: input beyond the vanilla limit (blocks); at most 0 is a pass. */
        double excessA;
        /** SpeedB: distance off the key directions beyond the tolerance; NaN when the input is too short to tell. */
        double excessB;
        /** SpeedC: input beyond walking while the client said it is not sprinting; NaN when it may be sprinting. */
        double excessC;
        String detailA;
        String detailB;
        String detailC;
        final double[] box = new double[6];
        boolean groundFriction;
        /** On the ground where the judged move started: the previous move ended on that floor. */
        boolean onGroundAtStart;
        double floorX;
        double floorY;
        double floorZ;
        /** Position at the start of the judged move, where {@code pushOutOfBlocks} looks. */
        double startX;
        double startY;
        double startZ;
        long acked;
        UUID player;
        String name;
        long pingNanos;

        void set(double excessA, double excessB, double excessC, String detailA, String detailB, String detailC,
                 boolean groundFriction, boolean onGroundAtStart, double floorX, double floorY, double floorZ,
                 double startX, double startY, double startZ, long acked, UUID player, String name, long pingNanos) {
            this.excessA = excessA;
            this.excessB = excessB;
            this.excessC = excessC;
            this.detailA = detailA;
            this.detailB = detailB;
            this.detailC = detailC;
            this.groundFriction = groundFriction;
            this.onGroundAtStart = onGroundAtStart;
            this.floorX = floorX;
            this.floorY = floorY;
            this.floorZ = floorZ;
            this.startX = startX;
            this.startY = startY;
            this.startZ = startZ;
            this.acked = acked;
            this.player = player;
            this.name = name;
            this.pingNanos = pingNanos;
        }
    }
}
