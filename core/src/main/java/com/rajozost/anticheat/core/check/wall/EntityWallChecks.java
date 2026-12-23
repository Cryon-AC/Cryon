package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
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
public final class EntityWallChecks implements AttackListener, PlayerContext.TickListener {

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

        Pending(int targetId, int exactOutcome, int outcome, double x, double y, double z, long tick) {
            this.targetId = targetId;
            this.exactOutcome = exactOutcome;
            this.outcome = outcome;
            this.x = x;
            this.y = y;
            this.z = z;
            this.tick = tick;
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

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final CameraWatch camera;
    private final Occluders occluders;
    private final SubCheck check = new SubCheck(CheckType.WALL_B);
    private final SubCheck aimedCheck = new SubCheck(CheckType.WALL_E);
    /** WallE's look directions of one attack and its eye box. */
    private final AttackLooks looks = new AttackLooks();
    private final Aabb box = new Aabb();
    private final double[] eye = new double[6];
    private final double[][][] targetsBySize = new double[TrackedPlayer.MAX_BRANCHES + 1][][];
    private final PlayerCovers covers = new PlayerCovers();
    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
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
        this.config = config;
        this.sink = sink;
        this.camera = camera;
        this.occluders = occluders;
    }

    /** Called for the attacks of a tick before the tick listeners, so the "last tick" fields are the previous one's. */
    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        lastAttackNanos = a.arrivalNanos;
        CheckSettings s = config.get().get(CheckType.WALL_B);
        if (a.status != AttackResult.Status.OK || a.spectatorPossible || spectatorAtLastTick
                || camera.awaySince(ackedAtLastTick) || !(s.enabled || config.get().get(CheckType.WALL_E).enabled)) {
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
                pending.add(new Pending(a.targetId, exact, outcome, self.x(), self.y(), self.z(), self.tick()));
                return;
            }
        }
        apply(player, s, a.targetId, outcome, a.arrivalNanos);
    }

    /**
     * The player or crystal that hides the target from every eye the client may have had, or why there is none. A 1.9+
     * client under a low block may have picked from a lower eye than its packets tell: one that sees past the cover makes
     * the attack neither a pass nor a failure.
     */
    private int hidden(PlayerContext player, AttackResult a, double omission, double[][] targets) {
        int outcome = covers.hiddenBehind(player, a.targetId, WallChecks.eyeBox(a, omission, eye), targets, occluders,
                true);
        if (outcome < 0 || !lowerEye(a)) {
            return outcome;
        }
        return covers.hiddenBehind(player, a.targetId, eye, targets, occluders, true) < 0 ? SKIP : outcome;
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
        if (pending.isEmpty()) {
            return;
        }
        SelfState self = player.self();
        CheckSettings s = config.get().get(CheckType.WALL_B);
        for (Iterator<Pending> it = pending.iterator(); it.hasNext(); ) {
            Pending p = it.next();
            if (self.positionExact()) {
                it.remove();
                boolean still = self.x() == p.x && self.y() == p.y && self.z() == p.z;
                if (still) {
                    stillHeld++;
                }
                apply(player, s, p.targetId, still ? p.exactOutcome : p.outcome, nanos);
            } else if (self.tick() - p.tick > MAX_HOLD_TICKS) {
                it.remove();
                apply(player, s, p.targetId, p.outcome, nanos);
            }
        }
    }

    private void apply(PlayerContext player, CheckSettings s, int targetId, int outcome, long nanos) {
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
                targetId, covers.crystal(outcome) ? "end crystal" : "player", outcome,
                covers.crystal(outcome) ? "crystal's" : "player's"));
    }

    /**
     * WallE, for an attack WallB passed with another player in between: every ray along every look the client may
     * have aimed with ({@code AttackGeometry}'s yaws and pitches, every trig implementation, as WallC) that reaches the
     * target enters that player's box first, so the vanilla mouse-over picks that player. Uses the covers WallB just
     * collected for {@link #eye}.
     */
    private void aimed(PlayerContext player, AttackResult a, double[][] targets) {
        CheckSettings s = config.get().get(CheckType.WALL_E);
        if (!s.enabled) {
            return;
        }
        looks.fill(a.lookFormula, a.prevYaw, a.prevPitch, a.curYaw, a.curPitch, a.tickYaw, a.tickPitch);
        int outcome = looks.coveredAlong(covers, eye, targets, a.lookLimit() + AttackGeometry.NUMERIC_SLACK);
        if (outcome == PlayerCovers.NOT_AIMED) {
            return;
        }
        if (outcome >= 0 && lowerEye(a)
                && (covers.hiddenBehind(player, a.targetId, eye, targets, occluders, true) != PASS
                || looks.coveredAlong(covers, eye, targets, a.lookLimit() + AttackGeometry.NUMERIC_SLACK) < 0)) {
            return;
        }
        aimedJudged++;
        if (outcome == PASS) {
            aimedCheck.pass(s);
            return;
        }
        lastFailureNanos = a.arrivalNanos;
        aimedCheck.fail(player, s, sink, 1.0D, String.format(
                "attack #%d aimed through %s #%d: every look ray that reaches it enters that %s box first",
                a.targetId, covers.crystal(outcome) ? "end crystal" : "player", outcome,
                covers.crystal(outcome) ? "crystal's" : "player's"));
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
