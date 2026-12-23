package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.PoseClicks;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.SwimPose;
import com.rajozost.anticheat.geometry.Aabb;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.function.Supplier;

/**
 * WallB and WallE: an attack through another player. 1.8.9's {@code getMouseOver} picks the entity whose box (grown by the
 * collision border) the look ray enters first; a player standing in front of the target takes every ray that would
 * reach the target behind it, so a vanilla client hits the one in front. A kill aura sends the attack for whatever it
 * targets.
 *
 * <p>An attack fails when, for every candidate box at which the client may have shown the target, every part of that
 * box is hidden behind one other player ({@link WallGeometry#prove} with that player's box as the cover). The cover
 * is the part every candidate position of the other player shares: its boxes grown by the border, shrunk by each
 * candidate's radius and {@link AttackGeometry#NUMERIC_SLACK}. The ray must enter it at least {@link PlayerCovers#GAP} before the
 * target (on equal distances the list order decides). Rotation-free: no look direction can explain the hit.
 *
 * <p>WallE, for attacks WallB passed with another player in between: the same covers along the look instead of every
 * line of sight. For every look the client may have aimed with (WallC's yaws, pitches and trig implementations) and
 * every target candidate a ray along it reaches, every such ray from the eye box enters one cover through the cover's
 * near face, at least {@link PlayerCovers#GAP} before the target ({@link PlayerCovers#hiddenAlong}): the vanilla
 * mouse-over picks that player, whatever part of the target shows beside it.
 *
 * <p>Judged on the network thread at the attack, from packets only, so traces replay it. Not judged:
 * <ul>
 *   <li>when the attacker's eye may be inside any player's box: the client then starts over with the next box the ray
 *       meets ({@code d2 == 0}), which can be the target,</li>
 *   <li>when the platform reports a non-player entity near the eye ({@link Occluders#otherEntityNearEye}), for the
 *       same reason (mobs, armor stands, boats; packets do not tell their boxes),</li>
 *   <li>players the client may not have, may have removed, or may show elsewhere: spawn not certainly processed, a
 *       destroy written, degraded tracking, possibly riding, or reported by the platform as dead, in spectator mode,
 *       sleeping or changed recently ({@link Occluders#unreliable}; the client does not ray-trace spectators and
 *       shrinks dead and sleeping players),</li>
 *   <li>attacks that are not judged by the attack geometry, in spectator mode, or while the camera may have been on
 *       another entity (as WallA).</li>
 * </ul>
 */
public final class EntityWallChecks extends CheckFamily implements AttackListener, PlayerContext.TickListener {

    /** Outcomes of {@link PlayerCovers#hiddenBehind}; a cover's entity id (0 or more) means the attack fails. */
    private static final int PASS = PlayerCovers.PASS;
    private static final int SKIP = PlayerCovers.SKIP;
    private static final int EYE_INSIDE = PlayerCovers.EYE_INSIDE;
    /** 1.8.9 sends its position at least every 20 ticks; a little more for a late packet. */
    static final long MAX_HOLD_TICKS = 25;
    private static final int MAX_PENDING = 64;

    /** An attack that fails with the exact eye, waiting for the client's next position. Network thread. */
    private static final class Pending {
        final int targetId;
        final int exactOutcome;
        final int outcome;
        final double x;
        final double y;
        final double z;
        final long tick;
        /** A lower eye than the packets tell sees past the exact outcome's cover: what the blocks around it say counts. */
        final boolean lowerSees;
        /** The exact outcome's cover is an end crystal. */
        final boolean crystal;
        final double slack;
        final boolean maySwim;
        final long acked;

        Pending(AttackResult a, int exactOutcome, int outcome, double x, double y, double z, long tick,
                boolean lowerSees, boolean crystal) {
            this.targetId = a.targetId;
            this.exactOutcome = exactOutcome;
            this.outcome = outcome;
            this.x = x;
            this.y = y;
            this.z = z;
            this.tick = tick;
            this.lowerSees = lowerSees;
            this.crystal = crystal;
            this.slack = a.eyeSlack;
            this.maySwim = a.maySwim;
            this.acked = a.ackedSequenceAtArrival;
        }
    }

    /** What only the server knows about the players and entities around the attacker. Thread-safe. */
    public interface Occluders {
        /** Every player counts, no other entities: for replays, which carry no deaths or mobs. */
        Occluders PACKETS_ONLY = new Occluders() {
            @Override
            public boolean unreliable(int entityId) {
                return false;
            }

            @Override
            public boolean otherEntityNearEye() {
                return false;
            }
        };

        /**
         * True if the client may not ray-trace this player as a full player box right now: dead or dying, in spectator
         * mode, sleeping, or one of those changed in the last few seconds.
         */
        boolean unreliable(int entityId);

        /** True unless the server recently saw no non-player entity whose box could hold the attacker's eye. */
        boolean otherEntityNearEye();
    }

    private final CameraWatch camera;
    private final Occluders occluders;
    private final SubCheck check = sub(CheckType.WALL_B);
    private final SubCheck aimedCheck = sub(CheckType.WALL_E);
    /** WallE's look directions of one attack and its eye box. */
    private final AttackLooks looks = new AttackLooks();
    private final Aabb box = new Aabb();
    private final double[] eye = new double[6];
    private final double[][][] targetsBySize = new double[TrackedPlayer.MAX_BRANCHES + 1][][];
    private final PlayerCovers covers = new PlayerCovers();
    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    /** {@link #hidden}: a lower eye than the client's packets tell sees past the cover it found. */
    private boolean lowerSees;
    /**
     * Failures that the eye of a lower pose explains, until the main thread has looked for the blocks that would force it:
     * the target in {@link PoseClicks#blockX}, the cover in {@link PoseClicks#blockY}. Made with the first one.
     */
    private volatile PoseClicks lower;
    private long ackedAtLastTick;
    private boolean spectatorAtLastTick;
    private volatile long lastAttackNanos = Long.MIN_VALUE;
    private volatile long lastFailureNanos = Long.MIN_VALUE;
    private volatile long judged;
    private volatile long eyeInside;
    private volatile long stillHeld;
    private volatile long aimedJudged;

    /** For replays and tests: packets only, no camera packets. */
    public EntityWallChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, new CameraWatch(), Occluders.PACKETS_ONLY);
    }

    public EntityWallChecks(Supplier<CheckConfig> config, ViolationSink sink, CameraWatch camera,
                            Occluders occluders) {
        super(config, sink, CheckType.WALL_B, CheckType.WALL_E);
        this.camera = camera;
        this.occluders = occluders;
    }

    /** Called for the attacks of a tick before the tick listeners, so the "last tick" fields are the previous one's. */
    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        judgeAnswered(player, a.arrivalNanos);
        lastAttackNanos = a.arrivalNanos;
        CheckSettings s = settings(CheckType.WALL_B);
        if (a.status != AttackResult.Status.OK || a.spectatorPossible || spectatorAtLastTick
                || camera.awaySince(ackedAtLastTick) || !(s.enabled || settings(CheckType.WALL_E).enabled)) {
            return;
        }
        TrackedPlayer target = player.entities().get(a.targetId);
        if (target == null) {
            return;
        }
        SelfState self = player.self();
        double[][] targets = WallChecks.targetBoxes(target, box, a.targetBorder(), targetsBySize);
        covers.setPick(a);
        int outcome = hidden(player, a, a.eyeSlack, targets);
        boolean ask = lowerSees;
        if (outcome == PASS) {
            aimed(player, a, targets);
        }
        if (!s.enabled) {
            return;
        }
        if (outcome < 0 && outcome != PASS && a.eyeSlack > 0.0D) {
            // The client left its position out (moved less than 0.03, the threshold of its release), or may have run
            // ticks it sent nothing for. If the next position it sends is exactly the last one, it stood still, and
            // the exact eye decides.
            int exact = hidden(player, a, 0.0D, targets);
            if (exact >= 0 && pending.size() < MAX_PENDING) {
                pending.add(new Pending(a, exact, outcome, self.x(), self.y(), self.z(), self.tick(), lowerSees,
                        covers.crystal(exact)));
                return;
            }
        }
        if (ask) {
            ask(0, a.targetId, outcome, covers.crystal(outcome), a.eyeX, a.eyeY, a.eyeZ, a.eyeSlack, a.maySwim,
                    a.ackedSequenceAtArrival);
        } else {
            apply(player, s, a.targetId, outcome, covers.crystal(outcome), a.arrivalNanos);
        }
    }

    /**
     * The player or crystal that hides the target from every eye the client's packets tell, or why there is none. A 1.9+
     * client under a low block may have picked from a lower one: {@link #lowerSees} if that sees past the cover.
     */
    private int hidden(PlayerContext player, AttackResult a, double omission, double[][] targets) {
        int outcome = covers.hiddenBehind(player, a.targetId, WallChecks.eyeBox(a, omission, eye), targets, occluders,
                true);
        lowerSees = outcome >= 0 && lowerEye(a)
                && covers.hiddenBehind(player, a.targetId, eye, targets, occluders, true) < 0;
        return outcome;
    }

    /**
     * Failure of {@code check} (0 WallB, 1 WallE) with {@code cover} in between, from feet at {@code x, y, z}: counts once
     * the main thread has found room to stand there. One too many is neither a pass nor a failure.
     */
    private void ask(int check, int targetId, int cover, boolean crystal, double x, double y, double z, double slack,
                     boolean maySwim, long acked) {
        PoseClicks waiting = lower;
        if (waiting == null) {
            lower = waiting = new PoseClicks();
        }
        int slot = waiting.add(x, y, z, slack, SwimPose.CROUCHED, maySwim, acked);
        if (slot >= 0) {
            waiting.check[slot] = check;
            waiting.blockX[slot] = targetId;
            waiting.blockY[slot] = cover;
            waiting.blockZ[slot] = crystal ? 1 : 0;
            waiting.ask(slot);
        }
    }

    /** Whether failures wait for {@link #drain}. Any thread. */
    public boolean hasQueued() {
        PoseClicks waiting = lower;
        return waiting != null && waiting.waiting();
    }

    /**
     * Main thread: whether the attacker can have had the lower pose at the attacks its eye explains. They are judged on
     * its next tick or attack, on its network thread.
     */
    public void drain(PoseClicks.World world) {
        PoseClicks waiting = lower;
        if (waiting != null && waiting.waiting()) {
            waiting.answer(world);
        }
    }

    /** Counts the failures {@link #drain} has answered, in order. */
    private void judgeAnswered(PlayerContext player, long nanos) {
        PoseClicks waiting = lower;
        if (waiting == null) {
            return;
        }
        for (int k = waiting.take(); k >= 0; k = waiting.take()) {
            int targetId = waiting.blockX[k];
            int cover = waiting.blockY[k];
            boolean crystal = waiting.blockZ[k] == 1;
            boolean aimed = waiting.check[k] == 1;
            CheckSettings s = settings(aimed ? CheckType.WALL_E : CheckType.WALL_B);
            if (waiting.possible(k) || !s.enabled) {
                continue;
            }
            if (aimed) {
                failAimed(player, s, targetId, cover, crystal, nanos);
            } else {
                apply(player, s, targetId, cover, crystal, nanos);
            }
        }
    }

    /** Lets {@link #eye} reach down to the lowest pose's; false if it did already. */
    private boolean lowerEye(AttackResult a) {
        if (!(a.eyeLowest < a.eyeLow)) {
            return false;
        }
        eye[1] -= a.eyeLow - a.eyeLowest;
        return true;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        ackedAtLastTick = player.latency().ackedSequence();
        spectatorAtLastTick = player.gameMode().possibly(GameModeTracker.SPECTATOR);
        judgeAnswered(player, nanos);
        if (pending.isEmpty()) {
            return;
        }
        SelfState self = player.self();
        CheckSettings s = settings(CheckType.WALL_B);
        for (Iterator<Pending> it = pending.iterator(); it.hasNext(); ) {
            Pending p = it.next();
            if (self.positionExact()) {
                it.remove();
                boolean still = self.x() == p.x && self.y() == p.y && self.z() == p.z;
                if (still) {
                    stillHeld++;
                }
                if (still && p.lowerSees) {
                    ask(0, p.targetId, p.exactOutcome, p.crystal, p.x, p.y, p.z, p.slack, p.maySwim, p.acked);
                } else {
                    apply(player, s, p.targetId, still ? p.exactOutcome : p.outcome, still && p.crystal, nanos);
                }
            } else if (self.tick() - p.tick > MAX_HOLD_TICKS) {
                it.remove();
                apply(player, s, p.targetId, p.outcome, false, nanos);
            }
        }
    }

    private void apply(PlayerContext player, CheckSettings s, int targetId, int outcome, boolean crystal, long nanos) {
        if (outcome == EYE_INSIDE) {
            eyeInside++;
            return;
        }
        if (outcome == SKIP) {
            return;
        }
        judged++;
        if (outcome == PASS) {
            check.pass(s);
            return;
        }
        lastFailureNanos = nanos;
        check.fail(player, s, sink, 1.0D, String.format(
                "attack #%d through %s #%d: every line of sight enters that %s box first",
                targetId, crystal ? "end crystal" : "player", outcome,
                crystal ? "crystal's" : "player's"));
    }

    /**
     * WallE, for an attack WallB passed with another player in between: every ray along every look the client may
     * have aimed with ({@code AttackGeometry}'s yaws and pitches, every trig implementation, as WallC) that reaches the
     * target enters that player's box first, so the vanilla mouse-over picks that player. Uses the covers WallB just
     * collected for {@link #eye}.
     */
    private void aimed(PlayerContext player, AttackResult a, double[][] targets) {
        CheckSettings s = settings(CheckType.WALL_E);
        if (!s.enabled) {
            return;
        }
        looks.fill(a.lookFormula, a.prevYaw, a.prevPitch, a.curYaw, a.curPitch, a.tickYaw, a.tickPitch);
        int outcome = looks.coveredAlong(covers, eye, targets, a.lookLimit() + AttackGeometry.NUMERIC_SLACK);
        if (outcome == PlayerCovers.NOT_AIMED) {
            return;
        }
        boolean crystal = covers.crystal(outcome);
        if (outcome >= 0 && lowerEye(a)
                && (covers.hiddenBehind(player, a.targetId, eye, targets, occluders, true) != PASS
                || looks.coveredAlong(covers, eye, targets, a.lookLimit() + AttackGeometry.NUMERIC_SLACK) < 0)) {
            ask(1, a.targetId, outcome, crystal, a.eyeX, a.eyeY, a.eyeZ, a.eyeSlack, a.maySwim, a.ackedSequenceAtArrival);
            return;
        }
        if (outcome == PASS) {
            aimedJudged++;
            aimedCheck.pass(s);
            return;
        }
        failAimed(player, s, a.targetId, outcome, crystal, a.arrivalNanos);
    }

    private void failAimed(PlayerContext player, CheckSettings s, int targetId, int outcome, boolean crystal,
                           long nanos) {
        aimedJudged++;
        lastFailureNanos = nanos;
        aimedCheck.fail(player, s, sink, 1.0D, String.format(
                "attack #%d aimed through %s #%d: every look ray that reaches it enters that %s box first",
                targetId, crystal ? "end crystal" : "player", outcome,
                crystal ? "crystal's" : "player's"));
    }

    // ---- counters ---------------------------------------------------------------------------------------------------

    /** Arrival time of the last attack, for the platform to know whom to look around. */
    public long lastAttackNanos() {
        return lastAttackNanos;
    }

    /** When WallB last failed (the newest packet's time then), or {@code Long.MIN_VALUE}. */
    public long lastFailureNanos() {
        return lastFailureNanos;
    }

    public double buffer() {
        return check.buffer();
    }

    public int violations() {
        return check.violations();
    }

    public long failures() {
        return check.failures();
    }

    /** Attacks with another player that might have stood in the way. */
    public long judged() {
        return judged;
    }

    /**
     * Attacks judged with the exact eye because the client's next position was exactly its last one (it stood
     * still while it left its position out).
     */
    public long stillHeld() {
        return stillHeld;
    }

    /** Attacks not judged because the eye may have been inside a player's box. */
    public long eyeInside() {
        return eyeInside;
    }

    /** WallE: attacks WallB passed with another player in between and some look ray reaching the target. */
    public long aimedJudged() {
        return aimedJudged;
    }

    public long aimedFailures() {
        return aimedCheck.failures();
    }

    public int aimedViolations() {
        return aimedCheck.violations();
    }

    public double aimedBuffer() {
        return aimedCheck.buffer();
    }
}
