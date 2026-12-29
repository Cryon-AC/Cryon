package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.MoveOwner;
import com.rajozost.anticheat.core.check.RuleSource;
import java.util.function.Consumer;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.MoveFixTracker;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * PredictionA for one player: every client tick is run through the 1.8.9 movement code ({@link MovementPredictor}) with
 * every input the client could have had, and the position it sent must be one of the results. See {@code
 * docs/checks/prediction.md}.
 *
 * <h2>Threads</h2>
 * The network thread writes each tick's facts (position, look, keys it sent, teleports; hits and sprint: {@link
 * SprintFacts}; item use: {@link HeldUse}; effects, food and the movement speed attribute: {@link GivenState}) into a
 * fixed ring, and velocities into a second one. {@link #drain} runs them on the main thread against the server's
 * blocks, {@link TickQueue#LOOKAHEAD} ticks behind the newest, so an effect that the client may have let run out a
 * tick before the server's {@code S1E} arrived is seen in time. No allocation per tick.
 *
 * <h2>Velocity</h2>
 * {@code S12} and {@code S27} are tied to the transaction written before them: the client may have
 * applied one in a tick whose flying packet came after it answered that transaction, and certainly had once it answered
 * the next one. The predictor tries the velocity in every tick it may have arrived in, and must apply it in the first
 * tick it certainly had; a velocity the prediction used is dropped.
 */
public final class PredictionChecks implements RuleSource, PlayerContext.TickListener, PlayerContext.MotionListener,
        PlayerContext.ItemUseListener, PlayerContext.HealthListener, PlayerContext.FlagListener, AttackListener {

    /** {@link #groundSpoof}: the client's on-ground is the prediction's (or not judged). */
    public static final int GROUND_OK = 0;
    /** {@link #groundSpoof}: on-ground reported, the position is in the air (GroundSpoofA). */
    public static final int GROUND_CLAIMED = 1;
    /** {@link #groundSpoof}: in the air reported, the position landed (GroundSpoofB). */
    public static final int AIR_CLAIMED = 2;

    private final Supplier<CheckConfig> config;
    private final PredictionState state;
    /** What is known of the ViaVersion that translates for a 1.9+ client ({@link ModernBlocks#VIA_JOINS}, ...). */
    private volatile int via;

    // ---- network thread ---------------------------------------------------------------------------------------------
    private final GivenState given = new GivenState();
    private final SprintFacts sprints = new SprintFacts(given);
    private final HeldUse use;
    private final TickWriter writer;

    // ---- between them -----------------------------------------------------------------------------------------------
    private final TickQueue ring = new TickQueue();
    private final VelocityQueue velocities;

    // ---- main thread ------------------------------------------------------------------------------------------------
    private final TickReader reader;
    private final TargetRun run;
    private final SetbackTarget setback;
    private final RuleJudge rules;
    private final PredictionJudge judge;
    private final GroundTicks ground;
    private final MoveFixCheck moveFix;
    /** Most one-tick simulations one predicted tick took. */
    private long maxSimulations;
    /** What the client had answered in the tick read last. */
    private long lastAcked;

    public PredictionChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, 0);
    }

    /** {@code swords}: the {@code SwordBlocking} feature bits of this server's ViaVersion (0 when none or unknown). */
    public PredictionChecks(Supplier<CheckConfig> config, ViolationSink sink, int swords) {
        this.config = config;
        state = new PredictionState(sink);
        use = new HeldUse(given, swords);
        velocities = new VelocityQueue(state, ring);
        writer = new TickWriter(state, ring, velocities, given, sprints, use);
        Target target = new Target();
        run = new TargetRun(state, target, ring, velocities);
        setback = new SetbackTarget(state, target, run, ring, velocities);
        SubCheck predictionA = new SubCheck(CheckType.PREDICTION_A);
        rules = new RuleJudge(state, predictionA, setback);
        judge = new PredictionJudge(state, predictionA, setback, rules, ring, velocities);
        ground = new GroundTicks(state);
        moveFix = new MoveFixCheck(state);
        reader = new TickReader(state, rules, setback, ring, velocities, () -> rules(SubCheck::forget));
    }

    /**
     * Any thread: what is known of the ViaVersion that translates for this client, if it is 1.9+
     * ({@link ModernBlocks#of(PredictionWorld, int, int)} flags; 0, the default, knows nothing).
     */
    public void setVia(int flags) {
        via = flags;
    }

    /** Main thread (or before the first drain): see {@link MoveOwner}. */
    public void setMoveOwner(MoveOwner owner) {
        judge.moveOwner = owner;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.PREDICTION_A || type == CheckType.KILLAURA_H
                || type == CheckType.GROUNDSPOOF_A
                || type == CheckType.GROUNDSPOOF_B;
    }

    // ---- network thread ---------------------------------------------------------------------------------------------

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        velocities.push(player, x, y, z, false);
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
        velocities.push(player, x, y, z, true);
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        given.effect(player, effectId, amplifier);
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        sprints.attack(attack);
    }

    @Override
    public void onServerAbilities(PlayerContext player, int flags, float flySpeed) {
        given.abilities(player, flags, flySpeed);
    }

    @Override
    public void onClientAbilities(PlayerContext player, int flags) {
        given.clientAbilities(player, flags);
    }

    @Override
    public void onServerMovementSpeed(PlayerContext player, double base, long[] uuidMost, long[] uuidLeast,
                                      double[] amounts, int[] operations) {
        given.movementSpeed(player, base, uuidMost, uuidLeast, amounts, operations);
    }

    @Override
    public void onHealth(PlayerContext player, float health, int food, long nanos) {
        given.food(player, food);
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        use.start(player, kind);
        writer.useStarted();
    }

    @Override
    public void onServerUseFlag(PlayerContext player, boolean using) {
        use.serverFlag(player, using);
    }

    @Override
    public void onOwnStackChange(PlayerContext player) {
        use.ownStackChanged(player);
    }

    @Override
    public void onServerSelfFlags(PlayerContext player, int flags) {
        sprints.selfFlags(player, flags);
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        sprints.flagPacket(player, cause, target);
        if (cause != PlayerContext.FlagCause.HELD_ITEM || !use.switched(player)) {
            return;
        }
        synchronized (ring.lock) {
            if (ring.written > ring.read) {
                ring.flags[(int) ((ring.written - 1) % TickQueue.MAX_QUEUED)] &= ~TickQueue.ITEM_SURE;
            }
        }
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        use.end(player, fromServer);
        writer.letGo |= !fromServer;
    }

    @Override
    public void onItemUseMayEnd(PlayerContext player) {
        use.mayEnd(player);
    }

    @Override
    public void onItemUseMayGoOn(PlayerContext player) {
        use.mayGoOn();
    }

    @Override
    public void onServerSlot(PlayerContext player) {
        use.slotSet();
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        writer.tick(player, nanos);
    }

    // ---- main thread ------------------------------------------------------------------------------------------------

    public boolean hasQueued() {
        synchronized (ring.lock) {
            return ring.written - ring.read > TickQueue.LOOKAHEAD;
        }
    }

    /** Any thread: client ticks received so far. */
    public long ticksReceived() {
        synchronized (ring.lock) {
            return ring.written;
        }
    }

    /** Any thread: of {@link #ticksReceived}, the ones {@link #drain} is done with. */
    public long ticksJudged() {
        synchronized (ring.lock) {
            return ring.read;
        }
    }

    /** Any thread: ticks never judged, because the main thread was behind by a full queue. */
    public long ticksLost() {
        synchronized (ring.lock) {
            return ring.lost;
        }
    }

    /**
     * Main thread: what the client had answered in the tick before the first that {@link #drain} has still to read, as far
     * back as it asks the world for a block; {@code Long.MAX_VALUE} before the first tick.
     */
    public long answeredBefore() {
        synchronized (ring.lock) {
            return ring.read > 0L ? lastAcked : ring.written > 0L ? ring.acked[0] : Long.MAX_VALUE;
        }
    }

    /** As {@link #drain(PredictionWorld, long)} at the newest queued tick. */
    public void drain(PredictionWorld serverWorld) {
        long newest;
        synchronized (ring.lock) {
            newest = ring.written == 0L ? 0L : ring.nanos[(int) ((ring.written - 1L) % TickQueue.MAX_QUEUED)];
        }
        drain(serverWorld, newest);
    }

    /**
     * Main thread, at {@code now}: predicts every queued tick but the newest {@link TickQueue#LOOKAHEAD} against {@code
     * world}.
     */
    public void drain(PredictionWorld serverWorld, long now) {
        state.drainNanos = now;
        int version = state.protocol;
        boolean modern = Protocols.newerThan18(version);
        PredictionWorld world = state.legacy ? reader.legacyWorld.of(serverWorld)
                : modern && serverWorld.table() == null ? reader.modernWorld.of(serverWorld, version, via) : serverWorld;
        CheckSettings s = config.get().get(CheckType.PREDICTION_A);
        CheckSettings groundA = config.get().get(CheckType.GROUNDSPOOF_A);
        CheckSettings groundB = config.get().get(CheckType.GROUNDSPOOF_B);
        boolean ground = groundA.enabled || groundB.enabled;
        CheckSettings fix = config.get().get(CheckType.KILLAURA_H);
        if (setback.held && !setback.taken) {
            // Ticks that arrived since the last drain move the target on before this drain's ticks take their
            // velocities off the queue (a burst): the ghost applies each one when the client got it.
            run.project(world);
        }
        while (next(world, serverWorld)) {
            setback.tick();
            if (!s.enabled && !ground && !fix.enabled) {
                state.predictor.forget();
                continue;
            }
            play(world);
            InputRule rule = rules.brokenRule();
            if (fix.enabled) {
                moveFix.tick(fix);
            }
            if (ground) {
                this.ground.tick(world, groundA, groundB);
            }
            if (s.enabled) {
                judge.judge(s, rule);
            }
        }
        if (setback.held && !setback.taken) {
            run.project(world);
            setback.checkWay(serverWorld);
        }
    }

    /** Loads the next queued tick into {@link PredictionState#tick}. False if none is ready. */
    private boolean next(PredictionWorld world, PredictionWorld serverWorld) {
        synchronized (ring.lock) {
            long waiting = ring.written - ring.read;
            if (waiting <= TickQueue.LOOKAHEAD) {
                return false;
            }
            int i = (int) (ring.read % TickQueue.MAX_QUEUED);
            if (waiting < TickQueue.MAX_QUEUED / 2 && !serverWorld.noted(ring.acked[i], ring.nanos[i])) {
                return false;
            }
            reader.load(world);
            lastAcked = ring.acked[i];
            ring.read++;
            return true;
        }
    }

    /** Predicts the loaded tick, and takes the velocity it used off the queue. */
    private void play(PredictionWorld world) {
        long sims = state.predictor.simulations();
        state.predictor.tick(world, state.tick);
        sims = state.predictor.simulations() - sims;
        if (sims > maxSimulations) {
            maxSimulations = sims;
        }
        velocities.consume();
        run.recordState();
    }

    /** Ticks held to {@code rule} by where they ended ({@link InputRule#byPlace}). Main thread. */
    public long judged(InputRule rule) {
        return rules.judged[rule.ordinal()];
    }

    /** Breaks of {@code rule}. Main thread. */
    public long broken(InputRule rule) {
        return rules.broken[rule.ordinal()];
    }

    /** Ground jumps the prediction proved. */
    public long groundJumps() {
        return rules.jumps.jumps();
    }

    /** Of them, those {@link JumpRun#CYCLE} or fewer ticks after the last. */
    public long shortJumps() {
        return rules.jumps.shorts();
    }

    /** Of them, those that stood on the ground first while the delay ran. */
    public long waitedJumps() {
        return rules.jumps.waited();
    }

    public int longestJumpStreak() {
        return rules.jumps.longest();
    }

    /**
     * GroundSpoof: a strictly judged tick (state known, tolerance 1E-5) whose sent position the prediction reached, but
     * every tick that ends there with the client's on-ground is farther than the tolerance (+ {@code margin}). 1.8.9
     * sets on-ground from the same move ({@code isCollidedVertically && motionY < 0}), so a legit client never differs.
     */
    public static int groundSpoof(MovementPredictor p, ClientTick t, double margin) {
        if (!p.judged() || !p.strict() || !t.exact || !p.groundMismatch() || p.offset() > p.tolerance()
                || p.groundOffset() <= p.tolerance() + margin) {
            return GROUND_OK;
        }
        return t.onGround ? GROUND_CLAIMED : AIR_CLAIMED;
    }

    public long moveFixFailures() {
        return moveFix.rule.failures();
    }

    public int moveFixViolations() {
        return moveFix.rule.violations();
    }

    /** KillAuraH: most fitting key changes among any 16 in a row so far, and fitting/all key changes. */
    public MoveFixTracker moveFix() {
        return moveFix.tracker;
    }

    /**
     * Receives the fall damage a NoFall hid (main thread, at the predicted landing): {@code damage} hearts x2 as 1.8.9
     * computes it from the real fall, minus what the server dealt at the client's false claims.
     */
    public interface FallDebt {
        void owe(int damage, float fallen, int jumpBoost);
    }

    public void setFallDebt(FallDebt debt) {
        ground.fallDebt = debt;
    }

    /** 1.8.9 {@code EntityLivingBase.fall}: {@code ceil(distance - 3 - jump boost level)}. */
    static int fallDamage(float distance, int jumpBoost) {
        return Math.max(0, (int) Math.ceil(distance - 3.0F - (float) jumpBoost));
    }

    /** Fall damage (half hearts) GroundSpoofA landings owed in total. */
    public long owedDamage() {
        return ground.owedDamage;
    }

    /** Main thread: a setback target is held (a failure since the last teleport answer). */
    public boolean holdsSetback() {
        return setback.held;
    }

    /**
     * Main thread: the held target, not sent yet, comes from a tick the client sent while a teleport was on its way to
     * it. The server takes no move until the client stands at that teleport, so the target is a place the player never
     * reached there: on a line slower than {@value SetbackTarget#SETBACK_HOLD_TICKS} ticks, the far side of the wall
     * that {@code moved wrongly} keeps it out of (#486). Or the server's player cannot get there ({@link
     * SetbackTarget#checkWay}). The setback goes to the safe position instead.
     */
    public boolean setbackBeyond() {
        return setback.held && !setback.taken && setback.beyond;
    }

    /** Network thread: the client processed a teleport (answered it, or moved on past the transaction after it). */
    public void teleportProcessed() {
        synchronized (ring.lock) {
            setback.teleportedAt = ring.written;
        }
    }

    /**
     * Main thread: the held target, not sent yet, comes from a tick before the last teleport the client processed.
     * The ticks are judged {@value TickQueue#LOOKAHEAD} late, so the answer that lets the target go is drained up to
     * that much after the client stands at the teleport: a target sent in between would put it back where it cheated,
     * on the ground as far as it knows ({@code onGround} survives an {@code S08}), and it jumps from there (#340).
     * Once every tick from before the teleport is drained, a target no answer let go (the client skipped it) is let
     * go here.
     */
    public boolean setbackStale() {
        return setback.stale();
    }

    /**
     * Main thread: the held target, once ({@code out}: x, y, z, then the motion to send after the teleport, components
     * the client would zero already 0). False if none is held or it was taken: the setback is on its way.
     */
    public boolean takeSetbackTarget(double[] out) {
        return setback.take(out);
    }

    /**
     * Main thread: the target just taken ({@link #takeSetbackTarget}) was not sent (no S08, no S12 after it): its S12
     * serial is some later velocity's, and no answer will continue its chain.
     */
    public void setbackNotSent() {
        setback.notSent();
    }

    /** Setback targets that followed a refused knockback ({@link TargetRun#project}; diagnostics). */
    public long projectedTargets() {
        return run.projected;
    }

    /** Setback targets fixed so far (diagnostics). */
    public long setbackTargets() {
        return setback.targets;
    }

    // ---- diagnostics ------------------------------------------------------------------------------------------------

    public int violations() {
        return judge.predictionA.violations();
    }

    public long failures() {
        return judge.predictionA.failures();
    }

    /** Ticks that were judged from the end of idle ticks the client may have skipped (1.9+). */
    public long ghostTicks() {
        return state.predictor.ghostTicks();
    }

    public long judged() {
        return judge.judged;
    }

    /** Velocities the client surely took whole, in a judged tick. */
    public long knockbacksTaken() {
        return judge.knockbacks.taken();
    }

    /** Ticks judged with the state fully known (the strict tolerance). */
    public long strict() {
        return state.predictor.strictTicks();
    }

    /** Largest offset of a failed tick. */
    public double maxOffset() {
        return judge.maxOffset;
    }

    /** Largest offset of a passed tick. */
    public double maxPassed() {
        return judge.maxPassed;
    }

    /** One-tick simulations run so far (cost; deterministic for a given trace). */
    public long simulations() {
        return state.predictor.simulations();
    }

    /** Most one-tick simulations a single predicted tick took (worst case). */
    public long maxSimulations() {
        return maxSimulations;
    }

    /** Average one-tick simulations per predicted tick (cost). */
    public double simulationsPerTick() {
        long n = ring.read;
        return n == 0 ? 0.0D : (double) state.predictor.simulations() / (double) n;
    }

    /** Ticks GroundSpoof judged: strict, sent position reached. */
    public long groundJudged() {
        return ground.judged;
    }

    public long groundFailures(CheckType type) {
        return (type == CheckType.GROUNDSPOOF_A ? ground.groundA : ground.groundB).failures();
    }

    public int groundViolations(CheckType type) {
        return (type == CheckType.GROUNDSPOOF_A ? ground.groundA : ground.groundB).violations();
    }

    /** The sine table the client's ticks show: a {@code PlayerPhysics.TRIG_*} value. */
    public int trig() {
        return state.predictor.trig();
    }

    @Override
    public void rules(Consumer<SubCheck> each) {
        each.accept(judge.predictionA);
        each.accept(judge.knockbacks.rule);
        each.accept(moveFix.rule);
        each.accept(ground.groundA);
        each.accept(ground.groundB);
    }

    /**
     * Nothing here: ticks from before the naming may still wait for the main thread, which forgets at the first one
     * after it ({@link TickQueue#NAMED}).
     */
    @Override
    public void forgetFailures() {
    }
}
