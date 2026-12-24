package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.SwimPose;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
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
 * {@link #GRACE_NANOS} of a respawn, join or world change (the client builds a new world, and the platform reads the
 * player's current one). A teleport within the world needs no grace: {@link BlockSync} counts a chunk the client has
 * not processed, or got less than its window ago, as no wall, and an attack while a teleport is unanswered was aimed
 * from where the client reported itself (it answers the teleport before any later attack), or is left to BacktrackE
 * when the answer is held back. A server-set rotation needs none either: WallA holds for every rotation, and WallC tries the rotation
 * before a teleport answer as HitboxA does.
 *
 * <p>WallC judges the attacks WallA passes (or all, with WallA off) with the look directions the client may have aimed
 * along ({@link AttackGeometry}'s rotation candidates): for every direction and target candidate whose rays from the
 * eye box reach the target within reach, every ray must hit full blocks first ({@link BlockWalls}). A target that
 * peeks over the edge of a wall passes WallA, which considers every rotation, but fails WallC when the client aimed
 * through the wall at it. It is confirmed on a later drain like WallA.
 *
 * <p>WallD judges the attacks WallA and WallC pass (or all, with them off) with the same two proofs, rotation-free and
 * along the look, through a view that also counts blocks the 1.8.9 ray stops on although they are not full cubes:
 * slabs, stairs, fences, panes, walls, gates, doors, trapdoors, signs, plants, cobwebs ({@link RayShapes}). It is
 * confirmed on a later drain like WallA and does not refuse hits.
 *
 * <p>Hit gate ({@link #refuseHit}): with server-side hit validation the platform asks, as the server applies a hit,
 * whether WallA's or WallC's proof holds for it right now, and refuses the hit (no damage, no knockback) if so.
 */
public final class WallChecks extends CheckFamily implements AttackListener, PlayerContext.TickListener {

    /**
     * Attacks this close to a respawn, join or world change are not judged; captured attacks older than this are
     * dropped.
     */
    public static final long GRACE_NANOS = 3_000_000_000L;
    /** Captured attacks are judged no earlier than this after they arrived. */
    public static final long SETTLE_NANOS = 100_000_000L;
    /** "No such event yet" for {@link #drain}'s {@code newWorldNanos}. */
    public static final long NEVER = Long.MIN_VALUE;
    /**
     * How far 1.8.9 traces blocks for the mouse-over in creative ({@code PlayerControllerMP.getBlockReachDistance}).
     * Survival's 4.5 lies beyond its 3.0 entity reach, so there every wall in front of a reachable target counts.
     */
    static final double CREATIVE_BLOCK_REACH = 5.0D;
    private static final int MAX_QUEUED = 64;
    private static final double EYE_SLACK = 1.0e-3D;

    /** An attack whose wall stood on one drain, waiting for the drain that confirms it. Main thread only. */
    private static final class Pending {
        /** WallA, WallC or WallD (WallD's proofs count ray shapes: {@link BlockCache#shapes}). */
        final CheckType type;
        final Query query;
        /** The eye box of the proofs. */
        final double[] eye;
        /** The look direction of each proof, or null for rotation-free ones (one per target candidate). */
        final double[][] dirs;
        final WallGeometry.Proof[] proofs;
        /** The mark queued on the drain after the first proof, or 0 until then. */
        long mark;

        Pending(CheckType type, Query query, double[] eye, double[][] dirs, WallGeometry.Proof[] proofs) {
            this.type = type;
            this.query = query;
            this.eye = eye;
            this.dirs = dirs;
            this.proofs = proofs;
        }
    }

    private static final class Query {
        final long nanos;
        final int targetId;
        final double[] eye;
        /**
         * The bottom of the eye box in the lowest pose, or NaN if {@link #eye} covers every pose: {@link #eye} has the ones
         * the client's packets say, and an attack it proves is judged again with {@link #lowered} if {@link LowPose}
         * allows it for the feet at {@code feetY}, {@code slack} off.
         */
        final double lowEye;
        final double feetY;
        final double slack;
        final boolean maySwim;
        final double[][] targets;
        /** Unit look directions the client may have aimed along. */
        final double[][] looks;
        final double reach;
        final long ackedSequence;
        final boolean creative;
        final UUID player;
        final String name;
        final long pingNanos;

        Query(PlayerContext player, AttackResult a, double[] eye, double lowEye, double[][] targets, double[][] looks) {
            this.nanos = a.arrivalNanos;
            this.targetId = a.targetId;
            this.eye = eye;
            this.lowEye = lowEye;
            this.feetY = a.eyeY;
            this.slack = a.eyeSlack;
            this.maySwim = a.maySwim;
            this.targets = targets;
            this.looks = looks;
            this.reach = a.lookLimit();
            this.ackedSequence = a.ackedSequenceAtArrival;
            this.creative = a.reachLimit != AttackResult.SURVIVAL_REACH;
            this.player = player.uuid();
            this.name = player.name();
            this.pingNanos = player.latency().medianRttNanos();
        }

        /** {@link #lowered}. */
        private Query(Query q) {
            this.nanos = q.nanos;
            this.targetId = q.targetId;
            this.eye = q.eye.clone();
            this.eye[1] = Math.min(q.eye[1], q.lowEye);
            this.lowEye = Double.NaN;
            this.feetY = q.feetY;
            this.slack = q.slack;
            this.maySwim = q.maySwim;
            this.targets = q.targets;
            this.looks = q.looks;
            this.reach = q.reach;
            this.ackedSequence = q.ackedSequence;
            this.creative = q.creative;
            this.player = q.player;
            this.name = q.name;
            this.pingNanos = q.pingNanos;
        }

        /** The same attack with the lowest pose among the ones the client may have picked from. */
        Query lowered() {
            return Double.isNaN(lowEye) ? this : new Query(this);
        }

        /** True if the client may have picked from a lower pose than {@link #eye} covers. */
        boolean mayLie(BlockView blocks) {
            return !Double.isNaN(lowEye) && LowPose.lowest(blocks, (eye[0] + eye[3]) * 0.5D, feetY,
                    (eye[2] + eye[5]) * 0.5D, maySwim, slack, ackedSequence) != SwimPose.OWN;
        }
    }

    /**
     * Attacks the hit gate remembers (a ring); more than the server receives in {@link #GATE_WINDOW_NANOS} (16 attacks
     * per client tick at most, 128 a second for 64). One overwritten within the window opens the gate (see
     * {@link #refuseHit}).
     */
    static final int GATE_SIZE = 64;
    /**
     * The hit gate judges a hit with every attack on its target that arrived this recently: the server processes an
     * attack on its main thread a tick or so after the network thread released it, and cannot tell which one it is.
     */
    public static final long GATE_WINDOW_NANOS = 500_000_000L;
    /** {@link #refuseHit}: the hit may land. */
    public static final int GATE_ALLOW = 0;
    /** {@link #refuseHit}: a wall hides the whole target from every eye point (WallA's proof). */
    public static final int GATE_WALL = 1;
    /** {@link #refuseHit}: every ray along the client's look that reaches the target hits a wall first (WallC). */
    public static final int GATE_AIM = 2;

    private final CameraWatch camera;
    private final ConcurrentLinkedQueue<Query> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    private final ArrayDeque<Pending> proven = new ArrayDeque<>();
    /** Network thread scratch. */
    private final Aabb box = new Aabb();
    /** Main thread scratch. */
    private final Aabb beamBox = new Aabb();
    private final BlockCache cache = new BlockCache();
    // The previous tick-ending flying packet (network thread).
    private long ackedAtLastTick;
    private boolean spectatorAtLastTick;
    /** Main thread, by {@link #index}. */
    private final long[] judged = new long[3];
    // Hit gate: network thread writes, main thread reads, both under gateLock.
    private final Object gateLock = new Object();
    private final boolean[] gateUsed = new boolean[GATE_SIZE];
    private final int[] gateTargets = new int[GATE_SIZE];
    private final long[] gateNanos = new long[GATE_SIZE];
    private final Query[] gateQueries = new Query[GATE_SIZE];
    private int gateNext;
    /** Arrival time of the latest attack overwritten in the ring ({@link #NEVER} if none). */
    private long gateLostNanos = NEVER;
    /** Main thread scratch for {@link #refuseHit}. */
    private final Query[] gateScratch = new Query[GATE_SIZE];
    /** Network thread scratch. */
    private final AttackLooks looks = new AttackLooks();
    /** Main thread scratch of {@link #prove}: its proofs, the look direction of each (WallC), and the eye box. */
    private final ArrayList<WallGeometry.Proof> proofs = new ArrayList<>();
    private final ArrayList<double[]> proofDirs = new ArrayList<>();
    private final double[] beamEye = new double[6];
    private final WallGeometry.Scratch splits = new WallGeometry.Scratch();
    private final BlockWalls walls = new BlockWalls();

    /** For a client whose camera is never moved (tests: no camera packets). */
    public WallChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, new CameraWatch());
    }

    public WallChecks(Supplier<CheckConfig> config, ViolationSink sink, CameraWatch camera) {
        super(config, sink, CheckType.WALL_A, CheckType.WALL_C, CheckType.WALL_D);
        this.camera = camera;
    }

    // ---- network thread ---------------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        ackedAtLastTick = player.latency().ackedSequence();
        spectatorAtLastTick = player.gameMode().possibly(GameModeTracker.SPECTATOR);
    }

    /** Called for the attacks of a tick before the tick listeners, so the "last tick" fields are the previous one's. */
    @Override
    public void onAttack(PlayerContext player, AttackResult a) {
        Query q = capture(player, a);
        if (q != null && queued.get() < MAX_QUEUED) {
            queue.add(q);
            queued.incrementAndGet();
        }
        // Every attack, judgeable or not: an attack without a query keeps the hit gate open for its target.
        remember(a.targetId, a.arrivalNanos, q);
    }

    /** The attack's query, or null if WallA, WallC and WallD would not judge it. */
    private Query capture(PlayerContext player, AttackResult a) {
        if (a.status != AttackResult.Status.OK || a.spectatorPossible || spectatorAtLastTick
                || camera.awaySince(ackedAtLastTick)
                || !(settings(CheckType.WALL_A).enabled || settings(CheckType.WALL_C).enabled
                || settings(CheckType.WALL_D).enabled)) {
            return null;
        }
        TrackedPlayer target = player.entities().get(a.targetId);
        if (target == null) {
            return null;
        }
        double[] eye = eyeBox(a, a.eyeSlack, new double[6]);
        double lowEye = Double.NaN;
        if (a.eyeLowest < a.eyeLow || a.maySwim) {
            eye[1] = a.eyeY + a.eyeLowUpright - a.eyeSlack - EYE_SLACK;
            lowEye = a.eyeY + a.eyeLowest - a.eyeSlack - EYE_SLACK;
        }
        double[][] targets = targetBoxes(target, box, a.targetBorder());
        if (!withinReach(eye, targets)) {
            // Beyond every reach (ReachA's attack, refused by hit validation): the proofs walk the block layers between
            // eye and target, so a far position the client claims would cost unbounded main-thread work.
            return null;
        }
        looks.fill(a);
        return new Query(player, a, eye, lowEye, targets, looks.copy());
    }

    /** Network thread: attack on {@code targetId} may reach the server now ({@code q} null: not judgeable). */
    private void remember(int targetId, long nanos, Query q) {
        synchronized (gateLock) {
            int i = gateNext;
            gateNext = (i + 1) & (GATE_SIZE - 1);
            if (gateUsed[i] && (gateLostNanos == NEVER || gateNanos[i] - gateLostNanos > 0)) {
                gateLostNanos = gateNanos[i];
            }
            gateUsed[i] = true;
            gateTargets[i] = targetId;
            gateNanos[i] = nanos;
            gateQueries[i] = q;
        }
    }

    /**
     * Largest gap between the eye box and a target candidate that is judged: creative's entity reach plus a block. A
     * hit from further away lands on no candidate, and the work per judged attack stays bounded.
     */
    static final double MAX_JUDGED_GAP = AttackResult.CREATIVE_REACH + 1.0D;

    /** True if every candidate box lies within {@link #MAX_JUDGED_GAP} of the eye box (false for non-finite ones). */
    static boolean withinReach(double[] eye, double[][] targets) {
        for (double[] t : targets) {
            double gx = Math.max(0.0D, Math.max(t[0] - eye[3], eye[0] - t[3]));
            double gy = Math.max(0.0D, Math.max(t[1] - eye[4], eye[1] - t[4]));
            double gz = Math.max(0.0D, Math.max(t[2] - eye[5], eye[2] - t[5]));
            if (!(gx * gx + gy * gy + gz * gz <= MAX_JUDGED_GAP * MAX_JUDGED_GAP)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Every point the attacker's eye could have been at for the mouse-over: the last reported position (within the
     * omission radius if the packet left it out) at both eye heights while sneaking may have changed.
     */
    public static double[] eyeBox(SelfState self) {
        return eyeBox(self, self.positionExact());
    }

    private static double[] eyeBox(SelfState self, boolean exact) {
        double slack = (exact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + EYE_SLACK;
        boolean sneakUncertain = self.eyeHeightUncertain();
        double lowEye = sneakUncertain || self.sneaking() ? SelfState.EYE_HEIGHT_SNEAKING : SelfState.EYE_HEIGHT;
        double highEye = sneakUncertain || !self.sneaking() ? SelfState.EYE_HEIGHT : SelfState.EYE_HEIGHT_SNEAKING;
        return new double[]{self.baseX() - slack, self.baseY() + lowEye - slack, self.baseZ() - slack,
                self.baseX() + slack, self.baseY() + highEye + slack, self.baseZ() + slack};
    }

    /**
     * Every point the attacker's eye could have been at for {@code a}'s mouse-over, as the attack geometry took them
     * (the release's eye heights and movement threshold), written into {@code out} (min x, y, z, max x, y, z).
     * {@code omission} is {@link AttackResult#eyeSlack}, or 0 to take the reported position as exact.
     */
    public static double[] eyeBox(AttackResult a, double omission, double[] out) {
        double slack = omission + EYE_SLACK;
        out[0] = a.eyeX - slack;
        out[1] = a.eyeY + a.eyeLow - slack;
        out[2] = a.eyeZ - slack;
        out[3] = a.eyeX + slack;
        out[4] = a.eyeY + a.eyeHigh + slack;
        out[5] = a.eyeZ + slack;
        return out;
    }

    /** Each candidate box at which the client may have shown {@code target}, grown by its release's pick border. */
    public static double[][] targetBoxes(TrackedPlayer target, Aabb scratch, double border) {
        return targetBoxes(target, scratch, border, new double[target.branchCount() + 1][][]);
    }

    /**
     * As {@link #targetBoxes(TrackedPlayer, Aabb, double)}, into arrays reused per candidate count: {@code bySize} has
     * {@link TrackedPlayer#MAX_BRANCHES} + 1 slots and is filled on first use of each count.
     */
    static double[][] targetBoxes(TrackedPlayer target, Aabb scratch, double border, double[][][] bySize) {
        int n = target.branchCount();
        double[][] targets = bySize[n];
        if (targets == null) {
            targets = new double[n][6];
            bySize[n] = targets;
        }
        for (int c = 0; c < n; c++) {
            target.branchBox(c, scratch).expand(target.branchRadius(c) + border + AttackGeometry.NUMERIC_SLACK);
            double[] t = targets[c];
            t[0] = scratch.minX;
            t[1] = scratch.minY;
            t[2] = scratch.minZ;
            t[3] = scratch.maxX;
            t[4] = scratch.maxY;
            t[5] = scratch.maxZ;
        }
        return targets;
    }

    // ---- main thread ------------------------------------------------------------------------------------------------

    /**
     * Judges every captured attack that is at least {@link #SETTLE_NANOS} old at {@code now}. Call from the thread
     * that may read {@code blocks}, once per server tick, right after queueing {@code mark} on the player's network
     * thread behind everything written to the player so far; marks count up from 1, and {@code markDone} is the last
     * one that has run there. {@code newWorldNanos} is the platform's own time of the player's last respawn, join or
     * world change ({@link #NEVER} if none); attacks within {@link #GRACE_NANOS} of it, before or after, are dropped.
     */
    public void drain(BlockView blocks, long now, long newWorldNanos, long mark, long markDone) {
        for (Iterator<Pending> it = proven.iterator(); it.hasNext(); ) {
            Pending p = it.next();
            if (p.mark == 0) {
                // The server handed every block change made before the first proof to the network at the end of that
                // tick, so before this mark.
                p.mark = mark;
            }
            if (!settings(p.type).enabled || near(p.query.nanos, newWorldNanos) || now - p.query.nanos >= GRACE_NANOS) {
                // Disabled, a new world since, or the network thread is too far behind to tell: not judged.
                it.remove();
                continue;
            }
            if (markDone >= p.mark) {
                it.remove();
                confirm(p, blocks);
            }
        }
        Query q;
        while ((q = queue.peek()) != null && now - q.nanos >= SETTLE_NANOS) {
            queue.poll();
            queued.decrementAndGet();
            if (near(q.nanos, newWorldNanos)) {
                continue;
            }
            judge(q, blocks);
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

    /**
     * Hit gate for server-side hit validation: the server is processing a hit of this player on {@code targetId} now
     * (call from the thread that may read {@code blocks}, as the server applies the hit). The network thread released
     * the attack only after {@link #onAttack} saw it, so its query is among the ones remembered; which one the server
     * holds is not known, so every attack on that target in the last {@link #GATE_WINDOW_NANOS} is judged, and the
     * hit is refused only if each of them is: proven hidden by WallA's walls (with WallA enabled) or, along every look
     * that reaches the target, by WallC's (with WallC enabled). Any attack that cannot be judged, or no attack at all,
     * lets the hit land, and so does an attack the ring overwrote within the window (it may have been that one).
     * Unlike {@link #drain}, the wall is not confirmed on a later tick: the hit is decided now. {@code newWorldNanos}
     * as for {@link #drain}.
     *
     * @return {@link #GATE_ALLOW}, {@link #GATE_WALL} or {@link #GATE_AIM}
     */
    public int refuseHit(int targetId, BlockView blocks, long now, long newWorldNanos) {
        int n = 0;
        synchronized (gateLock) {
            if (gateLostNanos != NEVER && now - gateLostNanos <= GATE_WINDOW_NANOS) {
                return GATE_ALLOW;
            }
            for (int i = 0; i < GATE_SIZE; i++) {
                if (!gateUsed[i] || gateTargets[i] != targetId || now - gateNanos[i] > GATE_WINDOW_NANOS) {
                    continue;
                }
                Query q = gateQueries[i];
                if (q == null) {
                    return GATE_ALLOW;
                }
                gateScratch[n++] = q;
            }
        }
        if (n == 0) {
            return GATE_ALLOW;
        }
        boolean lines = settings(CheckType.WALL_A).enabled;
        boolean aimed = settings(CheckType.WALL_C).enabled;
        int verdict = GATE_WALL;
        try {
            for (int i = 0; i < n; i++) {
                Query q = gateScratch[i].lowered();
                if (near(q.nanos, newWorldNanos)) {
                    return GATE_ALLOW;
                }
                BlockView cached = cache.reset(blocks);
                if (lines && prove(q, cached, false) == PROVEN) {
                    continue;
                }
                if (!aimed || prove(q, cached, true) != PROVEN) {
                    return GATE_ALLOW;
                }
                verdict = GATE_AIM;
            }
        } finally {
            Arrays.fill(gateScratch, 0, n, null);
            dropProofs();
        }
        return verdict;
    }

    /** First look: passes the attack, or holds it for {@link #confirm} on a later drain. */
    private void judge(Query q, BlockView blocks) {
        BlockCache cached = cache.reset(blocks);
        // One rule's failure covers the ones after it.
        boolean held = false;
        if (settings(CheckType.WALL_A).enabled) {
            if (prove(q, cached, false) == PROVEN && q.mayLie(cached)) {
                q = q.lowered();
                prove(q, cached, false);
            }
            held = settle(CheckType.WALL_A, q, false);
        }
        if (!held && settings(CheckType.WALL_C).enabled) {
            held = aimed(CheckType.WALL_C, q, cached);
        }
        if (!held && settings(CheckType.WALL_D).enabled && cached.shapes(true).shapes()) {
            // WallA's and WallC's proofs again, with the blocks' ray shapes counted too; full cubes stay cached.
            if (prove(q, cached, false) == PROVEN && q.mayLie(cached)) {
                q = q.lowered();
                prove(q, cached, false);
            }
            if (result == PROVEN) {
                settle(CheckType.WALL_D, q, false);
            } else {
                aimed(CheckType.WALL_D, q, cached);
            }
        }
        dropProofs();
    }

    /** {@link #settle} of the proofs along the look; from the lowest pose where the client may have had it. */
    private boolean aimed(CheckType type, Query q, BlockView view) {
        if (prove(q, view, true) == PROVEN && q.mayLie(view)) {
            q = q.lowered();
            prove(q, view, true);
        }
        return settle(type, q, true);
    }

    /** Holds the attack for {@link #confirm} if {@link #prove} just proved it (true), else passes {@code type}. */
    private boolean settle(CheckType type, Query q, boolean aimed) {
        if (result == PROVEN) {
            if (proven.size() < MAX_QUEUED) {
                proven.add(new Pending(type, q, aimed ? beamEye.clone() : q.eye,
                        aimed ? proofDirs.toArray(new double[0][]) : null, proofs.toArray(new WallGeometry.Proof[0])));
            }
            return true;
        }
        if (result == OPEN || type != CheckType.WALL_C) {
            pass(type);
        }
        return false;
    }

    private void pass(CheckType type) {
        judged[index(type)]++;
        sub(type).pass(settings(type));
    }

    /** Lets the last attack's proofs go: up to 32 candidates times 64 parts a look, else held until the next attack. */
    private void dropProofs() {
        proofs.clear();
        proofDirs.clear();
    }

    /** No look direction reaches a target candidate (ReachA's or HitboxA's attack): WallC does not judge it. */
    private static final int NOT_AIMED = 0;
    /** Some line or ray is open, or creative's block trace may end before the wall. */
    private static final int OPEN = 1;
    private static final int PROVEN = 2;
    /** What the last {@link #prove} returned. */
    private int result;

    private int prove(Query q, BlockView view, boolean aimed) {
        dropProofs();
        try {
            return result = aimed ? raysStopped(q, view) : linesStopped(q, view);
        } finally {
            walls.set(null, null, 0L);
        }
    }

    /** WallA's walls for every target candidate into {@link #proofs}. */
    private int linesStopped(Query q, BlockView view) {
        walls.set(null, view, q.ackedSequence);
        for (double[] target : q.targets) {
            if (tooFar(q, q.eye, target) || openLine(q.eye, target)) {
                return OPEN;
            }
        }
        for (double[] target : q.targets) {
            if (!stopped(q.eye, target)) {
                return OPEN;
            }
        }
        return PROVEN;
    }

    /**
     * WallC: every look direction and target candidate whose rays reach the target within reach needs its own proof,
     * into {@link #proofs} and {@link #proofDirs}, from {@link #beamEye}.
     */
    private int raysStopped(Query q, BlockView view) {
        double[] eye = AttackLooks.beamEye(q.eye, q.targets, beamEye);
        double reach = q.reach + AttackGeometry.NUMERIC_SLACK;
        for (double[] dir : q.looks) {
            walls.set(dir, view, q.ackedSequence);
            for (double[] target : q.targets) {
                if (!WallGeometry.reaches(eye, target, dir, reach, beamBox)) {
                    continue;
                }
                if (tooFar(q, eye, target) || openRay(eye, target, dir, reach) || !stopped(eye, target)) {
                    return OPEN;
                }
                proofDirs.add(dir);
            }
        }
        return proofs.isEmpty() ? NOT_AIMED : PROVEN;
    }

    private boolean stopped(double[] eye, double[] target) {
        WallGeometry.Proof proof = WallGeometry.prove(eye, target, walls, true, splits);
        return proof != null && proofs.add(proof);
    }

    /** Creative: the client's block trace may have ended before the wall. */
    private static boolean tooFar(Query q, double[] eye, double[] target) {
        return q.creative && WallGeometry.maxDistance(eye, target) >= CREATIVE_BLOCK_REACH;
    }

    /**
     * True if a line from the eye box's centre to the target's middle or near its top meets nothing the proofs count
     * ({@link BlockWalls#clear}): then no proof exists, and the search is skipped. Most attacks see their target.
     */
    private boolean openLine(double[] eye, double[] target) {
        double ex = (eye[0] + eye[3]) * 0.5D;
        double ey = (eye[1] + eye[4]) * 0.5D;
        double ez = (eye[2] + eye[5]) * 0.5D;
        double tx = (target[0] + target[3]) * 0.5D;
        double tz = (target[2] + target[5]) * 0.5D;
        return walls.clear(ex, ey, ez, tx, (target[1] + target[4]) * 0.5D, tz)
                || walls.clear(ex, ey, ez, tx, target[1] + OPEN_LINE_TOP * (target[4] - target[1]), tz);
    }

    /** Where {@link #openLine}'s second line meets the target, as a share of its height. */
    private static final double OPEN_LINE_TOP = 0.9D;

    /**
     * True if the ray along {@code dir} from the eye box's centre enters {@code target} within {@code reach} and meets
     * nothing the proofs count on the way ({@link BlockWalls#clear}): then no beam proof exists.
     */
    private boolean openRay(double[] eye, double[] target, double[] dir, double reach) {
        double ex = (eye[0] + eye[3]) * 0.5D;
        double ey = (eye[1] + eye[4]) * 0.5D;
        double ez = (eye[2] + eye[5]) * 0.5D;
        beamBox.set(target[0], target[1], target[2], target[3], target[4], target[5]);
        double t = Intersections.rayEntryDistance(ex, ey, ez, dir[0], dir[1], dir[2], beamBox);
        return t <= reach && walls.clear(ex, ey, ez, ex + dir[0] * t, ey + dir[1] * t, ez + dir[2] * t);
    }

    /** Fails the attack if every wall of its proof still stands, with every block change before the proof known. */
    private void confirm(Pending p, BlockView blocks) {
        Query q = p.query;
        boolean shaped = p.type == CheckType.WALL_D;
        BlockView cached = cache.reset(blocks).shapes(shaped);
        // Water or a block above may be known only now.
        boolean stands = !q.mayLie(cached);
        int n = p.proofs.length;
        for (int i = 0; i < n && stands; i++) {
            stands = walls.set(p.dirs == null ? null : p.dirs[i], cached, q.ackedSequence).holds(p.eye, p.proofs[i]);
        }
        walls.set(null, null, 0L);
        if (!stands) {
            pass(p.type);
            return;
        }
        judged[index(p.type)]++;
        WallGeometry.Proof last = p.proofs[n - 1];
        String through = shaped ? "blocks" : "a solid wall";
        String at = (shaped ? "blocks the 1.8.9 ray stops on" : "full blocks") + " at "
                + BlockWalls.describe(last.codes[0]);
        sub(p.type).fail(q.player, q.name, q.pingNanos, settings(p.type), sink, 1.0D, p.dirs != null
                ? "attack #" + q.targetId + " through " + through + " along the look: every ray of " + n
                + " look direction" + (n == 1 ? "" : "s") + " that reaches the target first crosses the " + at
                : "attack #" + q.targetId + " through " + through + ": every line of sight crosses the " + at
                + (last.size > 1 ? " and " + (last.size - 1) + " more planes" : ""));
    }

    /** Attacks {@code type} (WallA, WallC or WallD) judged. Main thread. */
    public long judged(CheckType type) {
        return judged[index(type)];
    }

    private static int index(CheckType type) {
        return type == CheckType.WALL_A ? 0 : type == CheckType.WALL_C ? 1 : 2;
    }
}
