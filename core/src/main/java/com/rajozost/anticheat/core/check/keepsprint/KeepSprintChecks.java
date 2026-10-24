package com.rajozost.anticheat.core.check.keepsprint;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.geometry.VanillaMath;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * KeepSprintA for one player: after a sprinting hit on a player the client must lose 40% of its horizontal motion.
 * See {@code docs/checks/keepsprint.md}.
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
 * 0.6 does and 1.0 does not. Everything else is unclear: walls (the platform's {@link MotionView}), ice and slime
 * (other friction), steps and cut jumps, sneaking at edges, pushes from a player within reach of the boxes, a velocity
 * or explosion, moves too slow to tell. Speed levels the session did not see (a trace started mid-session, plugins
 * changing the speed attribute) are learned from plain ground moves without hits.
 *
 * <h2>Was the client sprinting?</h2>
 * The client reports sprint changes ({@code C0B}) at the end of its tick, after its clicks, so the state after the
 * previous tick's packets is the one the hit saw. One thing changes it unseen: the server echoes the player's own
 * entity flags ({@code S1C}) whenever they change, and the echo overwrites the client's sprint flag with the server's.
 * The server stops the sprint itself on a damaging sprint hit, so after a hit the echo of the next flag change (the
 * hit itself, sneaking, blocking) may say "not sprinting". A client holding the sprint key starts sprinting again in
 * the same tick, after the click, and sends nothing; only a hit in the first tick after such an echo is unslowed. A
 * hit is therefore not judged while an echo of a packet that may have changed the server's flags may have been
 * processed right before the hit's tick: from the moment the client answered the transaction written before that
 * packet until it answered {@link #ECHO_TRANSACTIONS} more before its previous tick ended. Such a packet only counts
 * if the client was sprinting after it (see {@link #armFresh}), and hits only while the server may still be
 * sprinting (a later hit on the same target past its invulnerability surely stopped it). After a catch-up burst of
 * transactions (a frozen client) the order of echo and hit is unknown and the hit is not judged either.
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
    static final double GROUND_ACCEL = 0.13D * 1.0001D;
    /** {@code EntityPlayer.speedInAir} * 1.3 for sprinting. */
    static final double AIR_ACCEL = (double) 0.026F;
    static final double AIR_FRICTION = (double) 0.91F;
    static final double GROUND_FRICTION = (double) (0.6F * 0.91F);
    /** Factors tried for a KeepSprint client: 0.62, 0.64 ... 1.0. */
    static final double KEEP_STEP = 0.02D;
    static final int MAX_SLOWDOWNS = 4;
    /**
     * Transactions after a flag packet within which the server has certainly echoed it: the packet is handled in
     * the server tick it arrives in or the next one, the echo goes out in the tick after that, and every server tick
     * starts with a transaction.
     */
    static final int ECHO_TRANSACTIONS = 3;
    static final int MAX_FLAG_PACKETS = 64;
    /** Transactions the client may answer between two of its ticks before the tick counts as a catch-up burst. */
    static final int MAX_ACK_STEP = 4;
    /**
     * Server ticks (one transaction each) between two hits on one target after which the second certainly finds it
     * vulnerable: 10 ticks of hurtResistantTime, plus one for the tick each hit may wait before it is handled.
     */
    static final int INVULNERABLE_TRANSACTIONS = 12;
    /** Highest Speed level learned from moves (Speed V), and how long a learned level lasts without being needed. */
    static final int MAX_LEARNED_SPEED = 4;
    static final int LEARNED_SPEED_TICKS = 1200;
    static final int MAX_PENDING = 8;
    static final int MAX_QUEUED = 256;
    static final int SPEED = 1;
    static final int WEAKNESS = 18;
    static final double HALF_WIDTH = 0.3D;
    static final double PLAYER_HEIGHT = 1.8D;
    static final double INSET = 0.001D;
    /**
     * {@code EntityLivingBase.collideWithNearbyEntities} pushes players apart (up to 0.05 per axis, added after the
     * move's friction) when their boxes, one grown by 0.2, overlap: centres closer than 0.8 on both axes.
     */
    static final double PUSH_REACH = 0.8D + 0.05D;
    /** Magnitude (blocks) at which a failure gets the full weight of 2. */
    static final double FULL_WEIGHT_AT = 0.1D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Network thread.
    private final ArrayDeque<Long> velocities = new ArrayDeque<>();
    private final long[] flagSeqs = new long[MAX_FLAG_PACKETS];
    private final boolean[] flagArmed = new boolean[MAX_FLAG_PACKETS];
    private int flagHead;
    private int flagCount;
    /** Flag packets of the current client tick (the newest ones), not yet armed or disarmed. */
    private int flagFresh;
    private final Effect speed = new Effect();
    private final Effect weakness = new Effect();
    private long explosionSeq = -1;
    private int learnedSpeed;
    private long learnedAt;
    /** Ticks still affected by a velocity or explosion the client applied. */
    private int motionHold;
    /** The server may consider the player sprinting / certainly does (see the class comment). */
    private boolean serverMaySprint;
    private boolean serverSurelySprints;
    private int firstAttackTarget = -1;
    private long firstAttackSeq;

    private int playerHits;
    private boolean unclearAttack;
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
    private boolean prevCrowded;
    private double crowdX;
    private double crowdY;
    private double crowdZ;
    private double crowdSlack;
    private boolean crowdFound;
    private final Consumer<TrackedPlayer> crowdTest = this::testCrowd;
    private double ppX;
    private double ppY;
    private double ppZ;
    private boolean ppExact;
    private boolean ppOnGround;

    private long sprintHits;

    // Main thread.
    private final ArrayDeque<Judgement> queue = new ArrayDeque<>();
    private double buffer;
    private int violations;
    private long failures;
    private long passes;
    private long judged;
    private double maxKept;
    private long echoPasses;
    private long echoFailures;

    public KeepSprintChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.KEEPSPRINT_A;
    }

    // ---- network thread ----------------------------------------------------------------------------------------

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        long seq = player.latency().sentSequence();
        boolean risky;
        switch (cause) {
            case START_SPRINTING:
                // Its echo says "sprinting".
                serverMaySprint = true;
                serverSurelySprints = true;
                firstAttackTarget = -1;
                // A client sprinting again before an echo arrives has its sprint stopped by it.
                for (int i = 0; i < flagCount; i++) {
                    flagArmed[(flagHead + i) % MAX_FLAG_PACKETS] = true;
                }
                risky = false;
                break;
            case STOP_SPRINTING:
                serverMaySprint = false;
                serverSurelySprints = false;
                risky = true;
                break;
            case ATTACK:
                // A damaging hit stops the server's sprint, and the echo says so. Whether this one was damaging is
                // not known: the target may still be invulnerable (EntityLivingBase.hurtResistantTime, 10 ticks
                // after its last damage). A hit on the same target that the server handled more than 10 ticks after
                // an earlier one is damaging if the target can be damaged at all; after it the server's sprint is
                // certainly off (or the target is immune, and the server never stops the sprint).
                risky = serverMaySprint;
                serverSurelySprints = false;
                if (serverMaySprint) {
                    if (firstAttackTarget != target) {
                        firstAttackTarget = target;
                        firstAttackSeq = seq;
                    } else if (seq - firstAttackSeq >= INVULNERABLE_TRANSACTIONS) {
                        serverMaySprint = false;
                    }
                }
                break;
            default:
                // Sneaking or item use: the echo carries the server's sprint, which may already be off.
                risky = !serverSurelySprints;
                break;
        }
        if (!risky) {
            return;
        }
        if (flagCount > 0 && flagSeqs[(flagHead + flagCount - 1) % MAX_FLAG_PACKETS] == seq) {
            return;
        }
        if (flagCount == MAX_FLAG_PACKETS) {
            flagHead = (flagHead + 1) % MAX_FLAG_PACKETS;
            flagCount--;
            flagFresh = Math.max(0, flagFresh - 1);
        }
        int slot = (flagHead + flagCount) % MAX_FLAG_PACKETS;
        flagSeqs[slot] = seq;
        flagArmed[slot] = false;
        flagCount++;
        flagFresh++;
    }

    /**
     * An echo that says "not sprinting" only changes a client that is sprinting when it arrives. A client that sent
     * no {@code STOP_SPRINTING} by the end of the packet's tick (it holds the sprint key, so a hit does not stop its
     * sprint for long) or that starts sprinting again before the echo ({@code START_SPRINTING}) can be stopped by it.
     * A client that taps W to sprint stops its sprint at the hit itself and is unaffected until it sprints again.
     */
    private void armFresh(boolean sprinting) {
        for (int i = flagCount - flagFresh; i < flagCount; i++) {
            int slot = (flagHead + i) % MAX_FLAG_PACKETS;
            flagArmed[slot] |= sprinting;
        }
        flagFresh = 0;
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
        ackedAtAttack = Math.max(ackedAtAttack, attack.ackedSequenceAtArrival);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        int hits = playerHits;
        boolean unclear = unclearAttack;
        long hitAcked = ackedAtAttack;
        playerHits = 0;
        unclearAttack = false;
        ackedAtAttack = -1;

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
                && player.pendingTeleports() == 0 && player.teleportAnswers() == prevTeleportAnswers
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !(player.selfEntityId() != -1 && player.riding().possiblyRiding(player.selfEntityId(), acked))
                && motionHold == 0;
        if (motionHold > 0) {
            motionHold--;
        }

        boolean crowded = crowded(player, self);
        if (prevCrowded) {
            // A push after the previous move is part of this move.
            unclear = true;
        }
        prevCrowded = crowded;
        if (usable && prevUsable && hits == 0 && !unclear) {
            observeSpeed(self);
        }
        // The client caught up on many server ticks at once (a freeze, a burst after packet loss): it may have run
        // several ticks in one frame right after the packets, so the order of echo and hit is not known.
        boolean burst = acked - prevAcked > MAX_ACK_STEP || prevAcked - ppAcked > MAX_ACK_STEP;
        if (usable && prevUsable && hits > 0 && !unclear && !burst && prevSprinting && weakness.max() == 0) {
            sprintHits++;
            judge(player, self, acked, hits, echoPossible(hitAcked));
        }
        armFresh(self.sprinting());
        pruneFlags();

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
        prevTeleportAnswers = player.teleportAnswers();
    }

    /** True if some player the client may show stands close enough to push this one after this tick's move. */
    private boolean crowded(PlayerContext player, SelfState self) {
        if (!self.hasPosition()) {
            return false;
        }
        crowdX = self.x();
        crowdY = self.y();
        crowdZ = self.z();
        crowdSlack = self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS;
        crowdFound = false;
        player.entities().forEach(crowdTest);
        return crowdFound;
    }

    private void testCrowd(TrackedPlayer p) {
        for (int i = 0; i < p.branchCount() && !crowdFound; i++) {
            double r = p.branchRadius(i) + crowdSlack;
            crowdFound = Math.abs(p.branchX(i) - crowdX) < PUSH_REACH + r
                    && Math.abs(p.branchZ(i) - crowdZ) < PUSH_REACH + r
                    && Math.abs(p.branchY(i) - crowdY) < PLAYER_HEIGHT + r;
        }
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

    static double groundAccel(int speedLevel) {
        return GROUND_ACCEL * (1.0D + 0.2D * speedLevel);
    }

    /**
     * True if the echo of a flag packet may have been processed right before this tick: the client had answered the
     * transaction written before the packet when it hit, but not all of the next {@link #ECHO_TRANSACTIONS} by the
     * end of its previous tick.
     */
    private boolean echoPossible(long hitAcked) {
        for (int i = 0; i < flagCount; i++) {
            int slot = (flagHead + i) % MAX_FLAG_PACKETS;
            long seq = flagSeqs[slot];
            if (flagArmed[slot] && seq <= hitAcked && seq + ECHO_TRANSACTIONS > prevAcked) {
                return true;
            }
        }
        return false;
    }

    private void pruneFlags() {
        // Echoes processed before the tick that just ended can no longer precede a hit.
        while (flagCount > flagFresh && flagSeqs[flagHead] + ECHO_TRANSACTIONS <= prevAcked) {
            flagHead = (flagHead + 1) % MAX_FLAG_PACKETS;
            flagCount--;
        }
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
        if (prevOnGround && (prevSneaking || self.sneaking())) {
            // Sneaking on the ground stops at edges (Entity.moveEntity).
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
        double accel = prevOnGround ? groundAccel(Math.max(speed.max(), learnedSpeed)) : AIR_ACCEL;
        float yawRad = self.yaw() * (float) Math.PI / 180.0F;
        float sin = VanillaMath.sin(yawRad);
        float cos = VanillaMath.cos(yawRad);

        // A component that did not move at all while the motion had one: a block stopped that axis.
        if ((dx == 0.0D && Math.abs(bx * SLOWDOWN) >= 0.005D) || (dz == 0.0D && Math.abs(bz * SLOWDOWN) >= 0.005D)) {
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
        double keptMiss = Double.MAX_VALUE;
        for (int i = 1; SLOWDOWN + i * KEEP_STEP <= 1.0D + 1.0e-9D; i++) {
            double s = SLOWDOWN + i * KEEP_STEP;
            double m = miss(bx, bz, s, dx, dz, jumped, accel, sin, cos) - slack;
            if (m < keptMiss) {
                keptMiss = m;
                kept = s;
            }
        }
        double full = miss(bx, bz, 1.0D, dx, dz, jumped, accel, sin, cos) - slack;
        Outcome outcome;
        if (vanilla <= 0.0D) {
            outcome = full > 0.0D ? Outcome.PASS : Outcome.UNCLEAR;
        } else {
            outcome = keptMiss <= 0.0D ? Outcome.FAIL : Outcome.UNCLEAR;
        }
        if (outcome == Outcome.UNCLEAR) {
            return;
        }
        double margin = HALF_WIDTH + 0.05D;
        double[] box = {
                Math.min(ppX, Math.min(prevX, self.x())) - margin, Math.min(ppY, Math.min(prevY, self.y())) + INSET,
                Math.min(ppZ, Math.min(prevZ, self.z())) - margin,
                Math.max(ppX, Math.max(prevX, self.x())) + margin,
                Math.max(ppY, Math.max(prevY, self.y())) + PLAYER_HEIGHT + 0.05D,
                Math.max(ppZ, Math.max(prevZ, self.z())) + margin};
        double expected = Math.sqrt(bx * bx + bz * bz) * SLOWDOWN;
        double moved = Math.sqrt(dx * dx + dz * dz);
        String detail = String.format("kept x%.2f of its motion after a sprint hit (vanilla x0.60): moved %.3f, "
                        + "%.3f + input follows (%s, %d hits)", kept, moved, expected,
                prevOnGround ? "ground" : "air", hits);
        Judgement j = new Judgement(echo, outcome == Outcome.PASS, Math.max(0.0D, vanilla), kept, detail, box,
                ppOnGround, ppX, ppY, ppZ, acked, player.uuid(), player.name(), player.latency().medianRttNanos());
        synchronized (queue) {
            if (queue.size() == MAX_QUEUED) {
                queue.removeFirst();
            }
            queue.addLast(j);
        }
    }

    /** Distance from the displacement to the nearest one with this factor and some vanilla input. */
    static double miss(double bx, double bz, double scale, double dx, double dz, boolean jumped, double accel,
                       float sin, float cos) {
        double best = Double.MAX_VALUE;
        for (int j = 0; j < (jumped ? 2 : 1); j++) {
            // Attacks slow x/z before onLivingUpdate zeroes small components; then the sprint jump.
            double rx = dx - zeroSmall(bx * scale) + (j == 1 ? sin * SPRINT_JUMP_BOOST : 0.0D);
            double rz = dz - zeroSmall(bz * scale) - (j == 1 ? cos * SPRINT_JUMP_BOOST : 0.0D);
            best = Math.min(best, Math.sqrt(rx * rx + rz * rz));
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
                    double t = Math.max(0.0D, Math.min(accel, rx * ux + rz * uz));
                    double ex = rx - t * ux;
                    double ez = rz - t * uz;
                    best = Math.min(best, Math.sqrt(ex * ex + ez * ez));
                }
            }
        }
        return best;
    }

    private static double zeroSmall(double v) {
        // EntityLivingBase.onLivingUpdate zeroes motion components under 0.005 before moving.
        return Math.abs(v) < 0.005D ? 0.0D : v;
    }

    // ---- main thread -------------------------------------------------------------------------------------------

    /** Judges the queued hits against the blocks around the player. Main thread (or the replay thread). */
    public void drain(MotionView view) {
        CheckSettings s = config.get().get(CheckType.KEEPSPRINT_A);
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
            judged++;
            if (j.passed) {
                passes++;
                buffer = Math.max(0.0D, buffer - s.decay);
                continue;
            }
            failures++;
            maxKept = Math.max(maxKept, j.kept);
            double weight = 1.0D + Math.min(1.0D, j.magnitude / FULL_WEIGHT_AT);
            buffer = Math.min(2.0D * s.threshold, buffer + weight);
            boolean confirmed = buffer >= s.threshold;
            if (confirmed) {
                violations++;
            }
            sink.onViolation(new Violation(CheckType.KEEPSPRINT_A, j.player, j.name, (int) failures, confirmed,
                    buffer, j.magnitude, j.detail, j.pingNanos));
        }
    }

    public boolean hasQueued() {
        synchronized (queue) {
            return !queue.isEmpty();
        }
    }

    public double buffer() {
        return buffer;
    }

    public int violations() {
        return violations;
    }

    public long failures() {
        return failures;
    }

    public long passes() {
        return passes;
    }

    /** Hits run through {@link #drain} with clear surroundings (passed or failed). */
    public long judged() {
        return judged;
    }

    /** Highest factor a failed hit kept (0 without failures). */
    public double maxKept() {
        return maxKept;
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

    // ---- state -------------------------------------------------------------------------------------------------

    private enum Outcome { PASS, FAIL, UNCLEAR }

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
        /** An echo may have stopped the sprint before the hit: counted, never judged. */
        final boolean echo;
        final boolean passed;
        final double magnitude;
        final double kept;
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

        Judgement(boolean echo, boolean passed, double magnitude, double kept, String detail, double[] box, boolean groundFriction,
                  double floorX, double floorY, double floorZ, long acked, UUID player, String name, long pingNanos) {
            this.echo = echo;
            this.passed = passed;
            this.magnitude = magnitude;
            this.kept = kept;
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
