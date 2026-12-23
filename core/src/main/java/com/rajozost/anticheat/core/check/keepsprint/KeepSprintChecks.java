package com.rajozost.anticheat.core.check.keepsprint;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.movement.SpeedFollower;
import com.rajozost.anticheat.core.check.wtap.SprintEchoes;
import com.rajozost.anticheat.core.combat.AttackCharge;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.VanillaMath;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * KeepSprintA and KeepSprintB for one player: after a sprinting hit on a player the client must lose 40% of its
 * horizontal motion, no less (A) and no more (B). See {@code docs/checks/keepsprint.md}.
 *
 * <h2>The hit</h2>
 * {@code EntityPlayer.attackTargetEntityWithCurrentItem} counts sprinting as one knockback level. When the hit lands
 * ({@code EntityOtherPlayerMP.attackEntityFrom} always returns true on the client) and the knockback level is above
 * zero, it multiplies the attacker's x/z motion by 0.6 and stops its sprint. A second hit in the same tick only slows
 * again with a Knockback enchantment. Mobs never slow the attacker on the client ({@code attackEntityFrom} returns
 * false there). The attack runs in {@code clickMouse}, before {@code onLivingUpdate} moves the player, so the move
 * reported by the flying packet that ends the tick carries the slowdown.
 *
 * <h2>The move</h2>
 * The tick's displacement is the previous displacement times the friction chosen before that move (0.91 in the air,
 * 0.6 x 0.91 on a plain floor), times 0.6 per slowing hit, with components under 0.005 zeroed, plus a sprint jump
 * (0.2 along the yaw) and at most one input acceleration along one of the eight key directions (0.026 in the air,
 * 0.13 on the ground with sprint, times Speed). A KeepSprint client keeps a factor above 0.6 (Slinky "Retained
 * speed"). A hit fails when no vanilla factor explains the move and some factor from 0.62 to 1.0 does; it passes when
 * 0.6 does and 1.0 does not. KeepSprintB is the mirror for clients that lose more (Slinky "Retained speed" below
 * 60%): a hit fails when no vanilla factor explains the move and some factor from 0 to 0.58 does; it passes when 0.6
 * does and 0 does not. Everything else is unclear: walls (the platform's {@link MotionView}), ice and slime
 * (other friction), steps and cut jumps, sneaking at edges, pushes from a player within reach of the boxes, a velocity
 * or explosion, moves too slow to tell. The ground acceleration follows the
 * movement speed attribute the server sent ({@link SpeedFollower}); while that is not known (a trace started
 * mid-session) Speed levels are learned from plain ground moves without hits.
 *
 * <h2>Was the client sprinting?</h2>
 * The client reports sprint changes ({@code C0B}) at the end of its tick, after its clicks, so the state after the
 * previous tick's packets is the one the hit saw. One thing changes it unseen: the server echoes the player's own
 * entity flags ({@code S1C}) whenever they change, and the echo overwrites the client's sprint flag with the server's.
 * The server stops the sprint itself on a damaging sprint hit, so after a hit the echo of the next flag change (the
 * hit itself, sneaking, blocking) may say "not sprinting". A client holding the sprint key starts sprinting again in
 * the same tick, after the click, and sends nothing; only a hit in the first tick after such an echo is unslowed. A
 * hit is therefore not judged while an echo with the sprint bit off may have been processed right before the hit's
 * tick ({@link SprintEchoes}): exactly the tick that answered the transaction before the echo and not yet the one after
 * it, where the stream reports the echoes; guessed from the packets that may have changed the server's flags in older
 * traces. After a catch-up burst of transactions (a frozen client) the order of echo and hit is unknown and the hit is
 * not judged either. An echo only ever leaves a hit unslowed, never slowed more, so KeepSprintB judges hits inside echo
 * windows too.
 *
 * <h2>1.9+ clients (ViaVersion)</h2>
 * {@code Player.attack} counts sprinting as knockback only when the attack charge was above 0.9 (decompiled 1.21.11
 * and 26.1, the same from 1.9), and only that knockback slows the attacker and ends its sprint
 * ({@code causeExtraKnockback}); a Knockback enchantment does until 1.20.6, never from 1.21 on (the client no longer
 * counts it). A tick is judged only when its first attack was surely charged ({@link AttackCharge#FULL}: with
 * ViaVersion's attack speed any attack not preceded by a reset in its own tick or a new item at the end of the
 * previous one, otherwise one 5 ticks after the last reset); an attack earlier in the tick on anything reset the
 * charge, so later player hits only slow with the enchantment, which the factors already allow. The rest is the 1.8
 * model: {@code RemotePlayer.hurtClient} returns true and mobs never slow the attacker, the attack runs before the
 * move, friction, input and sprint jump are the same; the release's motion cutoff ({@link Protocols#motionCutoff},
 * by length from 1.21.5) and its sneak rule (held back at edges in the air from 1.16.2) apply. A tick it sent nothing for
 * may hide a hit's move: such a tick is not judged ({@link #fromRest}).
 *
 * <h2>Threads</h2>
 * Judgements are made on the network thread and queued; {@link #drain} runs them through the {@link MotionView} and
 * the buffer on the main thread, in order.
 */
public final class KeepSprintChecks implements PlayerContext.TickListener, PlayerContext.MotionListener,
        PlayerContext.FlagListener, AttackListener {

    /** Moves whose expected part (previous move times friction) is smaller than this are not judged. */
    static final double MIN_BASE = 0.1D;
    /** Float arithmetic in the client's movement code. */
    static final double EPSILON = 0.002D;
    static final double SLOWDOWN = 0.6D;
    static final double SPRINT_JUMP_BOOST = (double) 0.2F;
    static final double JUMP_MOTION = (double) 0.42F;
    /** Ground acceleration while sprinting at friction 0.6: 0.1 * 1.3 * 0.16277136 / (0.6 * 0.91)^3. */
    static final double GROUND_MULTIPLIER = 1.0001D;
    static final double GROUND_ACCEL = 0.13D * GROUND_MULTIPLIER;
    /** {@code EntityPlayer.speedInAir} * 1.3 for sprinting. */
    static final double AIR_ACCEL = (double) 0.026F;
    static final double AIR_FRICTION = (double) 0.91F;
    static final double GROUND_FRICTION = (double) (0.6F * 0.91F);
    /** Factors tried for a KeepSprint client: 0.62, 0.64 ... 1.0 (A) and 0, 0.02 ... 0.58 (B). */
    static final double KEEP_STEP = 0.02D;
    static final int MAX_SLOWDOWNS = 4;
    /** Transactions the client may answer between two of its ticks before the tick counts as a catch-up burst. */
    static final int MAX_ACK_STEP = 4;
    /** Highest Speed level learned from moves (Speed V), and how long a learned level lasts without being needed. */
    static final int MAX_LEARNED_SPEED = 4;
    static final int LEARNED_SPEED_TICKS = 1200;
    static final int MAX_PENDING = 8;
    static final int MAX_QUEUED = 256;
    static final int SPEED = 1;
    static final int WEAKNESS = 18;
    static final double HALF_WIDTH = 0.3D;
    static final double PLAYER_HEIGHT = 1.8D;
    /** The moves of ticks the client sent nothing for, together at most its threshold, and what the next one carries on. */
    static final double SKIPPED_MOVE = 0.03D * (1.0D + 2.0D * GROUND_FRICTION) + EPSILON;
    /** Magnitude (blocks) at which a failure gets the full weight of 2. */
    static final double FULL_WEIGHT_AT = 0.1D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Network thread.
    private final ArrayDeque<Long> velocities = new ArrayDeque<>();
    private final SprintEchoes echoes = new SprintEchoes();
    private final SpeedFollower attribute = new SpeedFollower();
    private final Effect speed = new Effect();
    private final Effect weakness = new Effect();
    private long explosionSeq = -1;
    private int learnedSpeed;
    private long learnedAt;
    /** Ticks still affected by a velocity or explosion the client applied. */
    private int motionHold;

    private int playerHits;
    private boolean unclearAttack;
    /** The tick's first attack (on anything) was a player hit with a surely full charge (1.9+). */
    private boolean firstAttackSeen;
    private boolean firstCharged;
    /** The client's release and what follows from it ({@link #version}). */
    private int protocol = Integer.MIN_VALUE;
    private boolean modern;
    private double cutoff = 0.005D;
    private boolean cutByLength;
    private boolean sneakInAir;
    /** A move the client leaves out is long enough to count (1.9-1.18.1). */
    private boolean maySkip;
    /** 1.21+: the client no longer counts a Knockback enchantment, so only the tick's first (charged) hit slows. */
    private boolean oneSlowdown;
    private long ackedAtAttack = -1;

    private boolean hasPrev;
    private double prevX;
    private double prevY;
    private double prevZ;
    private boolean prevExact;
    private boolean prevOnGround;
    private boolean prevSneaking;
    private boolean prevSprinting;
    private long prevAcked;
    private long ppAcked;
    private long prevTeleportAnswers;
    private boolean prevUsable;
    /** The previous move followed from the one before it without a block or push in the way. */
    private boolean prevFree;
    private double ppX;
    private double ppY;
    private double ppZ;
    private boolean ppExact;
    private boolean ppOnGround;

    private long sprintHits;

    // Main thread.
    private final ArrayDeque<Judgement> queue = new ArrayDeque<>();
    /** The axes {@link #directions} left for {@link #dirsSin} and {@link #dirsCos}: network thread only. */
    private final double[] dirs = new double[AXES * 2];
    private float dirsSin = Float.NaN;
    private float dirsCos = Float.NaN;
    private final Tally tallyA = new Tally(CheckType.KEEPSPRINT_A);
    private final Tally tallyB = new Tally(CheckType.KEEPSPRINT_B);
    private double maxKept;
    private double minKept = Double.NaN;
    private long echoPasses;
    private long echoFailures;
    private long blockedHits;
    private long floorHits;

    public KeepSprintChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.KEEPSPRINT_A || type == CheckType.KEEPSPRINT_B;
    }

    // ---- network thread ----------------------------------------------------------------------------------------

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        echoes.onFlagPacket(cause, target, player.latency().sentSequence());
    }

    @Override
    public void onServerSelfFlags(PlayerContext player, int flags) {
        echoes.onSelfFlags(flags, player.latency().sentSequence());
        attribute.onServerSelfFlags(player, flags);
    }

    @Override
    public void onServerMovementSpeed(PlayerContext player, double base, long[] uuidMost, long[] uuidLeast,
                                      double[] amounts, int[] operations) {
        attribute.onServerMovementSpeed(player, base, uuidMost, uuidLeast, amounts, operations);
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        if (velocities.size() == MAX_PENDING) {
            velocities.removeFirst();
        }
        velocities.addLast(player.latency().sentSequence());
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
        explosionSeq = player.latency().sentSequence();
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        long seq = player.latency().sentSequence();
        attribute.onServerEffect(player, effectId, amplifier);
        if (effectId == SPEED) {
            speed.set(amplifier + 1, seq);
        } else if (effectId == WEAKNESS) {
            weakness.set(amplifier + 1, seq);
        }
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        switch (attack.status) {
            case OK:
            case DEGRADED:
            case UNAIMED:
                // A player entity on the client: the hit lands there.
                playerHits++;
                break;
            case UNKNOWN_TARGET:
                // Not a player: attackEntityFrom returns false on the client, no slowdown.
                break;
            default:
                unclearAttack = true;
                break;
        }
        if (attack.afterEntityAction) {
            // Not the order a vanilla client sends (KillAuraA): the sprint state at the hit is not known.
            unclearAttack = true;
        }
        if (!firstAttackSeen) {
            firstAttackSeen = true;
            firstCharged = attack.charge == AttackCharge.FULL && (attack.status == AttackResult.Status.OK
                    || attack.status == AttackResult.Status.DEGRADED || attack.status == AttackResult.Status.UNAIMED);
        }
        ackedAtAttack = Math.max(ackedAtAttack, attack.ackedSequenceAtArrival);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        version(player);
        attribute.tick(player);
        // 1.21+: a later hit of the tick has a reset charge and no enchantment counts, so it never slows.
        int hits = oneSlowdown ? Math.min(playerHits, 1) : playerHits;
        // 1.9+: the sprint knockback needs the first attack of the tick to have been charged (class comment).
        boolean unclear = unclearAttack || (modern && hits > 0 && !firstCharged);
        long hitAcked = ackedAtAttack;
        playerHits = 0;
        unclearAttack = false;
        ackedAtAttack = -1;
        firstAttackSeen = false;
        firstCharged = false;

        // A velocity or explosion the client may have applied sets the motion of this tick and the next.
        boolean motion = false;
        while (!velocities.isEmpty() && velocities.peekFirst() <= acked) {
            motion = true;
            if (velocities.peekFirst() < acked) {
                velocities.removeFirst();
            } else {
                break;
            }
        }
        if (explosionSeq >= 0 && explosionSeq <= acked) {
            motion = true;
            if (explosionSeq < acked) {
                explosionSeq = -1;
            }
        }
        if (motion) {
            motionHold = 2;
        }
        boolean usable = hasPrev && self.hasPosition() && self.hasLook()
                && player.pendingTeleports() == 0 && player.placements() == prevTeleportAnswers
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !(player.selfEntityId() != -1 && player.riding().possiblyRiding(player.selfEntityId(), acked))
                && !player.possiblyDead(acked)
                && motionHold == 0;
        if (motionHold > 0) {
            motionHold--;
        }

        if (usable && prevUsable && hits == 0 && !unclear && !attribute.known()) {
            observeSpeed(self);
        }
        // The client caught up on many server ticks at once (a freeze, a burst after packet loss): it may have run
        // several ticks in one frame right after the packets, so the order of echo and hit is not known.
        boolean burst = acked - prevAcked > MAX_ACK_STEP || prevAcked - ppAcked > MAX_ACK_STEP;
        boolean skipped = usable && maySkip && prevOnGround && player.tickGap() > 0 && fromRest(self);
        if (usable && prevUsable && hits > 0 && !unclear && !burst && !skipped && prevSprinting
                && weakness.max() == 0) {
            sprintHits++;
            judge(player, self, acked, hits,
                    echoes.possible(player.selfFlagsReported(), hitAcked, prevAcked));
        }
        prevFree = usable && prevUsable && !unclear && !skipped && freeMove(self, hits);
        echoes.tickEnd(self.sprinting(), acked);

        prevUsable = usable;
        ppX = prevX;
        ppY = prevY;
        ppZ = prevZ;
        ppExact = prevExact;
        ppOnGround = prevOnGround;
        speed.settle(acked);
        weakness.settle(acked);
        hasPrev = self.hasPosition();
        prevX = self.x();
        prevY = self.y();
        prevZ = self.z();
        prevExact = self.positionExact();
        prevOnGround = self.onGround();
        prevSneaking = self.sneaking();
        // C0Bs of this tick arrived before its flying packet: this is the state the next tick's hits see.
        prevSprinting = self.sprinting();
        ppAcked = prevAcked;
        prevAcked = acked;
        prevTeleportAnswers = player.placements();
    }

    /**
     * Learns the ground acceleration from moves without hits: a trace that starts mid-session does not know the
     * Speed effects the player already had, and plugins may change the movement speed attribute. Only a level that
     * explains a whole plain-ground move is learned, so walls and ice raise nothing.
     */
    private void observeSpeed(SelfState self) {
        if (!ppOnGround || !prevOnGround || prevSneaking || self.sneaking() || !ppExact || !prevExact
                || !self.positionExact()) {
            return;
        }
        double bx = (prevX - ppX) * GROUND_FRICTION;
        double bz = (prevZ - ppZ) * GROUND_FRICTION;
        double dx = self.x() - prevX;
        double dz = self.z() - prevZ;
        boolean jumped = self.y() - prevY >= JUMP_MOTION - EPSILON;
        float yawRad = self.yaw() * (float) Math.PI / 180.0F;
        float sin = VanillaMath.sin(yawRad);
        float cos = VanillaMath.cos(yawRad);
        directions(sin, cos);
        for (int level = 0; level <= MAX_LEARNED_SPEED; level++) {
            if (miss(bx, bz, 1.0D, dx, dz, jumped, groundAccel(level), sin, cos) <= EPSILON) {
                if (level >= learnedSpeed) {
                    learnedSpeed = level;
                    learnedAt = self.tick();
                }
                break;
            }
        }
        if (learnedSpeed > 0 && self.tick() - learnedAt > LEARNED_SPEED_TICKS) {
            learnedSpeed = 0;
        }
    }

    /** A free jump of Jump Boost 0 to II: 0.42, 0.52 or 0.62 up in the first tick. */
    static boolean cleanJump(double dy, double slack) {
        for (int level = 0; level <= 2; level++) {
            if (Math.abs(dy - (JUMP_MOTION + 0.1D * level)) <= slack) {
                return true;
            }
        }
        return false;
    }

    /**
     * The most a sprinting client accelerates on a plain floor in this tick: by the movement speed attribute the server
     * sent it, or while that is not known by the Speed effects and moves seen so far.
     */
    private double groundAccel() {
        return attribute.known() ? attribute.maxSprint() * GROUND_MULTIPLIER
                : groundAccel(Math.max(speed.max(), learnedSpeed));
    }

    static double groundAccel(int speedLevel) {
        return GROUND_ACCEL * (1.0D + 0.2D * speedLevel);
    }

    private void judge(PlayerContext player, SelfState self, long acked, int hits, boolean echo) {
        double px = prevX - ppX;
        double pz = prevZ - ppZ;
        // moveEntityWithHeading picks friction and input from onGround before the move: the previous move's
        // friction from the state reported two ticks ago, this move's input from the previous state.
        double friction = ppOnGround ? GROUND_FRICTION : AIR_FRICTION;
        double bx = px * friction;
        double bz = pz * friction;
        if (Math.sqrt(bx * bx + bz * bz) < MIN_BASE) {
            return;
        }
        if ((prevOnGround || sneakInAir) && (prevSneaking || self.sneaking())) {
            // Sneaking on the ground stops at edges (Entity.moveEntity), from 1.16.2 also in the air near ground.
            return;
        }
        double unreported = (ppExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + 2.0D * (prevExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS);
        double slack = unreported + EPSILON;
        double dx = self.x() - prevX;
        double dy = self.y() - prevY;
        double dz = self.z() - prevZ;
        boolean jumped = prevOnGround && dy > EPSILON;
        if (jumped && !cleanJump(dy, slack)) {
            // A rise off the ground that is no free jump: a step, a slab or a ceiling touched the player.
            return;
        }
        double accel = prevOnGround ? groundAccel() : AIR_ACCEL;
        float yawRad = self.yaw() * (float) Math.PI / 180.0F;
        float sin = VanillaMath.sin(yawRad);
        float cos = VanillaMath.cos(yawRad);
        directions(sin, cos);

        // A component that did not move at all while the motion had one: a block stopped that axis.
        if ((Math.abs(dx) <= STILL && cut(bx * SLOWDOWN, bz * SLOWDOWN) != 0.0D)
                || (Math.abs(dz) <= STILL && cut(bz * SLOWDOWN, bx * SLOWDOWN) != 0.0D)) {
            return;
        }
        double vanilla = Double.MAX_VALUE;
        double scale = 1.0D;
        for (int k = 1; k <= Math.min(hits, MAX_SLOWDOWNS); k++) {
            scale *= SLOWDOWN;
            vanilla = Math.min(vanilla, miss(bx, bz, scale, dx, dz, jumped, accel, sin, cos));
        }
        vanilla -= slack;
        double kept = Double.NaN;
        double low = Double.NaN;
        Outcome outcome;
        Outcome lowOutcome;
        if (vanilla <= 0.0D) {
            // A vanilla hit: a pass unless the motion unslowed, or stopped, explains the move as well.
            double full = miss(bx, bz, 1.0D, dx, dz, jumped, accel, sin, cos) - slack;
            outcome = full > 0.0D ? Outcome.PASS : Outcome.UNCLEAR;
            double none = miss(bx, bz, 0.0D, dx, dz, jumped, accel, sin, cos) - slack;
            lowOutcome = none > 0.0D ? Outcome.PASS : Outcome.UNCLEAR;
        } else {
            double keptMiss = Double.MAX_VALUE;
            for (int i = 1; SLOWDOWN + i * KEEP_STEP <= 1.0D + 1.0e-9D; i++) {
                double s = SLOWDOWN + i * KEEP_STEP;
                double m = miss(bx, bz, s, dx, dz, jumped, accel, sin, cos) - slack;
                if (m < keptMiss) {
                    keptMiss = m;
                    kept = s;
                }
            }
            // Only after a free move: one that did not follow from the move before it says the model is off here.
            outcome = keptMiss <= 0.0D && prevFree ? Outcome.FAIL : Outcome.UNCLEAR;
            double lowMiss = Double.MAX_VALUE;
            for (int i = 0; i * KEEP_STEP < SLOWDOWN - 1.0e-9D; i++) {
                double s = i * KEEP_STEP;
                double m = miss(bx, bz, s, dx, dz, jumped, accel, sin, cos) - slack;
                if (m < lowMiss) {
                    lowMiss = m;
                    low = s;
                }
            }
            // A block that cut the previous move also zeroed that axis' motion, which looks like a lost factor.
            lowOutcome = lowMiss <= 0.0D && prevFree && !axisCut(bx, bz, hits, dx, dz, jumped, accel, sin, cos, slack)
                    ? Outcome.FAIL : Outcome.UNCLEAR;
            if (keptMiss <= 0.0D && lowMiss <= 0.0D) {
                // Both a kept and a lost factor fit (the input direction is far from the motion): which one is unknown.
                outcome = Outcome.UNCLEAR;
                lowOutcome = Outcome.UNCLEAR;
            }
        }
        if (outcome == Outcome.UNCLEAR && lowOutcome == Outcome.UNCLEAR) {
            return;
        }
        double margin = HALF_WIDTH + 0.05D;
        double[] box = {
                Math.min(ppX, Math.min(prevX, self.x())) - margin, Math.min(ppY, Math.min(prevY, self.y()))
                        + MotionView.INSET,
                Math.min(ppZ, Math.min(prevZ, self.z())) - margin,
                Math.max(ppX, Math.max(prevX, self.x())) + margin,
                Math.max(ppY, Math.max(prevY, self.y())) + PLAYER_HEIGHT + 0.05D,
                Math.max(ppZ, Math.max(prevZ, self.z())) + margin};
        self.addWebReach(protocol, box, margin, 0.0D, PLAYER_HEIGHT);
        double expected = Math.sqrt(bx * bx + bz * bz) * SLOWDOWN;
        double moved = Math.sqrt(dx * dx + dz * dz);
        if (outcome != Outcome.UNCLEAR) {
            enqueue(new Judgement(CheckType.KEEPSPRINT_A, echo, outcome == Outcome.PASS, Math.max(0.0D, vanilla),
                    kept, moved, expected, prevOnGround, hits, box, ppOnGround, ppX, ppY, ppZ, protocol, prevX, prevY,
                    prevZ, acked, player.uuid(), player.name(), player.latency().medianRttNanos()));
        }
        if (lowOutcome != Outcome.UNCLEAR) {
            // An echo can only leave the hit unslowed, so it does not hide a stronger slowdown.
            enqueue(new Judgement(CheckType.KEEPSPRINT_B, false, lowOutcome == Outcome.PASS, Math.max(0.0D, vanilla),
                    low, moved, expected, prevOnGround, hits, box, ppOnGround, ppX, ppY, ppZ, protocol, prevX, prevY,
                    prevZ, acked, player.uuid(), player.name(), player.latency().medianRttNanos()));
        }
    }

    private void enqueue(Judgement j) {
        synchronized (queue) {
            if (queue.size() == MAX_QUEUED) {
                queue.removeFirst();
            }
            queue.addLast(j);
        }
    }

    /**
     * Whether the move since the last position may be two ticks': one the client sent nothing for, as the hit and a key
     * against the motion left less than its move threshold (up to 1.18.1), and one from that near standstill. In the air
     * no key stops a judged motion that far.
     */
    private boolean fromRest(SelfState self) {
        float yawRad = self.yaw() * (float) Math.PI / 180.0F;
        float sin = VanillaMath.sin(yawRad);
        float cos = VanillaMath.cos(yawRad);
        directions(sin, cos);
        return miss(0.0D, 0.0D, 1.0D, self.x() - prevX, self.z() - prevZ, self.y() - prevY > EPSILON, groundAccel(),
                sin, cos) <= SKIPPED_MOVE;
    }

    /**
     * True if this tick's move follows from the previous one with vanilla friction, input and at most one 0.6 per
     * hit: nothing (a wall corner, a step, a player) cut it or zeroed its motion.
     */
    private boolean freeMove(SelfState self, int hits) {
        double bx = (prevX - ppX) * (ppOnGround ? GROUND_FRICTION : AIR_FRICTION);
        double bz = (prevZ - ppZ) * (ppOnGround ? GROUND_FRICTION : AIR_FRICTION);
        double dx = self.x() - prevX;
        double dz = self.z() - prevZ;
        double slack = (ppExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + 2.0D * (prevExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + EPSILON;
        boolean jumped = prevOnGround && self.y() - prevY > EPSILON;
        if (jumped && !cleanJump(self.y() - prevY, slack)) {
            return false;
        }
        if ((Math.abs(dx) <= STILL && cut(bx * SLOWDOWN, bz * SLOWDOWN) != 0.0D)
                || (Math.abs(dz) <= STILL && cut(bz * SLOWDOWN, bx * SLOWDOWN) != 0.0D)) {
            return false;
        }
        double accel = prevOnGround ? groundAccel() : AIR_ACCEL;
        float yawRad = self.yaw() * (float) Math.PI / 180.0F;
        float sin = VanillaMath.sin(yawRad);
        float cos = VanillaMath.cos(yawRad);
        directions(sin, cos);
        double scale = 1.0D;
        for (int k = 0; k <= Math.min(hits, MAX_SLOWDOWNS); k++) {
            if (miss(bx, bz, scale, dx, dz, jumped, accel, sin, cos) <= slack) {
                return true;
            }
            scale *= SLOWDOWN;
        }
        return false;
    }

    /**
     * True if a block that stopped one axis part-way explains the move: the other axis follows the vanilla slowdown
     * and this one moved between zero and its vanilla displacement.
     */
    private boolean axisCut(double bx, double bz, int hits, double dx, double dz, boolean jumped, double accel,
                            float sin, float cos, double slack) {
        double scale = 1.0D;
        for (int k = 1; k <= Math.min(hits, MAX_SLOWDOWNS); k++) {
            scale *= SLOWDOWN;
            for (int j = 0; j < (jumped ? 2 : 1); j++) {
                double ox = cut(bx * scale, bz * scale) - (j == 1 ? sin * SPRINT_JUMP_BOOST : 0.0D);
                double oz = cut(bz * scale, bx * scale) + (j == 1 ? cos * SPRINT_JUMP_BOOST : 0.0D);
                for (int strafe = -1; strafe <= 1; strafe++) {
                    for (int forward = -1; forward <= 1; forward++) {
                        double ux = strafe * cos - forward * sin;
                        double uz = forward * cos + strafe * sin;
                        double len = Math.sqrt(ux * ux + uz * uz);
                        // The input can have any length from 0 to accel; try its ends and the best fit per axis.
                        int tries = len == 0.0D ? 1 : 4;
                        for (int k2 = 0; k2 < tries; k2++) {
                            double t = k2 == 0 ? 0.0D : k2 == 1 ? accel
                                    : k2 == 2 ? clamp((dz - oz) * len / (uz == 0.0D ? Double.NaN : uz), accel)
                                    : clamp((dx - ox) * len / (ux == 0.0D ? Double.NaN : ux), accel);
                            double ex = ox + (len == 0.0D ? 0.0D : t * ux / len);
                            double ez = oz + (len == 0.0D ? 0.0D : t * uz / len);
                            if ((Math.abs(dz - ez) <= slack && between(dx, ex, slack))
                                    || (Math.abs(dx - ex) <= slack && between(dz, ez, slack))) {
                                return true;
                            }
                        }
                    }
                }
            }
        }
        return false;
    }

    private static double clamp(double t, double accel) {
        return Double.isNaN(t) ? 0.0D : Math.max(0.0D, Math.min(accel, t));
    }

    /** A displacement cut by a block: from zero towards the free one, never past it. */
    private static boolean between(double d, double free, double slack) {
        return free >= 0.0D ? d >= -slack && d <= free + slack : d <= slack && d >= free - slack;
    }

    /**
     * Distance from the displacement to the nearest one with this factor and some vanilla input, for the yaw of the last
     * {@link #directions}.
     */
    double miss(double bx, double bz, double scale, double dx, double dz, boolean jumped, double accel, float sin,
                float cos) {
        // Squares: the root of the least is the least root.
        double best = Double.POSITIVE_INFINITY;
        for (int j = 0; j < (jumped ? 2 : 1); j++) {
            // Attacks slow x/z before onLivingUpdate zeroes small components; then the sprint jump.
            double rx = dx - cut(bx * scale, bz * scale) + (j == 1 ? sin * SPRINT_JUMP_BOOST : 0.0D);
            double rz = dz - cut(bz * scale, bx * scale) - (j == 1 ? cos * SPRINT_JUMP_BOOST : 0.0D);
            best = Math.min(best, rx * rx + rz * rz);
            for (int i = 0; i < AXES * 2; i += 2) {
                double ux = dirs[i];
                double uz = dirs[i + 1];
                double t = Math.max(-accel, Math.min(accel, rx * ux + rz * uz));
                double ex = rx - t * ux;
                double ez = rz - t * uz;
                best = Math.min(best, ex * ex + ez * ez);
            }
        }
        return Math.min(Double.MAX_VALUE, Math.sqrt(best));
    }

    /** A move this short along an axis is none: a 1.9-1.16.5 client's new pose may move its position by an ulp. */
    private static final double STILL = 1.0E-9D;
    private static final int AXES = 4;

    /**
     * Four of the eight unit input directions of Entity.moveFlying for this yaw, (strafe, forward) turned by it, into
     * {@link #dirs} as x, z pairs; the other four are exactly these negated, so {@link #miss} follows each axis both
     * ways. Kept from the last call while the yaw is the same (up to three a tick).
     */
    void directions(float sin, float cos) {
        if (sin == dirsSin && cos == dirsCos) {
            return;
        }
        dirsSin = sin;
        dirsCos = cos;
        for (int i = 0; i < AXES; i++) {
            // Strafe with forward -1, 0 and 1, then forward alone.
            int strafe = i < 3 ? 1 : 0;
            int forward = i < 3 ? i - 1 : 1;
            double ux = strafe * cos - forward * sin;
            double uz = forward * cos + strafe * sin;
            double len = Math.sqrt(ux * ux + uz * uz);
            dirs[2 * i] = ux / len;
            dirs[2 * i + 1] = uz / len;
        }
    }

    /**
     * The horizontal component {@code v} (the other one {@code other}) after {@code onLivingUpdate} zeroed small motion
     * before the move: under 0.005 up to 1.8, 0.003 from 1.9, and from 1.21.5 both when the length is under it.
     */
    private double cut(double v, double other) {
        if (cutByLength) {
            return v * v + other * other < cutoff * cutoff ? 0.0D : v;
        }
        return Math.abs(v) < cutoff ? 0.0D : v;
    }

    /** Reads the client's release (it may change once, when a proxy names it) and the rules that follow from it. */
    private void version(PlayerContext player) {
        int now = player.protocol();
        if (now == protocol) {
            return;
        }
        protocol = now;
        modern = Protocols.newerThan18(now);
        cutoff = Protocols.motionCutoff(now);
        cutByLength = Protocols.horizontalCutoffByLength(now);
        sneakInAir = Protocols.sneakEdgeInAir(now);
        maySkip = modern && Protocols.movementThreshold(now) > EPSILON;
        oneSlowdown = now >= Protocols.V1_21;
    }

    // ---- main thread -------------------------------------------------------------------------------------------

    /** Judges the queued hits against the blocks around the player. Main thread (or the replay thread). */
    public void drain(MotionView view) {
        CheckConfig c = config.get();
        while (true) {
            Judgement j;
            synchronized (queue) {
                j = queue.pollFirst();
            }
            if (j == null) {
                return;
            }
            CheckSettings s = c.get(j.type);
            if (!s.enabled) {
                continue;
            }
            if (!view.clear(j.box[0], j.box[1], j.box[2], j.box[3], j.box[4], j.box[5], j.acked)) {
                // A block (or flight) may explain it: neither pass nor fail.
                if (j.type == CheckType.KEEPSPRINT_A) {
                    blockedHits++;
                }
                continue;
            }
            if (j.groundFriction && !plainFloor(view, j)
                    || j.protocol >= Protocols.V1_15 && view.soulSandUnder(j.startX, j.startY, j.startZ, j.acked)) {
                if (j.type == CheckType.KEEPSPRINT_A) {
                    floorHits++;
                }
                continue;
            }
            if (!j.passed && j.magnitude <= s.margin) {
                // Within the margin: too close to the vanilla slowdown to tell.
                continue;
            }
            if (j.echo) {
                if (j.passed) {
                    echoPasses++;
                } else {
                    echoFailures++;
                }
                continue;
            }
            Tally t = tally(j.type);
            t.judged++;
            if (j.passed) {
                t.passes++;
                t.check.pass(s);
                continue;
            }
            if (j.type == CheckType.KEEPSPRINT_A) {
                maxKept = Math.max(maxKept, j.kept);
            } else {
                minKept = Double.isNaN(minKept) ? j.kept : Math.min(minKept, j.kept);
            }
            double weight = 1.0D + Math.min(1.0D, j.magnitude / FULL_WEIGHT_AT);
            t.check.failWeighted(j.player, j.name, j.pingNanos, s, sink, weight, j.magnitude, j.detail());
        }
    }

    /** The floor whose friction the move before the hit took is plain; a 1.9+ client may read it from another block. */
    private static boolean plainFloor(MotionView view, Judgement j) {
        return view.plainFloorFor(j.protocol, j.floorX, j.floorY, j.floorZ, j.acked);
    }

    private Tally tally(CheckType type) {
        return type == CheckType.KEEPSPRINT_B ? tallyB : tallyA;
    }

    public boolean hasQueued() {
        synchronized (queue) {
            return !queue.isEmpty();
        }
    }

    /** KeepSprintA's numbers; the overloads with a type give either check's. */
    public double buffer() {
        return tallyA.check.buffer();
    }

    public int violations() {
        return tallyA.check.violations();
    }

    public long failures() {
        return tallyA.check.failures();
    }

    public long passes() {
        return tallyA.passes;
    }

    /** Hits run through {@link #drain} with clear surroundings (passed or failed). */
    public long judged() {
        return tallyA.judged;
    }

    public double buffer(CheckType type) {
        return tally(type).check.buffer();
    }

    public int violations(CheckType type) {
        return tally(type).check.violations();
    }

    public long failures(CheckType type) {
        return tally(type).check.failures();
    }

    public long passes(CheckType type) {
        return tally(type).passes;
    }

    public long judged(CheckType type) {
        return tally(type).judged;
    }

    /** Highest factor a failed KeepSprintA hit kept (0 without failures). */
    public double maxKept() {
        return maxKept;
    }

    /** Lowest factor a failed KeepSprintB hit kept (NaN without failures). */
    public double minKept() {
        return minKept;
    }

    /** Ticks with a hit on a player while sprinting (network thread). */
    public long sprintHits() {
        return sprintHits;
    }

    /**
     * Hits not judged because a flag echo may have stopped the sprint before them, by what the move showed: the
     * vanilla slowdown, or a kept factor.
     */
    public long echoPasses() {
        return echoPasses;
    }

    public long echoFailures() {
        return echoFailures;
    }

    /** KeepSprintA hits not judged because the box around the moves was not clear (blocks, flight allowed). */
    public long blockedHits() {
        return blockedHits;
    }

    /** KeepSprintA hits not judged because the floor was slippery or not yet settled on the client. */
    public long floorHits() {
        return floorHits;
    }

    // ---- state -------------------------------------------------------------------------------------------------

    private enum Outcome { PASS, FAIL, UNCLEAR }

    /** One check's counters and buffer, main thread. */
    private static final class Tally {
        final SubCheck check;
        long passes;
        long judged;

        Tally(CheckType type) {
            check = new SubCheck(type);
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
        /** An echo may have stopped the sprint before the hit: counted, never judged. */
        final boolean echo;
        final boolean passed;
        final double magnitude;
        final double kept;
        /** The detail's numbers: formatted only when the judgement becomes a violation. */
        final double moved;
        final double expected;
        final boolean ground;
        final int hits;
        final double[] box;
        final boolean groundFriction;
        final double floorX;
        final double floorY;
        final double floorZ;
        final int protocol;
        /** Where the hit's tick started: the end of the move whose motion it carries. */
        final double startX;
        final double startY;
        final double startZ;
        final long acked;
        final UUID player;
        final String name;
        final long pingNanos;

        Judgement(CheckType type, boolean echo, boolean passed, double magnitude, double kept, double moved,
                  double expected, boolean ground, int hits, double[] box, boolean groundFriction, double floorX,
                  double floorY, double floorZ, int protocol, double startX, double startY, double startZ, long acked,
                  UUID player, String name, long pingNanos) {
            this.type = type;
            this.echo = echo;
            this.passed = passed;
            this.magnitude = magnitude;
            this.kept = kept;
            this.moved = moved;
            this.expected = expected;
            this.ground = ground;
            this.hits = hits;
            this.box = box;
            this.groundFriction = groundFriction;
            this.floorX = floorX;
            this.floorY = floorY;
            this.floorZ = floorZ;
            this.protocol = protocol;
            this.startX = startX;
            this.startY = startY;
            this.startZ = startZ;
            this.acked = acked;
            this.player = player;
            this.name = name;
            this.pingNanos = pingNanos;
        }

        String detail() {
            return type == CheckType.KEEPSPRINT_A
                    ? String.format("kept x%.2f of its motion after a sprint hit (vanilla x0.60): moved %.3f, "
                    + "%.3f + input follows (%s, %d hits)", kept, moved, expected, ground ? "ground" : "air", hits)
                    : String.format("kept only x%.2f of its motion after a sprint hit (vanilla x0.60): moved "
                    + "%.3f, %.3f + input follows (%s, %d hits)", kept, moved, expected, ground ? "ground" : "air",
                    hits);
        }
    }
}
