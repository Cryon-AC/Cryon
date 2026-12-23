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

    final PlayerBox box = new PlayerBox(this);
    private final BoxClip clip = new BoxClip(this, box);
    final MoveLimit limit = new MoveLimit(this);
    private final WaterFlow flowing = new WaterFlow(this, box);
    final Footing footing = new Footing(this, clip);
    final InsideBlocks inside = new InsideBlocks(this, box);
    final StartScan around = new StartScan(this, clip, footing, box, flowing);
    final WallProbe walls = new WallProbe(this, clip, box);
    final PoseFit poses = new PoseFit(this, clip, inside, box);
    final FluidTravel fluids = new FluidTravel(this, box, poses, around, walls);
    private final LegacyMove legacyMove = new LegacyMove(this, clip, inside, limit, box, flowing);
    private final ModernMove modernMove = new ModernMove(this, clip, fluids, footing, inside, limit, box);

    // ---- state (what the client keeps between ticks) ----------------------------------------------------------------
    public double x;
    public double y;
    public double z;
    public double motionX;
    public double motionY;
    public double motionZ;
    public boolean onGround;
    /**
     * The on-ground the client reported for the tick about to run (1, or -1 in the air), 0 not known: decides where the
     * client's own is a matter of the last bit. Not copied.
     */
    int toldGround;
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
     * move ({@code super.onLivingUpdate()} comes first), so a tick in the air accelerates by the previous tick's
     * sprint.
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
    boolean jumpKey;
    public boolean uncertain;
    /**
     * {@link #uncertain} before the move: a block not known decides its motion (a flow, the friction, a ladder), not
     * only what stops it.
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
    /** The axes on which the next move's hit is the other one than its own box says ({@link WallProbe#grazes}). */
    int grazed;
    /**
     * The client's protocol ({@code Protocols}), from the view {@link #tick} reads ({@link BlockStates#protocol}): 1.9+
     * clients move by their release's code (version branches, {@code docs/CLIENT-1.9.md}).
     */
    public int protocol = Protocols.V1_8;
    /**
     * 1.14+: the shift key of the last tick, which slows this tick's input ({@code isMovingSlowly}) where the player
     * can crouch; the shift key of this one ({@link #sneaking}) holds at edges.
     */
    public boolean crouched;
    /** Fall distance as the client counts it (float up to 1.21.4), NaN not known. 1.16.2+: a sneak edge in the air. */
    public double fallDistance = Double.NaN;
    /** How far the client's may be from {@link #fallDistance}: ticks it left out rose and fell unseen. */
    public double fallSlack;
    /** Pitch in degrees: a swimming 1.13+ client sinks or rises along its look. */
    public float pitch;
    /**
     * What a 1.9+ client keeps of its body between ticks: the pose its box has (low two bits, {@link Body#STANDING},
     * {@link Body#CROUCHING}, {@link Body#SWIMMING}) and {@link Body#UNSURE}; 1.14+ also {@link Body#SWIMS}, {@link
     * Body#EYES_WET} and {@link Body#TOUCHED_LAVA}. 0 (standing, dry) for older clients.
     */
    public int body;
    /**
     * 1.14+: no liquid within a block of the box where the tick starts (known by the caller; the scans are skipped).
     */
    public boolean dry;
    /**
     * 1.14+: what the start of the tick decides whatever the keys ({@link FluidTravel#begin}); null not computed yet.
     */
    ModernStart start;
    /** Added to the motion right before the move: the predictor's correction to the position the client sent. */
    public double corrX;
    public double corrY;
    public double corrZ;

    /** {@code moveEntityWithHeading}: a liquid lifts a player against a wall out of it. */
    static final double LIFT = 0.30000001192092896D;
    /**
     * The vertical motion the last tick would have left had the lift after the move gone the other way: in a liquid
     * ({@link #LIFT}, {@link #inWater} or {@link #inLava} at its start) or, where it ends on a ladder or vine, the
     * climb.
     */
    double otherMotionY;
    /**
     * Whether an ulp of the client's box decided that lift: {@link #otherMotionY} is as possible as {@link #motionY}.
     */
    boolean liftEither;

    /** 1.21.5+ input after {@link #squareInput} (floats, sneak, item and 0.98 applied). */
    private float inStrafe;
    private float inForward;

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
        liftEither = o.liftEither;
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
        grazed = o.grazed;
        protocol = o.protocol;
        crouched = o.crouched;
        fallDistance = o.fallDistance;
        fallSlack = o.fallSlack;
        pitch = o.pitch;
        body = o.body;
        dry = o.dry;
        start = o.start;
        corrX = o.corrX;
        corrY = o.corrY;
        corrZ = o.corrZ;
        box.copyFrom(o.box);
        footing.copyFrom(o.footing);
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
        uncertain = (body & Body.UNSURE) != 0;
        limit.cut = false;
        bounced = false;
        bumped = false;
        edged = false;
        floorOnly = false;
        ceilingHeld = false;
        liftEither = false;
        // Entity.onEntityUpdate: handleWaterMovement (also pushes along the flow, unless the flight the tick began
        // with holds the player: EntityPlayer.isPushedByWater).
        boolean flewBefore = flyToggle == 0 ? flying : flyToggle == TOGGLE_STOP;
        ModernStart first = null;
        if (Protocols.modernCollision(protocol)) {
            if (start == null) {
                fluids.begin(w);
            }
            first = start;
            start = null;
            dry = first.dry;
            uncertain = first.uncertain;
            inWater = first.inWater;
            inLava = first.inLava;
            body = first.body;
            if (inWater) {
                fallDistance = 0.0D;
                fallSlack = 0.0D;
            }
            if (inLava) {
                fallDistance = protocol >= Protocols.V1_21_5 ? fallDistance * 0.5D
                        : (double) ((float) fallDistance * 0.5F);
            }
            if (!flewBefore) {
                fluids.flowPush(first.waterX, first.waterY, first.waterZ);
                fluids.flowPush(first.lavaX, first.lavaY, first.lavaZ);
            }
        } else if (around.recalled) {
            around.again();
        } else {
            around.lookAround(w, modern, !flewBefore);
        }
        ySizeAtPosY = ySize;
        if (legacy && sneaking && ySize < 0.2F) {
            // 1.7.10 EntityPlayerSP.onLivingUpdate.
            ySize = 0.2F;
        }
        if (first != null && inWater && sneaking && !flying) {
            // LocalPlayer.aiStep, 1.13+: the shift key sinks (goDownInWater).
            motionY -= 0.03999999910593033D;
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
        boolean slow = first != null ? first.slow : sneaking;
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
            if (first != null) {
                fluids.jump(first);
            } else if (inWater) {
                motionY += 0.03999999910593033D;
            } else if (flowing.inLava()) {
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
        } else if (first == null || !fluids.travel(w, first, moveStrafe, moveForward)) {
            moveWithHeading(w, moveStrafe, moveForward);
        }
        if (protocol >= Protocols.V1_21_2) {
            // Entity.applyEffectsFromBlocks, from 1.21.2 behind the whole travel, with the motion it leaves.
            footing.stepOnSlime(w);
        }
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
    void moveAny(BlockStates w, double dx, double dy, double dz) {
        if (Protocols.modernCollision(protocol)) {
            modernMove.move(w, dx, dy, dz);
        } else {
            legacyMove.move(w, dx, dy, dz);
        }
    }

    void jump() {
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

    /** The tick moved in a liquid (a start just reached knows it only from its own tick), lifted at a wall or not. */
    boolean movedInLiquid() {
        return otherMotionY == LIFT || motionY == LIFT;
    }

    private void moveWithHeading(BlockStates w, float strafe, float forward) {
        // EntityLivingBase.moveEntityWithHeading: a flying player takes neither liquid branch (isInWater still holds).
        if (Protocols.modernCollision(protocol)) {
            // travelInFluid took a liquid.
        } else if (inWater && !flying) {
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
            legacyMove.move(w, motionX, motionY, motionZ);
            motionX *= (double) f1;
            motionY *= 0.800000011920929D;
            motionZ *= (double) f1;
            motionY -= 0.02D;
            otherMotionY = LIFT;
            if (collidedHorizontally && walls.offsetFree(w, motionX, exitY(y0), motionZ)) {
                otherMotionY = motionY;
                motionY = LIFT;
            }
            return;
        } else if (flowing.inLava() && !flying) {
            double y0 = y;
            moveFlying(strafe, forward, 0.02F);
            correct();
            legacyMove.move(w, motionX, motionY, motionZ);
            motionX *= 0.5D;
            motionY *= 0.5D;
            motionZ *= 0.5D;
            motionY -= 0.02D;
            otherMotionY = LIFT;
            if (collidedHorizontally && walls.offsetFree(w, motionX, exitY(y0), motionZ)) {
                otherMotionY = motionY;
                motionY = LIFT;
            }
            return;
        }
        float f4 = 0.91F;
        float slip = 0.6F;
        if (onGround) {
            slip = around.startSlip(w);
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
        onLadder = around.startLadder(w);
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
                fallDistance = 0.0D;
                fallSlack = 0.0D;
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
        if ((collidedHorizontally || jumpKey && protocol >= Protocols.V1_14) && around.onLadder(w)) {
            other = motionY;
            motionY = 0.2D;
        }
        otherMotionY = (other - 0.08D) * DRAG;
        // The client sinks at 0.1 instead when the chunk at ((int) posX, (int) posZ) is not loaded on it
        // (moveEntityWithHeading, isRemote). Truncation, not floor: for a negative coordinate just below a chunk edge
        // that is the neighbouring chunk, which the moves read nowhere else.
        int cx = (int) x;
        int cz = (int) z;
        // 1.16.4+ ClientLevel.hasChunk is always true: the same branch is never taken, the player falls. Between 1.13
        // and 1.16.3 not read: not judged.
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

    void correct() {
        motionX += corrX;
        motionY += corrY;
        motionZ += corrZ;
    }

    float sin(float f) {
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

    void moveFlying(float strafe, float forward, float friction) {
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

    /**
     * Moves the player as a teleport does: {@link #placed}, and its supporting block stays ({@link
     * Footing#heldSupport}).
     */
    void place(double px, double py, double pz) {
        footing.heldSupport = true;
        footing.supportX = x;
        footing.supportY = y;
        footing.supportZ = z;
        x = px;
        y = py;
        z = pz;
        placed();
    }

    /** A teleport set this position ({@code Entity.setPosition}): {@link PlayerBox#exactX}. */
    public void placed() {
        box.exactX = true;
        box.exactY = true;
        box.exactZ = true;
        box.slipX = false;
        box.slipZ = false;
        box.setX = x;
        box.setY = y;
        box.setZ = z;
    }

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

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }

    public static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }

    /** The pose the box takes at the end of the client's tick ({@link PoseFit#endPose}). */
    public void endPose(BlockStates w) {
        poses.endPose(w);
    }
}
