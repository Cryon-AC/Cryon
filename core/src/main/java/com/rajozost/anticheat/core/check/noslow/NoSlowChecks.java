package com.rajozost.anticheat.core.check.noslow;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.movement.PendingMotions;
import com.rajozost.anticheat.core.movement.SpeedFollower;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.VanillaMath;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * NoSlowA for one player: while the client uses an item (sword block, drawn bow, food, potion, milk) its input moves it
 * at most a fifth as fast. See {@code docs/checks/noslow.md}.
 *
 * <h2>The slowdown</h2>
 * {@code EntityPlayerSP.onLivingUpdate} multiplies both movement inputs by 0.2 while {@code isUsingItem()}, and stops
 * the sprint in the same tick before the move (the forward input is then below 0.8). {@code EntityLivingBase} then
 * multiplies them by 0.98, and {@code Entity.moveFlying} only normalises inputs whose length is above 1, so even a
 * diagonal stays at 0.196 x sqrt 2 of the acceleration: 0.0277 on a plain floor (the movement speed attribute, 0.1
 * without Speed) and 0.0055 in the air (0.02). The tick's displacement is the previous displacement times the friction
 * chosen before that move (as in KeepSprintA) plus at most that input. NoSlow skips the 0.2; NoItemRelease stops using
 * the item on the client but never sends {@code C07 RELEASE_USE_ITEM}, so the server still sees it blocking. Both move
 * up to five times further than vanilla allows.
 *
 * <p>The attribute is the client's own ({@link SpeedFollower}): an {@code S20} the server wrote while it still had the
 * player sprinting puts the sprint modifier back, and a client that uses an item never calls {@code setSprinting}, so
 * it keeps the 1.3 for as long as it blocks.
 *
 * <h2>Sneaking at an edge</h2>
 * {@code Entity.moveEntity} shortens the move of a sneaking player on the ground in steps of 0.05 until it stays on the
 * block, per axis, and leaves the motion as it was: the displacement is then less than the motion the next move
 * carries. That motion lies between the displacement and what the move before carried plus the sneaking input. A tick
 * that only this range explains is neither passed nor failed.
 *
 * <h2>When the client uses its item</h2>
 * The client starts in the tick it sends {@code C08} with face 255, if the item is usable then; the platform reports
 * that from the server's inventory ({@link ConnectionEvents#traceItemUse}). It stops with {@code C07} release, a slot
 * change, a drop, a respawn, or when the server replaces the stack in its hand ({@link PlayerContext.ItemUseListener}).
 * Food, potions and milk also stop when the server finishes them ({@code S19} status 9), 32 server ticks after it
 * handled the {@code C08}: those are judged only while the client has answered at most {@link #CONSUME_TRANSACTIONS}
 * transactions past the one written before the {@code C08}. Uses of unknown kind (older traces) are never judged.
 *
 * <h2>What is not judged</h2>
 * Everything the move cannot be told from: walls, ice, slime, liquids, ladders (the platform's {@link MotionView}),
 * velocity and explosions, teleports, riding, creative and spectator, an open window (InventoryWalkA), pushes from
 * a player within reach of the boxes. Until the client has processed its first {@code S20} (a trace started
 * mid-session, or from before S20 was recorded) movement speed that the Speed effects do not explain is learned from
 * plain ground moves without an item in use.
 *
 * <h2>Slot changes</h2>
 * A number key or the mouse wheel changes the slot during {@code runTick}'s input; {@code EntityPlayer.onUpdate} then
 * sees another stack in hand and stops using the item before that tick's move, but the {@code C09} is only sent by
 * {@code updateController} at the start of the next tick, after the move's flying packet. So each tick is judged
 * only once the next flying packet arrived without a {@code C09} to another slot before it.
 *
 * <h2>1.9+ clients</h2>
 * The same 0.2 on both inputs in every release ({@code LocalPlayer.aiStep}; {@code docs/CLIENT-1.9.md}), with these
 * branches: from 1.14 (not 1.21.4) the sprint goes on while an item is in use, with its speed and its jump boost; the
 * release's motion cutoff, air speed, sneak edge and move threshold; no verdict on a span that may hold ticks without a
 * flying packet, near a player or mob the client pushes itself from, or on a floor that is not plain under the whole
 * box. When a use is sure: {@link SureUse}.
 *
 * <h2>Threads</h2>
 * Judgements are made on the network thread and queued; {@link #drain} runs them through the {@link MotionView} and
 * the buffer on the main thread, in order.
 */
public final class NoSlowChecks implements PlayerContext.TickListener, PlayerContext.MotionListener,
        PlayerContext.ItemUseListener, PlayerContext.FlagListener {

    /** {@code LivingEntity.jumpFromGround} while sprinting. */
    static final double JUMP_BOOST = (double) 0.2F;

    /** Float arithmetic in the client's movement code. */
    static final double EPSILON = 0.002D;
    /** Input while using an item: 0.2 x 0.98 per key, both keys of a diagonal kept (length below 1). */
    static final double USE_INPUT = (double) (0.2F * 0.98F) * Math.sqrt(2.0D);
    /**
     * A move this short along an axis is none: a 1.9-1.16.5 client that changes its pose builds its box anew, and the
     * middle of that box, which is its position, is up to an ulp away.
     */
    private static final double STILL = 1.0E-9D;
    /** Input while sneaking without an item in use, both keys of a diagonal. */
    static final double SNEAK_INPUT = (double) (0.3F * 0.98F) * Math.sqrt(2.0D);
    /** 0.16277136 / (0.6 * 0.91)^3, about 1: ground acceleration over the movement speed attribute, plain floor. */
    static final double GROUND_MULTIPLIER = 1.0001D;
    /** Ground acceleration without sprint and Speed (for learning the speed). */
    static final double WALK_ACCEL = 0.1D * GROUND_MULTIPLIER;
    /** Motion per axis a move may carry when the check does not know it (vanilla clamps an S12 to 3.9). */
    static final double UNKNOWN_MOTION = 4.0D;
    /** Sprinting ground acceleration, the most a move without item use needs (for learning the speed). */
    static final double SPRINT_ACCEL = 0.13D * GROUND_MULTIPLIER;
    /** {@code EntityPlayer.speedInAir}, not sprinting. */
    static final double AIR_ACCEL = (double) 0.02F;
    static final double AIR_FRICTION = (double) 0.91F;
    static final double GROUND_FRICTION = (double) (0.6F * 0.91F);
    /** A sprinting hit multiplies the attacker's motion by 0.6 (see KeepSprintA); a 2nd one only with Knockback. */
    static final double HIT_SLOWDOWN = 0.6D;
    static final int MAX_SLOWDOWNS = 4;
    /**
     * Transactions past the one written before a food/potion {@code C08} that the client may answer while it surely
     * still uses it: the server handles the packet in the tick that wrote that transaction at the earliest, finishes
     * 32 ticks later and only then writes {@code S19}, after the 31st transaction (one per tick, often more).
     */
    static final int CONSUME_TRANSACTIONS = 30;
    /** Highest learned speed factor (Speed III without a known effect) and how long it lasts without being needed. */
    static final double MAX_LEARNED_FACTOR = 1.6D;
    static final int LEARNED_TICKS = 1200;
    static final int MAX_QUEUED = 256;
    static final double HALF_WIDTH = 0.3D;
    static final double PLAYER_HEIGHT = 1.8D;
    /** Excess (blocks) at which a failure gets the full weight of 2. */
    static final double FULL_WEIGHT_AT = 0.05D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Network thread.
    private final SureUse use;
    private final PendingMotions motions = new PendingMotions();
    private int motionHold;
    private final SpeedFollower speed = new SpeedFollower();
    private double learnedFactor = 1.0D;
    private long learnedAt;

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
    /** The previous move may have been held at an edge; its motion is then at most {@link #boundX}, {@link #boundZ}. */
    private boolean prevHeld;
    private double boundX;
    private double boundZ;
    /** The client's release ({@link PlayerContext#protocol}), read every tick, and what follows from it. */
    private int protocol = Protocols.V1_8;
    private boolean modern;
    private double cutoff = 0.005D;
    private boolean cutByLength;
    private boolean sneakInAir;
    private boolean sneakByPose;
    /** 1.14+ (not 1.21.4): using an item does not stop the sprint. */
    private boolean sprintsUsing;
    private double radius = SelfState.OMITTED_POSITION_RADIUS;
    /** 1.9+: translator idle packets since the client's last own flying packet; ticks it may have skipped. */
    private int fillers;
    private boolean ghosts;
    private boolean prevGhosts;
    private boolean prevSprinting;
    private boolean prevSneaking;

    /** The last tick's judgement, queued when the next flying packet shows no slot change came before it. */
    private Judgement pending;
    private int pendingSlot;

    private long uses;
    private long unknownUses;
    private long switchedTicks;
    private long racedUses;
    private long reusesWhileUsing;
    private long sprintsWhileUsing;
    private long usingTicks;
    private long attacksWhileUsing;
    private long edgeTicks;

    // Main thread.
    private final ArrayDeque<Judgement> queue = new ArrayDeque<>();
    private final SubCheck a = new SubCheck(CheckType.NOSLOW_A);
    private long passes;
    private long judged;
    private double maxExcess;

    public NoSlowChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, 0);
    }

    /** {@code via}: the {@code SwordBlocking} feature bits of this server's ViaVersion (0 when none or unknown). */
    public NoSlowChecks(Supplier<CheckConfig> config, ViolationSink sink, int via) {
        this.config = config;
        this.sink = sink;
        this.use = new SureUse(via);
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.NOSLOW_A;
    }

    // ---- network thread ----------------------------------------------------------------------------------------

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        if (kind == ConnectionEvents.USE_UNKNOWN) {
            unknownUses++;
        } else if (SureUse.judged(kind)) {
            uses++;
            if (use.surely(player, player.latency().ackedSequence())) {
                // Minecraft.runTick only sends a use while no item is in use: the client stopped using the last one
                // without a release (NoItemRelease), or it never started. A fact for diagnostics; this use is judged.
                reusesWhileUsing++;
            }
        }
        if (!use.start(player, kind)) {
            // The client sent this before it processed a server packet that ends item use (the S2F that follows the
            // sword's durability loss on the hit before a block, typically): it stops using when that arrives.
            racedUses++;
        }
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        use.end(player, fromServer);
    }

    @Override
    public void onServerUseFlag(PlayerContext player, boolean using) {
        use.flag(player, using);
    }

    @Override
    public void onOwnStackChange(PlayerContext player) {
        use.end(player, false);
    }

    @Override
    public void onServerSlot(PlayerContext player) {
        use.slotSet();
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.ATTACK && SureUse.judged(use.kind())) {
            // A 1.8.9 client drops every attack click while it uses an item (Minecraft.runTick): it released first.
            attacksWhileUsing++;
        } else if (cause == PlayerContext.FlagCause.HELD_ITEM && pending != null && player.reportedSlot() != pendingSlot
                && use.switchedBeforeMove(player)) {
            // The client switched slots in the tick of the pending move and stopped using its item before it.
            pending = null;
            switchedTicks++;
        } else if (cause == PlayerContext.FlagCause.START_SPRINTING && use.surely(player, player.latency().ackedSequence())) {
            // onLivingUpdate never starts a sprint while an item is in use: NoItemRelease after its unsent release.
            sprintsWhileUsing++;
        }
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        motions.sent(player.latency().sentSequence());
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
        motions.sent(player.latency().sentSequence());
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        speed.onServerEffect(player, effectId, amplifier);
    }

    @Override
    public void onServerMovementSpeed(PlayerContext player, double base, long[] uuidMost, long[] uuidLeast,
                                      double[] amounts, int[] operations) {
        speed.onServerMovementSpeed(player, base, uuidMost, uuidLeast, amounts, operations);
    }

    @Override
    public void onServerSelfFlags(PlayerContext player, int flags) {
        speed.onServerSelfFlags(player, flags);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean idle = false;
        if (player.skipsTicks()) {
            if (player.tickStatusOnly()) {
                // The translator's idle packet, not a tick of the client.
                fillers = Math.min(fillers + 1, MovementPredictor.MAX_GHOSTS);
                return;
            }
            idle = fillers + player.skippedBeforeTick() > 0;
            fillers = 0;
        }
        ghosts = idle;
        version(player.protocol());
        if (pending != null) {
            enqueue(pending);
            pending = null;
        }
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        speed.tick(player);

        // A velocity or explosion the client may have applied sets the motion of this tick and the next.
        if (motions.tick(acked)) {
            motionHold = 2;
        }
        // Without the own entity id the player's velocity packets are not known (older traces).
        boolean usable = hasPrev && self.hasPosition() && self.hasLook() && player.selfEntityId() != -1
                && player.pendingTeleports() == 0 && player.placements() == prevTeleportAnswers
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !player.riding().possiblyRiding(player.selfEntityId(), acked)
                && !player.possiblyDead(acked)
                && player.openWindow() == -1
                && motionHold == 0;
        if (motionHold > 0) {
            motionHold--;
        }

        boolean using = use.surely(player, acked);
        if (using) {
            usingTicks++;
        }
        // The sneak state the move used: C0B is sent after it, right before its flying packet.
        boolean held = (prevOnGround || sneakInAir) && self.sneaking();
        if (usable && prevUsable && !ghosts && !prevGhosts) {
            if (using) {
                judge(player, self, acked, held);
            } else if (use.kind() == ConnectionEvents.USE_NONE && !speed.known()) {
                observeSpeed(self);
            }
        }
        boundMotion(self, usable, held);
        prevUsable = usable;
        ppX = prevX;
        ppY = prevY;
        ppZ = prevZ;
        ppExact = prevExact;
        ppOnGround = prevOnGround;
        hasPrev = self.hasPosition();
        prevX = self.baseX();
        prevY = self.baseY();
        prevZ = self.baseZ();
        prevExact = self.positionExact();
        prevOnGround = self.onGround();
        prevTeleportAnswers = player.placements();
        prevGhosts = ghosts;
        prevSprinting = maySprint(self);
        prevSneaking = self.sneaking();
    }

    /** The release's constants ({@link Protocols}); 1.8 and 1.7 keep the 1.8.9 ones. */
    private void version(int p) {
        if (p == protocol) {
            return;
        }
        protocol = p;
        modern = Protocols.newerThan18(p);
        cutoff = Protocols.motionCutoff(p);
        cutByLength = Protocols.horizontalCutoffByLength(p);
        sneakInAir = Protocols.sneakEdgeInAir(p);
        sneakByPose = Protocols.sneakSlowsByPose(p);
        sprintsUsing = !Protocols.sneakStopsSprint(p);
        radius = modern ? Protocols.movementThreshold(p) : SelfState.OMITTED_POSITION_RADIUS;
    }

    private static boolean maySprint(SelfState self) {
        return !self.sprintKnown() || self.sprinting();
    }

    /**
     * Bounds the motion the move that just ended had, per axis: the displacement itself unless it was held at an edge,
     * then at most what the move before carried plus the sneaking input.
     */
    private void boundMotion(SelfState self, boolean usable, boolean held) {
        double slack = (prevExact ? 0.0D : radius) + (self.positionExact() ? 0.0D : radius);
        double x = Math.abs(self.baseX() - prevX) + slack;
        double z = Math.abs(self.baseZ() - prevZ) + slack;
        if (!held) {
            boundX = x;
            boundZ = z;
        } else if (!usable || ghosts || prevGhosts) {
            boundX = UNKNOWN_MOTION;
            boundZ = UNKNOWN_MOTION;
        } else {
            double friction = ppOnGround ? GROUND_FRICTION : AIR_FRICTION;
            double input;
            if (sneakByPose && !prevSneaking) {
                // 1.14+: the shift key holds the move at once, but the slowdown and the sprint stop follow the pose, a
                // tick later.
                input = speed.maxSprint() * GROUND_MULTIPLIER + JUMP_BOOST;
            } else if (sprintsUsing) {
                input = speed.maxSprint() * GROUND_MULTIPLIER * SNEAK_INPUT + JUMP_BOOST;
            } else {
                input = groundAccel() * SNEAK_INPUT;
            }
            boundX = Math.max(x, boundX * friction + input);
            boundZ = Math.max(z, boundZ * friction + input);
        }
        prevHeld = held;
    }

    /**
     * Learns a movement speed above what the known Speed effects give, from flat moves on the ground without an item
     * in use (at most the sprinting acceleration). Ice or a push only raise it, which makes the check more lenient.
     */
    private void observeSpeed(SelfState self) {
        if (!ppOnGround || !prevOnGround || !ppExact || !prevExact || !self.positionExact()
                || Math.abs(self.baseY() - prevY) > EPSILON) {
            return;
        }
        double rx = (self.baseX() - prevX) - zeroSmall((prevX - ppX) * GROUND_FRICTION, (prevZ - ppZ) * GROUND_FRICTION);
        double rz = (self.baseZ() - prevZ) - zeroSmall((prevZ - ppZ) * GROUND_FRICTION, (prevX - ppX) * GROUND_FRICTION);
        double factor = Math.sqrt(rx * rx + rz * rz) / SPRINT_ACCEL;
        if (factor > groundAccel() / WALK_ACCEL + EPSILON) {
            learnedFactor = Math.min(MAX_LEARNED_FACTOR, Math.max(learnedFactor, factor));
            learnedAt = self.tick();
        }
        if (learnedFactor > 1.0D && self.tick() - learnedAt > LEARNED_TICKS) {
            learnedFactor = 1.0D;
        }
    }

    /** The most acceleration a client that is not sprinting gets on a plain floor. */
    private double groundAccel() {
        double accel = speed.maxWalk() * GROUND_MULTIPLIER;
        return speed.known() ? accel : Math.max(accel, WALK_ACCEL * learnedFactor);
    }

    private void judge(PlayerContext player, SelfState self, long acked, boolean held) {
        // moveEntityWithHeading picks friction and input from onGround before the move: the previous move's
        // friction from the state reported two ticks ago, this move's input from the previous state.
        double friction = ppOnGround ? GROUND_FRICTION : AIR_FRICTION;
        double fx = (prevX - ppX) * friction;
        double fz = (prevZ - ppZ) * friction;
        double dx = self.baseX() - prevX;
        double dz = self.baseZ() - prevZ;
        if (Math.abs(dx) <= STILL && zeroSmall(fx, fz) != 0.0D || Math.abs(dz) <= STILL && zeroSmall(fz, fx) != 0.0D) {
            // A component that did not move at all while the motion had one: a block stopped that axis.
            return;
        }
        double unreported = (ppExact ? 0.0D : radius) + 2.0D * (prevExact ? 0.0D : radius)
                + (self.positionExact() ? 0.0D : radius);
        // 1.14+ sprints on while it uses an item: the sprint's speed (the air speed of either tick's state) and jump.
        boolean sprint = sprintsUsing && (maySprint(self) || prevSprinting);
        double accel = !sprint ? prevOnGround ? groundAccel() : AIR_ACCEL
                : prevOnGround ? speed.maxSprint() * GROUND_MULTIPLIER : (double) Protocols.airSpeed(protocol, true, true);
        double allowed = accel * USE_INPUT;
        boolean mayBoost = sprint && prevOnGround
                && (self.baseY() > prevY || self.baseY() == prevY && !self.onGround());
        double jx = 0.0D;
        double jz = 0.0D;
        if (mayBoost) {
            float yawRad = self.yaw() * 0.017453292F;
            jx = -(double) (VanillaMath.sin(yawRad) * 0.2F);
            jz = (double) (VanillaMath.cos(yawRad) * 0.2F);
        }
        // A vanilla client may attack and then start blocking in one tick (Minecraft.runTick handles the attack key
        // before the use key): a sprinting hit slows the motion before the move. Not knowing whether it was
        // sprinting, the slowest explanation is taken.
        double input = Double.MAX_VALUE;
        double bx = 0.0D;
        double bz = 0.0D;
        double scale = 1.0D;
        for (int k = 0; k <= Math.min(player.movementAttacksThisTick(), MAX_SLOWDOWNS); k++) {
            for (int jump = 0; jump <= (mayBoost ? 1 : 0); jump++) {
                double sx = zeroSmall(fx * scale, fz * scale) + jump * jx;
                double sz = zeroSmall(fz * scale, fx * scale) + jump * jz;
                double rx = dx - sx;
                double rz = dz - sz;
                double r = Math.sqrt(rx * rx + rz * rz);
                if (r < input) {
                    input = r;
                    bx = sx;
                    bz = sz;
                }
            }
            scale *= HIT_SLOWDOWN;
        }
        double excess = input - allowed - unreported - EPSILON;
        if (excess > 0.0D && (held || prevHeld)) {
            input = edgeInput(player, dx, dz, fx, fz, friction, held, mayBoost);
            excess = input - allowed - unreported - EPSILON;
            if (excess <= 0.0D) {
                // An edge may explain it: neither pass nor fail.
                edgeTicks++;
                return;
            }
        }

        double margin = HALF_WIDTH + 0.05D;
        double[] box = {
                Math.min(ppX, Math.min(prevX, self.baseX())) - margin, Math.min(ppY, Math.min(prevY, self.baseY()))
                        + Protocols.insideMargin(protocol),
                Math.min(ppZ, Math.min(prevZ, self.baseZ())) - margin,
                Math.max(ppX, Math.max(prevX, self.baseX())) + margin,
                Math.max(ppY, Math.max(prevY, self.baseY())) + PLAYER_HEIGHT + 0.05D,
                Math.max(ppZ, Math.max(prevZ, self.baseZ())) + margin};
        self.addWebReach(protocol, box, margin, 0.0D, PLAYER_HEIGHT);
        String detail = excess <= 0.0D ? null : String.format("moved %.3f using %s, vanilla at most %.3f + %.4f "
                        + "input (%s, input %.4f = x%.1f)", Math.sqrt(dx * dx + dz * dz), kindName(use.kind()),
                Math.sqrt(bx * bx + bz * bz), allowed, prevOnGround ? "ground" : "air", input, input / allowed);
        pending = new Judgement(excess, detail, box, protocol, ppOnGround, ppX, ppY, ppZ, prevOnGround,
                prevX, prevY, prevZ, acked, player.uuid(), player.name(), player.latency().medianRttNanos());
        pendingSlot = player.reportedSlot();
    }

    /** The least input that explains the move if this one, or the one before, may have been held at an edge. */
    private double edgeInput(PlayerContext player, double dx, double dz, double fx, double fz, double friction,
                             boolean held, boolean boost) {
        double mostX = prevHeld ? boundX * friction : Math.abs(fx);
        double mostZ = prevHeld ? boundZ * friction : Math.abs(fz);
        double least = Double.MAX_VALUE;
        double scale = 1.0D;
        for (int k = 0; k <= Math.min(player.movementAttacksThisTick(), MAX_SLOWDOWNS); k++) {
            double x = edgeInput(dx, fx * scale, mostX * scale, held);
            double z = edgeInput(dz, fz * scale, mostZ * scale, held);
            // A crouched 1.14+ sprint jump adds its boost along the yaw: within the boost's length of it.
            least = Math.min(least, Math.max(0.0D, Math.sqrt(x * x + z * z) - (boost ? JUMP_BOOST : 0.0D)));
            scale *= HIT_SLOWDOWN;
        }
        return least;
    }

    /**
     * One axis: the motion carried into the move lies from {@code carried} to {@code most} in the same direction
     * (either one after a move held to a standstill), and the move is that plus the input or, held, less of it.
     */
    private double edgeInput(double move, double carried, double most, boolean held) {
        double low = carried > 0.0D ? zeroSmall(carried, 0.0D) : zeroSmall(-most, 0.0D);
        double high = carried < 0.0D ? zeroSmall(carried, 0.0D) : zeroSmall(most, 0.0D);
        double beyond = Math.max(0.0D, move - high);
        double below = Math.max(0.0D, low - move);
        if (!held) {
            return Math.max(beyond, below);
        }
        return move > STILL ? beyond : move < -STILL ? below : 0.0D;
    }

    private void enqueue(Judgement j) {
        synchronized (queue) {
            if (queue.size() == MAX_QUEUED) {
                queue.removeFirst();
            }
            queue.addLast(j);
        }
    }

    private static String kindName(int kind) {
        switch (kind) {
            case ConnectionEvents.USE_BLOCK:
                return "a sword block";
            case ConnectionEvents.USE_BOW:
                return "a bow";
            default:
                return "food/potion";
        }
    }

    /**
     * {@code EntityLivingBase.onLivingUpdate} zeroes motion components under the cutoff (0.005; 1.9+ 0.003) before
     * moving, from 1.21.5 the horizontal motion as a whole ({@code other}: the other component).
     */
    private double zeroSmall(double v, double other) {
        if (cutByLength) {
            return v * v + other * other < cutoff * cutoff ? 0.0D : v;
        }
        return Math.abs(v) < cutoff ? 0.0D : v;
    }

    // ---- main thread -------------------------------------------------------------------------------------------

    /** Judges the queued ticks against the blocks around the player. Main thread (or the replay thread). */
    public void drain(MotionView view) {
        CheckSettings s = config.get().get(CheckType.NOSLOW_A);
        while (true) {
            Judgement j;
            synchronized (queue) {
                j = queue.pollFirst();
            }
            if (j == null) {
                return;
            }
            if (!s.enabled) {
                continue;
            }
            if (!view.clear(j.box[0], j.box[1], j.box[2], j.box[3], j.box[4], j.box[5], j.acked)
                    || (j.groundFriction && !view.plainFloor(j.floorX, j.floorY, j.floorZ, j.acked))
                    || (j.onGroundAtStart && !view.plainFloorFor(j.protocol, j.startX, j.startY, j.startZ, j.acked))
                    || (Protocols.newerThan18(j.protocol) && (j.groundFriction
                    && !view.plainFloorFor(j.protocol, j.floorX, j.floorY, j.floorZ, j.acked)
                    || !view.unpushed(j.box[0], j.box[1], j.box[2], j.box[3], j.box[4], j.box[5])
                    || j.protocol >= Protocols.V1_15
                    && view.soulSandUnder(j.startX, j.startY, j.startZ, j.acked)))) {
                // A block may explain it: neither pass nor fail.
                continue;
            }
            if (j.excess <= 0.0D) {
                judged++;
                passes++;
                a.pass(s);
                continue;
            }
            if (j.excess <= s.margin) {
                // Within the margin: too close to the vanilla limit to tell.
                continue;
            }
            judged++;
            maxExcess = Math.max(maxExcess, j.excess);
            double weight = 1.0D + Math.min(1.0D, j.excess / FULL_WEIGHT_AT);
            a.failWeighted(j.player, j.name, j.pingNanos, s, sink, weight, j.excess, j.detail);
        }
    }

    public boolean hasQueued() {
        synchronized (queue) {
            return !queue.isEmpty();
        }
    }

    public double buffer() {
        return a.buffer();
    }

    public int violations() {
        return a.violations();
    }

    public long failures() {
        return a.failures();
    }

    public long passes() {
        return passes;
    }

    /** Ticks with an item in use run through {@link #drain} with clear surroundings (passed or failed). */
    public long judged() {
        return judged;
    }

    /** Largest excess of a failed tick (0 without failures). */
    public double maxExcess() {
        return maxExcess;
    }

    /** Item uses ({@code C08}) of a judged kind: sword, bow with arrows, food, drinkable potion, milk. */
    public long uses() {
        return uses;
    }

    /** Item uses without a {@code traceItemUse} before them (older traces): never judged. */
    public long unknownUses() {
        return unknownUses;
    }

    /** Uses not judged because a server packet that ends them was still on its way to the client. */
    public long racedUses() {
        return racedUses;
    }

    /** Ticks in use not judged because the client switched slots in them (its C09 follows the move). */
    public long switchedTicks() {
        return switchedTicks;
    }

    /** Ticks not judged because a sneaking move held at an edge explains them. */
    public long edgeTicks() {
        return edgeTicks;
    }

    /** Item uses that arrived while the last one should still be in use (NoItemRelease, autoblock). */
    public long reusesWhileUsing() {
        return reusesWhileUsing;
    }

    /** Sprint starts ({@code C0B}) while the item should be in use (NoItemRelease). */
    public long sprintsWhileUsing() {
        return sprintsWhileUsing;
    }

    /** Client ticks in which the item was surely in use (network thread). */
    public long usingTicks() {
        return usingTicks;
    }

    /**
     * Attacks that arrived while the client should still be using its item: a 1.8.9 client releases first (C07). The
     * NoItemRelease pattern, also autoblock; a fact for diagnostics, not judged.
     */
    public long attacksWhileUsing() {
        return attacksWhileUsing;
    }

    // ---- state -------------------------------------------------------------------------------------------------

    private static final class Judgement {
        /** Input beyond the vanilla limit (blocks); at most 0 is a pass. */
        final double excess;
        final String detail;
        final double[] box;
        final int protocol;
        final boolean groundFriction;
        final double floorX;
        final double floorY;
        final double floorZ;
        /** The last move ended on the ground there: slime under it slowed what the client kept of it. */
        final boolean onGroundAtStart;
        final double startX;
        final double startY;
        final double startZ;
        final long acked;
        final UUID player;
        final String name;
        final long pingNanos;

        Judgement(double excess, String detail, double[] box, int protocol, boolean groundFriction, double floorX,
                  double floorY, double floorZ, boolean onGroundAtStart, double startX, double startY, double startZ,
                  long acked, UUID player, String name, long pingNanos) {
            this.excess = excess;
            this.detail = detail;
            this.box = box;
            this.protocol = protocol;
            this.groundFriction = groundFriction;
            this.floorX = floorX;
            this.floorY = floorY;
            this.floorZ = floorZ;
            this.onGroundAtStart = onGroundAtStart;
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
