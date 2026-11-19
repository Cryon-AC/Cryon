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
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * WallA: attacks through a solid wall ({@link WallGeometry}). The check needs blocks, which only the server's main
 * thread may read, so it has two halves:
 * <ul>
 *   <li>On the player's network thread, as an {@link AttackListener}, it captures each attack's possible eye points
 *       (last reported position, its 0.03 uncertainty if omitted, both eye heights while sneaking changes), every
 *       candidate box of the target as the client showed it (grown by the collision border) and the client's last
 *       answered transaction.</li>
 *   <li>On the main thread, {@link #drain} judges captured attacks with the platform's {@link BlockView} once they are
 *       {@link #SETTLE_NANOS} old, so block updates sent in the attack's own tick are known to the view. It never
 *       reads the player's context, which belongs to the network thread.</li>
 * </ul>
 * A wall found on one drain is failed only on a later one, and only if the same wall still stands: a plugin can change
 * blocks without an event, and the packet that tells the client is written at the end of that server tick, after the
 * drain that already saw the new block. The later drain waits until a mark queued on the network thread behind those
 * packets has run, so every change made before the first drain is known to the view by then.
 * An attack fails when, for every target candidate, every part of the box is separated from all eye points by a layer
 * of solid blocks ({@link WallGeometry#prove}).
 * In creative mode the client traces blocks only {@value #CREATIVE_BLOCK_REACH} blocks far, so there an attack is
 * judged only if the whole target box is that close. Not judged: attacks while the client may be in spectator mode
 * (also at the previous flying packet), attacks since the previous flying packet while the client's camera may have
 * been on another entity ({@link CameraWatch}; it aims from that entity's eyes then), and attacks within
 * {@link #GRACE_NANOS} of a server teleport, respawn or world change (chunks around the new position may not have
 * reached the client yet).
 *
 * <p>WallC judges the attacks WallA passes (or all, with WallA off) with the look directions the client may have aimed
 * along ({@link AttackGeometry}'s rotation candidates): for every direction and target candidate whose rays from the
 * eye box reach the target within reach, every ray must hit full blocks first ({@link BeamGeometry}). A target that
 * peeks over the edge of a wall passes WallA, which considers every rotation, but fails WallC when the client aimed
 * through the wall at it. It is confirmed on a later drain like WallA.
 */
public final class WallChecks implements AttackListener, PlayerContext.TickListener {

    /** Attacks this close to a server teleport, respawn or world change are not judged. */
    public static final long GRACE_NANOS = 3_000_000_000L;
    /** Captured attacks are judged no earlier than this after they arrived. */
    public static final long SETTLE_NANOS = 100_000_000L;
    /** "No such event yet" for {@link #drain}'s {@code serverTeleportNanos}. */
    public static final long NEVER = Long.MIN_VALUE;
    /**
     * How far 1.8.9 traces blocks for the mouse-over in creative ({@code PlayerControllerMP.getBlockReachDistance}).
     * Survival's 4.5 lies beyond its 3.0 entity reach, so there every wall in front of a reachable target counts.
     */
    static final double CREATIVE_BLOCK_REACH = 5.0D;
    private static final int MAX_QUEUED = 64;
    private static final double EYE_SLACK = 1.0e-3D;
    /** Grows WallC's eye box for float error beyond the look direction's angular tolerance. */
    private static final double BEAM_SLACK = 1.0e-3D;
    /** Angular difference between accurate sine implementations rounded to float (a few float ulps), rounded up. */
    private static final double TRIG_ROUNDING_RAD = 1.0e-6D;

    /** An attack whose wall stood on one drain, waiting for the drain that confirms it. Main thread only. */
    private static final class Pending {
        final Query query;
        /** WallA: the walls for each target candidate; null for WallC. */
        final WallGeometry.Proof[] proofs;
        /** WallC: the look direction of each proof in {@link #beamProofs}; null for WallA. */
        final double[][] beamDirs;
        final WallGeometry.Proof[] beamProofs;
        /** WallC: the eye box the beams start from. */
        final double[] beamEye;
        /** The mark queued on the drain after the first proof, or 0 until then. */
        long mark;

        Pending(Query query, WallGeometry.Proof[] proofs) {
            this.query = query;
            this.proofs = proofs;
            this.beamDirs = null;
            this.beamProofs = null;
            this.beamEye = null;
        }

        Pending(Query query, double[] beamEye, double[][] beamDirs, WallGeometry.Proof[] beamProofs) {
            this.query = query;
            this.proofs = null;
            this.beamEye = beamEye;
            this.beamDirs = beamDirs;
            this.beamProofs = beamProofs;
        }

        CheckType type() {
            return proofs != null ? CheckType.WALL_A : CheckType.WALL_C;
        }
    }

    private static final class Query {
        final long nanos;
        final int targetId;
        final double[] eye;
        final double[][] targets;
        /** Unit look directions the client may have aimed along. */
        final double[][] looks;
        final double reach;
        final long ackedSequence;
        final boolean creative;
        final UUID player;
        final String name;
        final long pingNanos;

        Query(long nanos, int targetId, double[] eye, double[][] targets, double[][] looks, double reach,
              long ackedSequence, boolean creative, UUID player, String name, long pingNanos) {
            this.nanos = nanos;
            this.targetId = targetId;
            this.eye = eye;
            this.targets = targets;
            this.looks = looks;
            this.reach = reach;
            this.ackedSequence = ackedSequence;
            this.creative = creative;
            this.player = player;
            this.name = name;
            this.pingNanos = pingNanos;
        }
    }

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final CameraWatch camera;
    private final SubCheck check = new SubCheck(CheckType.WALL_A);
    private final SubCheck beamCheck = new SubCheck(CheckType.WALL_C);
    private final ConcurrentLinkedQueue<Query> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    private final ArrayDeque<Pending> proven = new ArrayDeque<>();
    private final Aabb box = new Aabb();
    private final Vec3 look = new Vec3();
    private final BlockCache cache = new BlockCache();
    /** Arrival time of the last tick in which a server-set rotation (teleport, respawn) may have been applied. */
    private volatile long lastForcedNanos = NEVER;
    // The previous tick-ending flying packet (network thread).
    private long ackedAtLastTick;
    private boolean spectatorAtLastTick;
    private long judged;
    private long beamJudged;

    /** For a client whose camera is never moved (tests: no camera packets). */
    public WallChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, new CameraWatch());
    }

    public WallChecks(Supplier<CheckConfig> config, ViolationSink sink, CameraWatch camera) {
        this.config = config;
        this.sink = sink;
        this.camera = camera;
    }

    // ---- network thread ---------------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.rotationForcedThisTick()) {
            lastForcedNanos = nanos;
        }
        ackedAtLastTick = player.latency().ackedSequence();
        spectatorAtLastTick = player.gameMode().possibly(GameModeTracker.SPECTATOR);
    }

    /** Called for the attacks of a tick before the tick listeners, so the "last tick" fields are the previous one's. */
    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        if (a.status != AttackResult.Status.OK || a.spectatorPossible || spectatorAtLastTick
                || camera.awaySince(ackedAtLastTick) || near(a.arrivalNanos, lastForcedNanos)
                || !(config.get().get(CheckType.WALL_A).enabled || config.get().get(CheckType.WALL_C).enabled)
                || queued.get() >= MAX_QUEUED) {
            return;
        }
        TrackedPlayer target = player.entities().get(a.targetId);
        if (target == null) {
            return;
        }
        double[] eye = eyeBox(player.self());
        double[][] targets = targetBoxes(target, box);
        queue.add(new Query(a.arrivalNanos, a.targetId, eye, targets, looks(a), a.reachLimit,
                a.ackedSequenceAtArrival, a.reachLimit != AttackResult.SURVIVAL_REACH, player.uuid(), player.name(),
                player.latency().medianRttNanos()));
        queued.incrementAndGet();
    }

    /**
     * The distinct look directions of {@link AttackGeometry}'s rotation candidates (every yaw with every pitch), each
     * through every trig implementation a client may use (vanilla table, OptiFine Fast Math, accurate sine): Fast Math
     * differs from the vanilla table by up to 3.2E-3 rad.
     */
    private double[][] looks(AttackResult a) {
        float[] yaws = {a.prevYaw, a.curYaw, a.tickYaw};
        float[] pitches = {a.curPitch, a.prevPitch, a.tickPitch};
        ArrayList<double[]> out = new ArrayList<>(27);
        for (float yaw : yaws) {
            for (float pitch : pitches) {
                for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                    LookVector.variant(trig, yaw, pitch, look);
                    double[] d = {look.x, look.y, look.z};
                    boolean known = false;
                    for (double[] o : out) {
                        known |= o[0] == d[0] && o[1] == d[1] && o[2] == d[2];
                    }
                    if (!known) {
                        out.add(d);
                    }
                }
            }
        }
        return out.toArray(new double[0][]);
    }

    /**
     * Every point the attacker's eye could have been at for the mouse-over: the last reported position (within the
     * omission radius if the packet left it out) at both eye heights while sneaking may have changed.
     */
    public static double[] eyeBox(SelfState self) {
        return eyeBox(self, self.positionExact());
    }

    /** As {@link #eyeBox(SelfState)}, with the last reported position taken as exact if {@code exact}. */
    static double[] eyeBox(SelfState self, boolean exact) {
        double slack = (exact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + EYE_SLACK;
        boolean sneakUncertain = self.sneakChangedWithin(1);
        double lowEye = sneakUncertain || self.sneaking() ? SelfState.EYE_HEIGHT_SNEAKING : SelfState.EYE_HEIGHT;
        double highEye = sneakUncertain || !self.sneaking() ? SelfState.EYE_HEIGHT : SelfState.EYE_HEIGHT_SNEAKING;
        return new double[]{self.x() - slack, self.y() + lowEye - slack, self.z() - slack,
                self.x() + slack, self.y() + highEye + slack, self.z() + slack};
    }

    /** Each candidate box at which the client may have shown {@code target}, grown by the collision border. */
    static double[][] targetBoxes(TrackedPlayer target, Aabb scratch) {
        int n = target.branchCount();
        double[][] targets = new double[n][];
        for (int c = 0; c < n; c++) {
            target.branchBox(c, scratch).expand(target.branchRadius(c) + Aabb.COLLISION_BORDER
                    + AttackGeometry.NUMERIC_SLACK);
            targets[c] = new double[]{scratch.minX, scratch.minY, scratch.minZ, scratch.maxX, scratch.maxY,
                    scratch.maxZ};
        }
        return targets;
    }

    // ---- main thread ------------------------------------------------------------------------------------------------

    /**
     * Judges every captured attack that is at least {@link #SETTLE_NANOS} old at {@code now}. Call from the thread
     * that may read {@code blocks}, once per server tick, right after queueing {@code mark} on the player's network
     * thread behind everything written to the player so far; marks count up from 1, and {@code markDone} is the last
     * one that has run there. {@code serverTeleportNanos} is the platform's own time of the player's last teleport,
     * respawn or world change ({@link #NEVER} if none); attacks within {@link #GRACE_NANOS} of it, before or after,
     * are dropped.
     */
    public void drain(BlockView blocks, long now, long serverTeleportNanos, long mark, long markDone) {
        CheckSettings s = config.get().get(CheckType.WALL_A);
        CheckSettings sc = config.get().get(CheckType.WALL_C);
        for (Iterator<Pending> it = proven.iterator(); it.hasNext(); ) {
            Pending p = it.next();
            CheckSettings ps = p.proofs != null ? s : sc;
            if (p.mark == 0) {
                // The server handed every block change made before the first proof to the network at the end of that
                // tick, so before this mark.
                p.mark = mark;
            }
            if (!ps.enabled || near(p.query.nanos, serverTeleportNanos) || near(p.query.nanos, lastForcedNanos)
                    || now - p.query.nanos >= GRACE_NANOS) {
                // Disabled, teleported since, or the network thread is too far behind to tell: not judged.
                it.remove();
                continue;
            }
            if (markDone >= p.mark) {
                it.remove();
                confirm(ps, p, blocks);
            }
        }
        Query q;
        while ((q = queue.peek()) != null && now - q.nanos >= SETTLE_NANOS) {
            queue.poll();
            queued.decrementAndGet();
            if (near(q.nanos, serverTeleportNanos) || near(q.nanos, lastForcedNanos)) {
                continue;
            }
            judge(s, sc, q, blocks);
        }
    }

    /**
     * True if attacks wait for {@link #drain}; lets the platform skip players with nothing to judge. Main thread
     * only.
     */
    public boolean hasQueued() {
        return queued.get() > 0 || !proven.isEmpty();
    }

    /** True if {@code event} happened less than {@link #GRACE_NANOS} before {@code nanos}, or at any time after it. */
    private static boolean near(long nanos, long event) {
        return event != NEVER && nanos - event < GRACE_NANOS;
    }

    /** Drops captured attacks that were not judged yet (world change, quit). Main thread only. */
    public void clear() {
        while (queue.poll() != null) {
            queued.decrementAndGet();
        }
        proven.clear();
    }

    /** First look: passes the attack, or holds it for {@link #confirm} on a later drain. */
    private void judge(CheckSettings s, CheckSettings sc, Query q, BlockView blocks) {
        BlockView cached = cache.reset(blocks);
        if (s.enabled) {
            WallGeometry.Proof[] proofs = wallProofs(q, cached);
            if (proofs != null) {
                if (proven.size() < MAX_QUEUED) {
                    proven.add(new Pending(q, proofs));
                }
                // WallA's failure covers WallC.
                return;
            }
            judged++;
            check.pass(s);
        }
        if (sc.enabled) {
            beamJudge(sc, q, cached);
        }
    }

    /** WallA's walls for every target candidate, or null if some candidate is not hidden. */
    private static WallGeometry.Proof[] wallProofs(Query q, BlockView cached) {
        WallGeometry.Proof[] proofs = new WallGeometry.Proof[q.targets.length];
        for (int c = 0; c < proofs.length; c++) {
            double[] target = q.targets[c];
            if (q.creative && WallGeometry.maxDistance(q.eye, target) >= CREATIVE_BLOCK_REACH) {
                // The client's block trace may have ended before the wall.
                return null;
            }
            proofs[c] = WallGeometry.prove(q.eye, target,
                    (eye, part) -> WallGeometry.blockingPlane(eye, part, cached, q.ackedSequence), true);
            if (proofs[c] == null) {
                return null;
            }
        }
        return proofs;
    }

    /**
     * WallC: every look direction and target candidate whose rays reach the target within reach needs its own proof.
     * Not judged if no ray reaches the target (ReachA/HitboxA's attack).
     */
    private void beamJudge(CheckSettings sc, Query q, BlockView cached) {
        double far = 0.0D;
        for (double[] target : q.targets) {
            far = Math.max(far, WallGeometry.maxDistance(q.eye, target));
        }
        // Every trig implementation is tried exactly (looks); what is left is float rounding of other accurate sines:
        // along a ray an angular error moves the point by at most the angle times the distance, which growing the eye
        // box covers.
        double slack = TRIG_ROUNDING_RAD * far + BEAM_SLACK;
        double[] eye = q.eye.clone();
        for (int a = 0; a < 3; a++) {
            eye[a] -= slack;
            eye[a + 3] += slack;
        }
        ArrayList<double[]> dirs = new ArrayList<>();
        ArrayList<WallGeometry.Proof> proofs = new ArrayList<>();
        for (double[] dir : q.looks) {
            for (double[] target : q.targets) {
                if (!reaches(eye, target, dir, q.reach + AttackGeometry.NUMERIC_SLACK)) {
                    continue;
                }
                if (q.creative && WallGeometry.maxDistance(eye, target) >= CREATIVE_BLOCK_REACH) {
                    beamJudged++;
                    beamCheck.pass(sc);
                    return;
                }
                WallGeometry.Proof proof = WallGeometry.prove(eye, target,
                        (e, part) -> BeamGeometry.blockingPlane(e, part, dir, cached, q.ackedSequence), true);
                if (proof == null) {
                    beamJudged++;
                    beamCheck.pass(sc);
                    return;
                }
                dirs.add(dir);
                proofs.add(proof);
            }
        }
        if (dirs.isEmpty()) {
            return;
        }
        if (proven.size() < MAX_QUEUED) {
            proven.add(new Pending(q, eye, dirs.toArray(new double[0][]),
                    proofs.toArray(new WallGeometry.Proof[0])));
        }
    }

    /** True if some ray along {@code dir} from {@code eye} enters {@code target} within {@code reach}. */
    private boolean reaches(double[] eye, double[] target, double[] dir, double reach) {
        // From the eye box's centre into the target grown by the eye box's half size (their Minkowski sum).
        double hx = (eye[3] - eye[0]) * 0.5D;
        double hy = (eye[4] - eye[1]) * 0.5D;
        double hz = (eye[5] - eye[2]) * 0.5D;
        box.set(target[0] - hx, target[1] - hy, target[2] - hz, target[3] + hx, target[4] + hy, target[5] + hz);
        return Intersections.rayEntryDistance(eye[0] + hx, eye[1] + hy, eye[2] + hz, dir[0], dir[1], dir[2], box)
                <= reach;
    }

    /** Fails the attack if every wall of its proof still stands, with every block change before the proof known. */
    private void confirm(CheckSettings s, Pending p, BlockView blocks) {
        Query q = p.query;
        BlockView cached = cache.reset(blocks);
        if (p.proofs == null) {
            beamJudged++;
            for (int i = 0; i < p.beamProofs.length; i++) {
                if (!BeamGeometry.holds(p.beamEye, p.beamProofs[i], p.beamDirs[i], cached, q.ackedSequence)) {
                    beamCheck.pass(s);
                    return;
                }
            }
            WallGeometry.Proof last = p.beamProofs[p.beamProofs.length - 1];
            beamCheck.fail(q.player, q.name, q.pingNanos, s, sink, 1.0D, String.format(
                    "attack #%d through a solid wall along the look: every ray of %d look direction%s that reaches "
                            + "the target first crosses the full blocks at %s",
                    q.targetId, p.beamDirs.length, p.beamDirs.length == 1 ? "" : "s",
                    WallGeometry.describe(last.codes[0])));
            return;
        }
        judged++;
        for (WallGeometry.Proof proof : p.proofs) {
            if (!WallGeometry.holds(q.eye, proof, cached, q.ackedSequence)) {
                check.pass(s);
                return;
            }
        }
        WallGeometry.Proof last = p.proofs[p.proofs.length - 1];
        check.fail(q.player, q.name, q.pingNanos, s, sink, 1.0D, String.format(
                "attack #%d through a solid wall: every line of sight crosses the full blocks at %s%s",
                q.targetId, WallGeometry.describe(last.codes[0]),
                last.size > 1 ? " and " + (last.size - 1) + " more planes" : ""));
    }

    /** Calls passed on to the platform's block view (after the per-attack cache). */
    public long blockLookups() {
        return cache.lookups();
    }

    // ---- counters (main thread) -------------------------------------------------------------------------------------

    public double buffer() {
        return check.buffer();
    }

    /** Failures that left the buffer at or above the threshold (confirmed violations). */
    public int violations() {
        return check.violations();
    }

    public long failures() {
        return check.failures();
    }

    public long judged() {
        return judged;
    }

    // WallC

    public double beamBuffer() {
        return beamCheck.buffer();
    }

    public int beamViolations() {
        return beamCheck.violations();
    }

    public long beamFailures() {
        return beamCheck.failures();
    }

    public long beamJudged() {
        return beamJudged;
    }
}
