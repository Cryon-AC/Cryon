package com.rajozost.anticheat.core.check.fly;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * FlyA (vertical motion against 1.8.9 gravity) and FlyB (on the ground with nothing to stand on) for one player. See
 * {@code docs/checks/fly.md}.
 *
 * <h2>FlyA: gravity</h2>
 * {@code EntityLivingBase.onLivingUpdate} zeroes {@code motionY} under 0.005, {@code moveEntity} moves by it, and
 * {@code moveEntityWithHeading} then sets {@code motionY = (motionY - 0.08) * 0.98F}, or {@code (0 - 0.08) * 0.98F}
 * when the move collided vertically ({@code motionY} is reset to 0 on a vertical collision). The arithmetic is double,
 * so in open air every move that started and ended in the air follows from the one before within rounding (measured
 * on every corpus trace: at most 1.3E-14). Collisions only explain:
 * <ul>
 *   <li>a ceiling: a move up shorter than the motion (0 up to the motion), after which the motion is -0.0784;</li>
 *   <li>landing: {@code onGround = isCollidedVertically && motionY < 0}, so the client can only land when its motion
 *   points down, and only a block stopped it (a landing at exactly the free-fall height had nothing to land on); it
 *   falls at most as far as its motion and steps up at most 0.6 (step height) when a wall stopped it too.</li>
 * </ul>
 * A move that started on the ground moves by the walk-off motion -0.0784, a jump (0.42 plus 0.1 per jump boost level),
 * or less up when a ceiling or a step stopped it (at most 0.6 or the jump); anything else is a takeoff no input makes.
 * Liquids, cobwebs, ladders and vines change the motion: a failure only counts when {@link MotionView#clear} proves the
 * space around both moves held none of them, and a takeoff only on a plain floor (a slime block bounces).
 *
 * <h2>Omitted positions</h2>
 * The client leaves the position out while it is within 0.03 of the last one it sent (client reference M2). The model
 * is a few hypotheses, each a height range and the motion the next move starts with (free, stopped by a ceiling, in an
 * unloaded chunk); an exact position keeps those that reach it, an omitted one those that stay within 0.03 of the last
 * position sent. A client that hovers without sending positions claims it stayed within 0.03 while gravity moved it
 * further: no hypothesis survives, and the tick fails.
 *
 * <h2>When it does not judge</h2>
 * Until the connection's own entity id is known (its velocity packets cannot be told apart), while a teleport is
 * unanswered or in the tick after an answer, in the tick a velocity or explosion may have been applied, while possibly
 * riding, in creative or spectator, or when the platform says the player may fly. In the ticks after a teleport or
 * respawn the client may still be in a chunk it has not loaded, where it falls at a constant 0.098: accepted for
 * {@link #UNLOADED_TICKS}.
 *
 * <h2>FlyB: ground without ground</h2>
 * A flying packet with {@code onGround=true} claims the move ended on a collision box. When every block that could hold
 * the feet at that height, within the position's precision, is passable and settled on the client, nothing held them:
 * the client spoofs its ground state (hover or air jumps with ground spoof). Only the platform knows the blocks
 * ({@link MotionView#unsupported}); traces carry none. The y move comes before x and z, so the block that held the
 * feet may lie under the start of the tick (sliding off an edge keeps {@code onGround}): every spot from the previous
 * position to this one counts. Landings and every {@link #GROUND_SAMPLE}th tick on the ground are judged.
 *
 * <h2>1.9+ clients</h2>
 * Version branches of the same model ({@code docs/CLIENT-1.9.md}): gravity, drag, the jump, the step height and the
 * landing rule are the same in every release; the motion cutoff is 0.003 ({@code LivingEntity.aiStep}) and an omitted
 * position lies within the release's move threshold of the last sent one. A tick may end without a flying packet
 * ({@code LocalPlayer.sendPosition}): the translator's idle packet is not a tick, and before a packet that may follow
 * idle ticks ({@link PlayerContext#skippedBeforeTick}) any number of them, up to that bound, are tried, each in the air
 * within the threshold of the last sent position (an idle tick does not change the ground state). StepA/StepB allow
 * the threshold such a tick may have moved. A takeoff's floor must be plain under the whole box at the 1.8 and the
 * 1.15+ friction layer ({@link MotionView#plainFloorFor}: from 1.12 a bed bounces like slime).
 *
 * <h2>Threads</h2>
 * Judgements are made on the network thread and queued; {@link #drain} runs them through the {@link MotionView} and
 * the buffers on the main thread, in order.
 */
public final class FlyChecks implements PlayerContext.TickListener, PlayerContext.MotionListener {

    static final double GRAVITY = 0.08D;
    /** {@code moveEntityWithHeading}: {@code motionY *= 0.9800000190734863D}. */
    static final double DRAG = (double) 0.98F;
    /** {@code onLivingUpdate} zeroes motion components under this. */
    static final double MIN_MOTION = 0.005D;
    /** Double rounding of the client's box offsets; the corpus peaks at 1.3E-14. */
    static final double EPSILON = 1.0E-7D;
    /** The motion after a tick that collided vertically, or after standing on the ground. */
    static final double RESET_MOTION = (0.0D - GRAVITY) * DRAG;
    /** {@code EntityLivingBase.getJumpUpwardsMotion()}. */
    static final double JUMP_MOTION = (double) 0.42F;
    /**
     * {@code Entity.stepHeight} of a player, 0.6F: a landing that a wall stopped may step up that far (corpus: 0.5971
     * and 0.5774 in two landings against a block edge).
     */
    static final double STEP_HEIGHT = (double) 0.6F;
    /** {@code moveEntityWithHeading} in a chunk the client has not loaded: {@code motionY = -0.1}, then the drag. */
    static final double UNLOADED_MOTION = -0.1D * DRAG;
    /** Ticks after a teleport or respawn in which a client may still stand in a chunk it has not loaded. */
    static final int UNLOADED_TICKS = 200;
    static final double HALF_WIDTH = 0.3D;
    static final double PLAYER_HEIGHT = 1.8D;
    static final double OMITTED = SelfState.OMITTED_POSITION_RADIUS;
    /** Every this many ticks on the ground, FlyB judges one (landings always). */
    static final int GROUND_SAMPLE = 4;
    static final int JUMP_BOOST = 8;
    static final int MAX_QUEUED = 256;
    static final int MAX_MOTIONS = 16;
    static final int MAX_HYPOTHESES = 8;
    /** Magnitude (blocks) at which a failure gets the full weight of 2. */
    static final double FULL_WEIGHT_AT = 0.2D;
    /** Magnitude reported when FlyB fails or a move landed where nothing could stop it. */
    static final double IMPOSSIBLE = -RESET_MOTION;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Network thread.
    private final long[] motionSeqs = new long[MAX_MOTIONS];
    private int motionCount;
    private long ackedPrev = Long.MIN_VALUE;
    private long lastTeleportAnswers;
    private int jumpLevel;
    private int jumpPrevious;
    private long jumpSeq = -1;
    private long ticksSinceReset;

    private boolean prevValid;
    private boolean prevExact;
    private double prevX;
    private double prevY;
    private double prevZ;
    private boolean prevOnGround;
    /**
     * The position before {@link #prevX}: where the previous tick started, whose liquid test (a swim up, the 0.3 climb
     * out of water against a wall) set the motion this move starts with.
     */
    private double beforeX;
    private double beforeY;
    private double beforeZ;
    /** Where the current flight left the ground (FlyA failures in it need that floor to be plain). */
    private boolean takeoffSet;
    private double takeoffX;
    private double takeoffY;
    private double takeoffZ;
    /** Displacement of the previous tick, from two exact positions with nothing in between. */
    private boolean lastDyValid;
    private double lastDy;

    /**
     * What the client may be doing: up to {@link #MAX_HYPOTHESES} pairs of a height range after the last tick and
     * the motion the next move starts with. None: unknown, nothing is judged until the model is fixed again.
     */
    private final double[] lo = new double[MAX_HYPOTHESES];
    private final double[] hi = new double[MAX_HYPOTHESES];
    private final double[] mo = new double[MAX_HYPOTHESES];
    private int count;
    private boolean overflow;
    private final double[] scratchLo = new double[MAX_HYPOTHESES];
    private final double[] scratchHi = new double[MAX_HYPOTHESES];
    private final double[] scratchMo = new double[MAX_HYPOTHESES];
    private int groundRun;
    /** The client's release ({@link PlayerContext#protocol}): its motion cutoff and move threshold. */
    private int protocol = Protocols.V1_8;
    private double cutoff = MIN_MOTION;
    /** How far an omitted position may be from the last sent one: 0.03, for 1.9+ the release's move threshold. */
    private double omitted = OMITTED;
    /** Translator idle packets since the client's last own flying packet (1.9+ that skip idle ticks). */
    private int fillers;
    /** Idle ticks the client may have run without a flying packet before this packet's tick. */
    private int ghosts;
    /** The motion after the last move is only known to within the idle ticks before it ({@link #follow}). */
    private boolean looseMotion;
    // StepA/StepB (network thread).
    private final SubCheck[] steps = SubCheck.of(CheckType.STEP_A, CheckType.STEP_B);
    private long stepJudged;
    private double maxStep = -Double.MAX_VALUE;
    private double minStep = Double.MAX_VALUE;

    private final ArrayDeque<Judgement> queue = new ArrayDeque<>();
    /** Drained judgements for reuse (guarded by {@link #queue}); never more than were once queued at a time. */
    private final ArrayDeque<Judgement> free = new ArrayDeque<>();

    // Main thread.
    private final Buffer[] buffers = {new Buffer(CheckType.FLY_A), new Buffer(CheckType.FLY_B)};
    private long judged;
    private long passes;
    private double maxMiss;

    public FlyChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.FLY_A || type == CheckType.FLY_B;
    }

    // ---- network thread ----------------------------------------------------------------------------------------

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        addMotion(player.latency().sentSequence());
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
        addMotion(player.latency().sentSequence());
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        if (effectId == JUMP_BOOST) {
            jumpPrevious = Math.max(jumpPrevious, jumpLevel);
            jumpLevel = Math.max(0, amplifier + 1);
            jumpSeq = player.latency().sentSequence();
        }
    }

    private void addMotion(long seq) {
        if (motionCount == MAX_MOTIONS) {
            System.arraycopy(motionSeqs, 1, motionSeqs, 0, MAX_MOTIONS - 1);
            motionCount--;
        }
        motionSeqs[motionCount++] = seq;
    }

    /**
     * A velocity or explosion written after transaction s is processed between the answers to s and s + 1, so it may
     * have changed the motion between the previous move and this one iff s lies in [acked then, acked now].
     */
    private boolean serverMotionSince(long acked) {
        boolean found = false;
        int kept = 0;
        for (int i = 0; i < motionCount; i++) {
            long s = motionSeqs[i];
            if (s <= acked && s >= ackedPrev) {
                found = true;
            }
            if (s >= acked) {
                motionSeqs[kept++] = s;
            }
        }
        motionCount = kept;
        return found;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        int idle = 0;
        if (player.skipsTicks()) {
            if (player.tickStatusOnly()) {
                // The translator's idle packet (ViaVersion on a proxy, or with nms-player-ticking off), not a tick of
                // the client: it may have run an idle tick then, which the next packet tries.
                fillers = Math.min(fillers + 1, MovementPredictor.MAX_GHOSTS);
                return;
            }
            idle = Math.min(fillers + player.skippedBeforeTick(), MovementPredictor.MAX_GHOSTS);
            fillers = 0;
        }
        ghosts = idle;
        version(player.protocol());
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        boolean serverMotion = serverMotionSince(acked);
        ackedPrev = acked;
        if (jumpSeq >= 0 && acked > jumpSeq) {
            jumpPrevious = 0;
            jumpSeq = -1;
        }
        boolean teleported = player.teleportAnswers() != lastTeleportAnswers;
        lastTeleportAnswers = player.teleportAnswers();
        if (teleported || !self.hasPosition()) {
            ticksSinceReset = 0;
        } else {
            ticksSinceReset++;
        }
        // Positions that follow from the previous tick by the client's own physics, with a velocity or not.
        boolean steady = self.hasPosition() && !teleported && player.selfEntityId() != -1
                && player.pendingTeleports() == 0
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !player.riding().possiblyRiding(player.selfEntityId(), acked)
                && !player.possiblyDead(acked);
        boolean usable = steady && !serverMotion;
        boolean exact = self.positionExact();
        boolean onGround = self.onGround();
        boolean continuous = usable && prevValid;
        if (continuous && prevOnGround && onGround && exact && prevExact) {
            judgeStep(player, self.y() - prevY, ghosts > 0 ? omitted : 0.0D);
        }
        if (!continuous || (prevOnGround && onGround)) {
            count = 0;
            takeoffSet = false;
        } else if (prevOnGround) {
            takeoff(player, self, exact, onGround, acked);
        } else {
            if (count == 0 && lastDyValid && prevExact) {
                // The previous move's result fixes the motion, unless a block stopped it vertically.
                count = 0;
                add(prevY, prevY, (lastDy - GRAVITY) * DRAG);
                if (lastDy >= -EPSILON) {
                    add(prevY, prevY, RESET_MOTION);
                }
                if (ticksSinceReset <= UNLOADED_TICKS) {
                    // G7: the previous move may already have been in a chunk the client has not loaded (join).
                    add(prevY, prevY, UNLOADED_MOTION);
                }
            }
            if (count > 0 && ghosts > 0) {
                idleTicks(ghosts);
            }
            if (count > 0) {
                move(player, self, exact, onGround, acked, false);
            }
        }
        if (usable && onGround) {
            groundRun++;
            if (continuous && (!prevOnGround || groundRun % GROUND_SAMPLE == 0)) {
                // moveEntity moves y before x and z: the block that stopped the fall is under the box where the tick
                // started, and the feet may then slide off its edge with onGround still true. The feet may have stood
                // anywhere between the previous position and this one,
                // at this height (a step up ends on the step).
                double slack = exact ? EPSILON : omitted;
                double prevSlack = (prevExact ? EPSILON : omitted) + (ghosts > 0 ? omitted : 0.0D);
                Judgement j = obtain().box(
                        Math.min(self.x() - slack, prevX - prevSlack) - HALF_WIDTH, self.y() - slack,
                        Math.min(self.z() - slack, prevZ - prevSlack) - HALF_WIDTH,
                        Math.max(self.x() + slack, prevX + prevSlack) + HALF_WIDTH, self.y() + slack,
                        Math.max(self.z() + slack, prevZ + prevSlack) + HALF_WIDTH).noFloor();
                enqueue(player, j, CheckType.FLY_B, true, 0.0D, acked);
            }
        } else {
            groundRun = 0;
        }

        // A velocity tick's own move still fixes the motion of the next one; a move after idle ticks spans several.
        lastDyValid = steady && prevValid && exact && prevExact && ghosts == 0;
        lastDy = self.y() - prevY;
        if (prevValid && steady) {
            beforeX = prevX;
            beforeY = prevY;
            beforeZ = prevZ;
        } else {
            beforeX = self.x();
            beforeY = self.y();
            beforeZ = self.z();
        }
        prevValid = steady;
        prevExact = exact;
        prevX = self.x();
        prevY = self.y();
        prevZ = self.z();
        prevOnGround = onGround;
    }

    /** The release's constants ({@link Protocols}); 1.8 and 1.7 keep the 1.8.9 ones. */
    private void version(int p) {
        if (p == protocol) {
            return;
        }
        protocol = p;
        cutoff = Protocols.motionCutoff(p);
        omitted = Protocols.newerThan18(p) ? Protocols.movementThreshold(p) : OMITTED;
    }

    /**
     * 1.9+: up to {@code idle} ticks the client may have run without a flying packet before this one, any number of
     * them from none. Each stayed in the air (its ground state was not sent) within the move threshold of the last sent
     * position, so every hypothesis is advanced once per tick and kept beside the ones before, clipped to that range.
     * A free fall leaves it within two or three ticks, so the hypotheses stop changing long before the bound.
     */
    private void idleTicks(int idle) {
        boolean unloaded = ticksSinceReset <= UNLOADED_TICKS;
        double reach = omitted + EPSILON;
        double[] l = scratchLo;
        double[] h = scratchHi;
        double[] m = scratchMo;
        for (int t = 0; t < idle; t++) {
            int n = count;
            System.arraycopy(lo, 0, l, 0, n);
            System.arraycopy(hi, 0, h, 0, n);
            System.arraycopy(mo, 0, m, 0, n);
            boolean any = false;
            for (int i = 0; i < n; i++) {
                double d = zeroSmall(m[i]);
                any |= keep(l[i] + d, h[i] + d, (d - GRAVITY) * DRAG, prevY, reach);
                if (unloaded) {
                    any |= keep(l[i] + d, h[i] + d, UNLOADED_MOTION, prevY, reach);
                }
                if (d > 0.0D) {
                    any |= keep(l[i], h[i] + d, RESET_MOTION, prevY, reach);
                }
            }
            if (overflow) {
                // More explanations than the model follows: judge nothing until it is fixed again.
                count = 0;
                return;
            }
            if (!any) {
                return;
            }
        }
    }

    /**
     * StepA/StepB, network thread: a move from the ground to the ground. The motion on the ground is
     * {@link #RESET_MOTION} down, and {@code moveEntity} lifts the box at most {@link #STEP_HEIGHT} when a wall stops
     * it; a move that stays on the ground can neither rise more nor sink faster. No block can explain more, so no
     * {@link MotionView} is needed.
     */
    private void judgeStep(PlayerContext player, double dy, double idleSlack) {
        CheckConfig cfg = config.get();
        CheckSettings up = cfg.get(CheckType.STEP_A);
        CheckSettings down = cfg.get(CheckType.STEP_B);
        stepJudged++;
        maxStep = Math.max(maxStep, dy);
        minStep = Math.min(minStep, dy);
        // After idle ticks (1.9+) the tick started up to the move threshold from the last sent position.
        double over = dy - STEP_HEIGHT - EPSILON - idleSlack - up.margin;
        double under = RESET_MOTION - EPSILON - idleSlack - down.margin - dy;
        if (over > 0.0D && up.enabled) {
            stepFail(player, 0, up, over, String.format("stepped up %.4f in one tick on the ground (max %.1f)", dy,
                    STEP_HEIGHT));
        } else {
            steps[0].pass(up);
        }
        if (under > 0.0D && down.enabled) {
            stepFail(player, 1, down, under, String.format("went down %.4f in one tick on the ground (max %.4f)",
                    -dy, -RESET_MOTION));
        } else {
            steps[1].pass(down);
        }
    }

    private void stepFail(PlayerContext player, int i, CheckSettings s, double magnitude, String detail) {
        steps[i].failWeighted(player, s, sink, 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT), magnitude, detail);
    }

    /** True for StepA and StepB, judged by this class on the network thread. */
    public static boolean judgesStep(CheckType type) {
        return type == CheckType.STEP_A || type == CheckType.STEP_B;
    }

    public double stepBuffer(CheckType type) {
        return steps[type == CheckType.STEP_A ? 0 : 1].buffer();
    }

    public int stepViolations(CheckType type) {
        return steps[type == CheckType.STEP_A ? 0 : 1].violations();
    }

    public long stepFailures(CheckType type) {
        return steps[type == CheckType.STEP_A ? 0 : 1].failures();
    }

    /** Ground-to-ground moves judged by StepA/StepB. */
    public long stepJudged() {
        return stepJudged;
    }

    /** Highest ground-to-ground rise seen (blocks). */
    public double maxStep() {
        return stepJudged == 0 ? 0.0D : maxStep;
    }

    /** Lowest ground-to-ground move seen (blocks, negative is down). */
    public double minStep() {
        return stepJudged == 0 ? 0.0D : minStep;
    }

    private int maxJumpLevel() {
        return Math.max(jumpLevel, jumpPrevious);
    }

    /** {@code EntityLivingBase.jump}: 0.42F, plus {@code (float) level * 0.1F} with jump boost. */
    static double jumpMotion(int level) {
        return JUMP_MOTION + (level > 0 ? (double) ((float) level * 0.1F) : 0.0D);
    }

    /** A move that started on the ground: walk-off or a jump, from the start the client was last known at. */
    private void takeoff(PlayerContext player, SelfState self, boolean exact, boolean onGround, long acked) {
        takeoffSet = true;
        takeoffX = prevX;
        takeoffY = prevY;
        takeoffZ = prevZ;
        // Idle ticks on the ground before it (1.9+) ended within the threshold of the last sent position too.
        double slack = (prevExact ? 0.0D : omitted) + (ghosts > 0 ? omitted : 0.0D);
        double lo = prevY - slack;
        double hi = prevY + slack;
        count = 0;
        add(lo, hi, RESET_MOTION);
        for (int level = 0; level <= maxJumpLevel(); level++) {
            add(lo, hi, jumpMotion(level));
        }
        move(player, self, exact, onGround, acked, true);
    }

    /**
     * Advances every hypothesis by one move and keeps those the packet allows. A move up may also have been stopped
     * by a ceiling, or, leaving the ground, by a step (anywhere from 0 to the motion or the step height, after which
     * the motion is reset); in the ticks after a teleport the client may stand in a chunk it has not loaded. A
     * position the client left out must lie within 0.03 of the last one sent.
     */
    private void move(PlayerContext player, SelfState self, boolean exact, boolean onGround, long acked,
                      boolean fromGround) {
        boolean unloaded = ticksSinceReset <= UNLOADED_TICKS;
        int n = count;
        double fromLo = Double.MAX_VALUE;
        double fromHi = -Double.MAX_VALUE;
        double toLo = Double.MAX_VALUE;
        double toHi = -Double.MAX_VALUE;
        double rising = 0.0D;
        double[] l = scratchLo;
        double[] h = scratchHi;
        double[] m = scratchMo;
        System.arraycopy(lo, 0, l, 0, n);
        System.arraycopy(hi, 0, h, 0, n);
        System.arraycopy(mo, 0, m, 0, n);
        count = 0;
        overflow = false;
        double target = self.y();
        double reach = exact ? EPSILON : omitted + EPSILON;
        boolean landed = false;
        boolean free = false;
        for (int i = 0; i < n; i++) {
            double d = zeroSmall(m[i]);
            fromLo = Math.min(fromLo, l[i]);
            fromHi = Math.max(fromHi, h[i]);
            toLo = Math.min(toLo, l[i] + d);
            toHi = Math.max(toHi, h[i] + d);
            rising = Math.max(rising, d);
            if (onGround) {
                // onGround = isCollidedVertically && motionY < 0: only a move down can land, a block stopped it
                // short of the free fall (or it stepped up after a wall stopped it too).
                if (d < 0.0D && target >= l[i] + d - reach && target <= h[i] + STEP_HEIGHT + reach
                        && (!exact || l[i] != h[i] || Math.abs(target - (l[i] + d)) > EPSILON)) {
                    landed = true;
                }
                continue;
            }
            free |= keep(l[i] + d, h[i] + d, (d - GRAVITY) * DRAG, target, reach);
            if (unloaded) {
                free |= keep(l[i] + d, h[i] + d, UNLOADED_MOTION, target, reach);
            }
            if (d > 0.0D) {
                double top = fromGround ? Math.max(d, STEP_HEIGHT) : d;
                keep(l[i], h[i] + top, RESET_MOTION, target, reach);
                toHi = Math.max(toHi, h[i] + top);
            }
        }
        if (overflow) {
            // More explanations than the model follows: judge nothing until it is fixed again.
            count = 0;
            return;
        }
        if (onGround) {
            count = 0;
            if (landed) {
                pass(player, acked);
            } else {
                double miss = rising > 0.0D || toLo > target ? IMPOSSIBLE : Math.max(IMPOSSIBLE, target - toHi);
                fail(player, self, acked, miss, fromGround, Math.min(fromLo, toLo), Math.max(fromHi, toHi),
                        Judgement.LANDED, target - fromLo, toLo - fromLo);
            }
            return;
        }
        boolean loose = looseMotion;
        looseMotion = false;
        if (count > 0) {
            if (exact) {
                // An exact position collapses every surviving hypothesis onto it.
                for (int i = 0; i < count; i++) {
                    lo[i] = target;
                    hi[i] = target;
                }
                if (!free || loose) {
                    // Only a stop explains this move up: a ceiling, or the drag of a liquid at the previous tick's
                    // start (0.8 per tick, not 0.98: knockback in water). After a liquid the next motion follows
                    // from this move.
                    observed(target, fromLo, fromHi);
                    if (overflow) {
                        count = 0;
                        return;
                    }
                }
            }
            pass(player, acked);
            return;
        }
        double miss = Math.max(EPSILON, Math.max(toLo - target, target - toHi) - (reach - EPSILON));
        fail(player, self, acked, miss, fromGround, Math.min(fromLo, toLo), Math.max(fromHi, toHi),
                exact ? Judgement.MOVED : Judgement.OMITTED, exact ? target - fromLo : toLo - fromLo,
                exact ? toLo - fromLo : Math.min(Math.abs(toLo - target), Math.abs(toHi - target)));
        // Follow on from where it is: as observed, or, without a position, as if it had been stopped there.
        if (exact) {
            double dy = observed(target, fromLo, fromHi);
            if (dy >= -EPSILON) {
                add(target, target, RESET_MOTION);
            }
        } else {
            add(target - omitted, target + omitted, RESET_MOTION);
        }
    }

    /**
     * The motion after a move the model does not explain, from the move itself; its length. 1.9+: idle ticks before it
     * may have left the start anywhere in {@code fromLo..fromHi}, so the next move may end that much off, and gives the
     * exact motion ({@link #looseMotion}); the start may also be the last sent height, in case none ran.
     */
    private double observed(double target, double fromLo, double fromHi) {
        double dy = target - (fromLo + fromHi) / 2.0D;
        if (ghosts > 0 && prevExact) {
            add(target, target, (target - prevY - GRAVITY) * DRAG);
        }
        double off = (fromHi - fromLo) / 2.0D * DRAG;
        if (off > EPSILON && Protocols.newerThan18(protocol)) {
            add(target - off, target + off, (dy - GRAVITY) * DRAG);
            looseMotion = true;
        } else {
            add(target, target, (dy - GRAVITY) * DRAG);
        }
        return dy;
    }

    /** Adds the hypothesis clipped to what the packet allows: the exact height, or the 0.03 around the last one. */
    private boolean keep(double l, double h, double motion, double target, double reach) {
        double cl = Math.max(l, target - reach);
        double ch = Math.min(h, target + reach);
        if (cl <= ch) {
            add(cl, ch, motion);
            return true;
        }
        return false;
    }

    /** Adds a hypothesis, merging it into one with the same motion; too many and the model gives up. */
    private void add(double l, double h, double motion) {
        for (int i = 0; i < count; i++) {
            if (Math.abs(mo[i] - motion) <= 1.0E-12D) {
                lo[i] = Math.min(lo[i], l);
                hi[i] = Math.max(hi[i], h);
                return;
            }
        }
        if (count == MAX_HYPOTHESES) {
            overflow = true;
            return;
        }
        lo[count] = l;
        hi[count] = h;
        mo[count] = motion;
        count++;
    }

    private void pass(PlayerContext player, long acked) {
        enqueue(player, obtain().noBox().noFloor(), CheckType.FLY_A, true, 0.0D, acked);
    }

    /**
     * {@code from} and {@code to}: the heights the move went between, observed and as gravity would have it. The box
     * is the space the player swept, with the 0.03 an omitted position hides; a block it only touches from above does
     * not count (it would have landed on it), a ceiling it touches does.
     */
    private void fail(PlayerContext player, SelfState self, long acked, double miss, boolean floor, double from,
                      double to, byte what, double first, double second) {
        double omitted = (prevExact ? 0.0D : this.omitted) + (self.positionExact() ? 0.0D : this.omitted)
                + (ghosts > 0 ? this.omitted : 0.0D);
        double side = HALF_WIDTH + omitted + 0.05D;
        // The previous tick's start too: water there set the motion this move starts with (climbing out of water).
        double lowY = Math.min(Math.min(Math.min(prevY, self.y()), beforeY), Math.min(from, to)) - omitted
                + Protocols.insideMargin(player.protocol());
        double highY = Math.max(Math.max(Math.max(prevY, self.y()), beforeY), Math.max(from, to)) + PLAYER_HEIGHT
                + omitted + 0.05D;
        Judgement j = obtain().box(Math.min(Math.min(prevX, self.x()), beforeX) - side, lowY,
                Math.min(Math.min(prevZ, self.z()), beforeZ) - side, Math.max(Math.max(prevX, self.x()), beforeX) + side,
                highY, Math.max(Math.max(prevZ, self.z()), beforeZ) + side);
        self.addWebReach(player.protocol(), j.box, side, omitted, PLAYER_HEIGHT);
        // The whole flight from a takeoff: slime bounces by the landing's motion, which the model does not know.
        if (floor) {
            j.floor(prevX, prevY, prevZ);
        } else if (takeoffSet) {
            j.floor(takeoffX, takeoffY, takeoffZ);
        } else {
            j.noFloor();
        }
        j.what = what;
        j.first = first;
        j.second = second;
        enqueue(player, j, CheckType.FLY_A, false, miss, acked);
    }

    /** A judgement to fill: a drained one when there is one, so a steady flight allocates none. */
    private Judgement obtain() {
        synchronized (queue) {
            Judgement j = free.pollFirst();
            return j != null ? j : new Judgement();
        }
    }

    private void enqueue(PlayerContext player, Judgement j, CheckType type, boolean passed, double magnitude,
                         long acked) {
        j.set(type, passed, magnitude, acked, player.uuid(), player.name(), player.latency().medianRttNanos());
        j.protocol = protocol;
        synchronized (queue) {
            if (queue.size() == MAX_QUEUED) {
                free.addLast(queue.removeFirst());
            }
            queue.addLast(j);
        }
    }

    /** {@code onLivingUpdate} zeroes a motion under the cutoff: 0.005, 1.9+ 0.003 (y per axis in every release). */
    private double zeroSmall(double v) {
        return Math.abs(v) < cutoff ? 0.0D : v;
    }

    // ---- main thread -------------------------------------------------------------------------------------------

    /** Judges the queued ticks against the blocks around the player. Main thread (or the replay thread). */
    public void drain(MotionView view) {
        CheckConfig cfg = config.get();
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
            CheckSettings s = cfg.get(j.type);
            Buffer b = buffers[j.type == CheckType.FLY_A ? 0 : 1];
            if (!s.enabled) {
                continue;
            }
            if (j.type == CheckType.FLY_B) {
                double[] f = j.box;
                if (!view.unsupported(f[0], f[2], f[3], f[5], f[1], f[4], j.acked)) {
                    b.pass(s);
                    continue;
                }
                judged++;
                b.fail(j, IMPOSSIBLE, s, sink, String.format("on the ground at y=%.4f with nothing to stand on", f[1]));
                continue;
            }
            judged++;
            if (j.passed) {
                passes++;
                b.pass(s);
                continue;
            }
            if (!view.clear(j.box[0], j.box[1], j.box[2], j.box[3], j.box[4], j.box[5], j.acked)
                    || (j.floor != null && !view.plainFloorFor(j.protocol, j.floor[0], j.floor[1], j.floor[2],
                    j.acked))) {
                // A block may explain it: neither pass nor fail.
                judged--;
                continue;
            }
            maxMiss = Math.max(maxMiss, j.magnitude);
            if (j.magnitude <= s.margin) {
                passes++;
                b.pass(s);
            } else {
                b.fail(j, j.magnitude, s, sink, j.detail());
            }
        }
    }

    public boolean hasQueued() {
        synchronized (queue) {
            return !queue.isEmpty();
        }
    }

    public double buffer(CheckType type) {
        return buffers[type == CheckType.FLY_A ? 0 : 1].check.buffer();
    }

    public int violations(CheckType type) {
        return buffers[type == CheckType.FLY_A ? 0 : 1].check.violations();
    }

    public long failures(CheckType type) {
        return buffers[type == CheckType.FLY_A ? 0 : 1].check.failures();
    }

    /** FlyA ticks judged (passed or failed in clear space) and FlyB ticks found without support. */
    public long judged() {
        return judged;
    }

    /** FlyA ticks that passed. */
    public long passes() {
        return passes;
    }

    /** Largest FlyA miss judged in clear space (blocks). */
    public double maxMiss() {
        return maxMiss;
    }

    // ---- state -------------------------------------------------------------------------------------------------

    /** Mutable and pooled: filled on the network thread, judged on the main thread, then reused. */
    private static final class Judgement {
        static final byte LANDED = 0;
        static final byte MOVED = 1;
        static final byte OMITTED = 2;

        CheckType type;
        boolean passed;
        double magnitude;
        /** What {@link #detail} names: written as text only for a failure (a flying player misses gravity every tick). */
        byte what;
        double first;
        double second;
        /** FlyA: the space both moves swept. FlyB: the feet, {minX, minY, minZ, maxX, maxY, maxZ}. Null: none. */
        double[] box;
        /** FlyA takeoffs: the position the move started from, whose floor must be plain. Null: none. */
        double[] floor;
        long acked;
        UUID player;
        String name;
        long pingNanos;
        /** The client's release: where its floor is read ({@link MotionView#plainFloorFor}). */
        int protocol;
        private final double[] boxStore = new double[6];
        private final double[] floorStore = new double[3];

        Judgement box(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            double[] b = boxStore;
            b[0] = minX;
            b[1] = minY;
            b[2] = minZ;
            b[3] = maxX;
            b[4] = maxY;
            b[5] = maxZ;
            box = b;
            return this;
        }

        Judgement noBox() {
            box = null;
            return this;
        }

        Judgement floor(double x, double y, double z) {
            floorStore[0] = x;
            floorStore[1] = y;
            floorStore[2] = z;
            floor = floorStore;
            return this;
        }

        String detail() {
            return String.format(what == LANDED ? "landed at %+.4f where the motion was %+.4f"
                    : what == MOVED ? "moved %+.4f in the air where gravity gives %+.4f"
                    : "sent no position, but its motion %+.4f puts it %.4f from the last one", first, second);
        }

        Judgement noFloor() {
            floor = null;
            return this;
        }

        void set(CheckType type, boolean passed, double magnitude, long acked, UUID player, String name, long pingNanos) {
            this.type = type;
            this.passed = passed;
            this.magnitude = magnitude;
            this.acked = acked;
            this.player = player;
            this.name = name;
            this.pingNanos = pingNanos;
        }
    }

    /** Buffer rules of {@link CheckSettings}, per judged tick. Main thread only. */
    private static final class Buffer {
        final SubCheck check;

        Buffer(CheckType type) {
            check = new SubCheck(type);
        }

        void pass(CheckSettings s) {
            check.pass(s);
        }

        void fail(Judgement j, double magnitude, CheckSettings s, ViolationSink sink, String detail) {
            double weight = 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT);
            check.failWeighted(j.player, j.name, j.pingNanos, s, sink, weight, magnitude, detail);
        }
    }
}
