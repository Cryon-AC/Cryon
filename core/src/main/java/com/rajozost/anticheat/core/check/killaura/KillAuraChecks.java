package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.noslow.SureUse;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.HitCrystals;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;

import java.util.function.Supplier;

/**
 * KillAuraA (packet order), KillAuraB (two targets in one tick), KillAuraD (combat rotations not made by a mouse,
 * see {@link RotationCheck}), KillAuraE (attacks while blocking), KillAuraF (snaps onto a player, see
 * {@link SnapCheck}) and KillAuraG (silent aim, see {@link SilentAimCheck}), KillAuraM (several targets within half a second, see
 * {@link MultiTargetCheck}) for one player. Runs on the player's network thread as both an {@link AttackListener},
 * which collects the attacks of a tick, and a {@link PlayerContext.TickListener}, which judges them once the tick has
 * ended. See {@code docs/checks/killaura.md}.
 *
 * <h2>KillAuraA</h2>
 * A 1.8.9 client sends attacks only from {@code Minecraft.clickMouse}: an arm swing ({@code C0A}) directly followed
 * by the attack ({@code C02}), in the key handling at the start of a tick, before {@code onUpdateWalkingPlayer} sends
 * that tick's sprint/sneak changes ({@code C0B}) and its flying packet. Packets from the server are handled only at
 * the start of a frame, before its ticks, so transaction and teleport answers never fall inside a tick (client
 * reference T3, T4, M1, M3, P1). An attack fails if it had no swing directly before it, came after a sprint/sneak
 * change of its own tick, or was followed by a transaction or teleport answer before the flying packet that closed its
 * tick (it was sent after its tick's flying packet: a "post" aura). The last one is not judged in a tick where a
 * server teleport or respawn may have been applied, since a freshly spawned player can skip one flying packet.
 *
 * <p>An attack also fails if the block the client was breaking stayed open through it (1.8.x). The mouse-over that gave
 * the attack its entity is still the tick's when {@code sendClickBlockToController} runs after the clicks: it is no
 * block, so {@code resetBlockRemoving} sends {@code C07 ABORT} in the attack's own tick (left out only while an item is
 * in use, i.e. after a {@code C08} of that tick). So a START in an earlier tick, an attack in a tick without a
 * {@code C07} or {@code C08}, and then an ABORT or FINISH with no START between them (which shows the dig was open: a
 * block broken at once leaves none) never come from vanilla: an aura next to a nuker or bed breaker. A dig resumed after
 * its ABORT ({@code isHittingBlock} false) sends none and is not judged.
 *
 * <h2>KillAuraB</h2>
 * Every attack in one tick uses the one mouse-over computed at the start of that tick (T3), so it hits one entity.
 * Two different entities the client knows (players, also degraded, held or riding, and tracked mobs it has spawned)
 * attacked between the same two flying packets, with no transaction or teleport answer between the attacks (same
 * frame), fail. The rule holds whatever the geometry; until 2026-12-20 (review) only evaluated players were judged.
 *
 * <h2>KillAuraE</h2>
 * {@code Minecraft.runTick} handles clicks at the start of a tick: while an item is in use it may release it
 * ({@code C07 RELEASE_USE_ITEM}) and drops every attack click of that tick; otherwise it handles the attack clicks
 * first and the use clicks ({@code C08}) after them. So an attack fails if a release came in its tick (before or after
 * it), a {@code C08} came before it in its tick, or a sword block or bow draw started in an earlier tick is surely still
 * going: no release or slot change since, from 1.9 no window click that may have moved the stack in hand (up to 1.8.9
 * opening the inventory sends the release first), and no server packet that may have replaced the stack in hand
 * ({@code S2F}, {@code S30}, {@code S09}, death; also one the client may have processed only after it sent the use). Eating and drinking are judged the same way, but the server ends them by itself: only while the client has
 * answered at most {@link #CONSUME_TRANSACTIONS} transactions past the {@code C08}. In creative mode only the first two
 * are judged: the client may replace the stack in hand on its own, which ends the use without a packet.
 *
 * <p>The server ends a use only when the stack in hand differs at its own player tick, so a slot change out and back
 * within one server tick, or an inventory it resends, ends the client's meal but not its own. An attack also fails if
 * the server's flag byte still says "using" {@link #GHOST_TICKS} transactions and ticks after the client's meal ended
 * with no {@code C08} since, once that happened in {@link #GHOST_MEALS} meals and at least half of all.
 *
 * <p>Not judged: a span between two flying packets that may hold several ticks, because the client's camera may have
 * been on another entity ({@link CameraWatch}; no flying packets then), or attacks while the client may have been in
 * spectator mode at either end of the span.
 *
 * <h2>KillAuraJ</h2>
 * A right click on an entity is sent only by {@code Minecraft.rightClickMouse}: {@code C02 INTERACT_AT} with the hit
 * point of the tick's mouse-over, then at once {@code C02 INTERACT} on the same entity (a player's {@code interactAt}
 * is false), and nothing else in between: the client answers keep-alives from its network thread, so only those can
 * slip between the two. {@code runTick} calls {@code rightClickMouse} only while no item is in use, and not in a tick
 * that releases one. So a right click fails if its INTERACT has no INTERACT_AT on the same entity directly before it,
 * an INTERACT_AT on a player has no INTERACT directly after it, the hit point is one no ray-traced box gives (inside
 * the player's box off its surface, far outside it, not a number: {@link InteractVector#madeUp}), it came in the tick of
 * a release, or while a use from an earlier tick is surely still going (as for KillAuraE). Auras'
 * "interact" AutoBlock modes send these packets themselves, often with the target's absolute position or (0, 0, 0) as
 * the hit point, or INTERACT alone. A hit point just outside the box is the surface of a grown or moved box (Hitboxes,
 * a box-moving Reach): HitboxD and ReachD judge it, so one cheat is not reported as two (since 2026-12-20).
 */
public final class KillAuraChecks implements AttackListener, PlayerContext.TickListener,
        PlayerContext.FlagListener, PlayerContext.ItemUseListener, PlayerContext.PlaceListener,
        PlayerContext.InteractListener, PlayerContext.DigListener {

    private static final int MAX_TICK_ATTACKS = 16;
    private static final int NO_SWING = 1;
    private static final int AFTER_ACTION = 2;
    private static final int POST = 4;
    private static final int E_RELEASE = 1;
    private static final int E_AFTER_USE = 2;
    private static final int E_USING = 4;
    private static final int E_GHOST = 8;
    private static final int J_NO_AT = 1;
    private static final int J_NO_INTERACT = 2;
    private static final int J_POINT = 4;
    private static final int J_RELEASE = 8;
    private static final int J_USING = 16;
    /**
     * Transactions past the last one written before the {@code C08} of food or a potion that the client may answer while
     * it surely still uses it: the server finishes 32 ticks after it handled the packet and only then writes {@code S19}
     * (one transaction per tick, often more; the same bound as NoSlow and PredictionA).
     */
    static final int CONSUME_TRANSACTIONS = 30;
    /** Buffer a full failure adds ({@link SubCheck#fail}). */
    private static final double FULL = 2.0D;
    /**
     * How much an attack of a 1.9+ client says about KillAuraA's order, failed or passed, where only the packets' timing
     * proves its span one tick ({@link #failTick}). Players sneak and sprint in the ticks they stand still in all the
     * time, so a timing that errs shows a failure now and then: ten confirm.
     */
    private static final double BY_TIMING = 0.125D;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck order = new SubCheck(CheckType.KILLAURA_A);
    private final SubCheck multi = new SubCheck(CheckType.KILLAURA_B);
    private final SubCheck blocking = new SubCheck(CheckType.KILLAURA_E);
    private final SubCheck interact = new SubCheck(CheckType.KILLAURA_J);
    private final RotationCheck rotation = new RotationCheck();
    private final SnapCheck snap = new SnapCheck();
    private final TriggerCheck trigger = new TriggerCheck();
    /** KillAuraI on end crystals: created for the first 1.9+ tick. */
    private CrystalRhythmCheck crystals;
    private final MultiTargetCheck multiTick = new MultiTargetCheck();
    private final AimHeuristics aim = new AimHeuristics();
    private final SilentAimCheck silent = new SilentAimCheck();
    private final AimSpreadCheck spread = new AimSpreadCheck();
    private final AimStatisticsCheck statistics = new AimStatisticsCheck();
    private final CorrectionCheck correction = new CorrectionCheck();
    private final ReflexCheck reflex = new ReflexCheck();
    private final SwitchAimCheck switchAim = new SwitchAimCheck();
    private final TurnStartCheck turnStart = new TurnStartCheck();
    private final CameraWatch camera;

    // Attacks resolved in the current tick.
    private int count;
    /**
     * An attack of the current tick hit an entity the client was sent (a tracked player or mob). Only these make the
     * tick a fighting one for the rotation checks: one C02 on an id the server never spawned every 20 ticks kept every
     * turn from being calm, so the mouse step and sensitivity were never learnt (review 2026-12-20).
     */
    private boolean knownAttack;
    /**
     * The first player of the tick's attacks that the client knows (not an unknown id, a mob or a player it has not
     * spawned), or -1: the target the aim checks follow. An attack on an id nobody has costs a cheat nothing and the
     * server ignores it, so it must not move their target or break their runs.
     */
    private int firstPlayer = -1;
    /** The same for an end crystal of a 1.9+ client. */
    private int firstCrystal = -1;
    private final int[] targets = new int[MAX_TICK_ATTACKS];
    private final boolean[] opensUp = new boolean[MAX_TICK_ATTACKS];
    private final int[] orderFlags = new int[MAX_TICK_ATTACKS];
    /** The client knows the target (KillAuraB): any status but an unknown id or one it has not spawned. */
    private final boolean[] known = new boolean[MAX_TICK_ATTACKS];
    private final long[] ackedAtArrival = new long[MAX_TICK_ATTACKS];
    private final long[] answersAtArrival = new long[MAX_TICK_ATTACKS];

    /** {@link PlayerContext#attacksWithoutSwing} at the last tick: the 1.9+ ones since are KillAuraA's. */
    private long noSwingSeen;

    // The previous tick-ending flying packet.
    private long ackedAtLastTick;
    private boolean spectatorAtLastTick;

    private long judgedAttacks;
    private long judgedTicks;

    // KillAuraE, in arrival order within the current tick.
    private long tickIndex;
    private int useKind = ConnectionEvents.USE_NONE;
    private long useTick;
    /** Last transaction written when the current use's {@code C08} was read. */
    private long useSeq;
    /** Transaction written before the last server packet that may end the client's item use. */
    private long serverEndSeq = Long.MIN_VALUE;
    /**
     * Transaction written before the first server packet that ends the current use (an {@code S2F} for the sword's
     * durability after a hit, {@code S30}, {@code S09}, death), or {@link Long#MAX_VALUE}. That packet ends the use only
     * once the client processes it: until it answered this transaction it has not, so the use surely still goes on.
     * Until 2026-12-20 (review) the use was dropped when the server wrote the packet, so every hit with a breakable
     * sword made the next attacks within one round trip unjudged.
     */
    private long useEndSeq = Long.MAX_VALUE;
    /** The item a 1.9+ client surely uses: ViaVersion's hand state and shields start and stop it too. */
    private final SureUse modernUse;
    /** What the player was using at the last attack or right click made meanwhile (the alert's text). */
    private int usingKind;
    private boolean releaseThisTick;
    private boolean useThisTick;
    private int eCount;
    private final int[] eFlags = new int[MAX_TICK_ATTACKS];
    private final int[] eTargets = new int[MAX_TICK_ATTACKS];
    private long judgedUseAttacks;

    // KillAuraE's meals the client ended while the server went on with them (ghost meals).
    /** Transactions and client ticks after the client's end by which the server's flag byte shows its own end. */
    private static final int GHOST_TICKS = 6;
    /** Meals with attacks behind the client's back, and their share of all meals (1 / this), before they fail. */
    private static final int GHOST_MEALS = 3;
    private static final int GHOST_SHARE = 2;
    /** Transactions after its {@code C08} from which a meal counts. */
    private static final int MEAL_TRANSACTIONS = 10;
    private static final int MEALS_KEPT = 32;
    /** Last transaction written when the client's meal ended, or -1; and in which tick. */
    private long ghostSeq = -1;
    private long ghostTick;
    /** Last transaction written at the last meal's {@code C08}, or -1. */
    private long mealSeq = -1;
    private boolean mealCounted;
    private boolean ghostCounted;
    private int meals;
    private int ghostMeals;

    // KillAuraA's open dig: a START in an earlier tick, not stopped since, and the attacks made meanwhile.
    private boolean digOpen;
    private boolean digThisTick;
    /** KillAuraI: the attack key met a block since the last tick it was given (C07 START). */
    private boolean digStarted;
    private int digAttacks;
    /** 1.17-1.20.6: attacks of the last span, held until the next one shows whether its ABORT belongs to them. */
    private int digHeld;
    private int digTarget;

    // KillAuraJ: the right clicks of the current tick; the INTERACT_AT still waiting for its INTERACT.
    private int jCount;
    private final int[] jFlags = new int[MAX_TICK_ATTACKS];
    private final int[] jTargets = new int[MAX_TICK_ATTACKS];
    private final float[] jPoint = new float[MAX_TICK_ATTACKS * 3];
    private int openAt = -1;
    private long openAtPacket;
    private boolean openAtPlayer;
    private long judgedInteracts;

    /** For a client whose camera is never moved (replays: traces do not record camera packets). */
    public KillAuraChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, new CameraWatch());
    }

    public KillAuraChecks(Supplier<CheckConfig> config, ViolationSink sink, CameraWatch camera) {
        this(config, sink, camera, 0);
    }

    /** {@code via}: the {@code SwordBlocking} feature bits of this server's ViaVersion (0 when none or unknown). */
    public KillAuraChecks(Supplier<CheckConfig> config, ViolationSink sink, CameraWatch camera, int via) {
        this.config = config;
        this.sink = sink;
        this.camera = camera;
        this.modernUse = new SureUse(via);
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        if (a.status != AttackResult.Status.UNKNOWN_TARGET && a.status != AttackResult.Status.NOT_ON_CLIENT) {
            aim.onAttack(a.targetId);
            if (firstPlayer < 0) {
                firstPlayer = a.targetId;
            }
        }
        multiTick.onAttack(player, a);
        TrackedPlayer mob = a.status == AttackResult.Status.UNKNOWN_TARGET ? player.mobs().get(a.targetId) : null;
        if (mob != null || player.entities().get(a.targetId) != null) {
            knownAttack = true;
        }
        if (count == MAX_TICK_ATTACKS) {
            return;
        }
        int i = count++;
        targets[i] = a.targetId;
        opensUp[i] = mob != null && HitCrystals.opensUp(player, a.targetId);
        if (opensUp[i] && firstCrystal < 0) {
            firstCrystal = a.targetId;
        }
        // KillAuraB holds whatever the geometry (degraded, held, a vehicle, a mob): one mouse-over per tick.
        known[i] = a.status != AttackResult.Status.UNKNOWN_TARGET && a.status != AttackResult.Status.NOT_ON_CLIENT
                || mob != null && mob.spawnedOnClient(player.latency().ackedSequence());
        ackedAtArrival[i] = a.ackedSequenceAtArrival;
        answersAtArrival[i] = a.teleportAnswersAtArrival;
        int flags = 0;
        if (!a.swung) {
            flags |= NO_SWING;
        }
        if (a.afterEntityAction) {
            flags |= AFTER_ACTION;
        }
        if (player.latency().ackedSequence() != a.ackedSequenceAtArrival
                || player.teleportAnswers() != a.teleportAnswersAtArrival) {
            flags |= POST;
        }
        orderFlags[i] = flags;
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.RELEASE_ITEM) {
            releaseThisTick = true;
            for (int i = 0; i < eCount; i++) {
                eFlags[i] |= E_RELEASE;
            }
            for (int i = 0; i < jCount; i++) {
                jFlags[i] |= J_RELEASE;
            }
        } else if (cause == PlayerContext.FlagCause.ATTACK && eCount < MAX_TICK_ATTACKS) {
            int flags = 0;
            if (releaseThisTick) {
                flags |= E_RELEASE;
            }
            if (useThisTick) {
                flags |= E_AFTER_USE;
            }
            // Creative: the client swaps the stack in hand itself (pick block, creative inventory, C10) and that ends
            // its use without a C07, so a block started earlier is not surely still going (alfa 2026-11-17, gmc).
            if (surelyUsing(player)) {
                flags |= E_USING;
            } else if (ghostMeal(player)) {
                flags |= E_GHOST;
            }
            eTargets[eCount] = target;
            eFlags[eCount++] = flags;
        }
    }

    /** A use (sword block, bow draw, eating) started in an earlier tick surely still goes on (KillAuraE, KillAuraJ). */
    private boolean surelyUsing(PlayerContext player) {
        long acked = player.latency().ackedSequence();
        if (Protocols.newerThan18(player.protocol())) {
            // Uses come after a tick's attacks and drop those of every later tick, so its own tick needs no exception.
            usingKind = modernUse.sureKind();
            return modernUse.goesOn(player, acked) && !player.gameMode().possibly(GameModeTracker.CREATIVE);
        }
        usingKind = useKind;
        return useKind != ConnectionEvents.USE_NONE && useTick < tickIndex && player.handClicksThisTick() == 0
                && acked < useEndSeq
                && (useKind != ConnectionEvents.USE_CONSUME || acked <= useSeq + CONSUME_TRANSACTIONS)
                && !player.gameMode().possibly(GameModeTracker.CREATIVE);
    }

    /**
     * An attack in a meal only the server still eats. One such meal is luck (a slot flicked out and back within one
     * server tick, an inventory update in the ticks in which the use key came up); most of a player's meals never.
     */
    private boolean ghostMeal(PlayerContext player) {
        if (ghostSeq < 0 || !player.serverUsesItem() || tickIndex - ghostTick < GHOST_TICKS
                || player.latency().sentSequence() - ghostSeq < GHOST_TICKS) {
            return false;
        }
        if (!ghostCounted) {
            ghostCounted = true;
            ghostMeals++;
        }
        return ghostMeals >= GHOST_MEALS && ghostMeals * GHOST_SHARE >= meals;
    }

    /** The server's meals: one from its flag's start to its end, however many {@code C08}s it holds. */
    private void countMeal(PlayerContext player) {
        if (!player.serverUsesItem()) {
            mealCounted = false;
            ghostCounted = false;
        } else if (!mealCounted && mealSeq >= 0 && player.latency().sentSequence() - mealSeq >= MEAL_TRANSACTIONS) {
            mealCounted = true;
            if (++meals > MEALS_KEPT) {
                meals /= 2;
                ghostMeals /= 2;
            }
        }
    }

    /** The client's meal is over without the server's word for it. */
    private void mealEnded(PlayerContext player) {
        if (useKind == ConnectionEvents.USE_CONSUME) {
            ghostSeq = player.latency().sentSequence();
            ghostTick = tickIndex;
        }
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z) {
        long packet = player.clientPackets();
        if (!at && openAt == entityId && packet == openAtPacket + 1) {
            openAt = -1; // the INTERACT of the right click its INTERACT_AT started
            return;
        }
        boolean late = !at && openAt == entityId;
        closeOpenAt();
        if (late) {
            return; // judged with its INTERACT_AT: not directly after it
        }
        if (jCount == MAX_TICK_ATTACKS) {
            return;
        }
        int i = jCount++;
        TrackedPlayer target = player.entities().get(entityId);
        boolean playerTarget = target != null;
        // 1.7 sends no INTERACT_AT (ViaRewind passes its INTERACT on as it is); 26.1+ sends one packet for both, which
        // ViaVersion splits.
        boolean pairs = !player.legacyClient() && player.protocol() < Protocols.V26_1;
        int flags = at || !pairs ? 0 : J_NO_AT;
        if (at && playerTarget && InteractVector.madeUp(player.protocol(), target, x, y, z, !player.self().hasPosition()
                || AttackGeometry.eyeMayBeInMovedBox(player.self().baseX(), player.self().baseZ(), target))) {
            flags |= J_POINT;
        }
        if (releaseThisTick) {
            flags |= J_RELEASE;
        }
        if (surelyUsing(player)) {
            flags |= J_USING;
        }
        jTargets[i] = entityId;
        jFlags[i] = flags;
        jPoint[3 * i] = x;
        jPoint[3 * i + 1] = y;
        jPoint[3 * i + 2] = z;
        if (at) {
            openAt = entityId;
            openAtPacket = packet;
            openAtPlayer = playerTarget && pairs;
        }
    }

    /** The open INTERACT_AT got no INTERACT directly after it: a failure if it was on a player. */
    private void closeOpenAt() {
        if (openAt >= 0 && openAtPlayer) {
            for (int i = jCount - 1; i >= 0; i--) {
                if (jTargets[i] == openAt && (jFlags[i] & J_NO_AT) == 0) {
                    jFlags[i] |= J_NO_INTERACT;
                    break;
                }
            }
        }
        openAt = -1;
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        useThisTick = true;
        modernUse.start(player, kind);
        boolean judged = kind == ConnectionEvents.USE_BLOCK || kind == ConnectionEvents.USE_BOW
                || kind == ConnectionEvents.USE_CONSUME;
        // Sent before the client processed a server packet that ends the use: that packet ends this one.
        boolean tracked = judged && player.latency().ackedSequence() > serverEndSeq;
        if (!tracked && surelyUsing(player)) {
            return; // a C08 while an earlier use surely goes on (AutoBlockA) does not end that use
        }
        if (kind != ConnectionEvents.USE_NONE) {
            ghostSeq = -1;
            mealSeq = tracked && kind == ConnectionEvents.USE_CONSUME ? player.latency().sentSequence() : -1;
        }
        useKind = tracked ? kind : ConnectionEvents.USE_NONE;
        useTick = tickIndex;
        useSeq = player.latency().sentSequence();
        useEndSeq = Long.MAX_VALUE;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        modernUse.end(player, fromServer);
        if (!fromServer) {
            mealEnded(player);
            useKind = ConnectionEvents.USE_NONE;
            return;
        }
        serverEndSeq = player.latency().sentSequence();
        if (useKind != ConnectionEvents.USE_NONE && useEndSeq == Long.MAX_VALUE) {
            useEndSeq = serverEndSeq;
        }
    }

    @Override
    public void onServerUseFlag(PlayerContext player, boolean using) {
        modernUse.flag(player, using);
    }

    @Override
    public void onOwnStackChange(PlayerContext player) {
        modernUse.end(player, false);
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        useThisTick = true;
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        if (action == ConnectionEvents.DIG_START) {
            digOpen = true;
            digStarted = true;
        } else if (action == ConnectionEvents.DIG_ABORT || action == ConnectionEvents.DIG_FINISH) {
            digOpen = false;
            if (digAttacks > 0) {
                CheckSettings s = config.get().get(CheckType.KILLAURA_A);
                if (s.enabled) {
                    order.fail(player, s, sink, 1.0D, String.format("attack #%d while breaking a block (%d attack ticks"
                            + " between C07 START and %s; vanilla aborts the dig in the tick of the attack)", digTarget,
                            digAttacks, action == ConnectionEvents.DIG_ABORT ? "ABORT" : "FINISH"));
                }
            }
        } else {
            return;
        }
        digThisTick = true;
        digAttacks = 0;
        digHeld = 0;
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
    }

    /**
     * The tick's attacks came in the middle of a dig: judged once its ABORT or FINISH shows that it was open. A 1.9+
     * client sends its ABORT in the attack's own tick too ({@code continueAttack}, {@code stopDestroyBlock}), however
     * many ticks the span holds.
     */
    private void openDig(PlayerContext player, boolean unknown) {
        if (!useThisTick) {
            digAttacks += digHeld;
        }
        digHeld = 0;
        if (digOpen && !digThisTick && count > 0 && !unknown && !useThisTick && !player.legacyClient()) {
            if (Protocols.useSendsPosition(player.protocol())) {
                // A right click that ViaVersion cancels leaves its flying packet between the attack and the ABORT (or
                // the use, by the off hand, that leaves it out).
                digHeld = 1;
            } else {
                digAttacks++;
            }
            digTarget = targets[0];
        }
        digThisTick = false;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        CheckConfig cfg = config.get();
        boolean spectator = player.gameMode().possibly(GameModeTracker.SPECTATOR);
        boolean unknown = spectator || spectatorAtLastTick || camera.awaySince(ackedAtLastTick);
        spectatorAtLastTick = spectator;
        ackedAtLastTick = player.latency().ackedSequence();
        boolean forced = player.rotationForcedThisTick();
        long noSwing = player.attacksWithoutSwing();
        int noSwingNow = (int) Math.min(MAX_TICK_ATTACKS, noSwing - noSwingSeen);
        noSwingSeen = noSwing;
        if (Protocols.swingsAfterAttack(player.protocol())) {
            modernTick(player, cfg, unknown, spectator, forced, noSwingNow, nanos);
            return;
        }
        if (count > 0 && !unknown) {
            judgeOrder(player, cfg.get(CheckType.KILLAURA_A), forced);
            judgeTargets(player, cfg.get(CheckType.KILLAURA_B), forced);
        }
        openDig(player, unknown);
        judgeUses(player, cfg, unknown, spectator, true);
        aimTick(player, cfg, unknown, spectator, forced, 0, unknown || spectator, nanos);
        count = 0;
        knownAttack = false;
        firstPlayer = -1;
        firstCrystal = -1;
    }

    /**
     * KillAuraE and KillAuraJ for the span that ends. {@code oneTick}: it was surely one tick, so what a release or use
     * forbids in its own tick holds for all of it.
     */
    private void judgeUses(PlayerContext player, CheckConfig cfg, boolean unknown, boolean spectator,
                           boolean oneTick) {
        if (!oneTick) {
            for (int i = 0; i < eCount; i++) {
                eFlags[i] &= ~(E_RELEASE | E_AFTER_USE);
            }
            for (int i = 0; i < jCount; i++) {
                jFlags[i] &= ~J_RELEASE;
            }
        }
        if (eCount > 0 && !unknown) {
            judgeBlocking(player, cfg.get(CheckType.KILLAURA_E));
        }
        closeOpenAt();
        if (jCount > 0) {
            judgeInteracts(player, cfg.get(CheckType.KILLAURA_J), unknown || spectator);
        }
        jCount = 0;
        if (player.handClicksThisTick() > 0 || player.latency().ackedSequence() >= useEndSeq) {
            // A click on the slot in hand may move the stack away, which ends the use without a packet; so does the
            // server packet that replaced it once the client may have processed it.
            mealEnded(player);
            useKind = ConnectionEvents.USE_NONE;
        }
        countMeal(player);
        eCount = 0;
        releaseThisTick = false;
        useThisTick = false;
        tickIndex++;
    }

    /**
     * Half the width the crosshair hits on a player, seen from the eye: {@code legacy} (the 0.6 box plus the 0.1 the
     * 1.8 pick adds on each side) up to 1.8, the target's own from 1.9 (no pick border, {@link Protocols#pickBorder}),
     * with the same 0.1 margin again for 1.21.11+, whose items pick with it ({@link Protocols#picksWithItemRange}).
     */
    static double crosshairHalfWidth(PlayerContext player, TrackedPlayer target, double legacy) {
        int protocol = player.protocol();
        if (!Protocols.newerThan18(protocol)) {
            return legacy;
        }
        return Protocols.picksWithItemRange(protocol) ? target.halfWidth() + (legacy - Aabb.PLAYER_HALF_WIDTH)
                : target.halfWidth();
    }

    /**
     * The aim checks (KillAuraD, F, G, M, N and Aim) for one tick. {@code gap}: the most ticks beyond one since the
     * previous call ({@link PlayerContext#tickGap}, 0 for a client that ends every tick with a flying packet). A tick
     * without a flying packet did not turn, so each call's turn is one tick's; the checks count ticks with it, judge
     * what lies within a number of ticks only where it surely does, and join turns into runs of consecutive ticks only
     * across spans of one tick. KillAuraI ({@code triggerUnknown}: its span is not judged) runs between them.
     */
    private void aimTick(PlayerContext player, CheckConfig cfg, boolean unknown, boolean spectator, boolean forced,
                         int gap, boolean triggerUnknown, long nanos) {
        rotation.onTick(player, cfg, sink, knownAttack, unknown, forced, gap);
        // SnapCheck only counts an attack on the player it snapped onto (a tracked one).
        snap.onTick(player, cfg, targets, count, unknown, forced, gap, sink);
        trigger.onTick(player, cfg, triggerUnknown, forced, digStarted, sink);
        digStarted = false;
        multiTick.onTick(player, cfg, unknown, forced, gap, sink);
        aim.onTick(player, cfg, knownAttack, unknown, forced, gap, rotation.step(), sink);
        silent.onTick(player, cfg, firstPlayer >= 0 ? firstPlayer : firstCrystal, unknown, forced, gap, sink);
        spread.onTick(player, cfg.get(CheckType.AIM_I), firstPlayer, unknown, forced, sink);
        statistics.onTick(player, cfg.get(CheckType.AIM_N), knownAttack, unknown, forced, gap, rotation.step(),
                sink);
        correction.onTick(player, cfg.get(CheckType.AIM_M), firstPlayer, unknown || spectator, forced, gap, sink);
        reflex.onTick(player, cfg.get(CheckType.AIM_P), firstPlayer, unknown || spectator, forced, gap,
                rotation.step(), sink);
        switchAim.onTick(player, cfg.get(CheckType.KILLAURA_N), firstPlayer, unknown, forced, gap, rotation.step(),
                sink);
        turnStart.onTick(player, cfg.get(CheckType.AIM_H), firstPlayer, unknown || spectator, forced, gap, nanos, sink);
    }

    /**
     * A 1.9+ client (ViaVersion), as a version branch: KillAuraA with the 1.9+ order (each attack directly followed by
     * its swing, {@link PlayerContext#attacksWithoutSwing}; the rest of 1.8.9's order on a span proven to be one tick),
     * KillAuraB on such a span ({@link PlayerContext#skippedBeforeTick}: several ticks without a flying packet may each
     * pick another player), KillAuraI with the release's pick on such spans, and the aim checks with the span's tick gap
     * ({@link #aimTick}). KillAuraA's open dig, KillAuraE and KillAuraJ as for 1.8.9, with the use a 1.9+ client surely
     * goes on with ({@link SureUse}); what a release or use forbids in its own tick needs a span of one tick.
     */
    private void modernTick(PlayerContext player, CheckConfig cfg, boolean unknown, boolean spectator,
                            boolean forced, int noSwing, long nanos) {
        boolean oneTick = player.skippedBeforeTick() == 0;
        // ViaVersion (1.16+) drops swings while a window the server opened is open in its view, which starts before the
        // client processed the S2D: that tick's attacks are not judged.
        if (!unknown && !player.swingMayBeDroppedInTick()) {
            judgeModernOrder(player, cfg.get(CheckType.KILLAURA_A), noSwing, oneTick, forced);
        }
        if (count > 0 && !unknown && oneTick) {
            judgeTargets(player, cfg.get(CheckType.KILLAURA_B), forced);
        }
        if (crystals == null) {
            crystals = new CrystalRhythmCheck();
        }
        crystals.onTick(player, cfg.get(CheckType.KILLAURA_I), targets, count, oneTick, unknown || spectator,
                trigger.check(), sink);
        openDig(player, unknown);
        judgeUses(player, cfg, unknown, spectator, oneTick);
        aimTick(player, cfg, unknown, spectator, forced, player.tickGap(), unknown || spectator || !oneTick, nanos);
        count = 0;
        knownAttack = false;
        firstPlayer = -1;
        firstCrystal = -1;
    }

    /**
     * KillAuraA for 1.9+: an attack fails that came without its swing, or after a sprint or sneak change or before a
     * transaction or teleport answer of the same tick. As in 1.8.9 {@code Minecraft.handleKeybinds} attacks before
     * {@code LocalPlayer.tick} sends the changes and the flying packet, and the client handles server packets only
     * before a frame's ticks. In a span that may hold a tick without a flying packet, the change or the attack may
     * belong to that one, so the order says nothing there, for the player or against.
     */
    private void judgeModernOrder(PlayerContext player, CheckSettings s, int noSwing, boolean oneTick, boolean forced) {
        if (!s.enabled) {
            return;
        }
        double weight = player.tickCertain() ? 1.0D : oneTick ? BY_TIMING : 0.0D;
        for (int i = 0; i < count; i++) {
            int flags = orderFlags[i];
            if ((flags & NO_SWING) != 0) {
                continue;
            }
            judgedAttacks++;
            flags &= forced ? AFTER_ACTION : AFTER_ACTION | POST;
            if (flags == 0) {
                order.passWeighted(s, weight);
            } else if (weight > 0.0D) {
                failTick(order, player, s, FULL * weight, orderDetail(targets[i], flags));
            }
        }
        for (int i = 0; i < noSwing; i++) {
            judgedAttacks++;
            order.fail(player, s, sink, 1.0D, "attack #" + player.noSwingTarget()
                    + " without the arm swing a 1.9+ client sends directly after it");
        }
    }

    private void judgeOrder(PlayerContext player, CheckSettings s, boolean forced) {
        if (!s.enabled) {
            return;
        }
        for (int i = 0; i < count; i++) {
            int flags = orderFlags[i];
            if (forced) {
                flags &= ~POST;
            }
            judgedAttacks++;
            if (flags == 0) {
                order.pass(s);
                continue;
            }
            order.fail(player, s, sink, 1.0D, orderDetail(targets[i], flags));
        }
    }

    private static String orderDetail(int target, int flags) {
        StringBuilder detail = new StringBuilder("attack #").append(target);
        if ((flags & NO_SWING) != 0) {
            detail.append(" without arm swing");
        }
        if ((flags & AFTER_ACTION) != 0) {
            detail.append((flags & NO_SWING) != 0 ? "," : "").append(" after sprint/sneak change in same tick");
        }
        if ((flags & POST) != 0) {
            detail.append((flags & (NO_SWING | AFTER_ACTION)) != 0 ? "," : "")
                    .append(" sent after its tick's movement packet");
        }
        return detail.toString();
    }

    /**
     * A failure that holds only if its span was one tick. Where only the packets' timing says so (a 1.9+ client,
     * {@link PlayerContext#tickCertain} false) it can be wrong, when the delay falls by a tick just where the client
     * skipped one: it adds to the buffer, but is reported only once that confirms.
     */
    private void failTick(SubCheck check, PlayerContext player, CheckSettings s, double weight, String detail) {
        Violation v = check.failDeferred(player, s, weight, 1.0D, detail);
        if (v.confirmed || player.tickCertain()) {
            check.report(sink, v);
        } else {
            check.drop(v);
        }
    }

    private void judgeBlocking(PlayerContext player, CheckSettings s) {
        if (!s.enabled) {
            return;
        }
        for (int i = 0; i < eCount; i++) {
            int flags = eFlags[i];
            judgedUseAttacks++;
            if (flags == 0) {
                blocking.pass(s);
                continue;
            }
            String detail = "attack #" + eTargets[i] + ((flags & E_RELEASE) != 0 ? " in the tick of an item release"
                    : (flags & E_AFTER_USE) != 0 ? " after an item use in the same tick"
                    : (flags & E_GHOST) != 0 ? " while the server still eats or drinks what the client dropped ("
                    + ghostMeals + " of " + meals + " meals)"
                    : usingText());
            blocking.fail(player, s, sink, 1.0D, detail);
        }
    }

    private String usingText() {
        int kind = usingKind;
        return kind == ConnectionEvents.USE_BOW ? " while drawing a bow"
                : kind == ConnectionEvents.USE_CONSUME ? " while eating or drinking" : " while blocking with a sword";
    }

    private void judgeInteracts(PlayerContext player, CheckSettings s, boolean unknown) {
        if (!s.enabled) {
            return;
        }
        for (int i = 0; i < jCount; i++) {
            int flags = jFlags[i];
            if (unknown) {
                // Spectator or a camera elsewhere: the use rules are not sure; the packet rules still hold.
                flags &= ~(J_RELEASE | J_USING);
            }
            judgedInteracts++;
            if (flags == 0) {
                interact.pass(s);
                continue;
            }
            StringBuilder detail = new StringBuilder("right click on #").append(jTargets[i]);
            if ((flags & J_NO_AT) != 0) {
                detail.append(": INTERACT without INTERACT_AT directly before it");
            } else {
                if ((flags & J_POINT) != 0) {
                    detail.append(String.format(": hit point (%.4f, %.4f, %.4f) not on its hitbox", jPoint[3 * i],
                            jPoint[3 * i + 1], jPoint[3 * i + 2]));
                }
                if ((flags & J_NO_INTERACT) != 0) {
                    detail.append((flags & J_POINT) != 0 ? "," : ":")
                            .append(" INTERACT_AT without INTERACT directly after it");
                }
            }
            if ((flags & J_RELEASE) != 0) {
                detail.append((flags & (J_NO_AT | J_POINT | J_NO_INTERACT)) != 0 ? "," : ":")
                        .append(" in the tick of an item release");
            } else if ((flags & J_USING) != 0) {
                detail.append((flags & (J_NO_AT | J_POINT | J_NO_INTERACT)) != 0 ? "," : ":")
                        .append(usingText());
            }
            interact.fail(player, s, sink, 1.0D, detail.toString());
        }
    }

    private void judgeTargets(PlayerContext player, CheckSettings s, boolean forced) {
        if (!s.enabled || forced) {
            return;
        }
        judgedTicks++;
        for (int i = 0; i < count; i++) {
            for (int j = i + 1; j < count; j++) {
                // A crystal that was hit first may be gone for the second click (HitCrystals).
                if (targets[i] != targets[j] && known[i] && known[j] && !opensUp[i]
                        && ackedAtArrival[i] == ackedAtArrival[j] && answersAtArrival[i] == answersAtArrival[j]) {
                    failTick(multi, player, s, FULL, String.format(
                            "attacked #%d and #%d in one tick (%d attacks)", targets[i], targets[j], count));
                    return;
                }
            }
        }
        multi.pass(s);
    }

    /** KillAuraI: the current run of end crystals hit the same number of ticks after they appeared. */
    int crystalStreak() {
        return crystals == null ? 0 : crystals.streak();
    }

    /** KillAuraI: end crystals whose first tick was certain. */
    public long crystalsJudged() {
        return crystals == null ? 0L : crystals.judged();
    }

    private SubCheck sub(CheckType type) {
        switch (type) {
            case KILLAURA_A:
                return order;
            case KILLAURA_B:
                return multi;
            case KILLAURA_D:
                return rotation.check();
            case KILLAURA_E:
                return blocking;
            case KILLAURA_J:
                return interact;
            case KILLAURA_F:
                return snap.check();
            case KILLAURA_G:
                return silent.check();
            case KILLAURA_I:
                return trigger.check();
            case KILLAURA_M:
                return multiTick.check();
            case KILLAURA_N:
                return switchAim.check();
            case AIM_I:
                return spread.check();
            case AIM_M:
                return correction.check();
            case AIM_N:
                return statistics.check();
            case AIM_P:
                return reflex.check();
            case AIM_D:
            case AIM_H:
                return aim.check(type);
            case AIM_G:
                return rotation.shiftCheck();
            case AIM_K:
                return rotation.gcdFixCheck();
            case AIM_L:
                return rotation.oneFrameCheck();
            default:
                throw new IllegalArgumentException(type.id() + " is not judged by KillAuraChecks");
        }
    }

    /** True for the checks this class judges (KillAuraA, B, D, E, F, G, I, J, M, N and Aim). */
    public static boolean judges(CheckType type) {
        return type == CheckType.KILLAURA_A || type == CheckType.KILLAURA_B || type == CheckType.KILLAURA_D
                || type == CheckType.KILLAURA_E || type == CheckType.KILLAURA_F || type == CheckType.KILLAURA_G
                || type == CheckType.KILLAURA_I || type == CheckType.KILLAURA_J || type == CheckType.KILLAURA_M
                || type == CheckType.KILLAURA_N || type.family().equals("Aim");
    }

    /** AimH has two rules with a buffer each: the fuller one. */
    public double buffer(CheckType type) {
        double buffer = sub(type).buffer();
        return type == CheckType.AIM_H ? Math.max(buffer, turnStart.check().buffer()) : buffer;
    }

    /** Failures that left the buffer at or above the threshold (confirmed violations). */
    public int violations(CheckType type) {
        return sub(type).violations() + (type == CheckType.AIM_H ? turnStart.check().violations() : 0);
    }

    /**
     * Failed events (attacks for A, ticks for B, runs of combat rotations for D), whether or not they were confirmed.
     */
    public long failures(CheckType type) {
        return sub(type).failures() + (type == CheckType.AIM_H ? turnStart.check().failures() : 0L);
    }

    /** Combat rotations that were not whole mouse steps, in the runs KillAuraD failed. */
    public long failedRotations() {
        return rotation.failedRotations();
    }

    /** Events judged: attacks for A, ticks with attacks for B, combat rotations for D, turns of 15+ degrees for F. */
    public long judged(CheckType type) {
        switch (type) {
            case KILLAURA_A:
                return judgedAttacks;
            case KILLAURA_B:
                return judgedTicks;
            case KILLAURA_D:
                return rotation.judgedRotations();
            case KILLAURA_E:
                return judgedUseAttacks;
            case KILLAURA_J:
                return judgedInteracts;
            case KILLAURA_F:
                return snap.judged();
            case KILLAURA_G:
                return silent.judged();
            case KILLAURA_I:
                return trigger.judged();
            case KILLAURA_M:
                return multiTick.judged();
            case KILLAURA_N:
                return switchAim.judged();
            case AIM_I:
                return spread.judged();
            case AIM_M:
                return correction.judged();
            case AIM_N:
                return statistics.judged();
            case AIM_P:
                return reflex.judged();
            case AIM_D:
                return aim.judged();
            case AIM_H:
                return aim.judgedProportional() + turnStart.judged();
            case AIM_G:
                return rotation.judgedShifts();
            case AIM_K:
                return rotation.judgedGcdFix();
            case AIM_L:
                return rotation.judgedOneFrame();
            default:
                throw new IllegalArgumentException(type.id() + " is not judged by KillAuraChecks");
        }
    }

    /** KillAuraM: the most ticks that turning to the hits took a hand beyond the share it keeps up (research). */
    public double mostOwed() {
        return multiTick.mostOwed();
    }

    /** AimM: the largest share minus momentum of any judged window (research), or -Infinity. */
    public double correctionScore() {
        return correction.maxScore();
    }

    /** AimH: the most of {@value TurnStartCheck#WINDOW} judged turns in a row that started at full speed (research). */
    public int mostFullStarts() {
        return turnStart.mostFull();
    }

    /** AimH: turns onto an attacked player whose start was judged (research). */
    public long judgedStarts() {
        return turnStart.judged();
    }

    /** AimP: the largest score of any judged window or run of windows (research), or -Infinity. */
    public double reflexScore() {
        return reflex.maxScore();
    }

    /** AimP: the runs with a frozen pitch that tracked the target for 3 ticks or more (research). */
    public long judgedFrozenPitchRuns() {
        return reflex.frozenPitch().judged();
    }

    /** AimP: the most ticks the yaw tracked the target in one run with a frozen pitch (research). */
    public int longestFrozenPitchRun() {
        return reflex.frozenPitch().longestRun();
    }

    /** AimP: the step learnt from every pitch change while the calm one was unknown, or 0 (research). */
    public double frozenPitchFallbackStep() {
        return reflex.frozenPitch().fallbackStep();
    }

    /** AimP: the yaw turned on the tracking ticks of that run, in degrees (research). */
    public double longestFrozenPitchRunYaw() {
        return reflex.frozenPitch().longestRunYaw();
    }

    /** AimL: the longest run of fight turns on the float of one frame (research). */
    public int longestOneFrameRun() {
        return rotation.longestOneFrameRun();
    }

    /** The estimated mouse step in degrees, or 0 while unknown. */
    public double mouseStep() {
        return rotation.step();
    }

    /** The exact sensitivity and the float profile of the player's calm turns (see {@code docs/checks/aim.md}, AimK). */
    public String floatProfile(int protocol) {
        return rotation.floatProfile(protocol);
    }

    public String floatProfile() {
        return floatProfile(Protocols.V1_8);
    }
}
