package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.HitCrystals;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Supplier;

/**
 * KillAura and Aim for one player: collects the attacks, right clicks and item uses of a tick and hands them to the
 * rules once it has ended, on the player's network thread. The packets: {@link OrderCheck} (A), {@link UseCheck} (E),
 * {@link RightClickCheck} (J). The rotations, all on one {@link AimTick}: {@link RotationCheck} and
 * {@link YawStepCheck} (D),
 * {@link SilentAimCheck} (G), {@link TriggerCheck} and {@link CrystalRhythmCheck} (I), {@link MultiTargetCheck}
 * (M), {@link FirstChanceCheck} (O), {@link ShareCheck}, {@link TurnStartCheck} and {@link TurnSpeedCheck} (AimH),
 * {@link CorrectionCheck} (AimM), {@link FrozenPitchCheck}, {@link ReflexCheck} and {@link PitchReflexCheck} (AimP),
 * {@link BodyPointCheck} (AimQ), {@link GlideAimCheck} (AimR).
 *
 * <p>1.9+ clients (ViaVersion) take the same way: the rules read the client's release ({@link Protocols}) and how many
 * ticks its span may hold ({@link com.rajozost.anticheat.core.TickSpans#tickGap}).
 */
public final class KillAuraChecks extends CheckFamily implements AttackListener, PlayerContext.TickListener,
        PlayerContext.FlagListener, PlayerContext.ItemUseListener, PlayerContext.PlaceListener,
        PlayerContext.InteractListener, PlayerContext.DigListener {

    /** Attacks (and right clicks) of one tick that are kept. */
    static final int MAX_TICK_ATTACKS = 16;
    /** The three rules of AimH, with a buffer each, come after these. */
    private static final int AIM_H = 9;
    /** The second rule of KillAuraD. */
    private static final int YAW_STEP = 12;

    private final OrderCheck order = new OrderCheck(sub(CheckType.KILLAURA_A));
    private final UseCheck uses;
    private final RightClickCheck rightClicks = new RightClickCheck(sub(CheckType.KILLAURA_J));
    private final RotationCheck rotation = new RotationCheck(sub(CheckType.KILLAURA_D));
    private final YawStepCheck yawStep = new YawStepCheck(checks[YAW_STEP]);
    private final SilentAimCheck silent = new SilentAimCheck(sub(CheckType.KILLAURA_G));
    private final Crosshair crosshair = new Crosshair();
    private final TriggerCheck trigger = new TriggerCheck(sub(CheckType.KILLAURA_I), crosshair);
    /** Created for the first tick on a modern server. */
    private FirstChanceCheck chance;
    private ShieldBreakCheck shields;
    /** Created for the first 1.9+ tick. */
    private CrystalRhythmCheck crystals;
    private final MultiTargetCheck multiTarget = new MultiTargetCheck(sub(CheckType.KILLAURA_M));
    private final ShareCheck share = new ShareCheck(checks[AIM_H]);
    private final TurnStartCheck turnStart = new TurnStartCheck(checks[AIM_H + 1]);
    private final TurnSpeedCheck turnSpeed = new TurnSpeedCheck(checks[AIM_H + 2]);
    private final CorrectionCheck correction = new CorrectionCheck(sub(CheckType.AIM_M));
    private final FrozenPitchCheck frozenPitch = new FrozenPitchCheck(sub(CheckType.AIM_P));
    private final WindowEvidence reflexes = new WindowEvidence();
    private final ReflexCheck reflex = new ReflexCheck(sub(CheckType.AIM_P), reflexes);
    private final PitchReflexCheck pitchReflex = new PitchReflexCheck(sub(CheckType.AIM_P), reflexes);
    private final BodyPointCheck bodyPoint = new BodyPointCheck(sub(CheckType.AIM_Q));

    /** Created for the first tick on a modern server. */
    private GlideAimCheck glideAim;

    private final CameraWatch camera;
    private AimTick tick = AimTick.first();
    // At the previous tick-ending flying packet.
    private long ackedAtLastTick;
    private boolean spectatorAtLastTick;

    // The attacks of the current tick.
    private int count;
    private final int[] targets = new int[MAX_TICK_ATTACKS];
    /**
     * One hit an entity the client was sent. Only these make a tick a fighting one for the rotations: an attack on an
     * id nobody has costs a cheat nothing, so it must not stop its other turns from being calm.
     */
    private boolean knownAttack;
    /** Those on anything but a player the client was sent. */
    private int mobAttacks;
    /**
     * The first player among them that the client knows, and the first end crystal of a 1.9+ client, or -1: what the
     * aim checks follow. An attack on an id nobody has must not move their target or break their runs either.
     */
    private int firstPlayer = -1;
    private int firstCrystal = -1;
    /** The attack key met a block in it (C07 START). */
    private boolean digStarted;
    /** It had a C08. */
    private boolean rightClick;

    /** For a client whose camera is never moved (replays: traces do not record camera packets). */
    public KillAuraChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, new CameraWatch());
    }

    public KillAuraChecks(Supplier<CheckConfig> config, ViolationSink sink, CameraWatch camera) {
        this(config, sink, camera, 0);
    }

    /** {@code via}: the {@code SwordBlocking} feature bits of this server's ViaVersion (0 when none or unknown). */
    public KillAuraChecks(Supplier<CheckConfig> config, ViolationSink sink, CameraWatch camera, int via) {
        super(config, sink, CheckType.KILLAURA_A, CheckType.KILLAURA_D, CheckType.KILLAURA_E,
                CheckType.KILLAURA_G, CheckType.KILLAURA_I, CheckType.KILLAURA_J, CheckType.KILLAURA_M, CheckType.AIM_M,
                CheckType.AIM_P, CheckType.AIM_H, CheckType.AIM_H, CheckType.AIM_H, CheckType.KILLAURA_D,
                CheckType.KILLAURA_O, CheckType.KILLAURA_R, CheckType.AIM_Q, CheckType.AIM_R);
        this.camera = camera;
        this.uses = new UseCheck(sub(CheckType.KILLAURA_E), via);
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        boolean unknownPlayer = a.status == AttackResult.Status.UNKNOWN_TARGET;
        if (firstPlayer < 0 && !unknownPlayer && a.status != AttackResult.Status.NOT_ON_CLIENT) {
            firstPlayer = a.targetId;
        }
        multiTarget.onAttack(player, a);
        TrackedPlayer mob = unknownPlayer ? player.mobs().get(a.targetId) : null;
        knownAttack |= mob != null || player.entities().get(a.targetId) != null;
        if (mob != null || unknownPlayer && (player.mobHulls().get(a.targetId) != null
                || player.otherTargets().mayHave(a.targetId, player.latency().ackedSequence()))) {
            mobAttacks++;
        }
        if (count == MAX_TICK_ATTACKS) {
            return;
        }
        if (firstCrystal < 0 && mob != null && HitCrystals.opensUp(player, a.targetId)) {
            firstCrystal = a.targetId;
        }
        order.onAttack(a, count);
        targets[count++] = a.targetId;
    }

    @Override
    public void onFlagPacket(PlayerContext player, PlayerContext.FlagCause cause, int target) {
        if (cause == PlayerContext.FlagCause.RELEASE_ITEM) {
            uses.onRelease();
            rightClicks.onRelease();
        } else if (cause == PlayerContext.FlagCause.ATTACK) {
            uses.onAttack(player, target);
        }
    }

    @Override
    public void onInteract(PlayerContext player, long nanos, int entityId, boolean at, float x, float y, float z) {
        rightClicks.onInteract(player, entityId, at, x, y, z, uses);
    }

    @Override
    public void onItemUse(PlayerContext player, int kind) {
        uses.onUse(player, kind);
        rightClick = true;
    }

    @Override
    public void onItemUseEnd(PlayerContext player, boolean fromServer) {
        uses.onUseEnd(player, fromServer);
    }

    @Override
    public void onServerSlot(PlayerContext player) {
        uses.onServerSlot();
    }

    @Override
    public void onServerUseFlag(PlayerContext player, boolean using) {
        uses.onServerFlag(player, using);
    }

    @Override
    public void onOwnStackChange(PlayerContext player) {
        uses.onOwnStackChange(player);
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        uses.onPlace();
        rightClick = true;
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        digStarted |= action == ConnectionEvents.DIG_START;
        order.onDig(player, action);
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        order.onDigTarget(player, x, y, z);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean spectator = player.gameMode().possibly(GameModeTracker.SPECTATOR);
        boolean unknown = spectator || spectatorAtLastTick || camera.awaySince(ackedAtLastTick);
        spectatorAtLastTick = spectator;
        ackedAtLastTick = player.latency().ackedSequence();
        int gap = player.spans().tickGap();
        boolean oneTick = gap == 0;

        order.onTick(player, targets, count, unknown);
        if (Protocols.newerThan18(player.protocol())) {
            if (crystals == null) {
                crystals = new CrystalRhythmCheck(sub(CheckType.KILLAURA_I));
            }
            crystals.onTick(player, targets, count, oneTick, unknown);
        }
        order.openDig(player, targets, count, unknown, uses.used());
        uses.onTick(player, unknown, oneTick);
        rightClicks.onTick(player, unknown, oneTick, uses);
        uses.endTick(player);

        tick = tick.next(player, nanos, gap, unknown, knownAttack, firstPlayer, firstCrystal);
        aim(tick, oneTick);
        count = 0;
        knownAttack = false;
        mobAttacks = 0;
        firstPlayer = -1;
        firstCrystal = -1;
        digStarted = false;
        rightClick = false;
    }

    private void aim(AimTick t, boolean oneTick) {
        rotation.onTick(t);
        yawStep.onTick(t);
        crosshair.version(t.player);
        if (t.player.modernSelf() != null) {
            if (chance == null) {
                chance = new FirstChanceCheck(sub(CheckType.KILLAURA_O), crosshair);
                shields = new ShieldBreakCheck(sub(CheckType.KILLAURA_R), crosshair);
                glideAim = new GlideAimCheck(sub(CheckType.AIM_R));
            }
            glideAim.onTick(t);
            chance.onTick(t, oneTick, digStarted, mobAttacks, uses.surely(t.player));
            shields.onTick(t, oneTick, uses.surely(t.player));
        }
        trigger.onTick(t, oneTick, digStarted, rightClick, mobAttacks);
        multiTarget.onTick(t);
        share.onTick(t, rotation.step());
        silent.onTick(t);
        correction.onTick(t);
        frozenPitch.onTick(t, rotation.step());
        reflex.onTick(t);
        pitchReflex.onTick(t);
        bodyPoint.onTick(t);
        turnStart.onTick(t);
        turnSpeed.onTick(t);
    }

    /** Events judged: attacks for A, combat rotations for D. */
    public long judged(CheckType type) {
        long judged = 0L;
        for (SubCheck check : checks) {
            judged += check.type == type ? check.judged : 0L;
        }
        return judged;
    }

    /** What speaks for a triggerbot so far, in the units of {@link com.rajozost.anticheat.core.check.Evidence}. */
    public double triggerEvidence() {
        return chance == null ? trigger.evidence() : Math.max(trigger.evidence(), chance.evidence());
    }

    /** What speaks for a shield breaker so far, in the units of {@link com.rajozost.anticheat.core.check.Evidence}. */
    double shieldEvidence() {
        return shields == null ? 0D : shields.evidence();
    }

    /** The clicks of the tick that ended may have been on a player within reach. */
    boolean mayMeet() {
        return trigger.mayMeet();
    }

    /** KillAuraI: the current run of end crystals hit the same number of ticks after they appeared. */
    int crystalStreak() {
        return crystals == null ? 0 : crystals.streak();
    }

    /** KillAuraI: end crystals whose first tick was certain. */
    public long crystalsJudged() {
        return crystals == null ? 0L : crystals.judged();
    }

    /** KillAuraM: the most ticks that turning to the hits took a hand beyond the share it keeps up (research). */
    public double mostOwed() {
        return multiTarget.mostOwed();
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
        return checks[AIM_H + 1].judged;
    }

    /** AimP: the most the answers ever spoke against the hand, in the units of the evidence (research). */
    public double reflexEvidence() {
        return reflexes.most();
    }

    /** AimP: windows whose pitch was judged (research). */
    public long pitchReflexWindows() {
        return pitchReflex.judgedWindows();
    }

    /** AimP: windows of this session whose reflexes were judged (long-term profile; any thread). */
    public long reflexWindows() {
        return reflex.judgedWindows();
    }

    /** AimP: the sum of their scores (long-term profile; any thread). */
    public double reflexScores() {
        return reflex.scoreSum();
    }

    /** AimQ: the most that ever spoke against the hand, in the units of {@link com.rajozost.anticheat.core.check.Evidence}. */
    public double bodyPointEvidence() {
        return bodyPoint.most();
    }

    /** AimR: the most that ever spoke against the hand, in the units of {@link com.rajozost.anticheat.core.check.Evidence}. */
    public double glideAimEvidence() {
        return glideAim == null ? 0D : glideAim.most();
    }

    FrozenPitchCheck frozenPitch() {
        return frozenPitch;
    }

    /** AimP: the most ticks the yaw tracked the target in one run with a frozen pitch (research). */
    public int longestFrozenPitchRun() {
        return frozenPitch.longestRun();
    }

    /** AimP: the most yaw turned in a fight without one pitch count, degrees (research). */
    public double longestFrozenYaw() {
        return frozenPitch.longestPath();
    }

    /** The estimated mouse step in degrees, or 0 while unknown. */
    public double mouseStep() {
        return rotation.step();
    }
}
