package com.rajozost.anticheat.core.check.noslow;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.speed.PendingMotions;
import com.rajozost.anticheat.core.check.speed.SpeedFollower;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;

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
 * <h2>Threads</h2>
 * Judgements are made on the network thread and queued; {@link #drain} runs them through the {@link MotionView} and
 * the buffer on the main thread, in order.
 */
public final class NoSlowChecks implements PlayerContext.TickListener, PlayerContext.MotionListener,
        PlayerContext.ItemUseListener, PlayerContext.FlagListener {

    /** Float arithmetic in the client's movement code. */
    static final double EPSILON = 0.002D;
    /** Input while using an item: 0.2 x 0.98 per key, both keys of a diagonal kept (length below 1). */
    static final double USE_INPUT = (double) (0.2F * 0.98F) * Math.sqrt(2.0D);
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
    static final double INSET = 0.001D;
    /** Excess (blocks) at which a failure gets the full weight of 2. */
    static final double FULL_WEIGHT_AT = 0.05D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Network thread.
    private int useKind = ConnectionEvents.USE_NONE;
    private long useSeq;
    /** Transaction written before the last server packet that ends item use on the client. */
    private long serverEndSeq = Long.MIN_VALUE;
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
        this.config = config;
        this.sink = sink;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.NOSLOW_A;
    }

    // ---- network thread ----------------------------------------------------------------------------------------

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        if (kind == ConnectionEvents.USE_UNKNOWN) {
            unknownUses++;
        } else if (kind != ConnectionEvents.USE_NONE && kind != ConnectionEvents.USE_UNCLEAR) {
            uses++;
        }
        if (judgedKind(kind) && surelyUsing(player.latency().ackedSequence())) {
            // Minecraft.runTick only sends a use while no item is in use: the client stopped using the last one
            // without a release (NoItemRelease), or it never started. A fact for diagnostics; this use is judged.
            reusesWhileUsing++;
        }
        if (judgedKind(kind) && player.latency().ackedSequence() <= serverEndSeq) {
            // The client sent this before it processed a server packet that ends item use (the S2F that follows the
            // sword's durability loss on the hit before a block, typically): it stops using when that arrives.
            racedUses++;
            kind = ConnectionEvents.USE_UNCLEAR;
        }
        // A new use of a consumable starts its 32 ticks again on the server.
        useKind = kind;
        useSeq = player.latency().sentSequence();
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        useKind = ConnectionEvents.USE_NONE;
        if (fromServer) {
            serverEndSeq = player.latency().sentSequence();
        }
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.ATTACK && judgedKind(useKind)) {
            // A 1.8.9 client drops every attack click while it uses an item (Minecraft.runTick): it released first.
            attacksWhileUsing++;
        } else if (cause == PlayerContext.FlagCause.HELD_ITEM && pending != null && player.heldSlot() != pendingSlot) {
            // The client switched slots in the tick of the pending move and stopped using its item before it.
            pending = null;
            switchedTicks++;
        } else if (cause == PlayerContext.FlagCause.START_SPRINTING && surelyUsing(player.latency().ackedSequence())) {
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

    private static boolean judgedKind(int kind) {
        return kind == ConnectionEvents.USE_BLOCK || kind == ConnectionEvents.USE_BOW
                || kind == ConnectionEvents.USE_CONSUME;
    }

    /** True if the client surely uses its item in the tick that just ended. */
    private boolean surelyUsing(long acked) {
        if (useKind == ConnectionEvents.USE_CONSUME) {
            return acked <= useSeq + CONSUME_TRANSACTIONS;
        }
        return useKind == ConnectionEvents.USE_BLOCK || useKind == ConnectionEvents.USE_BOW;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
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
                && player.pendingTeleports() == 0 && player.teleportAnswers() == prevTeleportAnswers
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !player.riding().possiblyRiding(player.selfEntityId(), acked)
                && !player.possiblyDead(acked)
                && player.openWindow() == -1
                && motionHold == 0;
        if (motionHold > 0) {
            motionHold--;
        }

        boolean using = surelyUsing(acked);
        if (using) {
            usingTicks++;
        }
        // The sneak state the move used: C0B is sent after it, right before its flying packet.
        boolean held = prevOnGround && self.sneaking();
        if (usable && prevUsable) {
            if (using) {
                judge(player, self, acked, held);
            } else if (useKind == ConnectionEvents.USE_NONE && !speed.known()) {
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
        prevX = self.x();
        prevY = self.y();
        prevZ = self.z();
        prevExact = self.positionExact();
        prevOnGround = self.onGround();
        prevTeleportAnswers = player.teleportAnswers();
    }

    /**
     * Bounds the motion the move that just ended had, per axis: the displacement itself unless it was held at an edge,
     * then at most what the move before carried plus the sneaking input.
     */
    private void boundMotion(SelfState self, boolean usable, boolean held) {
        double slack = (prevExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS);
        double x = Math.abs(self.x() - prevX) + slack;
        double z = Math.abs(self.z() - prevZ) + slack;
        if (!held) {
            boundX = x;
            boundZ = z;
        } else if (!usable) {
            boundX = UNKNOWN_MOTION;
            boundZ = UNKNOWN_MOTION;
        } else {
            double friction = ppOnGround ? GROUND_FRICTION : AIR_FRICTION;
            double input = groundAccel() * SNEAK_INPUT;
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
                || Math.abs(self.y() - prevY) > EPSILON) {
            return;
        }
        double rx = (self.x() - prevX) - zeroSmall((prevX - ppX) * GROUND_FRICTION);
        double rz = (self.z() - prevZ) - zeroSmall((prevZ - ppZ) * GROUND_FRICTION);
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
        double dx = self.x() - prevX;
        double dz = self.z() - prevZ;
        if ((dx == 0.0D && zeroSmall(fx) != 0.0D) || (dz == 0.0D && zeroSmall(fz) != 0.0D)) {
            // A component that did not move at all while the motion had one: a block stopped that axis.
            return;
        }
        double unreported = (ppExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + 2.0D * (prevExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS);
        double allowed = (prevOnGround ? groundAccel() : AIR_ACCEL) * USE_INPUT;
        // A vanilla client may attack and then start blocking in one tick (Minecraft.runTick handles the attack key
        // before the use key): a sprinting hit slows the motion before the move. Not knowing whether it was
        // sprinting, the slowest explanation is taken.
        double input = Double.MAX_VALUE;
        double bx = 0.0D;
        double bz = 0.0D;
        double scale = 1.0D;
        for (int k = 0; k <= Math.min(player.movementAttacksThisTick(), MAX_SLOWDOWNS); k++) {
            double sx = zeroSmall(fx * scale);
            double sz = zeroSmall(fz * scale);
            double rx = dx - sx;
            double rz = dz - sz;
            double r = Math.sqrt(rx * rx + rz * rz);
            if (r < input) {
                input = r;
                bx = sx;
                bz = sz;
            }
            scale *= HIT_SLOWDOWN;
        }
        double excess = input - allowed - unreported - EPSILON;
        if (excess > 0.0D && (held || prevHeld)) {
            input = edgeInput(player, dx, dz, fx, fz, friction, held);
            excess = input - allowed - unreported - EPSILON;
            if (excess <= 0.0D) {
                // An edge may explain it: neither pass nor fail.
                edgeTicks++;
                return;
            }
        }

        double margin = HALF_WIDTH + 0.05D;
        double[] box = {
                Math.min(ppX, Math.min(prevX, self.x())) - margin, Math.min(ppY, Math.min(prevY, self.y())) + INSET,
                Math.min(ppZ, Math.min(prevZ, self.z())) - margin,
                Math.max(ppX, Math.max(prevX, self.x())) + margin,
                Math.max(ppY, Math.max(prevY, self.y())) + PLAYER_HEIGHT + 0.05D,
                Math.max(ppZ, Math.max(prevZ, self.z())) + margin};
        String detail = excess <= 0.0D ? null : String.format("moved %.3f using %s, vanilla at most %.3f + %.4f "
                        + "input (%s, input %.4f = x%.1f)", Math.sqrt(dx * dx + dz * dz), kindName(useKind),
                Math.sqrt(bx * bx + bz * bz), allowed, prevOnGround ? "ground" : "air", input, input / allowed);
        pending = new Judgement(excess, detail, box, ppOnGround, ppX, ppY, ppZ, acked, player.uuid(),
                player.name(), player.latency().medianRttNanos());
        pendingSlot = player.heldSlot();
    }

    /** The least input that explains the move if this one, or the one before, may have been held at an edge. */
    private double edgeInput(PlayerContext player, double dx, double dz, double fx, double fz, double friction,
                             boolean held) {
        double mostX = prevHeld ? boundX * friction : Math.abs(fx);
        double mostZ = prevHeld ? boundZ * friction : Math.abs(fz);
        double least = Double.MAX_VALUE;
        double scale = 1.0D;
        for (int k = 0; k <= Math.min(player.movementAttacksThisTick(), MAX_SLOWDOWNS); k++) {
            double x = edgeInput(dx, fx * scale, mostX * scale, held);
            double z = edgeInput(dz, fz * scale, mostZ * scale, held);
            least = Math.min(least, Math.sqrt(x * x + z * z));
            scale *= HIT_SLOWDOWN;
        }
        return least;
    }

    /**
     * One axis: the motion carried into the move lies from {@code carried} to {@code most} in the same direction
     * (either one after a move held to a standstill), and the move is that plus the input or, held, less of it.
     */
    private static double edgeInput(double move, double carried, double most, boolean held) {
        double low = carried > 0.0D ? zeroSmall(carried) : zeroSmall(-most);
        double high = carried < 0.0D ? zeroSmall(carried) : zeroSmall(most);
        double beyond = Math.max(0.0D, move - high);
        double below = Math.max(0.0D, low - move);
        if (!held) {
            return Math.max(beyond, below);
        }
        return move > 0.0D ? beyond : move < 0.0D ? below : 0.0D;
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

    private static double zeroSmall(double v) {
        // EntityLivingBase.onLivingUpdate zeroes motion components under 0.005 before moving.
        return Math.abs(v) < 0.005D ? 0.0D : v;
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
                    || (j.groundFriction && !view.plainFloor(j.floorX, j.floorY, j.floorZ, j.acked))) {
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
        final boolean groundFriction;
        final double floorX;
        final double floorY;
        final double floorZ;
        final long acked;
        final UUID player;
        final String name;
        final long pingNanos;

        Judgement(double excess, String detail, double[] box, boolean groundFriction, double floorX, double floorY,
                  double floorZ, long acked, UUID player, String name, long pingNanos) {
            this.excess = excess;
            this.detail = detail;
            this.box = box;
            this.groundFriction = groundFriction;
            this.floorX = floorX;
            this.floorY = floorY;
            this.floorZ = floorZ;
            this.acked = acked;
            this.player = player;
            this.name = name;
            this.pingNanos = pingNanos;
        }
    }
}
