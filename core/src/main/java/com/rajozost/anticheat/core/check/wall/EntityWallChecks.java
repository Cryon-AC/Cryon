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
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Supplier;

/**
 * WallB: an attack through another player. 1.8.9's {@code getMouseOver} picks the entity whose box (grown by the
 * collision border) the look ray enters first; a player standing in front of the target takes every ray that would
 * reach the target behind it, so a vanilla client hits the one in front. A kill aura sends the attack for whatever it
 * targets.
 *
 * <p>An attack fails when, for every candidate box at which the client may have shown the target, every part of that
 * box is hidden behind one other player ({@link WallGeometry#prove} with that player's box as the cover). The cover
 * is the part every candidate position of the other player shares: its boxes grown by the border, shrunk by each
 * candidate's radius and {@link AttackGeometry#NUMERIC_SLACK}. The ray must enter it at least {@link #GAP} before the
 * target (on equal distances the list order decides). Rotation-free: no look direction can explain the hit.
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

    /** The ray must enter the cover at least this much earlier along the axis than the target. */
    static final double GAP = 1.0e-3D;
    /** Outcomes of {@link #evaluate}; a cover's entity id (0 or more) means the attack fails. */
    private static final int PASS = -1;
    private static final int SKIP = -2;
    private static final int EYE_INSIDE = -3;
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
    private final Aabb box = new Aabb();
    private final List<double[]> covers = new ArrayList<>();
    private final List<TrackedPlayer> coverPlayers = new ArrayList<>();
    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private long ackedAtLastTick;
    private boolean spectatorAtLastTick;
    private volatile long lastAttackNanos = Long.MIN_VALUE;
    private volatile long judged;
    private volatile long eyeInside;
    private volatile long stillHeld;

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
                || camera.awaySince(ackedAtLastTick) || !s.enabled) {
            return;
        }
        TrackedPlayer target = player.entities().get(a.targetId);
        if (target == null) {
            return;
        }
        SelfState self = player.self();
        int outcome = evaluate(player, a.targetId, target, WallChecks.eyeBox(self));
        if (outcome < 0 && outcome != PASS && !self.positionExact()) {
            // The client left its position out (moved less than 0.03). If the next position it sends is exactly the
            // last one, it stood still, and the exact eye decides.
            int exact = evaluate(player, a.targetId, target, WallChecks.eyeBox(self, true));
            if (exact >= 0 && pending.size() < MAX_PENDING) {
                pending.add(new Pending(a.targetId, exact, outcome, self.x(), self.y(), self.z(), self.tick()));
                return;
            }
        }
        apply(player, s, a.targetId, outcome);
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
                apply(player, s, p.targetId, still ? p.exactOutcome : p.outcome);
            } else if (self.tick() - p.tick > MAX_HOLD_TICKS) {
                it.remove();
                apply(player, s, p.targetId, p.outcome);
            }
        }
    }

    private void apply(PlayerContext player, CheckSettings s, int targetId, int outcome) {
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
        check.fail(player, s, sink, 1.0D, String.format(
                "attack #%d through player #%d: every line of sight enters that player's box first",
                targetId, outcome));
    }

    /**
     * The cover's entity id if every line of sight from {@code eye} to every candidate of the target enters another
     * player first, else {@link #PASS}, {@link #SKIP} (no player in between, or an entity near the eye) or
     * {@link #EYE_INSIDE}.
     */
    private int evaluate(PlayerContext player, int targetId, TrackedPlayer target, double[] eye) {
        double[][] targets = WallChecks.targetBoxes(target, box);
        // Everything between the eye and the target's candidates.
        double[] span = eye.clone();
        for (double[] t : targets) {
            for (int axis = 0; axis < 3; axis++) {
                span[axis] = Math.min(span[axis], t[axis]);
                span[axis + 3] = Math.max(span[axis + 3], t[axis + 3]);
            }
        }
        if (!collectCovers(player, targetId, eye, span)) {
            return EYE_INSIDE;
        }
        if (covers.isEmpty() || occluders.otherEntityNearEye()) {
            return SKIP;
        }
        WallGeometry.Blocker blocker = this::cover;
        int coverIndex = -1;
        for (double[] t : targets) {
            WallGeometry.Proof proof = WallGeometry.prove(eye, t, blocker, false);
            if (proof == null) {
                return PASS;
            }
            coverIndex = (int) proof.codes[0];
        }
        return coverPlayers.get(coverIndex).entityId();
    }

    /**
     * Fills {@link #covers} with the box every candidate position of each other player shares, for players that may
     * stand between the eye and the target. False if the eye may be inside some player's box.
     */
    private boolean collectCovers(PlayerContext player, int targetId, double[] eye, double[] span) {
        covers.clear();
        coverPlayers.clear();
        long acked = player.latency().ackedSequence();
        boolean[] inside = {false};
        player.entities().forEach(p -> {
            if (inside[0]) {
                return;
            }
            double[] core = {Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY,
                    Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY};
            for (int c = 0; c < p.branchCount(); c++) {
                double r = p.branchRadius(c);
                // Any box the client may show, whether or not it has the entity: the eye must be outside all.
                p.branchBox(c, box).expand(r + Aabb.COLLISION_BORDER + AttackGeometry.NUMERIC_SLACK);
                if (overlaps(eye, box)) {
                    inside[0] = true;
                    return;
                }
                p.branchBox(c, box).expand(Aabb.COLLISION_BORDER - r - AttackGeometry.NUMERIC_SLACK);
                core[0] = Math.max(core[0], box.minX);
                core[1] = Math.max(core[1], box.minY);
                core[2] = Math.max(core[2], box.minZ);
                core[3] = Math.min(core[3], box.maxX);
                core[4] = Math.min(core[4], box.maxY);
                core[5] = Math.min(core[5], box.maxZ);
            }
            int id = p.entityId();
            if (id == targetId || p.branchCount() == 0 || !p.spawnedOnClient(acked) || p.destroyWritten()
                    || p.degraded() || player.riding().possiblyRiding(id, acked) || occluders.unreliable(id)) {
                return;
            }
            for (int axis = 0; axis < 3; axis++) {
                if (core[axis] >= core[axis + 3] || core[axis + 3] <= span[axis] || core[axis] >= span[axis + 3]) {
                    return;
                }
            }
            covers.add(core);
            coverPlayers.add(p);
        });
        return !inside[0];
    }

    private static boolean overlaps(double[] eye, Aabb b) {
        return eye[0] <= b.maxX && eye[3] >= b.minX && eye[1] <= b.maxY && eye[4] >= b.minY
                && eye[2] <= b.maxZ && eye[5] >= b.minZ;
    }

    /** Index of a cover that takes every line from the eye to {@code part} before it, or {@link WallGeometry#NONE}. */
    private long cover(double[] eye, double[] part) {
        for (int i = 0; i < covers.size(); i++) {
            double[] o = covers.get(i);
            for (int axis = 0; axis < 3; axis++) {
                // Eye before the plane, part after it: the plane anywhere in the cover between them.
                double low = Math.max(eye[axis + 3], o[axis]);
                double high = Math.min(part[axis] - GAP, o[axis + 3]);
                if (low <= high && (WallGeometry.crossesInside(eye, part, axis, low, o)
                        || WallGeometry.crossesInside(eye, part, axis, high, o))) {
                    return i;
                }
                // Part before the plane, eye after it.
                low = Math.max(part[axis + 3] + GAP, o[axis]);
                high = Math.min(eye[axis], o[axis + 3]);
                if (low <= high && (WallGeometry.crossesInside(eye, part, axis, high, o)
                        || WallGeometry.crossesInside(eye, part, axis, low, o))) {
                    return i;
                }
            }
        }
        return WallGeometry.NONE;
    }

    // ---- counters ---------------------------------------------------------------------------------------------------

    /** Arrival time of the last attack, for the platform to know whom to look around. */
    public long lastAttackNanos() {
        return lastAttackNanos;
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
}
