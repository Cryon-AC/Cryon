package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.RuleSource;
import java.util.function.Consumer;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.UsableItems;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.wtap.SprintEchoes;
import com.rajozost.anticheat.core.combat.AttackCharge;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.criticals.CriticalsHop;
import com.rajozost.anticheat.core.check.noslow.SureUse;
import com.rajozost.anticheat.core.movement.ClientFlight;
import com.rajozost.anticheat.core.movement.ClientJumpBoost;
import com.rajozost.anticheat.core.movement.ClientSpeed;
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
 * The network thread writes each tick's facts (position, look, keys it sent, hits, item use, effects,
 * the movement speed attribute, teleports) into a fixed ring, and velocities into a second one. {@link #drain} runs
 * them on the main thread against the server's blocks, {@link TickQueue#LOOKAHEAD} ticks behind the newest, so an effect that
 * the client may have let run out a tick before the server's {@code S1E} arrived is seen in time. No allocation per
 * tick.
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

    private static final int JUMP_BOOST = 8;
    private static final int HASTE = 3;
    private static final int BLINDNESS = 15;
    private static final int WEAKNESS = 18;
    /**
     * 1.8.9 {@code EntityPlayerSP.sprintingTicksLeft}: {@code setSprinting(true)} sets 600 and the sprint stops 600
     * ticks later (a player not holding the sprint key then sends the stop). {@link #sinceStart} reads 599 in that
     * tick.
     */
    static final int SPRINT_TICKS = 599;
    /**
     * KillAuraH judges key changes only this many ticks after an attack: a silent aura's rotations differ from the
     * camera only while it has a target, and outside fights a legit client's W+strafe to W while turning toward the
     * walk fits now and then (simulated legit client, 1 in 80 runs of 6000 ticks).
     */
    static final int FIGHT_TICKS = 40;
    private int ticksSinceAttack = Integer.MAX_VALUE;
    /** 1.8.9 {@code EntityPlayerSP.onLivingUpdate}: sprinting needs food above 6 (or being allowed to fly). */
    static final int SPRINT_FOOD = 6;

    // Food (network thread): the food the client certainly has, and S06 sent it may not have processed yet.
    // The client only lowers its food itself (exhaustion), never raises it, so it has at most the confirmed level.
    private int foodConfirmed = 20;
    private int foodPending;
    private int foodPendingMax;
    private long foodSeq = -1;
    // Blindness (network thread): certainly blind, and a change sent the client may not have processed yet.
    private boolean blindConfirmed;
    private boolean blindPending;
    private long blindSeq = -1;
    /**
     * After the client stopped sprinting, the server may still echo its earlier sprint state back in the player's own
     * metadata ({@code S1C}), which sets the client's flag again without the start rules. Where the trace has no such
     * flags ({@link PlayerContext#selfFlagsReported}): judged once the client answered a transaction written after the
     * server processed the stop.
     */
    private long sprintStopSeq = -1;
    /** The shift key of the tick before (1.14+: this tick's crouching pose). */
    private boolean lastSneak;
    // Sprint stops (network thread).
    private final SprintEchoes echoes = new SprintEchoes();
    /** Client ticks since the last {@code START_SPRINTING}; {@link Integer#MAX_VALUE} before the first. */
    private int sinceStart = Integer.MAX_VALUE;
    private long prevTickAcked = -1;
    private int foodPendingMin;

    private final Supplier<CheckConfig> config;
    final ViolationSink sink;

    // ---- network thread ---------------------------------------------------------------------------------------------
    private long lastPutBacks;
    private long lastTeleportAnswers;
    private int lastNewEntities;
    /** The client's version changed since the last tick given to the predictor. */
    private boolean renamed;
    private long lastLostTeleports;
    /** The client's movement speed attribute (S20 snapshots, new entities, its own sprint modifier). */
    private final ClientSpeed speed = new ClientSpeed();
    /** The client's {@code isFlying} and fly speed (S39, C13, new entities). */
    private final ClientFlight flight = new ClientFlight();
    /** The client's Jump Boost (S1D, S1E, new entities). */
    private final ClientJumpBoost jump = new ClientJumpBoost();
    /** Weakness, whose levels reach the client as those of Jump Boost do. */
    private final ClientJumpBoost weakness = new ClientJumpBoost();
    // This tick's attacks: on a player entity of the client, the first one (1.9+: at full charge), any not surely one.
    private int playerHits;
    private boolean attacked;
    private boolean firstCharged;
    private boolean unclearHit;
    private boolean lastSprint;
    private boolean itemPossible;
    /** Network thread, {@link TickQueue#WINDOW_SURE}: a window was open at the end of the last tick, and is proven. */
    private boolean windowOpenLast;
    private boolean windowArmed;
    /** Network thread: the use the client surely holds. */
    private final SureUse use;
    /** Slot held when the last tick was queued: a C09 to another one before the next tick ended the use before it. */
    private int sureSlot = -2;
    // Haste (network thread): the level the client certainly has, and one sent it may not have processed yet.
    private int hasteLevel;
    private int hastePending;
    private long hasteSeq = -1;

    // ---- parts ------------------------------------------------------------------------------------------------------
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

    private boolean itemEnded;
    private long itemEndSeq = -1;
    /** No tick of the client may be missing between the last one and this one. */
    private boolean oneTick;
    /** The other attribute the client may hold in this tick (else its own). */
    private float altWalk;
    private float altSprint;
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
        use = new SureUse(swords);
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
        checkRespawn(player);
        if (effectId == BLINDNESS) {
            settleBlind(player.latency().ackedSequence());
            if (blindSeq >= 0) {
                // A change still in flight: the client may hold either, so only a run of the same keeps "certain".
                blindConfirmed = blindConfirmed && blindPending;
            }
            blindPending = amplifier >= 0;
            blindSeq = player.latency().sentSequence();
            return;
        }
        if (effectId == HASTE) {
            long acked = player.latency().ackedSequence();
            if (hasteSeq >= 0) {
                // Processed: the new level. Not yet: the client holds either, so the bound keeps the higher.
                hasteLevel = acked > hasteSeq ? hastePending : Math.max(hasteLevel, hastePending);
            }
            hastePending = Math.max(0, amplifier + 1);
            hasteSeq = player.latency().sentSequence();
            return;
        }
        // Speed and Slowness reach the client's movement only through the S20 that follows ({@link ClientSpeed}).
        if (effectId == JUMP_BOOST) {
            // -1 is also the removal (S1E): level 0 either way.
            jump.server(player.latency().ackedSequence(), amplifier + 1, player.latency().sentSequence());
        } else if (effectId == WEAKNESS) {
            weakness.server(player.latency().ackedSequence(), amplifier + 1, player.latency().sentSequence());
        }
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        boolean onPlayer = attack.status == AttackResult.Status.OK || attack.status == AttackResult.Status.DEGRADED
                || attack.status == AttackResult.Status.UNAIMED;
        if (onPlayer) {
            playerHits++;
        } else if (attack.status != AttackResult.Status.UNKNOWN_TARGET) {
            unclearHit = true;
        }
        // Sprint reported before the hit is not the order a vanilla client sends (KillAuraA): its sprint is not known.
        unclearHit |= attack.afterEntityAction;
        if (!attacked) {
            attacked = true;
            firstCharged = onPlayer && attack.charge == AttackCharge.FULL;
        }
    }

    /**
     * Whether a hit of this tick certainly slowed the client: {@code EntityPlayer.attackTargetEntityWithCurrentItem}
     * counts sprinting as one knockback level, and with one the attacker loses 40 % of its sideways motion when the hit
     * lands, which it always does on another player's entity ({@code EntityOtherPlayerMP.attackEntityFrom}) and never
     * on a mob's. The hit is made before the move and before the tick's own sprint report, so with the sprint of the
     * tick before, unless the server's echo of the flags may have stopped that unseen ({@link SprintEchoes}). 1.9+:
     * only with a charge above 0.9, which an attack earlier in the tick resets.
     */
    private boolean surelySlowed(PlayerContext player, long acked, int ghosts) {
        boolean modern = Protocols.newerThan18(protocol);
        boolean slowed = playerHits > 0 && !unclearHit && lastSprint && (!modern || firstCharged && ghosts == 0)
                && weakness.level() == 0 && weakness.levels() == 1
                && !echoes.possible(player.selfFlagsReported(), acked, prevTickAcked);
        playerHits = 0;
        attacked = false;
        firstCharged = false;
        unclearHit = false;
        return slowed;
    }

    @Override
    public void onServerAbilities(PlayerContext player, int flags, float flySpeed) {
        checkRespawn(player);
        flight.server(player.latency().sentSequence(), flags, flySpeed);
    }

    @Override
    public void onClientAbilities(PlayerContext player, int flags) {
        flight.client(flags, player.latency().ackedSequence());
    }

    @Override
    public void onServerMovementSpeed(PlayerContext player, double base, long[] uuidMost, long[] uuidLeast,
                                      double[] amounts, int[] operations) {
        checkRespawn(player);
        speed.attributes(player.latency().sentSequence(), base, uuidMost, uuidLeast, amounts, operations);
    }

    @Override
    public void onHealth(PlayerContext player, float health, int food, long nanos) {
        checkRespawn(player);
        settleFood(player.latency().ackedSequence());
        foodPendingMax = foodSeq >= 0 ? Math.max(foodPendingMax, food) : food;
        foodPendingMin = foodSeq >= 0 ? Math.min(foodPendingMin, food) : food;
        foodPending = food;
        foodSeq = player.latency().sentSequence();
    }

    /**
     * A new player entity starts with 20 food and no effects; the server's S06/S1D for it follow (checked as soon as
     * the next of them or a tick comes, so an S06/S1D sent right after the respawn counts for the new entity).
     */
    private void checkRespawn(PlayerContext player) {
        if (speed.respawns(player.respawns(), player.respawnsOnly(), player.lastRespawnSeq(),
                player.latency().sentSequence())) {
            // The new entity has no effects: Jump Boost comes back only with a new S1D.
            jump.server(player.latency().ackedSequence(), 0, speed.newEntitySeq());
            weakness.server(player.latency().ackedSequence(), 0, speed.newEntitySeq());
            flight.newEntity(speed.newEntitySeq());
            foodConfirmed = 20;
            foodSeq = -1;
            blindConfirmed = false;
            blindPending = false;
            blindSeq = -1;
        }
    }

    private void settleBlind(long acked) {
        if (blindSeq >= 0 && acked > blindSeq) {
            blindConfirmed = blindPending;
            blindSeq = -1;
        }
    }

    private void settleFood(long acked) {
        if (foodSeq >= 0 && acked > foodSeq) {
            foodConfirmed = foodPending;
            foodSeq = -1;
        }
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        if (!use.start(player, kind)) {
            // Sent before the client processed a server end (the durability S2F after a hit): it may stop at once.
            kind = ConnectionEvents.USE_UNCLEAR;
        }
        onItemUsePossible(player, kind);
    }

    @Override
    public void onServerUseFlag(PlayerContext player, boolean using) {
        // Only the sure use: whether a 1.9+ client uses anything is always open (both are tried).
        use.flag(player, using);
    }

    @Override
    public void onOwnStackChange(PlayerContext player) {
        use.end(player, false);
    }

    /** The client surely uses its item in the tick that just ended. */
    private boolean surelyUsing(PlayerContext player, long acked) {
        return use.surely(player, acked) && player.window().openWindow() == -1;
    }

    @Override
    public void onServerSelfFlags(PlayerContext player, int flags) {
        echoes.onSelfFlags(flags, player.latency().sentSequence());
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        echoes.onFlagPacket(cause, target, player.latency().sentSequence());
        if (cause != PlayerContext.FlagCause.HELD_ITEM || player.hand().reportedSlot() == sureSlot) {
            return;
        }
        // A number key or the wheel stopped the use before the last tick's move; its C09 follows that flying packet.
        boolean before = use.switchedBeforeMove(player);
        use.end(player, false);
        if (!before) {
            return;
        }
        synchronized (ring.lock) {
            if (ring.written > ring.read) {
                ring.flags[(int) ((ring.written - 1) % TickQueue.MAX_QUEUED)] &= ~TickQueue.ITEM_SURE;
            }
        }
    }

    /**
     * Network thread: this tick's {@code STOP_SPRINTING} has none of the client's reasons the packets show (see {@link
     * TickQueue#STOP_FREE}); the move decides the rest (forward key, sneaking, item, wall). A 1.9+ client stops for the
     * same ones ({@code LocalPlayer.aiStep}), 1.21.4 also for the crouching pose (the shift key of the tick before) or
     * an item in use, 1.21.9+ also for blindness; and not after a tick it may have run without a packet, whose move may
     * have hit a wall.
     */
    private boolean stopUnexplained(PlayerContext player, long acked, boolean idleBefore) {
        if (Protocols.newerThan18(protocol) && (idleBefore || itemPossible || lastSneak
                || Protocols.blindnessStopsSprint(protocol) && (blindConfirmed || blindPending || blindSeq >= 0))) {
            return false;
        }
        if (player.legacyClient() || acked <= player.newEntitySeq() || player.clicks().movementAttacksThisTick() > 0
                || sinceStart >= SPRINT_TICKS) {
            return false;
        }
        if (foodConfirmed <= SPRINT_FOOD || foodSeq >= 0 && foodPendingMin <= SPRINT_FOOD) {
            return false;
        }
        return !echoes.possible(player.selfFlagsReported(), acked, prevTickAcked);
    }

    private void onItemUsePossible(PlayerContext player, int kind) {
        settleFood(player.latency().ackedSequence());
        // NONE can be food the server just filled to 20: after a Q-drop the server eats its first use on (the drop
        // split the same stack) and finishes it while the client already eats again. Until the client has processed
        // that finish (S19 + S2F, a server end in flight) or the S06 (sent from the next flying packet), it eats at
        // its old food level. Or the server's hand is another item, or empty, and the client does not know it yet.
        if (kind != ConnectionEvents.USE_NONE || foodSeq >= 0 || player.hand().handMayDiffer()
                || UsableItems.dependsOnClient(player.hand().usedItemId())) {
            // A use after an end starts again; a server end still in flight may or may not cancel it (the client
            // may have processed it before the click): kept possible either way.
            itemPossible = true;
            itemEnded = false;
            itemEndSeq = -1;
        }
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        use.end(player, fromServer);
        if (fromServer) {
            // The client stops when it processes the packet: possible until it answered the next transaction.
            itemEndSeq = Math.max(itemEndSeq, player.latency().sentSequence());
        } else {
            // The client stopped before it sent this: possible for the tick of the end, then cleared.
            itemEnded = true;
        }
    }

    @Override
    public void onItemUseMayEnd(PlayerContext player) {
        // Not sure any more, but still possible: with the item's slowdown or without, both are tried.
        use.end(player, true);
    }

    @Override
    public void onItemUseMayGoOn(PlayerContext player) {
        itemPossible = true;
        itemEnded = false;
        itemEndSeq = -1;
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
        checkRespawn(player);
        jump.tick(acked);
        weakness.tick(acked);
        if (surelySlowed(player, acked, ghosts)) {
            flags |= TickQueue.HIT_SURE;
        }
        boolean sprint = self.sprinting();
        // A stop may be the server's sprint-off echo, which leaves the sprint modifier on, and a start its sprint-on
        // echo, which leaves it off (ClientSpeed, SprintEchoes).
        boolean startEcho = !lastSprint && sprint
                && echoes.possibleStart(player.selfFlagsReported(), acked, prevTickAcked);
        speed.tick(acked, sprint, lastSprint && !sprint
                && echoes.possible(player.selfFlagsReported(), acked, prevTickAcked), startEcho);
        flags |= speedFlags(self, acked) | sprintFlags(player, acked, startEcho, ghosts) | windowFlags(player);
        // 1.9+: an item may be in use the server does not see (the off hand, a shield the translator shows): both.
        boolean modern = Protocols.newerThan18(protocol);
        int item = itemPossible || modern ? 2 : 0;
        if ((itemPossible && !modern || modern && oneTick) && surelyUsing(player, acked)) {
            flags |= TickQueue.ITEM_SURE;
        }
        sureSlot = player.hand().reportedSlot();
        if (itemEndSeq >= 0 && acked > itemEndSeq) {
            itemEndSeq = -1;
            itemEnded = true;
        }
        if (itemEnded && itemEndSeq < 0) {
            itemPossible = false;
            itemEnded = false;
        }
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

    /** The flight, movement speed and Jump Boost the client may hold in the tick. */
    private int speedFlags(SelfState self, long acked) {
        int flags = 0;
        flight.tick(acked);
        if (flight.speedUnsure() && (flight.mask() & ClientFlight.FLYING) != 0) {
            flags |= TickQueue.FLY_SPEED_UNSURE;
        }
        boolean effectUnsure = jump.levels() > 1;
        boolean speedUnsure = speed.unsure();
        altWalk = speed.walk();
        altSprint = speed.sprint();
        if (speedUnsure) {
            altWalk = speed.unsureValue(false);
            altSprint = speed.unsureValue(true);
        }
        if (jump.levels() > 2 || speedUnsure && (Float.isNaN(altWalk) || Float.isNaN(altSprint))) {
            // Several attribute snapshots or Jump Boosts may each be the last handled: followed, not judged.
            flags |= TickQueue.EFFECT_UNSURE;
        } else if (effectUnsure && speedUnsure) {
            // An S20 and an S1D both maybe handled (in either order, so each alone too): every combination.
            flags |= TickQueue.EFFECT_ALT | TickQueue.EFFECT_MIX;
        } else if (effectUnsure || speedUnsure) {
            flags |= TickQueue.EFFECT_ALT;
        }
        if (self.keysUnsure()) {
            flags |= TickQueue.EFFECT_UNSURE;
        }
        // After an S20 or a new entity the client holds that sprint modifier until it sets its own sprint state.
        if (speed.sprintEither(self.sprinting())) {
            flags |= TickQueue.SPEED_EITHER;
        }
        return flags;
    }

    /** What its own code does to the sprint: food, Blindness, and a stop nothing outside the move explains. */
    private int sprintFlags(PlayerContext player, long acked, boolean startEcho, int ghosts) {
        SelfState self = player.self();
        boolean sprint = self.sprinting();
        int flags = 0;
        if (lastSprint && !sprint) {
            sprintStopSeq = player.latency().sentSequence();
        }
        settleBlind(acked);
        if (sprint && !lastSprint && blindConfirmed && (blindSeq < 0 || blindPending) && !startEcho
                && (player.selfFlagsReported() || sprintStopSeq < 0 || acked > sprintStopSeq)) {
            flags |= TickQueue.BLIND_START;
        }
        settleFood(acked);
        if (lastSprint && !sprint && stopUnexplained(player, acked, ghosts != 0)) {
            flags |= TickQueue.STOP_FREE;
        }
        echoes.tickEnd(sprint, acked);
        prevTickAcked = acked;
        if (sprint && !lastSprint) {
            sinceStart = 0;
        } else if (sinceStart < Integer.MAX_VALUE) {
            sinceStart++;
        }
        lastSprint = sprint;
        lastSneak = self.sneaking();
        if (foodConfirmed <= SPRINT_FOOD && (foodSeq < 0 || foodPendingMax <= SPRINT_FOOD) && !flight.mayAllow()) {
            // EntityPlayerSP.onLivingUpdate: food > 6 || capabilities.allowFlying (the client's, from S39).
            flags |= TickQueue.HUNGRY;
        }
        return flags;
    }

    private int windowFlags(PlayerContext player) {
        int flags = 0;
        // Open at the end of the last tick and of this one, proven (C16 or a click) since it opened; or
        // proven in this tick and not closed: runTick opens and clicks screens before the move, with the keys released.
        boolean windowOpen = player.window().certainlyOpen();
        boolean windowProof = player.window().proofsThisTick() > 0;
        if (windowProof) {
            windowArmed = true;
        }
        if (windowOpen && (windowOpenLast && windowArmed || windowProof)) {
            flags |= TickQueue.WINDOW_SURE;
        }
        if (!windowOpen) {
            windowArmed = false;
        }
        windowOpenLast = windowOpen;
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
            ring.walk[i] = speed.walk();
            ring.sprint[i] = speed.sprint();
            ring.jump[i] = jump.level();
            ring.altWalk[i] = altWalk;
            ring.altSprint[i] = altSprint;
            ring.altJump[i] = jump.alt();
            ring.fly[i] = flight.mask();
            ring.flySpeed[i] = flight.speed();
            ring.flyToggle[i] = flight.toggle();
            if (hasteSeq >= 0 && acked > hasteSeq) {
                hasteLevel = hastePending;
                hasteSeq = -1;
            }
            ring.haste[i] = hasteSeq >= 0 ? Math.max(hasteLevel, hastePending) : hasteLevel;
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
        while (true) {
            synchronized (ring.lock) {
                if (ring.written - ring.read <= TickQueue.LOOKAHEAD) {
                    break;
                }
                reader.load(world);
                ring.read++;
            }
            setback.tick();
            if (!s.enabled && !ground && !fix.enabled && !critE.enabled) {
                predictor.forget();
                continue;
            }
            long sims = predictor.simulations();
            predictor.tick(world, tick);
            sims = predictor.simulations() - sims;
            if (sims > maxSimulations) {
                maxSimulations = sims;
            }
            velocities.consume();
            run.recordState();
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
            if (!s.enabled) {
                continue;
            }
            // Flight is predicted (ClientFlight): PredictionA judges while the player may fly.
            double excess = predictor.offset() - predictor.tolerance();
            if (rule != null && !(predictor.judged() && excess > 0.0D)) {
                judged += predictor.judged() ? 1 : 0;
                rules.fail(s, rule);
                continue;
            }
            if (!predictor.judged()) {
                continue;
            }
            judged++;
            if (excess <= 0.0D) {
                maxPassed = Math.max(maxPassed, predictor.offset());
                predictionA.pass(s);
                if (velocities.takenAt == ring.read - 1) {
                    knockbacksTaken++;
                    knockbacks.pass(s, KNOCKBACK_PASSES);
                }
                continue;
            }
            if (excess <= s.margin) {
                continue;
            }
            fail(s, excess);
        }
        if (setback.held && !setback.taken) {
            run.project(world);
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
     * reached there: on a line slower than {@value SetbackTarget#SETBACK_HOLD_TICKS} ticks, the far side of the wall that {@code
     * moved wrongly} keeps it out of (#486). The setback goes to the safe position instead.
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
     * Main thread: the held target, not sent yet, comes from a tick before the last teleport the client processed. The
     * ticks are judged {@value #LOOKAHEAD} late, so the answer that lets the target go is drained up to that much after
     * the client stands at the teleport: a target sent in between would put it back where it cheated, on the ground as
     * far as it knows ({@code onGround} survives an {@code S08}), and it jumps from there (#340). Once every tick from
     * before the teleport is drained, a target no answer let go (the client skipped it) is let go here.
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

    /** Average one-tick simulations per predicted tick (cost). */
    /** One-tick simulations run so far (cost; deterministic for a given trace). */
    public long simulations() {
        return predictor.simulations();
    }

    /** Most one-tick simulations a single predicted tick took (worst case). */
    public long maxSimulations() {
        return maxSimulations;
    }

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
