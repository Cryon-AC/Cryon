package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.DoubleIndexMath;
import com.rajozost.anticheat.geometry.FastMath;
import com.rajozost.anticheat.geometry.ModernFastMath;
import com.rajozost.anticheat.geometry.VanillaMath;

/**
 * One 1.8.9 client player's movement for one tick, written from {@code EntityPlayerSP}, {@code EntityPlayer},
 * {@code EntityLivingBase} and {@code Entity} (onEntityUpdate's water handling, onLivingUpdate, moveEntityWithHeading,
 * moveFlying, jump, moveEntity with sneaking at edges and the step, onLanded, onEntityCollidedWithBlock and
 * doBlockCollisions). Float and double arithmetic as in the client, so a legit tick is reproduced to rounding.
 *
 * <p>The state is copied ({@link #copyFrom}) for every input the predictor tries; nothing allocates per tick.
 * {@link #uncertain} is set when the world held something this model does not reproduce exactly (an unknown block, a
 * shape it does not know, a block that would push the player out); the predictor does not judge such a tick.
 */
public final class PlayerPhysics {

    public static final double HALF_WIDTH = (double) (0.6F / 2.0F);
    public static final double HEIGHT = (double) 1.8F;
    static final double STEP_HEIGHT = (double) 0.6F;
    /** 1.7.10's {@code EntityPlayer.stepHeight}. */
    static final double LEGACY_STEP_HEIGHT = (double) 0.5F;
    static final float SPEED_IN_AIR = 0.02F;
    static final float JUMP_MOTION = 0.42F;
    static final double DRAG = 0.9800000190734863D;

    // ---- state (what the client keeps between ticks) ----------------------------------------------------------------
    public double x;
    public double y;
    public double z;
    public double motionX;
    public double motionY;
    public double motionZ;
    public boolean onGround;
    public boolean collidedHorizontally;
    /** With {@link #collidedHorizontally}: how much of the wanted horizontal move a wall took (largest axis). */
    public double clipH;
    public boolean inWeb;
    public int jumpTicks;
    // ---- per-tick facts the server knows -------------------------------------------------------------------------
    public float yaw;
    public boolean sprinting;
    /**
     * The sprint state {@code jumpMovementFactor} was set from: {@code EntityPlayer.onLivingUpdate} sets it after the
     * move ({@code super.onLivingUpdate()} comes first), so a tick in the air accelerates by the previous tick's sprint.
     */
    public boolean airSprinting;
    public boolean sneaking;
    /** {@code getAIMoveSpeed()}: the movement speed attribute value as a float (sprint modifier included). */
    public float moveSpeed = 0.1F;
    /** Jump Boost amplifier + 1, 0 without; negative for 128-255 (the S1D amplifier is a signed byte). */
    public int jumpBoost;
    /** Depth Strider: the highest level on any armor piece ({@code EnchantmentHelper.getDepthStriderModifier}), 0-3. */
    public int depthStrider;
    /** {@code capabilities.isFlying} during this tick's move. */
    public boolean flying;
    /** {@code capabilities.getFlySpeed()}. */
    public float flySpeed = 0.05F;
    /**
     * The client's own flight toggle in this tick, before the move ({@code EntityPlayerSP.onLivingUpdate}'s double
     * tap): 0 none, {@link #TOGGLE_START} it started flying, {@link #TOGGLE_STOP} it stopped. The water test at the
     * tick's start ({@code onEntityUpdate}) ran before it, with the flight the tick began with: a flying player is not
     * pushed by the flow ({@code EntityPlayer.isPushedByWater}).
     */
    public int flyToggle;
    public static final int TOGGLE_START = 1;
    public static final int TOGGLE_STOP = 2;
    // ---- results of the last tick -----------------------------------------------------------------------------------
    public boolean inWater;
    public boolean inLava;
    public boolean onLadder;
    /** The jump key this tick (1.14+ climbs with it, {@code LivingEntity.jumping}). */
    private boolean jumpKey;
    public boolean uncertain;
    /**
     * {@link #uncertain} before the move: a block not known decides its motion (a flow, the friction, a ladder), not only
     * what stops it.
     */
    boolean unsureMotion;
    /**
     * The move stopped vertically on slime, which turns a fall around (as fast as it was) and leaves a lift as it is:
     * the position does not show that motion.
     */
    public boolean bounced;
    /** The move asked for this tick (after sneaking at an edge) and how it was changed by blocks. */
    public double wantedX;
    public double wantedY;
    public double wantedZ;
    /**
     * The horizontal length of the last move before anything shortened it (cobweb, sneaking at an edge, blocks): no
     * collision, step or edge moves the player farther than this along the ground.
     */
    public double freeH;
    /**
     * A horizontal component was clipped, the step was taken (also one that ended lower: a knockback up from the ground
     * ducks under a ceiling's edge), or sneaking held the player at an edge.
     */
    public boolean bumped;
    /** Sneaking held the player at an edge: the move no longer shows the motion along that axis. */
    public boolean edged;
    /** {@link #bumped} only because a fall was stopped by the floor (no step tried, no wall, no edge). */
    public boolean floorOnly;
    /**
     * Flying into a ceiling, or on a ladder that clamped the vertical move (below -0.15, or below 0 sneaking): the
     * position no longer shows the vertical motion, which goes on ({@code EntityPlayer.moveEntityWithHeading} keeps 0.6
     * of the motion from before the move).
     */
    public boolean ceilingHeld;
    // ---- predictor controls -----------------------------------------------------------------------------------------
    /** Vanilla's sine table. */
    public static final int TRIG_VANILLA = 0;
    /** OptiFine 1.8's Fast Math table (Badlion and OptiFine with the option on). */
    public static final int TRIG_FAST = 1;
    /** The newer OptiFine Fast Math table (Lunar). */
    public static final int TRIG_MODERN = 2;
    /** The sine table the client uses: {@link #TRIG_VANILLA}, {@link #TRIG_FAST} or {@link #TRIG_MODERN}. */
    public int trig;
    /**
     * A 1.7.10 client (ViaRewind), from the world ({@link BlockStates#legacy}): step height 0.5, one step variant that
     * steps down by the full height, no step while sneaking in the air ({@code ySize} gate).
     */
    public boolean legacy;
    /**
     * 1.7.10 only ({@link #legacy}): {@code Entity.ySize} at the end of the last move. {@code EntityPlayerSP} raises it
     * to 0.2 while the sneak key is held and {@code moveEntity} multiplies it by 0.4 first, so it is 0.08 after a
     * sneaking tick and falls by 0.4 a tick after. The step needs it below 0.05 (or sneaking on the ground), and the
     * eye ({@code posY = minY + 1.62 - ySize}) shifts the liquid exit test. A teleport sets it to 0.
     */
    public float ySize;
    /** 1.7.10's {@code EntityPlayer.yOffset}: {@code posY} is this far above the feet (less {@link #ySize}). */
    private static final float EYE_1_7 = 1.62F;
    /** {@link #ySize} where this tick's {@code posY} was computed (the last move's end). */
    private float ySizeAtPosY;
    /**
     * The box is the client's own to the ulp on this axis: {@code setPosition} rebuilt it from {@link #boxX},
     * {@link #boxY}, {@link #boxZ} at a teleport (+- 0.3F, + 1.8F), and it has not moved along the axis since. A block it
     * overlaps by an ulp is one {@code calculateXOffset}, {@code calculateYOffset} and {@code calculateZOffset} ignore,
     * for as long as it stands there: compared without {@link #TOUCH}. 1.13+ clips within 1E-7 either way.
     */
    private boolean exactX;
    private boolean exactY;
    private boolean exactZ;
    private double boxX;
    private double boxY;
    private double boxZ;
    /**
     * The last move was clipped to a face so near the world's zero on this axis that the clip may have rounded past it:
     * {@code box + (face - box)} is an ulp off the face when the box came from farther out than the face lies (from
     * 0.19 to -0.0625: -0.06250000000000003), and {@code calculateXOffset} and {@code calculateZOffset} ignore a face
     * the box is past. Until the player moves along the axis. Up to 1.12 (1.13+ clips within 1E-7).
     */
    private boolean slipX;
    private boolean slipZ;
    /** The axes on which the next move's hit is the other one than its own box says ({@link #grazes}). */
    int grazed;
    /** Takes the box to be past the faces it touches on this axis ({@link #slipX}). Input of the next tick. */
    boolean pastX;
    boolean pastZ;
    /**
     * The client's protocol ({@code Protocols}), from the view {@link #tick} reads ({@link BlockStates#protocol}): 1.9+
     * clients move by their release's code (version branches, {@code docs/CLIENT-1.9.md}).
     */
    public int protocol = Protocols.V1_8;
    /**
     * 1.14+: the crouching pose of the end of the last tick ({@code Player.updatePlayerPose}: the shift key then), which
     * slows this tick's input ({@code isMovingSlowly}); the shift key itself ({@link #sneaking}) holds at edges.
     */
    public boolean crouched;
    /** Fall distance as the client counts it (float), NaN not known. 1.16.2+ holds a sneak at an edge in the air. */
    public float fallDistance = Float.NaN;
    /** Added to the motion right before the move: the predictor's correction to the position the client sent. */
    public double corrX;
    public double corrY;
    public double corrZ;

    private final BoxList boxes = new BoxList();

    public void copyFrom(PlayerPhysics o) {
        x = o.x;
        y = o.y;
        z = o.z;
        motionX = o.motionX;
        motionY = o.motionY;
        motionZ = o.motionZ;
        onGround = o.onGround;
        collidedHorizontally = o.collidedHorizontally;
        clipH = o.clipH;
        inWeb = o.inWeb;
        jumpTicks = o.jumpTicks;
        yaw = o.yaw;
        sprinting = o.sprinting;
        airSprinting = o.airSprinting;
        sneaking = o.sneaking;
        moveSpeed = o.moveSpeed;
        jumpBoost = o.jumpBoost;
        depthStrider = o.depthStrider;
        otherMotionY = o.otherMotionY;
        flying = o.flying;
        flySpeed = o.flySpeed;
        flyToggle = o.flyToggle;
        inWater = o.inWater;
        inLava = o.inLava;
        onLadder = o.onLadder;
        uncertain = o.uncertain;
        unsureMotion = o.unsureMotion;
        bounced = o.bounced;
        wantedX = o.wantedX;
        wantedY = o.wantedY;
        wantedZ = o.wantedZ;
        freeH = o.freeH;
        bumped = o.bumped;
        edged = o.edged;
        floorOnly = o.floorOnly;
        ceilingHeld = o.ceilingHeld;
        trig = o.trig;
        legacy = o.legacy;
        ySize = o.ySize;
        exactX = o.exactX;
        exactY = o.exactY;
        exactZ = o.exactZ;
        boxX = o.boxX;
        boxY = o.boxY;
        boxZ = o.boxZ;
        slipX = o.slipX;
        slipZ = o.slipZ;
        pastX = o.pastX;
        pastZ = o.pastZ;
        grazed = o.grazed;
        protocol = o.protocol;
        crouched = o.crouched;
        fallDistance = o.fallDistance;
        corrX = o.corrX;
        corrY = o.corrY;
        corrZ = o.corrZ;
    }

    /**
     * One client tick. {@code forward} and {@code strafe} are the keys (-1, 0, 1), {@code jump} the jump key,
     * {@code usingItem} an item in use (sword block, eating, bow).
     */
    public void tick(BlockStates w, int forward, int strafe, boolean jump, boolean usingItem) {
        legacy = w.legacy();
        protocol = w.protocol();
        jumpKey = jump;
        boolean modern = Protocols.newerThan18(protocol);
        uncertain = false;
        cut = false;
        bounced = false;
        bumped = false;
        edged = false;
        floorOnly = false;
        ceilingHeld = false;
        // Entity.onEntityUpdate: handleWaterMovement (also pushes along the flow, unless the flight the tick began
        // with holds the player: EntityPlayer.isPushedByWater).
        boolean flewBefore = flyToggle == 0 ? flying : flyToggle == TOGGLE_STOP;
        if (recalled) {
            again();
        } else {
            lookAround(w, modern, !flewBefore);
        }
        ySizeAtPosY = ySize;
        if (legacy && sneaking && ySize < 0.2F) {
            // 1.7.10 EntityPlayerSP.onLivingUpdate.
            ySize = 0.2F;
        }
        if (flying && modern) {
            // 1.9+ flight is not modelled (abilities, the pose, the 1.14+ input).
            uncertain = true;
        }
        if (flying) {
            // EntityPlayerSP.onLivingUpdate, before super.onLivingUpdate (so before the 0.005 cut). 1.7.10: a fixed
            // 0.15 (double), whatever the fly speed.
            double fly = legacy ? 0.15D : (double) (flySpeed * 3.0F);
            if (sneaking) {
                motionY -= fly;
            }
            if (jump) {
                motionY += fly;
            }
        }
        // EntityLivingBase.onLivingUpdate
        if (jumpTicks > 0) {
            jumpTicks--;
        }
        if (!modern) {
            if (Math.abs(motionX) < 0.005D) {
                motionX = 0.0D;
            }
            if (Math.abs(motionY) < 0.005D) {
                motionY = 0.0D;
            }
            if (Math.abs(motionZ) < 0.005D) {
                motionZ = 0.0D;
            }
        } else {
            // LivingEntity.aiStep: 0.003 per axis; 1.21.5+ zeroes x and z together by the horizontal length.
            if (Protocols.horizontalCutoffByLength(protocol)) {
                if (motionX * motionX + motionZ * motionZ < 9.0E-6D) {
                    motionX = 0.0D;
                    motionZ = 0.0D;
                }
            } else {
                if (Math.abs(motionX) < 0.003D) {
                    motionX = 0.0D;
                }
                if (Math.abs(motionZ) < 0.003D) {
                    motionZ = 0.0D;
                }
            }
            if (Math.abs(motionY) < 0.003D) {
                motionY = 0.0D;
            }
        }
        // MovementInputFromOptions + EntityPlayerSP.onLivingUpdate (sneak x0.3, item in use x0.2). 1.14+: the sneak
        // slowdown follows the last tick's pose (crouched).
        float moveStrafe = strafe;
        float moveForward = forward;
        boolean slow = Protocols.sneakSlowsByPose(protocol) ? crouched : sneaking;
        if (Protocols.squareInput(protocol)) {
            squareInput(strafe, forward, usingItem, slow);
            moveStrafe = inStrafe;
            moveForward = inForward;
        } else if (slow) {
            moveStrafe = (float) ((double) moveStrafe * 0.3D);
            moveForward = (float) ((double) moveForward * 0.3D);
        }
        if (usingItem && !Protocols.squareInput(protocol)) {
            moveStrafe *= 0.2F;
            moveForward *= 0.2F;
        }
        if (jump) {
            if (inWater) {
                motionY += 0.03999999910593033D;
            } else if (inLava()) {
                motionY += 0.03999999910593033D;
            } else if (onGround && jumpTicks == 0) {
                jump();
                jumpTicks = 10;
            }
        } else {
            jumpTicks = 0;
        }
        if (!Protocols.squareInput(protocol)) {
            moveStrafe *= 0.98F;
            moveForward *= 0.98F;
        }
        if (flying) {
            // EntityPlayer.moveEntityWithHeading: the vertical motion after the move is the one before it x 0.6,
            // whatever the move, the liquid or the gravity did to it (the correction is part of the motion before).
            double d3 = motionY;
            moveWithHeading(w, moveStrafe, moveForward);
            motionY = (d3 + corrY) * 0.6D;
        } else {
            moveWithHeading(w, moveStrafe, moveForward);
        }
    }

    /** Water (and its push along the flow), lava and the push out of blocks where the tick starts. */
    private void lookAround(BlockStates w, boolean modern, boolean pushed) {
        inWater = handleWater(w, pushed);
        outX = Double.NaN;
        outZ = Double.NaN;
        if (recalls) {
            aroundFlows = flows;
            aroundFlowX = flowedX;
            aroundFlowY = flowedY;
            aroundFlowZ = flowedZ;
        }
        if (modern) {
            // 1.9+ push out with their own rules (1.14: moveTowardsClosestSpace): not played, a push is uncertain.
            pushOutModern(w);
        } else {
            // EntityPlayerSP.onLivingUpdate pushes the player out of normal cubes at four points.
            pushOut(w, x - PUSH_OFFSET, z + PUSH_OFFSET);
            pushOut(w, x - PUSH_OFFSET, z - PUSH_OFFSET);
            pushOut(w, x + PUSH_OFFSET, z - PUSH_OFFSET);
            pushOut(w, x + PUSH_OFFSET, z + PUSH_OFFSET);
        }
        if (recalls) {
            aroundWater = inWater;
            aroundLava = inLava;
            aroundUnsure = uncertain;
            recalled = true;
        }
    }

    /** {@link #lookAround} of another input from the same start. */
    private void again() {
        inWater = aroundWater;
        inLava = aroundLava;
        uncertain = aroundUnsure;
        if (aroundFlows) {
            motionX += aroundFlowX;
            motionY += aroundFlowY;
            motionZ += aroundFlowZ;
        }
        if (!Double.isNaN(outX)) {
            motionX = outX;
        }
        if (!Double.isNaN(outZ)) {
            motionZ = outZ;
        }
    }

    /**
     * The next ticks all start in the same place among the same blocks (only their motion, keys and flags differ): what
     * the blocks there do before the move is looked up once. Until {@link #forget}.
     */
    void recall() {
        forget();
        recalls = true;
    }

    void forget() {
        recalls = false;
        recalled = false;
        aroundSlip = Float.NaN;
        aroundLadder = -1;
    }

    private boolean recalls;
    private boolean recalled;
    private boolean aroundWater;
    private boolean aroundLava;
    private boolean aroundUnsure;
    private boolean aroundFlows;
    private double aroundFlowX;
    private double aroundFlowY;
    private double aroundFlowZ;
    /** The motion {@link #pushOut} set, NaN: none. */
    private double outX;
    private double outZ;
    /** NaN and -1: not looked up yet. */
    private float aroundSlip = Float.NaN;
    private boolean aroundSlipUnsure;
    private int aroundLadder = -1;
    private boolean aroundLadderUnsure;

    /** {@link #slipperiness(BlockStates)} where the tick starts. */
    private float startSlip(BlockStates w) {
        if (aroundSlip == aroundSlip) {
            uncertain |= aroundSlipUnsure;
            return aroundSlip;
        }
        boolean before = uncertain;
        uncertain = false;
        float slip = slipperiness(w);
        if (recalls) {
            aroundSlip = slip;
            aroundSlipUnsure = uncertain;
        }
        uncertain |= before;
        return slip;
    }

    /** {@link #onLadder(BlockStates)} where the tick starts. */
    private boolean startLadder(BlockStates w) {
        if (aroundLadder >= 0) {
            uncertain |= aroundLadderUnsure;
            return aroundLadder == 1;
        }
        boolean before = uncertain;
        uncertain = false;
        boolean ladder = onLadder(w);
        if (recalls) {
            aroundLadder = ladder ? 1 : 0;
            aroundLadderUnsure = uncertain;
        }
        uncertain |= before;
        return ladder;
    }

    /**
     * {@code Entity.moveEntity} by a piston between two ticks ({@code TileEntityPiston.updatePushedObjects}, after the
     * player's own move): collisions, the step, the sneak edge, a cobweb's slowdown; a clipped axis stops its motion,
     * and the on-ground and the block collisions are those of this move. Sets {@link #uncertain} on an unknown block.
     */
    public void push(BlockStates w, double dx, double dy, double dz) {
        legacy = w.legacy();
        protocol = w.protocol();
        moveAny(w, dx, dy, dz);
    }

    /** {@code Entity.move} of the client's release. */
    private void moveAny(BlockStates w, double dx, double dy, double dz) {
        if (Protocols.modernCollision(protocol)) {
            moveModern(w, dx, dy, dz);
        } else {
            move(w, dx, dy, dz);
        }
    }

    private void jump() {
        if (protocol >= Protocols.V1_14) {
            // LivingEntity.jumpFromGround: the power in float; 1.20.5+ no jump without power, 1.21.2+ keeps a faster
            // upward motion.
            float f = JUMP_MOTION;
            if (jumpBoost != 0) {
                f += 0.1F * (float) jumpBoost;
            }
            if (protocol >= Protocols.V1_20_5 && f <= 1.0E-5F) {
                return;
            }
            motionY = protocol >= Protocols.V1_21_2 ? Math.max((double) f, motionY) : (double) f;
        } else {
            motionY = (double) JUMP_MOTION;
            if (jumpBoost != 0) {
                motionY += (double) ((float) jumpBoost * 0.1F);
            }
        }
        if (sprinting) {
            float f = yaw * 0.017453292F;
            if (protocol >= Protocols.V1_20_5) {
                motionX += (double) (-sin(f)) * 0.2D;
                motionZ += (double) cos(f) * 0.2D;
            } else {
                motionX -= (double) (sin(f) * 0.2F);
                motionZ += (double) (cos(f) * 0.2F);
            }
        }
    }

    /**
     * The y offset of the liquid exit test, {@code motionY + 0.6F - posY + d} ({@code d}: {@code posY} before the
     * move). 1.8's {@code posY} is the feet; 1.7.10's is the eye, {@code minY + 1.62F - ySize}, with the ySize of each
     * move's end.
     */
    private double exitY(double y0) {
        if (!legacy) {
            return motionY + 0.6000000238418579D - y + y0;
        }
        double posY = y + (double) EYE_1_7 - (double) ySize;
        double d = y0 + (double) EYE_1_7 - (double) ySizeAtPosY;
        return motionY + 0.6000000238418579D - posY + d;
    }

    /** {@code moveEntityWithHeading}: a liquid lifts a player against a wall out of it. */
    static final double LIFT = 0.30000001192092896D;
    /**
     * The vertical motion the last tick would have left had the lift after the move gone the other way: in a liquid
     * ({@link #LIFT}, {@link #inWater} or {@link #inLava} at its start) or, where it ends on a ladder or vine, the climb.
     */
    double otherMotionY;

    /** The tick moved in a liquid (a start just reached knows it only from its own tick), lifted at a wall or not. */
    boolean movedInLiquid() {
        return otherMotionY == LIFT || motionY == LIFT;
    }

    private void moveWithHeading(BlockStates w, float strafe, float forward) {
        // EntityLivingBase.moveEntityWithHeading: a flying player takes neither liquid branch (isInWater still holds).
        if (inWater && !flying) {
            double y0 = y;
            float f1 = 0.8F;
            float f2 = 0.02F;
            float f3 = (float) Math.min(3, depthStrider);
            if (!onGround) {
                f3 *= 0.5F;
            }
            if (f3 > 0.0F) {
                f1 += (0.54600006F - f1) * f3 / 3.0F;
                f2 += (moveSpeed * 1.0F - f2) * f3 / 3.0F;
            }
            moveFlying(strafe, forward, f2);
            correct();
            move(w, motionX, motionY, motionZ);
            motionX *= (double) f1;
            motionY *= 0.800000011920929D;
            motionZ *= (double) f1;
            motionY -= 0.02D;
            otherMotionY = LIFT;
            if (collidedHorizontally && offsetFree(w, motionX, exitY(y0), motionZ)) {
                otherMotionY = motionY;
                motionY = LIFT;
            }
            return;
        }
        if (inLava() && !flying) {
            double y0 = y;
            moveFlying(strafe, forward, 0.02F);
            correct();
            move(w, motionX, motionY, motionZ);
            motionX *= 0.5D;
            motionY *= 0.5D;
            motionZ *= 0.5D;
            motionY -= 0.02D;
            otherMotionY = LIFT;
            if (collidedHorizontally && offsetFree(w, motionX, exitY(y0), motionZ)) {
                otherMotionY = motionY;
                motionY = LIFT;
            }
            return;
        }
        float f4 = 0.91F;
        float slip = 0.6F;
        if (onGround) {
            slip = startSlip(w);
            f4 = slip * 0.91F;
        }
        float f = Protocols.newerThan18(protocol) ? Protocols.groundAcceleration(protocol, slip)
                : 0.16277136F / (f4 * f4 * f4);
        float f5;
        if (onGround) {
            f5 = moveSpeed * f;
        } else {
            f5 = jumpMovementFactor();
        }
        moveFlying(strafe, forward, f5);
        // moveEntityWithHeading reads the same block's friction again here.
        onLadder = startLadder(w);
        boolean ladderHeld = false;
        if (onLadder) {
            float f6 = 0.15F;
            motionX = clamp(motionX, -f6, f6);
            motionZ = clamp(motionZ, -f6, f6);
            double free = motionY;
            // 1.14+ handleOnClimbable: Math.max(y, (double) -0.15F); before, -0.15D. The fall is cleared (1.9+ reads
            // it at edges from 1.16.2).
            double down = protocol >= Protocols.V1_14 ? (double) -0.15F : -0.15D;
            if (motionY < down) {
                motionY = down;
            }
            if (sneaking && motionY < 0.0D) {
                motionY = 0.0D;
            }
            if (Protocols.newerThan18(protocol)) {
                fallDistance = 0.0F;
            }
            ladderHeld = flying && motionY != free;
        }
        correct();
        moveAny(w, motionX, motionY, motionZ);
        if (ladderHeld) {
            // Flying, the move took the clamped motion but the flight keeps 0.6 of the one before it: as a ceiling.
            bumped = true;
            ceilingHeld = true;
        }
        // 1.14+: (horizontalCollision || jumping) && onClimbable(); before, the wall only.
        double other = 0.2D;
        if ((collidedHorizontally || jumpKey && protocol >= Protocols.V1_14) && onLadder(w)) {
            other = motionY;
            motionY = 0.2D;
        }
        otherMotionY = (other - 0.08D) * DRAG;
        // The client sinks at 0.1 instead when the chunk at ((int) posX, (int) posZ) is not loaded on it
        // (moveEntityWithHeading, isRemote). Truncation, not floor: for a negative coordinate just below a chunk edge
        // that is the neighbouring chunk, which the moves read nowhere else.
        int cx = (int) x;
        int cz = (int) z;
        // 1.16.4+ ClientLevel.hasChunk is always true: the same branch is never taken, the player falls. Between 1.13 and
        // 1.16.3 not read: not judged.
        if (protocol < Protocols.V1_16_4 && !w.columnLoaded(cx, cz)) {
            uncertain |= protocol >= Protocols.V1_13;
            motionY = y > 0.0D ? -0.1D : 0.0D;
        } else {
            if ((cx >> 4 != floor(x) >> 4 || cz >> 4 != floor(z) >> 4)
                    && w.state(cx, floor(y), cz) == BlockStates.UNKNOWN) {
                uncertain = true;
            }
            motionY -= 0.08D;
        }
        motionY *= DRAG;
        motionX *= (double) f4;
        motionZ *= (double) f4;
    }

    private void correct() {
        motionX += corrX;
        motionY += corrY;
        motionZ += corrZ;
    }

    private float sin(float f) {
        if (trig == TRIG_VANILLA) {
            return protocol >= Protocols.V1_21_11 ? DoubleIndexMath.sin(f) : VanillaMath.sin(f);
        }
        return trig == TRIG_FAST ? FastMath.sin(f) : ModernFastMath.sin(f);
    }

    private float cos(float f) {
        if (trig == TRIG_VANILLA) {
            return protocol >= Protocols.V1_21_11 ? DoubleIndexMath.cos(f) : VanillaMath.cos(f);
        }
        return trig == TRIG_FAST ? FastMath.cos(f) : ModernFastMath.cos(f);
    }

    /** {@code (double) this.width * 0.35D}. */
    private static final double PUSH_OFFSET = (double) 0.6F * 0.35D;

    /**
     * {@code EntityPlayerSP.pushOutOfBlocks} at one point (feet + 0.5): if the cell or the one above holds a normal
     * cube, the motion towards the nearest open neighbour (west, east, north, south) becomes 0.1.
     */
    private void pushOut(BlockStates w, double px, double pz) {
        int bx = floor(px);
        int by = floor(y + 0.5D);
        int bz = floor(pz);
        int open = openSpace(w, bx, by, bz);
        if (open != 0) {
            return; // open, or not known (uncertain is set)
        }
        double d0 = px - (double) bx;
        double d1 = pz - (double) bz;
        int side = -1;
        double d2 = 9999.0D;
        // Each neighbour is looked at only if the earlier tests did not already rule it out by distance; vanilla
        // evaluates isOpenBlockSpace first, so a neighbour that is not known makes the push unknown.
        int o = openSpace(w, bx - 1, by, bz);
        if (o == 1 && d0 < d2) {
            d2 = d0;
            side = 0;
        }
        o = openSpace(w, bx + 1, by, bz);
        if (o == 1 && 1.0D - d0 < d2) {
            d2 = 1.0D - d0;
            side = 1;
        }
        o = openSpace(w, bx, by, bz - 1);
        if (o == 1 && d1 < d2) {
            d2 = d1;
            side = 4;
        }
        o = openSpace(w, bx, by, bz + 1);
        if (o == 1 && 1.0D - d1 < d2) {
            side = 5;
        }
        float f = 0.1F;
        if (side == 0) {
            motionX = outX = (double) (-f);
        } else if (side == 1) {
            motionX = outX = (double) f;
        } else if (side == 4) {
            motionZ = outZ = (double) (-f);
        } else if (side == 5) {
            motionZ = outZ = (double) f;
        }
    }

    /**
     * {@code EntityPlayerSP.isOpenBlockSpace}: 1 if neither the cell nor the one above is a normal cube, 0 if one is,
     * -1 if not known (and the tick is uncertain).
     */
    private int openSpace(BlockStates w, int bx, int by, int bz) {
        int s = w.state(bx, by, bz);
        int a = w.state(bx, by + 1, bz);
        if (s == BlockStates.UNKNOWN || a == BlockStates.UNKNOWN || !openKnown(s >>> 4) || !openKnown(a >>> 4)) {
            uncertain = true;
            return -1;
        }
        return s >>> 4 != 36 && BlockShapes.normalCube(s >>> 4) || a >>> 4 != 36 && BlockShapes.normalCube(a >>> 4) ? 0 : 1;
    }

    /** A moving piston block (36) is never a normal cube ({@code isFullCube} false), with or without its box. */
    private static boolean openKnown(int id) {
        return id == 36 || BlockShapes.known(id);
    }

    private float jumpMovementFactor() {
        if (flying) {
            // EntityPlayer.moveEntityWithHeading: the fly speed, doubled by this tick's sprint (1.7.10: not doubled).
            return legacy ? flySpeed : flySpeed * (float) (sprinting ? 2 : 1);
        }
        if (Protocols.newerThan18(protocol)) {
            return Protocols.airSpeed(protocol, sprinting, airSprinting);
        }
        float f = SPEED_IN_AIR;
        if (airSprinting) {
            f = (float) ((double) f + (double) SPEED_IN_AIR * 0.3D);
        }
        return f;
    }

    private void moveFlying(float strafe, float forward, float friction) {
        if (Protocols.doubleInput(protocol)) {
            // 1.14+ Entity.getInputVector: doubles, normalised only past length 1 (before 1.17 by a float length).
            double s = strafe;
            double fw = forward;
            double lsq = s * s + fw * fw;
            if (lsq < 1.0E-7D) {
                return;
            }
            if (lsq > 1.0D) {
                double len = protocol >= Protocols.V1_17 ? Math.sqrt(lsq) : (double) (float) Math.sqrt(lsq);
                if (len < 1.0E-4D) {
                    return;
                }
                s /= len;
                fw /= len;
            }
            s *= (double) friction;
            fw *= (double) friction;
            float rad = yaw * 0.017453292F;
            float f1 = sin(rad);
            float f2 = cos(rad);
            motionX += s * (double) f2 - fw * (double) f1;
            motionZ += fw * (double) f2 + s * (double) f1;
            return;
        }
        float f = strafe * strafe + forward * forward;
        if (f >= 1.0E-4F) {
            f = (float) Math.sqrt((double) f);
            if (f < 1.0F) {
                f = 1.0F;
            }
            f = friction / f;
            strafe *= f;
            forward *= f;
            // 1.9+: Mth.DEG_TO_RAD (0.017453292F) instead of (float) PI / 180.
            float rad = Protocols.newerThan18(protocol) ? yaw * 0.017453292F : yaw * (float) Math.PI / 180.0F;
            float f1 = sin(rad);
            float f2 = cos(rad);
            motionX += (double) (strafe * f2 - forward * f1);
            motionZ += (double) (forward * f2 + strafe * f1);
        }
    }

    // ---- Entity.moveEntity ------------------------------------------------------------------------------------------

    private double bMinX;
    private double bMinY;
    private double bMinZ;
    private double bMaxX;
    private double bMaxY;
    private double bMaxZ;
    /** How far a block may reach into the box, per axis, and still only touch it ({@link #box}). */
    private double marginX;
    private double marginY;
    private double marginZ;

    /** A teleport set this position ({@code Entity.setPosition}): {@link #exactX}. */
    public void placed() {
        exactX = true;
        exactY = true;
        exactZ = true;
        slipX = false;
        slipZ = false;
        boxX = x;
        boxY = y;
        boxZ = z;
    }

    /** Whether the client's box may be an ulp past a face it touches: bit 0 along x, bit 1 along z. */
    int slips() {
        return (slipX ? 1 : 0) | (slipZ ? 2 : 0);
    }

    /** Whether a move of {@code d} that clipped the box to {@code edge} may have rounded past it. */
    private static boolean slipped(double d, double edge) {
        return Math.abs(edge) > TOUCH && Math.getExponent(d) >= Math.getExponent(edge);
    }

    private void box() {
        if (exactX || exactY || exactZ || pastX || pastZ) {
            clientBox();
            return;
        }
        bMinX = x - HALF_WIDTH;
        bMinY = y;
        bMinZ = z - HALF_WIDTH;
        bMaxX = x + HALF_WIDTH;
        bMaxY = y + HEIGHT;
        bMaxZ = z + HALF_WIDTH;
        marginX = TOUCH;
        marginY = protocol < Protocols.V1_13 ? TOUCH_Y : TOUCH;
        marginZ = TOUCH;
    }

    /** {@link #box} where the client's own is known to the ulp on an axis, or taken to be past a face. */
    private void clientBox() {
        boolean rebuilt = protocol < Protocols.V1_13;
        exactX = exactX && rebuilt && Math.abs(x - boxX) <= TOUCH;
        exactY = exactY && rebuilt && Math.abs(y - boxY) <= TOUCH;
        exactZ = exactZ && rebuilt && Math.abs(z - boxZ) <= TOUCH;
        // The position is the middle of the box, which can be an ulp from the one it was built from.
        double cx = exactX ? boxX : x;
        double cy = exactY ? boxY : y;
        double cz = exactZ ? boxZ : z;
        bMinX = cx - HALF_WIDTH;
        bMinY = cy;
        bMinZ = cz - HALF_WIDTH;
        bMaxX = cx + HALF_WIDTH;
        bMaxY = cy + HEIGHT;
        bMaxZ = cz + HALF_WIDTH;
        marginX = pastX ? -TOUCH : exactX ? 0.0D : TOUCH;
        marginY = exactY ? 0.0D : rebuilt ? TOUCH_Y : TOUCH;
        marginZ = pastZ ? -TOUCH : exactZ ? 0.0D : TOUCH;
    }

    /**
     * Longest move simulated per axis, in blocks: every block it crosses is read, for every input. Only a velocity, fly
     * speed or attribute the server sent asks for more ({@code MovementPredictor.MAX_FOLLOW} ends the client's).
     */
    static final double MAX_MOVE = 40.0D;

    /**
     * A move longer than {@link #MAX_MOVE}, or not a number: not modelled. The player stays, and the motion is learned
     * from the client.
     */
    private boolean tooFar(double dx, double dy, double dz) {
        if (Math.abs(dx) <= MAX_MOVE && Math.abs(dy) <= MAX_MOVE && Math.abs(dz) <= MAX_MOVE) {
            return false;
        }
        uncertain = true;
        wantedX = 0.0D;
        wantedY = 0.0D;
        wantedZ = 0.0D;
        collidedHorizontally = false;
        clipH = 0.0D;
        motionX = 0.0D;
        motionY = 0.0D;
        motionZ = 0.0D;
        return true;
    }

    /**
     * Where the caller looks for the tick's end, and how far from it an end still tells it something (any: the
     * default). A tick that cannot end that near is {@link #cut} before its move, which reads most of its blocks:
     * blocks only shorten a move, so it ends between the start and where its motion leads, or a step higher.
     */
    double aimX;
    double aimY;
    double aimZ;
    double aimReach = Double.MAX_VALUE;
    /** The tick ended before its move ({@link #aimReach}): only {@link #freeH} is known of it. */
    boolean cut;

    private boolean outOfReach(double dx, double dy, double dz) {
        if (aimReach == Double.MAX_VALUE || uncertain) {
            return false;
        }
        double ox = outside(aimX - x, dx, 0.0D);
        double oy = outside(aimY - y, dy, STEP_HEIGHT);
        double oz = outside(aimZ - z, dz, 0.0D);
        if (ox * ox + oy * oy + oz * oz <= aimReach * aimReach) {
            return false;
        }
        cut = true;
        collidedHorizontally = false;
        return true;
    }

    /** How far {@code way} is outside of every part of the move {@code d}, and of {@code more} past its upper end. */
    private static double outside(double way, double d, double more) {
        double low = Math.min(d, 0.0D);
        double high = Math.max(d, 0.0D) + more;
        return way < low ? low - way : way > high ? way - high : 0.0D;
    }

    /** The move {@link #step} took. */
    private double movedX;
    private double movedY;
    private double movedZ;

    private void move(BlockStates w, double dx, double dy, double dz) {
        unsureMotion = uncertain;
        freeH = Math.sqrt(dx * dx + dz * dz);
        if (legacy) {
            ySize *= 0.4F;
        }
        box();
        if (inWeb) {
            inWeb = false;
            dx *= 0.25D;
            dy *= 0.05000000074505806D;
            dz *= 0.25D;
            motionX = 0.0D;
            motionY = 0.0D;
            motionZ = 0.0D;
        }
        if (tooFar(dx, dy, dz) || outOfReach(dx, dy, dz)) {
            return;
        }
        double ox = dx;
        double oy = dy;
        double oz = dz;
        double dx0 = dx;
        double dz0 = dz;
        if (onGround && sneaking) {
            hold(w, dx, dz);
            dx = wantedX;
            dz = wantedZ;
            ox = dx;
            oz = dz;
        }
        edged = ox != dx0 || oz != dz0;
        bumped = edged;
        wantedX = dx;
        wantedY = dy;
        wantedZ = dz;
        double sMinX = bMinX;
        double sMinY = bMinY;
        double sMinZ = bMinZ;
        double sMaxX = bMaxX;
        double sMaxY = bMaxY;
        double sMaxZ = bMaxZ;
        collide(w, bMinX + Math.min(0, dx), bMinY + Math.min(0, dy), bMinZ + Math.min(0, dz),
                bMaxX + Math.max(0, dx), bMaxY + Math.max(0, dy), bMaxZ + Math.max(0, dz));
        for (int i = 0; i < boxes.size(); i++) {
            dy = yOffset(i, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ, dy);
        }
        bMinY += dy;
        bMaxY += dy;
        boolean stepOk = onGround || oy != dy && oy < 0.0D;
        for (int i = 0; i < boxes.size(); i++) {
            dx = xOffset(i, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ, dx);
        }
        bMinX += dx;
        bMaxX += dx;
        if (pastX && dx != 0.0D) {
            // Off the face, or well into its block.
            marginX = TOUCH;
        }
        for (int i = 0; i < boxes.size(); i++) {
            dz = zOffset(i, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ, dz);
        }
        bMinZ += dz;
        bMaxZ += dz;
        // 1.7.10: EntityPlayerSP sets ySize to 0.2 while the sneak key is held, moveEntity first multiplies it by 0.4,
        // and the step needs ySize < 0.05 unless the player sneaks on the ground.
        boolean stepTried = stepOk && (!legacy || ySize < 0.05F || onGround && sneaking) && (ox != dx || oz != dz);
        boolean stepped = false;
        if (stepTried) {
            stepped = step(w, ox, oz, dx, dy, dz, sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ);
            dx = movedX;
            dy = movedY;
            dz = movedZ;
        }
        // resetPositionToBB
        x = (bMinX + bMaxX) / 2.0D;
        y = bMinY;
        z = (bMinZ + bMaxZ) / 2.0D;
        boolean hitX = (ox != dx) != ((grazed & FACE_X) != 0);
        boolean hitZ = (oz != dz) != ((grazed & FACE_Z) != 0);
        collidedHorizontally = hitX || hitZ;
        grazed = 0;
        clipH = Math.max(Math.abs(ox - dx), Math.abs(oz - dz));
        if (ox != 0.0D || dx != 0.0D) {
            slipX = ox != dx && protocol < Protocols.V1_13 && slipped(dx, ox < 0.0D ? bMinX : bMaxX);
            pastX = false;
        }
        if (oz != 0.0D || dz != 0.0D) {
            slipZ = oz != dz && protocol < Protocols.V1_13 && slipped(dz, oz < 0.0D ? bMinZ : bMaxZ);
            pastZ = false;
        }
        if (collidedHorizontally || dy > oy || stepped) {
            floorOnly = !bumped && !collidedHorizontally && !stepTried && oy < 0.0D && dy <= 0.0D;
            bumped = true;
        }
        if (flying && dy < oy) {
            // A ceiling stops a flying move but not its motion (moveEntityWithHeading keeps 0.6 of the one before):
            // inputs that end against it alike leave different motions.
            bumped = true;
            ceilingHeld = true;
        }
        boolean collidedVertically = oy != dy;
        onGround = collidedVertically && oy < 0.0D;
        // The block the player stands on (a fence, wall or gate one below an air block counts).
        int bx = floor(x);
        int by = floor(y - 0.20000000298023224D);
        int bz = floor(z);
        int under = w.state(bx, by, bz);
        if (under == 0) {
            int below = w.state(bx, by - 1, bz);
            int id = below >>> 4;
            if (below != BlockStates.UNKNOWN && fenceLike(id)) {
                under = below;
            }
        }
        if (under == BlockStates.UNKNOWN) {
            uncertain = true;
        }
        int underId = under >>> 4;
        bounced = underId == 165 && collidedVertically && !sneaking;
        if (bounced && oy > 0.0D) {
            // A jump and a bounce stopped by a ceiling or a step alike go on with different motions.
            bumped = true;
            floorOnly = false;
        }
        // EntityLivingBase.updateFallState: out of water, the moved box is tested again (and pushed along the flow)
        // before the collided axes stop; the push then takes the branch's friction. A fall into water is pushed twice.
        if (!inWater && waterPush(w, !flying)) {
            inWater = true;
        }
        if (hitX) {
            motionX = 0.0D;
        }
        if (hitZ) {
            motionZ = 0.0D;
        }
        if (oy != dy) {
            // Block.onLanded: slime bounces (unless sneaking), everything else stops.
            if (underId == 165 && !sneaking) {
                if (motionY < 0.0D) {
                    motionY = -motionY;
                }
            } else {
                motionY = 0.0D;
            }
        }
        if (!flying && !(onGround && sneaking) && onGround && underId == 165) {
            // BlockSlime.onEntityCollidedWithBlock (walking on slime), behind canTriggerWalking: not while flying.
            if (Math.abs(motionY) < 0.1D && !sneaking) {
                double d0 = 0.4D + Math.abs(motionY) * 0.2D;
                motionX *= d0;
                motionZ *= d0;
            }
        }
        blockCollisions(w);
    }

    /**
     * {@code Entity.moveEntity}: a sneaking player on the ground is held at an edge, the move shortened in steps of 0.05
     * ({@link #wantedX}, {@link #wantedZ}). Apart from {@link #move}, as {@link #step}: rare, and the small method is
     * the one the JIT inlines the block reads into.
     */
    private void hold(BlockStates w, double dx, double dz) {
        double d6 = 0.05D;
        // 1.11+ looks one step height down instead of a block.
        double drop = Protocols.sneakEdgeDrop(protocol);
        while (dx != 0.0D && empty(w, bMinX + dx, bMinY - drop, bMinZ, bMaxX + dx, bMaxY - drop, bMaxZ)) {
            if (dx < d6 && dx >= -d6) {
                dx = 0.0D;
            } else if (dx > 0.0D) {
                dx -= d6;
            } else {
                dx += d6;
            }
        }
        while (dz != 0.0D && empty(w, bMinX, bMinY - drop, bMinZ + dz, bMaxX, bMaxY - drop, bMaxZ + dz)) {
            if (dz < d6 && dz >= -d6) {
                dz = 0.0D;
            } else if (dz > 0.0D) {
                dz -= d6;
            } else {
                dz += d6;
            }
        }
        while (dx != 0.0D && dz != 0.0D
                && empty(w, bMinX + dx, bMinY - drop, bMinZ + dz, bMaxX + dx, bMaxY - drop, bMaxZ + dz)) {
            if (dx < d6 && dx >= -d6) {
                dx = 0.0D;
            } else if (dx > 0.0D) {
                dx -= d6;
            } else {
                dx += d6;
            }
            if (dz < d6 && dz >= -d6) {
                dz = 0.0D;
            } else if (dz > 0.0D) {
                dz -= d6;
            } else {
                dz += d6;
            }
        }
        wantedX = dx;
        wantedZ = dz;
    }

    /**
     * {@code Entity.moveEntity}'s step: the wanted move ({@code ox}, {@code oz}) again from the start box ({@code s...})
     * lifted by the step height, kept if it gets farther than the plain one ({@code dx}, {@code dy}, {@code dz}, whose
     * end the box is at). True if it stepped; the move taken is in {@link #movedX}, {@link #movedY}, {@link #movedZ}.
     */
    private boolean step(BlockStates w, double ox, double oz, double dx, double dy, double dz, double sMinX,
                         double sMinY, double sMinZ, double sMaxX, double sMaxY, double sMaxZ) {
        double keepX = dx;
        double keepY = dy;
        double keepZ = dz;
        double kMinX = bMinX;
        double kMinY = bMinY;
        double kMinZ = bMinZ;
        double kMaxX = bMaxX;
        double kMaxY = bMaxY;
        double kMaxZ = bMaxZ;
        if (pastX) {
            marginX = -TOUCH;
        }
        double stepHeight = legacy ? LEGACY_STEP_HEIGHT : STEP_HEIGHT;
        dy = stepHeight;
        collide(w, sMinX + Math.min(0, ox), sMinY, sMinZ + Math.min(0, oz), sMaxX + Math.max(0, ox),
                sMaxY + dy, sMaxZ + Math.max(0, oz));
        // Variant 1: the lift is found for the box swept by the horizontal move.
        double eMinX = sMinX + Math.min(0, ox);
        double eMaxX = sMaxX + Math.max(0, ox);
        double eMinZ = sMinZ + Math.min(0, oz);
        double eMaxZ = sMaxZ + Math.max(0, oz);
        double d9 = dy;
        for (int i = 0; i < boxes.size(); i++) {
            d9 = yOffset(i, eMinX, sMinY, eMinZ, eMaxX, sMaxY, eMaxZ, d9);
        }
        double aMinX = sMinX;
        double aMinY = sMinY + d9;
        double aMinZ = sMinZ;
        double aMaxX = sMaxX;
        double aMaxY = sMaxY + d9;
        double aMaxZ = sMaxZ;
        double d15 = ox;
        for (int i = 0; i < boxes.size(); i++) {
            d15 = xOffset(i, aMinX, aMinY, aMinZ, aMaxX, aMaxY, aMaxZ, d15);
        }
        aMinX += d15;
        aMaxX += d15;
        double d16 = oz;
        for (int i = 0; i < boxes.size(); i++) {
            d16 = zOffset(i, aMinX, aMinY, aMinZ, aMaxX, aMaxY, aMaxZ, d16);
        }
        aMinZ += d16;
        aMaxZ += d16;
        // Variant 2: the lift is found for the box where it stands.
        double d17 = dy;
        for (int i = 0; i < boxes.size(); i++) {
            d17 = yOffset(i, sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ, d17);
        }
        double cMinX = sMinX;
        double cMinY = sMinY + d17;
        double cMinZ = sMinZ;
        double cMaxX = sMaxX;
        double cMaxY = sMaxY + d17;
        double cMaxZ = sMaxZ;
        double d18 = ox;
        for (int i = 0; i < boxes.size(); i++) {
            d18 = xOffset(i, cMinX, cMinY, cMinZ, cMaxX, cMaxY, cMaxZ, d18);
        }
        cMinX += d18;
        cMaxX += d18;
        double d19 = oz;
        for (int i = 0; i < boxes.size(); i++) {
            d19 = zOffset(i, cMinX, cMinY, cMinZ, cMaxX, cMaxY, cMaxZ, d19);
        }
        cMinZ += d19;
        cMaxZ += d19;
        // 1.7.10 has only the second variant and steps down by the full step height, not by the lift.
        if (!legacy && d15 * d15 + d16 * d16 > d18 * d18 + d19 * d19) {
            dx = d15;
            dz = d16;
            dy = -d9;
            bMinX = aMinX;
            bMinY = aMinY;
            bMinZ = aMinZ;
            bMaxX = aMaxX;
            bMaxY = aMaxY;
            bMaxZ = aMaxZ;
        } else {
            dx = d18;
            dz = d19;
            dy = legacy ? -stepHeight : -d17;
            bMinX = cMinX;
            bMinY = cMinY;
            bMinZ = cMinZ;
            bMaxX = cMaxX;
            bMaxY = cMaxY;
            bMaxZ = cMaxZ;
        }
        for (int i = 0; i < boxes.size(); i++) {
            dy = yOffset(i, bMinX, bMinY, bMinZ, bMaxX, bMaxY, bMaxZ, dy);
        }
        bMinY += dy;
        bMaxY += dy;
        if (keepX * keepX + keepZ * keepZ >= dx * dx + dz * dz) {
            dx = keepX;
            dy = keepY;
            dz = keepZ;
            bMinX = kMinX;
            bMinY = kMinY;
            bMinZ = kMinZ;
            bMaxX = kMaxX;
            bMaxY = kMaxY;
            bMaxZ = kMaxZ;
            movedX = dx;
            movedY = dy;
            movedZ = dz;
            return false;
        }
        movedX = dx;
        movedY = dy;
        movedZ = dz;
        return true;
    }

    /**
     * {@code Entity.doBlockCollisions}: soul sand slows, cobweb catches (not a flying player:
     * {@code EntityPlayer.setInWeb}), for blocks inside the box shrunk by 0.001.
     */
    private void blockCollisions(BlockStates w) {
        int x0 = floor(bMinX + 0.001D);
        int y0 = floor(bMinY + 0.001D);
        int z0 = floor(bMinZ + 0.001D);
        int x1 = floor(bMaxX - 0.001D);
        int y1 = floor(bMaxY - 0.001D);
        int z1 = floor(bMaxZ - 0.001D);
        for (int i = x0; i <= x1; i++) {
            for (int j = y0; j <= y1; j++) {
                for (int k = z0; k <= z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        uncertain = true;
                        continue;
                    }
                    int id = s >>> 4;
                    if (id == 88 && protocol < Protocols.V1_15) {
                        // From 1.15 soul sand slows by its speed factor instead (speedFactor).
                        motionX *= 0.4D;
                        motionZ *= 0.4D;
                    } else if (id == 30 && !flying) {
                        // BlockWeb calls setInWeb, which EntityPlayer ignores while flying.
                        inWeb = true;
                    }
                }
            }
        }
    }

    /**
     * The cobweb test of {@code Entity.doBlockCollisions} for the box at {@link #x}, {@link #y}, {@link #z}: 1 in a
     * web, 0 not (or flying: {@code EntityPlayer.setInWeb} ignores the web), -1 a block there is unknown. For a
     * position moved after the tick (the client's, sent).
     */
    public int webAt(BlockStates w) {
        if (flying) {
            return 0;
        }
        int x0 = floor(x - HALF_WIDTH + 0.001D);
        int y0 = floor(y + 0.001D);
        int z0 = floor(z - HALF_WIDTH + 0.001D);
        int x1 = floor(x + HALF_WIDTH - 0.001D);
        int y1 = floor(y + HEIGHT - 0.001D);
        int z1 = floor(z + HALF_WIDTH - 0.001D);
        int result = 0;
        for (int i = x0; i <= x1; i++) {
            for (int j = y0; j <= y1; j++) {
                for (int k = z0; k <= z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        result = -1;
                    } else if (s >>> 4 == 30) {
                        return 1;
                    }
                }
            }
        }
        return result;
    }

    /** True if a cobweb is within {@code m} of the box. */
    public boolean webNear(BlockStates w, double m) {
        int x0 = floor(x - HALF_WIDTH - m);
        int y0 = floor(y - m);
        int z0 = floor(z - HALF_WIDTH - m);
        int x1 = floor(x + HALF_WIDTH + m);
        int y1 = floor(y + HEIGHT + m);
        int z1 = floor(z + HALF_WIDTH + m);
        for (int i = x0; i <= x1; i++) {
            for (int j = y0; j <= y1; j++) {
                for (int k = z0; k <= z1; k++) {
                    int s = w.state(i, j, k);
                    if (s != BlockStates.UNKNOWN && (s & ~BlockStates.OR_AIR) >>> 4 == 30) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** {@code World.getCollidingBoundingBoxes} for the query box (blocks only). */
    private void collide(BlockStates w, double minX, double minY, double minZ, double maxX, double maxY,
                         double maxZ) {
        boxes.clear();
        int x0 = floor(minX);
        int x1 = floor(maxX + 1.0D);
        int y0 = floor(minY) - 1;
        int y1 = floor(maxY + 1.0D);
        int z0 = floor(minZ);
        int z1 = floor(maxZ + 1.0D);
        for (int i = x0; i < x1; i++) {
            for (int k = z0; k < z1; k++) {
                int wall = w.borderWall(i, k);
                if (wall != 0) {
                    borderColumn(wall, i, k, y0, y1, minX, minY, minZ, maxX, maxY, maxZ);
                    continue;
                }
                for (int j = y0; j < y1; j++) {
                    BlockShapes.collect(w, i, j, k, minX, minY, minZ, maxX, maxY, maxZ, boxes);
                }
            }
        }
        if (boxes.uncertain()) {
            uncertain = true;
        }
    }

    /** A column of the world border's wall ({@link BlockStates#borderWall}): stone boxes, or not known. */
    private void borderColumn(int wall, int i, int k, int y0, int y1, double minX, double minY, double minZ,
                              double maxX, double maxY, double maxZ) {
        if (wall < 0) {
            boxes.markUncertain();
            return;
        }
        if (i + 1 <= minX || i >= maxX || k + 1 <= minZ || k >= maxZ) {
            return;
        }
        for (int j = y0; j < y1; j++) {
            if (j + 1 > minY && j < maxY) {
                boxes.add(i, j, k, i + 1, j + 1, k + 1);
            }
        }
    }

    /**
     * {@code getCollidingBoundingBoxes(...).isEmpty()} for a box offset from the player's: boxes that reach into it by
     * no more than {@link #TOUCH} do not count, except along an axis with the client's own box ({@link #exactX}). The
     * client's box ends exactly on a block it was clipped to; rebuilt from the position it can reach an ulp into that
     * block (a player held against a wall over the edge of the block below would otherwise find it under the box and not
     * be held by sneaking).
     */
    private boolean empty(BlockStates w, double minX, double minY, double minZ, double maxX, double maxY,
                          double maxZ) {
        collide(w, minX, minY, minZ, maxX, maxY, maxZ);
        double hx = marginX;
        double hy = marginY;
        double hz = marginZ;
        for (int i = 0; i < boxes.size(); i++) {
            if (maxX > boxes.minX(i) + hx && minX < boxes.maxX(i) - hx && maxY > boxes.minY(i) + hy
                    && minY < boxes.maxY(i) - hy && maxZ > boxes.minZ(i) + hz && minZ < boxes.maxZ(i) - hz) {
                return false;
            }
        }
        return true;
    }

    /*
     * The client keeps its bounding box and derives the position from it, so a box clipped to a wall ends exactly on
     * the block edge. Rebuilt from the sent position (+- 0.3F) it can land an ulp inside the wall (50.69999998807908 +
     * 0.3F = 51.00000000000001), where calculateXYZOffset would ignore the wall. Boxes this close count as touching.
     */
    private static final double TOUCH = 1.0E-9D;
    /**
     * The same for the feet and head: the sent y is the box's bottom itself, only its height carries rounding. A jump key
     * in water and its sink leave a player 8.9E-10 below the floor ({@code 0.04F - 0.02}), who then runs into its edge.
     */
    private static final double TOUCH_Y = 1.0E-11D;

    private double yOffset(int i, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                           double d) {
        double hx = marginX;
        double hy = marginY;
        double hz = marginZ;
        if (maxX > boxes.minX(i) + hx && minX < boxes.maxX(i) - hx
                && maxZ > boxes.minZ(i) + hz && minZ < boxes.maxZ(i) - hz) {
            if (d > 0.0D && maxY <= boxes.minY(i) + hy) {
                double e = boxes.minY(i) - maxY;
                if (e < d) {
                    d = e;
                }
            } else if (d < 0.0D && minY >= boxes.maxY(i) - hy) {
                double e = boxes.maxY(i) - minY;
                if (e > d) {
                    d = e;
                }
            }
        }
        return d;
    }

    private double xOffset(int i, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                           double d) {
        double hx = marginX;
        double hy = marginY;
        double hz = marginZ;
        if (maxY > boxes.minY(i) + hy && minY < boxes.maxY(i) - hy
                && maxZ > boxes.minZ(i) + hz && minZ < boxes.maxZ(i) - hz) {
            if (d > 0.0D && maxX <= boxes.minX(i) + hx) {
                double e = boxes.minX(i) - maxX;
                if (e < d) {
                    d = e;
                }
            } else if (d < 0.0D && minX >= boxes.maxX(i) - hx) {
                double e = boxes.maxX(i) - minX;
                if (e > d) {
                    d = e;
                }
            }
        }
        return d;
    }

    private double zOffset(int i, double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                           double d) {
        double hx = marginX;
        double hy = marginY;
        double hz = marginZ;
        if (maxX > boxes.minX(i) + hx && minX < boxes.maxX(i) - hx
                && maxY > boxes.minY(i) + hy && minY < boxes.maxY(i) - hy) {
            if (d > 0.0D && maxZ <= boxes.minZ(i) + hz) {
                double e = boxes.minZ(i) - maxZ;
                if (e < d) {
                    d = e;
                }
            } else if (d < 0.0D && minZ >= boxes.maxZ(i) - hz) {
                double e = boxes.maxZ(i) - minZ;
                if (e > d) {
                    d = e;
                }
            }
        }
        return d;
    }

    // ---- 1.9+ (version branches) -------------------------------------------------------------------------------------

    /** 1.21.5+ input after {@link #squareInput} (floats, sneak, item and 0.98 applied). */
    private float inStrafe;
    private float inForward;

    /**
     * 1.21.5+ {@code ClientInput}: the keys normalised ({@code Vec2.normalized}), x0.98, the item (x0.2) and the
     * crouching pose (x0.3), then scaled for square movement ({@code modifyInputSpeedForSquareMovement}).
     */
    private void squareInput(int strafe, int forward, boolean usingItem, boolean slow) {
        float sx = (float) strafe;
        float sz = (float) forward;
        float len = (float) Math.sqrt((double) (sx * sx + sz * sz));
        if (len < 1.0E-4F) {
            inStrafe = 0.0F;
            inForward = 0.0F;
            return;
        }
        sx /= len;
        sz /= len;
        sx *= 0.98F;
        sz *= 0.98F;
        if (usingItem) {
            sx *= 0.2F;
            sz *= 0.2F;
        }
        if (slow) {
            sx *= 0.3F;
            sz *= 0.3F;
        }
        float length = (float) Math.sqrt((double) (sx * sx + sz * sz));
        if (length <= 0.0F) {
            inStrafe = sx;
            inForward = sz;
            return;
        }
        float scale = 1.0F / length;
        float ux = sx * scale;
        float uz = sz * scale;
        float ax = Math.abs(ux);
        float az = Math.abs(uz);
        float extra = az > ax ? ax / az : az / ax;
        float distance = (float) Math.sqrt((double) (1.0F + extra * extra));
        float m = Math.min(length * distance, 1.0F);
        inStrafe = ux * m;
        inForward = uz * m;
    }

    /**
     * 1.9+ push out of blocks (not played): at the four points of {@link #pushOut}, a cell whose boxes reach into the
     * box's height there would push. Only a box already inside a block meets one (a 1.14+ crouching or crawling pose
     * under a low ceiling); the tick is then uncertain.
     */
    private void pushOutModern(BlockStates w) {
        // The four points are the corners of a rectangle, so their cells are every cell from (x0, z0) to (x1, z1):
        // one collect over them, then each box against the cell it lies in (the query of one point).
        int x0 = floor(x - PUSH_OFFSET);
        int x1 = floor(x + PUSH_OFFSET);
        int z0 = floor(z - PUSH_OFFSET);
        int z1 = floor(z + PUSH_OFFSET);
        double minY = y + 1.0E-7D;
        double maxY = y + HEIGHT - 1.0E-7D;
        collide(w, x0 + 1.0E-7D, minY, z0 + 1.0E-7D, x1 + 1.0D - 1.0E-7D, maxY, z1 + 1.0D - 1.0E-7D);
        if (uncertain) {
            return;
        }
        for (int i = 0; i < boxes.size(); i++) {
            for (int cx = x0; cx <= x1; cx++) {
                for (int cz = z0; cz <= z1; cz++) {
                    if (boxes.maxX(i) > cx + 1.0E-7D && boxes.minX(i) < cx + 1.0D - 1.0E-7D
                            && boxes.maxY(i) > minY && boxes.minY(i) < maxY
                            && boxes.maxZ(i) > cz + 1.0E-7D && boxes.minZ(i) < cz + 1.0D - 1.0E-7D) {
                        uncertain = true;
                        return;
                    }
                }
            }
        }
    }

    /** Result of {@link #collideBoxes}. */
    private double cX;
    private double cY;
    private double cZ;

    /**
     * 1.14+ {@code Entity.collideBoundingBox}: the boxes in the box grown along the move, then
     * {@link #collideBoxes}. A move of zero is not collided.
     */
    private void collideAll(BlockStates w, double minX, double minY, double minZ, double maxX, double maxY,
                            double maxZ, double dx, double dy, double dz) {
        if (dx == 0.0D && dy == 0.0D && dz == 0.0D) {
            cX = 0.0D;
            cY = 0.0D;
            cZ = 0.0D;
            return;
        }
        collide(w, minX + Math.min(0, dx), minY + Math.min(0, dy), minZ + Math.min(0, dz),
                maxX + Math.max(0, dx), maxY + Math.max(0, dy), maxZ + Math.max(0, dz));
        collideBoxes(minX, minY, minZ, maxX, maxY, maxZ, dx, dy, dz);
    }

    /**
     * 1.14+ {@code Entity.collideWithShapes} against {@link #boxes}: y first, then z before x if {@code |x| < |z|}
     * (else x, then z); an axis of 0 is not collided, and {@code Shapes.collide} answers 0 for a move under 1.0E-7
     * once a box is in the list.
     */
    private void collideBoxes(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                              double dx, double dy, double dz) {
        int n = boxes.size();
        if (dy != 0.0D) {
            for (int i = 0; i < n; i++) {
                if (Math.abs(dy) < 1.0E-7D) {
                    dy = 0.0D;
                    break;
                }
                dy = yOffset(i, minX, minY, minZ, maxX, maxY, maxZ, dy);
            }
            if (dy != 0.0D) {
                minY += dy;
                maxY += dy;
            }
        }
        boolean zFirst = Math.abs(dx) < Math.abs(dz);
        if (zFirst && dz != 0.0D) {
            for (int i = 0; i < n; i++) {
                if (Math.abs(dz) < 1.0E-7D) {
                    dz = 0.0D;
                    break;
                }
                dz = zOffset(i, minX, minY, minZ, maxX, maxY, maxZ, dz);
            }
            if (dz != 0.0D) {
                minZ += dz;
                maxZ += dz;
            }
        }
        if (dx != 0.0D) {
            for (int i = 0; i < n; i++) {
                if (Math.abs(dx) < 1.0E-7D) {
                    dx = 0.0D;
                    break;
                }
                dx = xOffset(i, minX, minY, minZ, maxX, maxY, maxZ, dx);
            }
            if (!zFirst && dx != 0.0D) {
                minX += dx;
                maxX += dx;
            }
        }
        if (!zFirst && dz != 0.0D) {
            for (int i = 0; i < n; i++) {
                if (Math.abs(dz) < 1.0E-7D) {
                    dz = 0.0D;
                    break;
                }
                dz = zOffset(i, minX, minY, minZ, maxX, maxY, maxZ, dz);
            }
        }
        cX = dx;
        cY = dy;
        cZ = dz;
    }

    /** {@code Player.isAboveGround} (MC-2404, 1.16.2+): on the ground, or ground within the step height less the fall. */
    private boolean aboveGround(BlockStates w) {
        if (onGround) {
            return true;
        }
        if (!Protocols.sneakEdgeInAir(protocol)) {
            return false;
        }
        double step = (double) STEP_F;
        if (Float.isNaN(fallDistance)) {
            // Not known: ground within the step height holds or not by the fall distance.
            if (!canFall(w, 0.0D, 0.0D, step)) {
                uncertain = true;
            }
            return false;
        }
        return fallDistance < STEP_F && !canFall(w, 0.0D, 0.0D, (double) (STEP_F - fallDistance));
    }

    private static final float STEP_F = 0.6F;

    /**
     * {@code Player.canFallAtLeast}: nothing to stand on within {@code h} below the box moved by {@code ox, oz}. 1.20.5+
     * only the space under the feet; before, the whole box moved down.
     */
    private boolean canFall(BlockStates w, double ox, double oz, double h) {
        if (Protocols.sneakEdgeUnderFeet(protocol)) {
            double below = protocol >= Protocols.V1_21_5 ? 1.0E-7D : (double) 1.0E-5F;
            return empty(w, bMinX + 1.0E-7D + ox, bMinY - h - below, bMinZ + 1.0E-7D + oz,
                    bMaxX - 1.0E-7D + ox, bMinY - 1.0E-7D, bMaxZ - 1.0E-7D + oz);
        }
        return empty(w, bMinX + ox, bMinY - h, bMinZ + oz, bMaxX + ox, bMaxY - h, bMaxZ + oz);
    }

    /** Candidate step heights (1.21+), sorted, {@link #stepCount} of them. */
    private float[] stepHeights = new float[16];
    private int stepCount;

    /**
     * 1.14+ {@code Entity.move} and {@code Entity.collide} (from 1.14 the step and the clip rules of the release; the
     * sneak edge with {@link #aboveGround}; a crouching or crawling pose under blocks is uncertain).
     */
    private void moveModern(BlockStates w, double dx, double dy, double dz) {
        unsureMotion = uncertain;
        freeH = Math.sqrt(dx * dx + dz * dz);
        box();
        if (inWeb) {
            // Not modelled for 1.9+ (cobweb is unknown in ModernBlocks).
            inWeb = false;
            uncertain = true;
        }
        if (tooFar(dx, dy, dz) || outOfReach(dx, dy, dz)) {
            return;
        }
        // The pose: a box that meets a block above 0.6 is crouching (1.5) or crawling (0.6), not the standing box here.
        collide(w, bMinX, bMinY + 0.6D, bMinZ, bMaxX, bMaxY, bMaxZ);
        if (boxes.size() > 0) {
            uncertain = true;
        }
        if (crouched || sneaking) {
            // A crouching box may go under a block the standing one would hit (its pose changes at the tick's end).
            collide(w, bMinX + Math.min(0, dx), bMinY + 1.5D + Math.min(0, dy), bMinZ + Math.min(0, dz),
                    bMaxX + Math.max(0, dx), bMaxY + Math.max(0, dy), bMaxZ + Math.max(0, dz));
            if (boxes.size() > 0) {
                uncertain = true;
            }
        }
        double dx0 = dx;
        double dz0 = dz;
        if (!flying && sneaking && aboveGround(w)) {
            // Player.maybeBackOffFromEdge.
            double drop = (double) STEP_F;
            double d6 = 0.05D;
            while (dx != 0.0D && canFall(w, dx, 0.0D, drop)) {
                if (dx < d6 && dx >= -d6) {
                    dx = 0.0D;
                } else if (dx > 0.0D) {
                    dx -= d6;
                } else {
                    dx += d6;
                }
            }
            while (dz != 0.0D && canFall(w, 0.0D, dz, drop)) {
                if (dz < d6 && dz >= -d6) {
                    dz = 0.0D;
                } else if (dz > 0.0D) {
                    dz -= d6;
                } else {
                    dz += d6;
                }
            }
            while (dx != 0.0D && dz != 0.0D && canFall(w, dx, dz, drop)) {
                if (dx < d6 && dx >= -d6) {
                    dx = 0.0D;
                } else if (dx > 0.0D) {
                    dx -= d6;
                } else {
                    dx += d6;
                }
                if (dz < d6 && dz >= -d6) {
                    dz = 0.0D;
                } else if (dz > 0.0D) {
                    dz -= d6;
                } else {
                    dz += d6;
                }
            }
        }
        edged = dx != dx0 || dz != dz0;
        bumped = edged;
        wantedX = dx;
        wantedY = dy;
        wantedZ = dz;
        double ox = dx;
        double oy = dy;
        double oz = dz;
        double sMinX = bMinX;
        double sMinY = bMinY;
        double sMinZ = bMinZ;
        double sMaxX = bMaxX;
        double sMaxY = bMaxY;
        double sMaxZ = bMaxZ;
        collideAll(w, sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ, ox, oy, oz);
        double rx = cX;
        double ry = cY;
        double rz = cZ;
        boolean vClip = oy != ry;
        boolean stepTried = (onGround || vClip && oy < 0.0D) && (ox != rx || oz != rz);
        boolean stepped = false;
        if (stepTried) {
            double step = (double) STEP_F;
            if (Protocols.candidateStep(protocol)) {
                // 1.21+: from the box as the fall left it, each height of the boxes met, lowest first.
                boolean fell = vClip && oy < 0.0D;
                double lift = fell ? ry : 0.0D;
                double aMinY = sMinY + lift;
                double aMaxY = sMaxY + lift;
                double qMinY = aMinY + (fell ? 0.0D : (double) -1.0E-5F);
                collide(w, sMinX + Math.min(0, ox), qMinY, sMinZ + Math.min(0, oz), sMaxX + Math.max(0, ox),
                        aMaxY + step, sMaxZ + Math.max(0, oz));
                collectStepHeights(aMinY, (float) ry);
                double h0 = rx * rx + rz * rz;
                for (int c = 0; c < stepCount; c++) {
                    collideBoxes(sMinX, aMinY, sMinZ, sMaxX, aMaxY, sMaxZ, ox, (double) stepHeights[c], oz);
                    if (cX * cX + cZ * cZ > h0) {
                        rx = cX;
                        ry = cY + lift;
                        rz = cZ;
                        stepped = true;
                        break;
                    }
                }
            } else {
                // 1.14-1.20.6: up and across; up from the box grown along the move, then across; then down again.
                collideAll(w, sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ, ox, step, oz);
                double ax = cX;
                double ay = cY;
                double az = cZ;
                collideAll(w, sMinX + Math.min(0, ox), sMinY, sMinZ + Math.min(0, oz), sMaxX + Math.max(0, ox),
                        sMaxY, sMaxZ + Math.max(0, oz), 0.0D, step, 0.0D);
                double up = cY;
                if (up < step) {
                    collideAll(w, sMinX, sMinY + up, sMinZ, sMaxX, sMaxY + up, sMaxZ, ox, 0.0D, oz);
                    if (cX * cX + cZ * cZ > ax * ax + az * az) {
                        ax = cX;
                        ay = cY + up;
                        az = cZ;
                    }
                }
                if (ax * ax + az * az > rx * rx + rz * rz) {
                    collideAll(w, sMinX + ax, sMinY + ay, sMinZ + az, sMaxX + ax, sMaxY + ay, sMaxZ + az,
                            0.0D, -ay + oy, 0.0D);
                    rx = ax;
                    ry = ay + cY;
                    rz = az;
                    stepped = true;
                }
            }
        }
        if (protocol < Protocols.V1_18_2 && ox != rx && oz != rz) {
            // 1.14-1.18.1 clip both axes in a corner by rules not played here.
            uncertain = true;
        }
        double lsq = rx * rx + ry * ry + rz * rz;
        if (lsq > 1.0E-7D || protocol >= Protocols.V1_21_2 && ox * ox + oy * oy + oz * oz - lsq < 1.0E-7D) {
            x += rx;
            y += ry;
            z += rz;
        }
        boolean xClip = Protocols.clipByEpsilon(protocol) ? Math.abs(rx - ox) >= (double) 1.0E-5F : ox != rx;
        boolean zClip = Protocols.clipByEpsilon(protocol) ? Math.abs(rz - oz) >= (double) 1.0E-5F : oz != rz;
        // 1.14-1.18.1 stop the motion of every clipped axis, but horizontalCollision is Mth.equal's from 1.14 on: a
        // sideways move under 1.0E-7, which the collision leaves out, is no wall and does not stop a sprint.
        clipH = Math.max(Math.abs(ox - rx), Math.abs(oz - rz));
        collidedHorizontally = clipH >= (double) 1.0E-5F;
        if (collidedHorizontally || ry > oy || stepped) {
            floorOnly = !bumped && !collidedHorizontally && !stepTried && oy < 0.0D && ry <= 0.0D;
            bumped = true;
        }
        if (flying && ry < oy) {
            bumped = true;
            ceilingHeld = true;
        }
        boolean collidedVertically = oy != ry;
        onGround = collidedVertically && oy < 0.0D;
        if (onGround) {
            fallDistance = 0.0F;
        } else if (ry < 0.0D) {
            fallDistance = (float) ((double) fallDistance - ry);
        }
        if (xClip) {
            motionX = 0.0D;
        }
        if (zClip) {
            motionZ = 0.0D;
        }
        if (collidedVertically) {
            // Block.updateEntityAfterFallOn (slime is unknown for 1.9+).
            motionY = 0.0D;
        }
        box();
        blockCollisions(w);
        if (protocol >= Protocols.V1_15 && !flying) {
            // Entity.move: setDeltaMovement(getDeltaMovement().multiply(f, 1.0D, f)), f = getBlockSpeedFactor().
            double f = speedFactor(w);
            motionX *= f;
            motionZ *= f;
        }
    }

    /**
     * 1.15+ {@code Entity.getBlockSpeedFactor} (soul sand 0.4F, every other block here 1): the block at the feet, or if
     * that is not soul sand the block at {@link Protocols#frictionY} (1.20+: under the supporting block when on the
     * ground; a box over cells that differ is uncertain).
     */
    private double speedFactor(BlockStates w) {
        int at = soulSand(w.state(floor(x), floor(y), floor(z)));
        if (at < 0) {
            uncertain = true;
            return 1.0D;
        }
        if (at == 1) {
            return (double) 0.4F;
        }
        int by = Protocols.frictionY(protocol, y);
        int below = soulSand(w.state(floor(x), by, floor(z)));
        if (protocol >= Protocols.V1_20 && onGround) {
            int x0 = floor(x - HALF_WIDTH);
            int x1 = floor(x + HALF_WIDTH);
            int z0 = floor(z - HALF_WIDTH);
            int z1 = floor(z + HALF_WIDTH);
            for (int i = x0; i <= x1; i++) {
                for (int k = z0; k <= z1; k++) {
                    if (soulSand(w.state(i, by, k)) != below) {
                        below = -1;
                    }
                }
            }
        }
        if (below < 0) {
            uncertain = true;
            return 1.0D;
        }
        return below == 1 ? (double) 0.4F : 1.0D;
    }

    /** 1 soul sand, 0 another block, -1 not known (unknown, or soul sand or not). */
    private static int soulSand(int s) {
        if (s == BlockStates.UNKNOWN) {
            return -1;
        }
        if ((s & BlockStates.OR_STATE) != 0) {
            int a = soulSand(BlockStates.first(s));
            return a == soulSand(BlockStates.second(s)) ? a : -1;
        }
        boolean sand = (s & ~BlockStates.OR_AIR) >>> 4 == 88;
        return sand && (s & BlockStates.OR_AIR) != 0 ? -1 : sand ? 1 : 0;
    }

    /**
     * 1.21 {@code collectCandidateStepUpHeights}: each y bound of {@link #boxes}, as a float above {@code minY}, from 0
     * to the step height, not the height the fall stopped at; sorted, without repeats.
     */
    private void collectStepHeights(double minY, float skip) {
        stepCount = 0;
        for (int i = 0; i < boxes.size(); i++) {
            addStepHeight((float) (boxes.minY(i) - minY), skip);
            addStepHeight((float) (boxes.maxY(i) - minY), skip);
        }
    }

    private void addStepHeight(float f, float skip) {
        if (f < 0.0F || f == skip || f > STEP_F) {
            return;
        }
        int at = 0;
        while (at < stepCount && stepHeights[at] < f) {
            at++;
        }
        if (at < stepCount && stepHeights[at] == f) {
            return;
        }
        if (stepCount == stepHeights.length) {
            stepHeights = java.util.Arrays.copyOf(stepHeights, stepCount * 2);
        }
        System.arraycopy(stepHeights, at, stepHeights, at + 1, stepCount - at);
        stepHeights[at] = f;
        stepCount++;
    }

    // ---- surroundings -----------------------------------------------------------------------------------------------

    private float slipperiness(BlockStates w) {
        if (Protocols.newerThan18(protocol)) {
            return slipperinessModern(w);
        }
        int s = w.state(floor(x), floor(y) - 1, floor(z));
        if (s == BlockStates.UNKNOWN) {
            uncertain = true;
            return 0.6F;
        }
        return slipperiness(s >>> 4);
    }

    /** {@code Block.slipperiness} of a 1.8 block id: ice and packed ice 0.98, slime 0.8, every other block 0.6. */
    public static float slipperiness(int id) {
        switch (id) {
            case 79: case 174:
                return 0.98F;
            case 165:
                return 0.8F;
            default:
                return 0.6F;
        }
    }

    /**
     * 1.9+: the block at {@link Protocols#frictionY}. From 1.20 friction comes from the block that supports the box
     * ({@code mainSupportingBlockPos}), which may be another column than the centre's: a box over cells of different
     * friction is uncertain.
     */
    private float slipperinessModern(BlockStates w) {
        int by = Protocols.frictionY(protocol, y);
        float f = friction(w.state(floor(x), by, floor(z)));
        if (protocol >= Protocols.V1_20) {
            int x0 = floor(x - HALF_WIDTH);
            int x1 = floor(x + HALF_WIDTH);
            int z0 = floor(z - HALF_WIDTH);
            int z1 = floor(z + HALF_WIDTH);
            for (int i = x0; i <= x1; i++) {
                for (int k = z0; k <= z1; k++) {
                    if (friction(w.state(i, by, k)) != f) {
                        uncertain = true;
                    }
                }
            }
        }
        return f;
    }

    /** Slipperiness of a state (unknown: 0.6 and the tick is uncertain). */
    private float friction(int s) {
        if (s == BlockStates.UNKNOWN) {
            uncertain = true;
            return 0.6F;
        }
        switch ((s & ~BlockStates.OR_AIR) >>> 4) {
            case 79: case 174:
                if ((s & BlockStates.OR_AIR) != 0) {
                    uncertain = true;
                }
                return 0.98F;
            case 165:
                return 0.8F;
            default:
                return 0.6F;
        }
    }

    /** {@code EntityLivingBase.isOnLadder}: a ladder or vine in the cell of the feet. */
    private boolean onLadder(BlockStates w) {
        int s = w.state(floor(x), floor(y), floor(z));
        if (s == BlockStates.UNKNOWN) {
            uncertain = true;
            return false;
        }
        return ladder(s >>> 4);
    }

    /** {@code isOnLadder}'s blocks: a ladder or a vine. */
    public static boolean ladder(int id) {
        return id == 65 || id == 106;
    }

    /**
     * {@code Entity.moveEntity}'s block under the feet: below an air block, a fence, wall or fence gate one further
     * down counts ({@code instanceof BlockFence}, {@code BlockWall}, {@code BlockFenceGate}).
     */
    public static boolean fenceLike(int id) {
        return id == 85 || id == 113 || (id >= 188 && id <= 192) || id == 139 || id == 107 || (id >= 183 && id <= 187);
    }

    /**
     * {@code isOnLadder} where the move ended: with {@code isCollidedHorizontally} it lifts the player (0.2) after the
     * move, also when the move started off the ladder. A block not known is none (as at the start).
     */
    boolean endsOnLadder(BlockStates w) {
        return ladder(w.state(floor(x), floor(y), floor(z)) >> 4);
    }

    /** {@code Material.water}: still and flowing water. */
    public static boolean water(int id) {
        return id == 8 || id == 9;
    }

    /** {@code Material.lava}: still and flowing lava. */
    public static boolean lava(int id) {
        return id == 10 || id == 11;
    }

    /** {@code Entity.isInLava}: lava anywhere in the box shrunk by 0.1 sideways and 0.4 vertically. */
    private boolean inLava() {
        return inLava;
    }

    private boolean lavaAround(BlockStates w) {
        box();
        return anyMaterial(w, bMinX + 0.10000000149011612D, bMinY + 0.4000000059604645D, bMinZ + 0.10000000149011612D,
                bMaxX - 0.10000000149011612D, bMaxY - 0.4000000059604645D, bMaxZ - 0.10000000149011612D, true);
    }

    private boolean anyMaterial(BlockStates w, double minX, double minY, double minZ, double maxX, double maxY,
                                double maxZ, boolean lavaWanted) {
        int x0 = floor(minX);
        int x1 = floor(maxX + 1.0D);
        int y0 = floor(minY);
        int y1 = floor(maxY + 1.0D);
        int z0 = floor(minZ);
        int z1 = floor(maxZ + 1.0D);
        for (int i = x0; i < x1; i++) {
            for (int j = y0; j < y1; j++) {
                for (int k = z0; k < z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        uncertain = true;
                        continue;
                    }
                    int id = s >>> 4;
                    if (lavaWanted ? lava(id) : water(id)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * {@code Entity.handleWaterMovement} at the start of the tick (onEntityUpdate): water reaching the box shrunk by 0.4
     * vertically and 0.001 everywhere, up to its
     * surface height; adds 0.014 along the normalised sum of the flows. Also decides lava for this tick.
     */
    private boolean handleWater(BlockStates w, boolean pushed) {
        inLava = lavaAround(w);
        box();
        return waterPush(w, pushed);
    }

    /**
     * {@code Entity.handleWaterMovement} without the lava test: the water test and its push, for the current box. The
     * push only if {@code pushed} ({@code isPushedByWater}: not flying); the water counts either way.
     */
    private boolean waterPush(BlockStates w, boolean pushed) {
        double minX = bMinX + 0.001D;
        double minY = bMinY + 0.4000000059604645D + 0.001D;
        double minZ = bMinZ + 0.001D;
        double maxX = bMaxX - 0.001D;
        double maxY = bMaxY - 0.4000000059604645D - 0.001D;
        double maxZ = bMaxZ - 0.001D;
        int x0 = floor(minX);
        int x1 = floor(maxX + 1.0D);
        int y0 = floor(minY);
        int y1 = floor(maxY + 1.0D);
        int z0 = floor(minZ);
        int z1 = floor(maxZ + 1.0D);
        boolean found = false;
        double fx = 0.0D;
        double fy = 0.0D;
        double fz = 0.0D;
        for (int i = x0; i < x1; i++) {
            for (int j = y0; j < y1; j++) {
                for (int k = z0; k < z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        uncertain = true;
                        continue;
                    }
                    if (!water(s >>> 4)) {
                        continue;
                    }
                    int level = s & 15;
                    double surface = (double) ((float) (j + 1) - liquidHeight(level));
                    // World.handleMaterialAcceleration compares the block-rounded top, floor(maxY + 1).
                    if ((double) y1 >= surface) {
                        found = true;
                        flow(w, i, j, k);
                        fx += flowX;
                        fy += flowY;
                        fz += flowZ;
                    }
                }
            }
        }
        double len = (double) (float) Math.sqrt(fx * fx + fy * fy + fz * fz);
        flows = false;
        if (len > 0.0D && pushed) {
            if (len < 1.0E-4D) {
                fx = fy = fz = 0.0D;
            } else {
                fx /= len;
                fy /= len;
                fz /= len;
            }
            flows = true;
            flowedX = fx * 0.014D;
            flowedY = fy * 0.014D;
            flowedZ = fz * 0.014D;
            motionX += flowedX;
            motionY += flowedY;
            motionZ += flowedZ;
        }
        return found;
    }

    /** {@code BlockLiquid.getLiquidHeightPercent}. */
    private static float liquidHeight(int level) {
        if (level >= 8) {
            level = 0;
        }
        return (float) (level + 1) / 9.0F;
    }

    /** What {@link #waterPush} last added to the motion. */
    private boolean flows;
    private double flowedX;
    private double flowedY;
    private double flowedZ;
    private double flowX;
    private double flowY;
    private double flowZ;

    /** {@code BlockLiquid.getFlowVector} for water, normalised (Vec3.normalize with a float length). */
    private void flow(BlockStates w, int x, int y, int z) {
        int here = w.state(x, y, z);
        int decay = decay(here);
        double vx = 0.0D;
        double vy = 0.0D;
        double vz = 0.0D;
        // EnumFacing.Plane.HORIZONTAL: north, east, south, west.
        for (int f = 0; f < 4; f++) {
            int ox = f == 1 ? 1 : f == 3 ? -1 : 0;
            int oz = f == 0 ? -1 : f == 2 ? 1 : 0;
            int s = w.state(x + ox, y, z + oz);
            if (s == BlockStates.UNKNOWN) {
                uncertain = true;
                continue;
            }
            int j = decay(s);
            if (j < 0) {
                if (!blocksMovement(s >>> 4)) {
                    int below = w.state(x + ox, y - 1, z + oz);
                    if (below == BlockStates.UNKNOWN) {
                        uncertain = true;
                        continue;
                    }
                    j = decay(below);
                    if (j >= 0) {
                        int k = j - (decay - 8);
                        vx += ox * k;
                        vz += oz * k;
                    }
                }
            } else {
                int l = j - decay;
                vx += ox * l;
                vz += oz * l;
            }
        }
        if ((here & 15) >= 8) {
            for (int f = 0; f < 4; f++) {
                int ox = f == 1 ? 1 : f == 3 ? -1 : 0;
                int oz = f == 0 ? -1 : f == 2 ? 1 : 0;
                if (solidSide(w, x + ox, y, z + oz) || solidSide(w, x + ox, y + 1, z + oz)) {
                    double len = (double) (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
                    if (len < 1.0E-4D) {
                        vx = vy = vz = 0.0D;
                    } else {
                        vx /= len;
                        vy /= len;
                        vz /= len;
                    }
                    vy += -6.0D;
                    break;
                }
            }
        }
        double len = (double) (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (len < 1.0E-4D) {
            flowX = flowY = flowZ = 0.0D;
        } else {
            flowX = vx / len;
            flowY = vy / len;
            flowZ = vz / len;
        }
    }

    /** {@code BlockLiquid.getEffectiveFlowDecay} for water: -1 if not water, 0 for a falling or source block. */
    private static int decay(int state) {
        if (state == BlockStates.UNKNOWN || !water(state >>> 4)) {
            return -1;
        }
        int level = state & 15;
        return level >= 8 ? 0 : level;
    }

    /** {@code BlockLiquid.isBlockSolid} for a horizontal side: a solid material that is neither water nor ice. */
    private boolean solidSide(BlockStates w, int x, int y, int z) {
        int s = w.state(x, y, z);
        if (s == BlockStates.UNKNOWN) {
            uncertain = true;
            return false;
        }
        int id = s >>> 4;
        return !water(id) && id != 79 && solidMaterial(id);
    }

    /** {@code Material.isSolid}: as {@code blocksMovement}, except that cobweb is solid. */
    public static boolean solidMaterial(int id) {
        return id == 30 || blocksMovement(id);
    }

    /** {@code Material.blocksMovement} of the block's material. */
    private static boolean blocksMovement(int id) {
        return BlockShapes.blocksMovement(id);
    }

    /**
     * True if a collision box starts right above the head (within {@link #TOUCH}): flying against it, inputs that push
     * up and inputs that do not end in the same place, with different vertical motions.
     */
    public boolean touchesCeiling(BlockStates w) {
        box();
        collide(w, bMinX, bMaxY, bMinZ, bMaxX, bMaxY + TOUCH, bMaxZ);
        return boxes.size() > 0;
    }

    /**
     * The axes along which the motion points into a wall the body touches (within {@link #TOUCH}): bit 0 x, bit 1 z. A
     * move the wall stopped there would have left none.
     */
    int wallsAhead(BlockStates w) {
        boolean before = uncertain;
        box();
        int ahead = 0;
        if (motionX != 0.0D) {
            collide(w, motionX > 0.0D ? bMaxX : bMinX - TOUCH, bMinY + TOUCH, bMinZ + TOUCH,
                    motionX > 0.0D ? bMaxX + TOUCH : bMinX, bMaxY - TOUCH, bMaxZ - TOUCH);
            ahead = boxes.size() > 0 ? 1 : 0;
        }
        if (motionZ != 0.0D) {
            collide(w, bMinX + TOUCH, bMinY + TOUCH, motionZ > 0.0D ? bMaxZ : bMinZ - TOUCH, bMaxX - TOUCH,
                    bMaxY - TOUCH, motionZ > 0.0D ? bMaxZ + TOUCH : bMinZ);
            ahead |= boxes.size() > 0 ? 2 : 0;
        }
        uncertain = before;
        return ahead;
    }

    static final int FACE_X = 1;
    static final int FACE_Z = 2;
    static final int FACE_FEET = 4;
    static final int FACE_HEAD = 8;
    static final int ALL_FACES = 15;

    /**
     * Where a block, whatever it is, could have stopped the client at this position: the sides of its box, its feet and
     * its head that are on the grid of 1/16 every block's faces lie on.
     */
    int faces(double x, double y, double z) {
        int faces = face(x - HALF_WIDTH) || face(x + HALF_WIDTH) ? FACE_X : 0;
        faces |= face(z - HALF_WIDTH) || face(z + HALF_WIDTH) ? FACE_Z : 0;
        faces |= face(y) ? FACE_FEET : 0;
        return faces | (face(y + HEIGHT)
                || protocol >= Protocols.V1_9 && (face(y + (double) 1.65F) || face(y + (double) 1.5F)) ? FACE_HEAD : 0);
    }

    /** On the grid, within what 1.13+ clips to. */
    private static boolean face(double v) {
        return Math.abs(v * 16.0D - Math.rint(v * 16.0D)) <= 1.0E-5D;
    }

    /**
     * The axes ({@link #FACE_X}, {@link #FACE_Z}) along which this move, from {@code fromX}, {@code fromZ}, reached a wall
     * with its last {@link #TOUCH}: whether it was stopped there (and lifted, on a ladder) or just ended there was decided
     * by the client's own box, an ulp from the one built from its position. Up to 1.12 (1.13+ clips within 1E-7).
     */
    int grazes(BlockStates w, double fromX, double fromZ) {
        int full = Math.abs(wantedX) > TOUCH && Math.abs(x - fromX - wantedX) <= TOUCH ? FACE_X : 0;
        full |= Math.abs(wantedZ) > TOUCH && Math.abs(z - fromZ - wantedZ) <= TOUCH ? FACE_Z : 0;
        if (full == 0 || protocol >= Protocols.V1_13) {
            return 0;
        }
        int hit = collidedHorizontally ? (motionX == 0.0D ? FACE_X : 0) | (motionZ == 0.0D ? FACE_Z : 0) : 0;
        return full & (hit | wallsAhead(w));
    }

    /** Whether a side of the body touches a block (within {@link #TOUCH}): a push that way ends the move against it. */
    boolean touchesWall(BlockStates w) {
        boolean before = uncertain;
        box();
        collide(w, bMinX - TOUCH, bMinY + TOUCH, bMinZ + TOUCH, bMaxX + TOUCH, bMaxY - TOUCH, bMaxZ - TOUCH);
        boolean touches = boxes.size() > 0;
        if (!touches) {
            collide(w, bMinX + TOUCH, bMinY + TOUCH, bMinZ - TOUCH, bMaxX - TOUCH, bMaxY - TOUCH, bMaxZ + TOUCH);
            touches = boxes.size() > 0;
        }
        uncertain = before;
        return touches;
    }

    /**
     * True if a move from {@code from} to this position may have met a wall: at its end, or between its two sideways
     * axes, after which the second one can leave the wall behind.
     */
    boolean touchedWall(BlockStates w, PlayerPhysics from) {
        if (touchesWall(w)) {
            return true;
        }
        double ownX = x;
        double ownZ = z;
        z = from.z;
        boolean touched = touchesWall(w);
        if (!touched && Protocols.newerThan18(w.protocol())) {
            // 1.8.9 always moves along x first.
            x = from.x;
            z = ownZ;
            touched = touchesWall(w);
        }
        x = ownX;
        z = ownZ;
        box();
        return touched;
    }

    /**
     * Whether the headroom of a rise of {@code rise} depends on where within {@code margin} of this position the player
     * stands: a ceiling's edge lies inside the margin. A side where a block closes the body in does not count (what is
     * over that block is a wall going on, no ceiling). Looks at most {@link #SWEEP_MAX} up. Does not change this
     * object's state but its scratch list.
     */
    public boolean ceilingEdge(BlockStates w, double wanted, double margin) {
        boolean before = uncertain;
        double rise = Math.min(wanted, SWEEP_MAX);
        box();
        double minX = empty(w, bMinX - margin, bMinY, bMinZ, bMinX, bMaxY, bMaxZ) ? bMinX - margin : bMinX;
        double maxX = empty(w, bMaxX, bMinY, bMinZ, bMaxX + margin, bMaxY, bMaxZ) ? bMaxX + margin : bMaxX;
        double minZ = empty(w, bMinX, bMinY, bMinZ - margin, bMaxX, bMaxY, bMinZ) ? bMinZ - margin : bMinZ;
        double maxZ = empty(w, bMinX, bMinY, bMaxZ, bMaxX, bMaxY, bMaxZ + margin) ? bMaxZ + margin : bMaxZ;
        boolean edge = headroom(w, minX, minZ, maxX, maxZ, rise)
                < headroom(w, bMinX + margin, bMinZ + margin, bMaxX - margin, bMaxZ - margin, rise);
        uncertain = before;
        return edge;
    }

    /** The lowest bottom of a block over the head of {@link #box}, at most {@code rise} up, over the given ground. */
    private double headroom(BlockStates w, double minX, double minZ, double maxX, double maxZ, double rise) {
        collide(w, minX, bMaxY, minZ, maxX, bMaxY + rise, maxZ);
        double lowest = bMaxY + rise;
        for (int i = 0; i < boxes.size(); i++) {
            if (boxes.minY(i) >= bMaxY - TOUCH) {
                lowest = Math.min(lowest, boxes.minY(i));
            }
        }
        return lowest;
    }

    /**
     * WTapC: true if no block's collision box (and no block not known) lies within {@code margin} sideways of the box
     * swept from this position to {@code (toX, toY, toZ)}. The floor and ceiling the box only touches do not count
     * (a hair is taken off the top and bottom). False for a way too long to look at ({@link #SWEEP_MAX}). Does not
     * change this object's state but its scratch list.
     */
    public boolean sweepFree(BlockStates w, double toX, double toY, double toZ, double margin) {
        double minX = Math.min(x, toX) - HALF_WIDTH - margin;
        double maxX = Math.max(x, toX) + HALF_WIDTH + margin;
        double minZ = Math.min(z, toZ) - HALF_WIDTH - margin;
        double maxZ = Math.max(z, toZ) + HALF_WIDTH + margin;
        double minY = Math.min(y, toY) + SWEEP_HAIR;
        double maxY = Math.max(y, toY) + HEIGHT - SWEEP_HAIR;
        if (!(maxX - minX <= SWEEP_MAX && maxY - minY <= SWEEP_MAX && maxZ - minZ <= SWEEP_MAX)) {
            return false;
        }
        boxes.clear();
        int x0 = floor(minX);
        int x1 = floor(maxX + 1.0D);
        int y0 = floor(minY) - 1;
        int y1 = floor(maxY + 1.0D);
        int z0 = floor(minZ);
        int z1 = floor(maxZ + 1.0D);
        for (int i = x0; i < x1; i++) {
            for (int k = z0; k < z1; k++) {
                int wall = w.borderWall(i, k);
                if (wall != 0) {
                    borderColumn(wall, i, k, y0, y1, minX, minY, minZ, maxX, maxY, maxZ);
                    if (boxes.size() > 0 || boxes.uncertain()) {
                        return false;
                    }
                    continue;
                }
                for (int j = y0; j < y1; j++) {
                    BlockShapes.collect(w, i, j, k, minX, minY, minZ, maxX, maxY, maxZ, boxes);
                    if (boxes.size() > 0 || boxes.uncertain()) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** {@link #sweepFree}: taken off the swept box's top and bottom so a floor or ceiling it rests on does not count. */
    private static final double SWEEP_HAIR = 1.0E-7D;
    /**
     * {@link #sweepFree}, {@link #ceilingEdge}: the longest way looked at (a knockback moves at most 3.9 blocks). The
     * client chooses where the way ends: one thousands of blocks away would read millions of blocks on the main thread.
     */
    private static final double SWEEP_MAX = 16.0D;

    private int lastBlock(double max) {
        int last = floor(max);
        return protocol >= Protocols.V1_9 && last == max ? last - 1 : last;
    }

    /**
     * {@code isOffsetPositionInLiquid} right after the move, for the box it left: a side held against a wall is exactly
     * on its face, so whether the row of blocks from there on counts is not left to an ulp of a rebuilt box.
     */
    private boolean offsetFree(BlockStates w, double dx, double dy, double dz) {
        if (protocol >= Protocols.V1_13) {
            box();
        }
        double minX = bMinX + dx;
        double minY = bMinY + dy;
        double minZ = bMinZ + dz;
        double maxX = bMaxX + dx;
        double maxY = bMaxY + dy;
        double maxZ = bMaxZ + dz;
        if (!empty(w, minX, minY, minZ, maxX, maxY, maxZ)) {
            return false;
        }
        // World.isAnyLiquid: floor(min) to floor(max), inclusive; from 1.9 to before ceil(max). 1.7.10 starts one block
        // lower on each axis whose min is negative.
        int x0 = floor(minX) - (legacy && minX < 0.0D ? 1 : 0);
        int y0 = floor(minY) - (legacy && minY < 0.0D ? 1 : 0);
        int z0 = floor(minZ) - (legacy && minZ < 0.0D ? 1 : 0);
        int x1 = lastBlock(maxX);
        int y1 = lastBlock(maxY);
        int z1 = lastBlock(maxZ);
        for (int i = x0; i <= x1; i++) {
            for (int j = y0; j <= y1; j++) {
                for (int k = z0; k <= z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        uncertain = true;
                        continue;
                    }
                    int id = s >>> 4;
                    if (water(id) || lava(id)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    public static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
