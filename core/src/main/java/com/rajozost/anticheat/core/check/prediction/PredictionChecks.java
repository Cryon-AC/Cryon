package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.RuleSource;
import java.util.function.Consumer;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.criticals.CriticalsHop;
import com.rajozost.anticheat.core.movement.ClientFlight;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.MoveFixTracker;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.PutBacks;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.UUID;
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

    /** What a knockback taken whole takes off {@link #knockbacks}, in passed ticks. */
    static final int KNOCKBACK_PASSES = 5;
    /** Buffer added per failure: 1 plus up to 1 more at {@link #FULL_WEIGHT_AT}. */
    static final double FULL_WEIGHT_AT = 0.1D;
    /** {@link #groundSpoof}: the client's on-ground is the prediction's (or not judged). */
    public static final int GROUND_OK = 0;
    /** {@link #groundSpoof}: on-ground reported, the position is in the air (GroundSpoofA). */
    public static final int GROUND_CLAIMED = 1;
    /** {@link #groundSpoof}: in the air reported, the position landed (GroundSpoofB). */
    public static final int AIR_CLAIMED = 2;

    /**
     * KillAuraH judges key changes only this many ticks after an attack: a silent aura's rotations differ from the
     * camera only while it has a target, and outside fights a legit client's W+strafe to W while turning toward the
     * walk fits now and then (simulated legit client, 1 in 80 runs of 6000 ticks).
     */
    static final int FIGHT_TICKS = 40;
    private int ticksSinceAttack = Integer.MAX_VALUE;

    private final Supplier<CheckConfig> config;
    final ViolationSink sink;

    // ---- network thread ---------------------------------------------------------------------------------------------
    private long lastPutBacks;
    private long lastTeleportAnswers;
    private int lastNewEntities;
    /** The client's version changed since the last tick given to the predictor. */
    private boolean renamed;
    private long lastLostTeleports;

    // ---- parts ------------------------------------------------------------------------------------------------------
    private final GivenState given = new GivenState();
    private final SprintFacts sprints = new SprintFacts(given);
    private final HeldUse use;
    private final TickQueue ring = new TickQueue();
    private final VelocityQueue velocities = new VelocityQueue(this, ring);
    private final Target target = new Target();
    private final TargetRun run = new TargetRun(this, target, ring, velocities);
    private final SetbackTarget setback = new SetbackTarget(this, target, run, ring, velocities);
    private final RuleJudge rules = new RuleJudge(this, setback);
    private final TickReader reader = new TickReader(this, rules, setback, ring, velocities);
    private final GroundTicks ground = new GroundTicks(this);

    // ---- main thread ------------------------------------------------------------------------------------------------
    final MovementPredictor predictor = new MovementPredictor();
    /**
     * A 1.7 client (ViaRewind): ticks are predicted in {@link TickReader#legacyWorld}, the blocks and moves 1.7.10 has.
     */
    private volatile boolean legacy;
    /** The connection's latency tracker, for {@link LatencyTracker#sentSequence} on the main thread. */
    volatile LatencyTracker latency;
    /**
     * The client's protocol. A 1.9+ client (ViaVersion) is predicted by its release's movement code ({@link
     * PlayerPhysics} version branches) in {@link TickReader#modernWorld}; PredictionA and the movement checks with a
     * version branch judge it (see {@link #drain}).
     */
    private volatile int protocol = Protocols.V1_8;
    /** What is known of the ViaVersion that translates for a 1.9+ client ({@link ModernBlocks#VIA_JOINS}, ...). */
    private volatile int via;
    /** A check that does not run (the 1.8.9-only checks for a 1.9+ client). */
    private static final CheckSettings OFF = new CheckSettings(false, false, 10.0D, 0.0D, 0.0D);
    /** Network thread: translator idle packets since the last tick of a client that skips idle ticks. */
    private int fillers;
    private int lastSneakChanges;
    private int lastSprintChanges;
    final ClientTick tick = new ClientTick();
    volatile UUID uuid;
    volatile String name;
    volatile long pingNanos;
    final SubCheck predictionA = new SubCheck(CheckType.PREDICTION_A);
    /**
     * PredictionA's misses in the tick that takes a knockback and those that cut or refuse one, which come once per
     * knockback and not every tick: only the knockbacks taken whole count as passes, so what the ticks between two of
     * them take off does not hide a cheat that changes some of them.
     */
    private final SubCheck knockbacks = new SubCheck(CheckType.PREDICTION_A);
    /** The check that names a move PredictionA also fails (Phase); null: none. Main thread. */
    private MoveOwner moveOwner;
    private long judged;
    private long knockbacksTaken;
    private double maxOffset;
    private double maxPassed;
    /**
     * The drained tick may have moved flying ({@link ClientFlight#mayFly}, the client's own {@code isFlying}): the
     * fall, CriticalsE and KillAuraH skip it. Being allowed to fly is no exemption (a double-jump hub walks like any
     * other place); the checks that read the prediction judge flying ticks with the flight physics.
     */
    boolean mayFly;

    /** No tick of the client may be missing between the last one and this one. */
    private boolean oneTick;
    /** The position last reported in a tick. */
    private double reportedX = Double.NaN;
    private double reportedY = Double.NaN;
    private double reportedZ = Double.NaN;
    /** KillAuraH: this tick is within {@link #FIGHT_TICKS} of an attack. */
    boolean fight;
    private final MoveFixTracker moveFix = new MoveFixTracker();
    /** CriticalsE (main thread): critical hits after hops the prediction proves no 1.8.9 input makes. */
    private final CriticalsHop hop = new CriticalsHop();
    private final SubCheck killAuraH = new SubCheck(CheckType.KILLAURA_H);
    /** Most one-tick simulations one predicted tick took. */
    private long maxSimulations;
    /** {@link #drain(PredictionWorld, long)}'s time. */
    long drainNanos;
    /**
     * The client skips idle ticks (1.9+ without the tick-end packet): its packets do not count its ticks, so the target
     * is run on by the clock ({@link TargetRun#projectByClock}). Written on the network thread.
     */
    volatile boolean skips;

    public PredictionChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, 0);
    }

    /** {@code swords}: the {@code SwordBlocking} feature bits of this server's ViaVersion (0 when none or unknown). */
    public PredictionChecks(Supplier<CheckConfig> config, ViolationSink sink, int swords) {
        this.config = config;
        this.sink = sink;
        use = new HeldUse(given, swords);
        tick.depthStrider = -1;
    }

    /**
     * A check that reports some moves under its own, more exact name (Phase: into or through a block). PredictionA
     * fails such a move quietly ({@link SubCheck#failQuietly}): one cheat, one alert; the owner's setback stands.
     */
    public interface MoveOwner {
        /** Main thread: true if the owner failed the sent position {@code x, y, z} (already judged). */
        boolean owns(double x, double y, double z);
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
        moveOwner = owner;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.PREDICTION_A || type == CheckType.KILLAURA_H
                || type == CheckType.GROUNDSPOOF_A
                || type == CheckType.GROUNDSPOOF_B
                || type == CheckType.CRITICALS_E;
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
        legacy = player.legacyClient();
        if (player.protocol() != protocol) {
            protocol = player.protocol();
            renamed = true;
        }
        skips = player.skipsTicks();
        int ghosts = 0;
        oneTick = true;
        if (player.skipsTicks()) {
            if (player.tickStatusOnly()) {
                // The translator's idle packet (ViaVersion on a proxy, or with nms-player-ticking off), not a tick of
                // the client: it may have run an idle tick then, which the next tick tries (MovementPredictor ghosts).
                fillers = Math.min(fillers + 1, ClientTick.MAX_GHOSTS);
                return;
            }
            ghosts = skipped(player);
        }
        latency = player.latency();
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        if (uuid == null) {
            uuid = player.uuid();
            name = player.name();
        }
        pingNanos = player.latency().medianRttNanos();
        boolean teleported = player.teleportAnswers() != lastTeleportAnswers;
        lastTeleportAnswers = player.teleportAnswers();
        if (teleported && player.answersHideTicks()) {
            ghosts = 1;
            oneTick = false;
        }
        PutBacks back = teleported ? null : player.putBack();
        int flags = startFlags(player, acked, teleported, back) | ownFlags(self, player.clicks().attacksThisTick() > 0);
        // No crowding test: the 1.8.9 client never pushes its own player away from other players or mobs
        // (EntityLivingBase.collideWithNearbyEntities runs only on the server, which sends no velocity for it), so a
        // fight at close range moves the client exactly as alone. Ticks there are judged.
        given.checkRespawn(player);
        given.tickEffects(acked);
        if (sprints.surelySlowed(player, protocol, acked, ghosts)) {
            flags |= TickQueue.HIT_SURE;
        }
        flags |= sprints.tick(player, protocol, acked, ghosts, use.possible()) | use.windowFlags(player);
        // 1.9+: an item may be in use the server does not see (the off hand, a shield the translator shows): both.
        int item = use.possible() || Protocols.newerThan18(protocol) ? 2 : 0;
        flags |= use.tick(player, protocol, acked, oneTick);
        queue(player, nanos, flags, item, ghosts, teleported, back);
        reportedX = self.baseX();
        reportedY = self.baseY();
        reportedZ = self.baseZ();
    }

    /** {@link TickQueue#ghosts}: the ticks the client may have skipped before this one, and what they may have held. */
    private int skipped(PlayerContext player) {
        int ghosts = Math.min(fillers + player.spans().maySkipBeforeTick(), ClientTick.MAX_GHOSTS);
        oneTick = fillers + player.spans().skippedBeforeTick() == 0;
        fillers = 0;
        // The client sends its sneak and sprint changes in the ticks it skips too: two or more since the last
        // flying packet passed through the other state, which a skipped tick may have run with.
        SelfState s = player.self();
        if (s.sneakChanges() - lastSneakChanges >= 2) {
            ghosts |= TickQueue.GHOST_SNEAK_EITHER;
        }
        if (s.sprintChanges() - lastSprintChanges >= 2) {
            ghosts |= TickQueue.GHOST_SPRINT_EITHER;
        }
        lastSneakChanges = s.sneakChanges();
        lastSprintChanges = s.sprintChanges();
        return ghosts;
    }

    /** Where the tick starts: at a teleport's target, out of a block that put the client back, or not known. */
    private int startFlags(PlayerContext player, long acked, boolean teleported, PutBacks back) {
        SelfState self = player.self();
        int flags = 0;
        boolean usable = self.hasPosition() && self.hasLook() && player.selfEntityId() != -1
                && !player.gameMode().possibly(GameModeTracker.CREATIVE)
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !player.riding().possiblyRiding(player.selfEntityId(), acked)
                && !player.possiblyDead(acked) && !player.loadingWorld();
        if (!usable) {
            flags |= TickQueue.UNKNOWN;
        }
        if (teleported) {
            flags |= TickQueue.RESET | player.teleportAnswerDoubt() << TickQueue.RESET_DOUBT;
        }
        if (player.maybeTeleportAnswer()) {
            flags |= TickQueue.MAYBE_ANSWER;
        }
        long putBacks = player.placements() - lastTeleportAnswers;
        if (back != null) {
            flags |= (putBacks != lastPutBacks ? TickQueue.PUT_BACK | TickQueue.PUT_BACK_LIKELY : TickQueue.PUT_BACK)
                    | (back.dug() ? 0 : TickQueue.PUT_BACK_CLICKED) | (back.loose() ? TickQueue.PUT_BACK_LOOSE : 0);
        }
        lastPutBacks = putBacks;
        if (player.pendingTeleports() > 0) {
            flags |= TickQueue.TELEPORT_PENDING;
        }
        if (player.newEntities() != lastNewEntities || player.lostTeleports() != lastLostTeleports || renamed) {
            renamed = false;
            lastNewEntities = player.newEntities();
            lastLostTeleports = player.lostTeleports();
            flags |= TickQueue.FORGET;
        }
        return flags;
    }

    /** What the client said of itself. */
    private int ownFlags(SelfState self, boolean attacks) {
        int flags = 0;
        if (self.positionExact()) {
            flags |= TickQueue.EXACT;
        }
        if (self.onGround()) {
            flags |= TickQueue.GROUND;
        }
        if (self.sprinting()) {
            flags |= TickQueue.SPRINT;
        }
        if (self.sneaking()) {
            flags |= TickQueue.SNEAK;
        }
        if (attacks) {
            ticksSinceAttack = 0;
        } else if (ticksSinceAttack < Integer.MAX_VALUE) {
            ticksSinceAttack++;
        }
        if (ticksSinceAttack <= FIGHT_TICKS) {
            flags |= TickQueue.FIGHT;
        }
        return flags;
    }

    /** Hands the tick to the main thread. */
    private void queue(PlayerContext player, long nanos, int flags, int item, int ghosts, boolean teleported,
                       PutBacks back) {
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        synchronized (ring.lock) {
            if (ring.written - ring.read == TickQueue.MAX_QUEUED) {
                // The main thread fell behind: the oldest tick is lost and the prediction starts over there.
                ring.read++;
                ring.flags[(int) (ring.read % TickQueue.MAX_QUEUED)] |= TickQueue.UNKNOWN;
            }
            int i = (int) (ring.written % TickQueue.MAX_QUEUED);
            ring.flags[i] = flags;
            // The context counts the velocities from the join, this check from where it was registered.
            long unseen = player.serverMotions() - velocities.pushed;
            long later = player.pendingTeleportMotions();
            ring.later[i] = later == Long.MAX_VALUE ? later : later - unseen;
            if (back != null) {
                ring.resetX[i] = back.x();
                ring.resetY[i] = back.y();
                ring.resetZ[i] = back.z();
                ring.resetSlackX[i] = back.fromX();
                ring.resetSlackY[i] = back.fromY();
                ring.resetSlackZ[i] = back.fromZ();
            }
            if (teleported) {
                // The client answered a teleport before this tick: it moved from there.
                ring.resetX[i] = player.teleportAnswerX();
                ring.resetY[i] = player.teleportAnswerY();
                ring.resetZ[i] = player.teleportAnswerZ();
                // Omitted after the answer, a position is within 0.03 of the last one reported in a tick (SelfState);
                // so is every idle tick's before one with a position.
                boolean omitted = !self.positionExact();
                ring.resetSlackX[i] = omitted ? self.baseX() : reportedX;
                ring.resetSlackY[i] = omitted ? self.baseY() : reportedY;
                ring.resetSlackZ[i] = omitted ? self.baseZ() : reportedZ;
                ring.keeps[i] = player.teleportAnswerKeeps();
                ring.handled[i] = player.teleportAnswerMotions() - unseen;
                ring.clearedX[i] = player.teleportClearedX() - unseen;
                ring.clearedY[i] = player.teleportClearedY() - unseen;
                ring.clearedZ[i] = player.teleportClearedZ() - unseen;
            }
            ring.x[i] = self.x();
            ring.y[i] = self.y();
            ring.z[i] = self.z();
            ring.yaw[i] = self.yaw();
            ring.pitch[i] = self.pitch();
            ring.acked[i] = acked;
            ring.nanos[i] = nanos;
            ring.item[i] = item;
            ring.attacks[i] = player.clicks().movementAttacksThisTick();
            given.write(ring, i, acked);
            ring.ghosts[i] = ghosts;
            ring.written++;
        }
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
        drainNanos = now;
        int version = protocol;
        boolean modern = Protocols.newerThan18(version);
        PredictionWorld world = legacy ? reader.legacyWorld.of(serverWorld)
                : modern ? reader.modernWorld.of(serverWorld, version, via) : serverWorld;
        CheckSettings s = config.get().get(CheckType.PREDICTION_A);
        CheckSettings groundA = config.get().get(CheckType.GROUNDSPOOF_A);
        CheckSettings groundB = config.get().get(CheckType.GROUNDSPOOF_B);
        boolean ground = groundA.enabled || groundB.enabled;
        CheckSettings fix = config.get().get(CheckType.KILLAURA_H);
        CheckSettings critE = config.get().get(CheckType.CRITICALS_E);
        if (modern) {
            // The fight's move fix reads 1.8.9 rules the version branches do not have yet.
            fix = OFF;
        }
        if (setback.held && !setback.taken) {
            // Ticks that arrived since the last drain move the target on before this drain's ticks take their
            // velocities off the queue (a burst): the ghost applies each one when the client got it.
            run.project(world);
        }
        while (next(world)) {
            setback.tick();
            if (!s.enabled && !ground && !fix.enabled && !critE.enabled) {
                predictor.forget();
                continue;
            }
            play(world);
            InputRule rule = rules.brokenRule();
            if (fix.enabled) {
                moveFixTick(fix);
            }
            if (ground) {
                this.ground.tick(world, groundA, groundB);
            }
            if (mayFly) {
                hop.reset();
            } else if (critE.enabled) {
                hop.tick(predictor, tick, critE, sink, uuid, name, pingNanos);
            }
            if (s.enabled) {
                judge(s, rule);
            }
        }
        if (setback.held && !setback.taken) {
            run.project(world);
            setback.checkWay(serverWorld);
        }
    }

    /** Loads the next queued tick into {@link #tick}. False if none is ready ({@link TickQueue#LOOKAHEAD}). */
    private boolean next(PredictionWorld world) {
        synchronized (ring.lock) {
            if (ring.written - ring.read <= TickQueue.LOOKAHEAD) {
                return false;
            }
            reader.load(world);
            ring.read++;
            return true;
        }
    }

    /** Predicts the loaded tick, and takes the velocity it used off the queue. */
    private void play(PredictionWorld world) {
        long sims = predictor.simulations();
        predictor.tick(world, tick);
        sims = predictor.simulations() - sims;
        if (sims > maxSimulations) {
            maxSimulations = sims;
        }
        velocities.consume();
        run.recordState();
    }

    /**
     * PredictionA on the tick just played; {@code rule}: the input rule it broke, or null. Flight is predicted
     * ({@code ClientFlight}), so it judges while the player may fly.
     */
    private void judge(CheckSettings s, InputRule rule) {
        double excess = predictor.offset() - predictor.tolerance();
        if (rule != null && !(predictor.judged() && excess > 0.0D)) {
            judged += predictor.judged() ? 1 : 0;
            rules.fail(s, rule);
            return;
        }
        if (!predictor.judged()) {
            return;
        }
        judged++;
        if (excess <= 0.0D) {
            maxPassed = Math.max(maxPassed, predictor.offset());
            predictionA.pass(s);
            if (velocities.takenAt == ring.read - 1) {
                knockbacksTaken++;
                knockbacks.pass(s, KNOCKBACK_PASSES);
            }
        } else if (excess > s.margin) {
            fail(s, excess);
        }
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

    /** KillAuraH: Movement fix, keys turned against the sent yaw's every turn ({@link MoveFixTracker}). */
    private void moveFixTick(CheckSettings s) {
        ClientTick t = tick;
        if (t.reset) {
            moveFix.reset();
        }
        int keys = t.unknown || t.pending || mayFly || !t.exact || !fight ? -1 : predictor.certainKeys();
        int r = moveFix.tick(t.yaw, keys, predictor.forward(), predictor.strafe());
        if (r == MoveFixTracker.OTHER) {
            killAuraH.pass(s);
            return;
        }
        if (r != MoveFixTracker.FAIL) {
            return;
        }
        killAuraH.failWeighted(uuid, name, pingNanos, s, sink, 1.0D, moveFix.lastWindow(), String.format(
                "%d of the last %d key changes turned the keys back by the sent yaw's turn (Movement fix: the walk "
                        + "follows a camera the rotations do not show)", moveFix.lastWindow(), MoveFixTracker.WINDOW));
    }

    public long moveFixFailures() {
        return killAuraH.failures();
    }

    public int moveFixViolations() {
        return killAuraH.violations();
    }

    public double moveFixBuffer() {
        return killAuraH.buffer();
    }

    /** KillAuraH: most fitting key changes among any 16 in a row so far, and fitting/all key changes. */
    public MoveFixTracker moveFix() {
        return moveFix;
    }

    public CriticalsHop criticalsHop() {
        return hop;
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

    /** How a failed tick that a share of the knockback explains took it ({@link MovementPredictor#knockbackFound}). */
    private static String knockbackShare(MovementPredictor p) {
        String what = p.knockbackExplosion() ? "explosion push" : "knockback";
        return p.knockbackIgnored() ? "; ignored the " + what
                : String.format("; took %.0f%% horizontal / %.0f%% vertical %s%s", p.knockbackH() * 100.0D,
                        p.knockbackV() * 100.0D, what,
                        p.knockbackTick() > 0 ? ", cut " + p.knockbackTick() + " ticks after" : "");
    }

    private void fail(CheckSettings s, double excess) {
        setback.hold(false);
        maxOffset = Math.max(maxOffset, predictor.offset());
        double weight = 1.0D + Math.min(1.0D, excess / FULL_WEIGHT_AT);
        ClientTick t = tick;
        String detail = String.format("%s, off %.5f (tolerance %.5f): sent %.4f %.4f %.4f, predicted %.4f %.4f %.4f "
                        + "(keys %d/%d%s%s%s)", t.exact ? predictor.missKind(t) : "Movement", predictor.offset(),
                                predictor.tolerance(), t.x, t.y, t.z,
                predictor.predictedX(), predictor.predictedY(), predictor.predictedZ(), predictor.forward(),
                predictor.strafe(), predictor.jumped() ? ", jump" : "", predictor.usedVelocity() ? ", velocity" : "",
                predictor.groundMismatch() ? ", ground differs" : "");
        if (predictor.knockbackFound()) {
            detail += knockbackShare(predictor);
        }
        if (t.exact && moveOwner != null && moveOwner.owns(t.x, t.y, t.z)) {
            predictionA.failQuietly(s, weight);
            return;
        }
        if (predictor.knockbackFound() || predictor.usedVelocity()) {
            predictionA.atLeast(knockbacks);
            knockbacks.failQuietly(s, weight);
        }
        predictionA.failWeighted(uuid, name, pingNanos, s, sink, weight, excess, detail);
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

    public double buffer() {
        return predictionA.buffer();
    }

    public int violations() {
        return predictionA.violations();
    }

    public long failures() {
        return predictionA.failures();
    }

    /** Ticks that were judged from the end of idle ticks the client may have skipped (1.9+). */
    public long ghostTicks() {
        return predictor.ghostTicks();
    }

    public long judged() {
        return judged;
    }

    /** Velocities the client surely took whole, in a judged tick. */
    public long knockbacksTaken() {
        return knockbacksTaken;
    }

    /** Ticks judged with the state fully known (the strict tolerance). */
    public long strict() {
        return predictor.strictTicks();
    }

    /** Largest offset of a failed tick. */
    public double maxOffset() {
        return maxOffset;
    }

    /** Largest offset of a passed tick. */
    public double maxPassed() {
        return maxPassed;
    }

    /** One-tick simulations run so far (cost; deterministic for a given trace). */
    public long simulations() {
        return predictor.simulations();
    }

    /** Most one-tick simulations a single predicted tick took (worst case). */
    public long maxSimulations() {
        return maxSimulations;
    }

    /** Average one-tick simulations per predicted tick (cost). */
    public double simulationsPerTick() {
        long n = ring.read;
        return n == 0 ? 0.0D : (double) predictor.simulations() / (double) n;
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

    public double groundBuffer(CheckType type) {
        return (type == CheckType.GROUNDSPOOF_A ? ground.groundA : ground.groundB).buffer();
    }

    /** The sine table the client's ticks show: a {@code PlayerPhysics.TRIG_*} value. */
    public int trig() {
        return predictor.trig();
    }

    @Override
    public void rules(Consumer<SubCheck> each) {
        each.accept(predictionA);
        each.accept(knockbacks);
        each.accept(killAuraH);
        each.accept(ground.groundA);
        each.accept(ground.groundB);
        hop.rules(each);
    }
}
