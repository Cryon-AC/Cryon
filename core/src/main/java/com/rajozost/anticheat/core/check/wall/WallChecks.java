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
import com.rajozost.anticheat.core.self.ModernSelf;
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
 * {@link #GRACE_NANOS} of a respawn, join or world change (the client builds a new world, and the platform reads the
 * player's current one). A teleport within the world needs no grace: {@link BlockSync} counts a chunk the client has
 * not processed, or got less than its window ago, as no wall, and an attack while a teleport is unanswered was aimed
 * from where the client reported itself (it answers the teleport before any later attack), or is left to BacktrackE
 * when the answer is held back. A server-set rotation needs none either: WallA holds for every rotation, and WallC tries the rotation
 * before a teleport answer as HitboxA does.
 *
 * <p>WallC judges the attacks WallA passes (or all, with WallA off) with the look directions the client may have aimed
 * along ({@link AttackGeometry}'s rotation candidates): for every direction and target candidate whose rays from the
 * eye box reach the target within reach, every ray must hit full blocks first ({@link BeamGeometry}). A target that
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
public final class WallChecks implements AttackListener, PlayerContext.TickListener {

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
    /** Grows WallC's eye box for float error beyond the look direction's angular tolerance. */
    static final double BEAM_SLACK = 1.0e-3D;
    /** Of the 1.14+ client's crouching pose. */
    private static final double CROUCHING_EYE_HEIGHT = (double) 1.27F;
    /** Angular difference between accurate sine implementations rounded to float (a few float ulps), rounded up. */
    static final double TRIG_ROUNDING_RAD = 1.0e-6D;

    /** An attack whose wall stood on one drain, waiting for the drain that confirms it. Main thread only. */
    private static final class Pending {
        final Query query;
        /** WallA, WallC or WallD (WallD's proofs count ray shapes: {@link BlockCache#shapes}). */
        final CheckType type;
        /** Rotation-free: the walls for each target candidate; null for a proof along the look. */
        final WallGeometry.Proof[] proofs;
        /** Along the look: the look direction of each proof in {@link #beamProofs}; null for a rotation-free one. */
        final double[][] beamDirs;
        final WallGeometry.Proof[] beamProofs;
        /** Along the look: the eye box the beams start from. */
        final double[] beamEye;
        /** The mark queued on the drain after the first proof, or 0 until then. */
        long mark;

        Pending(CheckType type, Query query, WallGeometry.Proof[] proofs) {
            this.type = type;
            this.query = query;
            this.proofs = proofs;
            this.beamDirs = null;
            this.beamProofs = null;
            this.beamEye = null;
        }

        Pending(CheckType type, Query query, double[] beamEye, double[][] beamDirs, WallGeometry.Proof[] beamProofs) {
            this.type = type;
            this.query = query;
            this.proofs = null;
            this.beamEye = beamEye;
            this.beamDirs = beamDirs;
            this.beamProofs = beamProofs;
        }
    }

    private static final class Query {
        final long nanos;
        final int targetId;
        final double[] eye;
        final double feetY;
        /**
         * Null if {@link #eye} covers every pose. Else {@link #eye} has the upright ones, and an attack it proves is judged
         * again with {@link #lowered} if the blocks may have had the client in a lower one.
         */
        final Stance stance;
        final double[][] targets;
        /** Unit look directions the client may have aimed along, 3 numbers each ({@code x, y, z}). */
        final double[] looks;
        final double reach;
        final long ackedSequence;
        /** Of the client's tick before. */
        final long lastAcked;
        final boolean creative;
        final UUID player;
        final String name;
        final long pingNanos;

        Query(long nanos, int targetId, double[] eye, double feetY, Stance stance, double[][] targets, double[] looks,
              double reach, long ackedSequence, long lastAcked, boolean creative, UUID player, String name,
              long pingNanos) {
            this.nanos = nanos;
            this.targetId = targetId;
            this.eye = eye;
            this.feetY = feetY;
            this.stance = stance;
            this.targets = targets;
            this.looks = looks;
            this.reach = reach;
            this.ackedSequence = ackedSequence;
            this.lastAcked = lastAcked;
            this.creative = creative;
            this.player = player;
            this.name = name;
            this.pingNanos = pingNanos;
        }

        /** The same attack from other feet, in the same pose. */
        Query from(double[] feet, int at) {
            double[] moved = eye.clone();
            double x = feet[at] - (eye[0] + eye[3]) * 0.5D;
            double y = feet[at + 1] - feetY;
            double z = feet[at + 2] - (eye[2] + eye[5]) * 0.5D;
            for (int i = 0; i < 6; i += 3) {
                moved[i] += x;
                moved[i + 1] += y;
                moved[i + 2] += z;
            }
            return new Query(nanos, targetId, moved, feet[at + 1], null, targets, looks, reach, ackedSequence, lastAcked,
                    creative, player, name, pingNanos);
        }

        /** The same attack with the poses down to {@code pose} among the ones the client may have picked from. */
        Query lowered(int pose) {
            double[] all = eye.clone();
            all[1] = Math.min(all[1], stance.y - EYE_SLACK + stance.scaleLow
                    * (pose == BlockView.LYING ? AttackGeometry.SWIM_EYE_HEIGHT : CROUCHING_EYE_HEIGHT));
            if (pose == BlockView.LYING) {
                // One that is inside a block keeps the pose it had, whatever its keys say.
                all[4] = Math.max(all[4], stance.y + EYE_SLACK + stance.scale * SelfState.EYE_HEIGHT);
            }
            return new Query(nanos, targetId, all, feetY, null, targets, looks, reach, ackedSequence, lastAcked, creative,
                    player, name, pingNanos);
        }

        /** The lowest pose the client may have picked from, {@link BlockView#UPRIGHT} if {@link #eye} covers it. */
        int pose(BlockView blocks) {
            return stance == null ? BlockView.UPRIGHT : blocks.pose((eye[0] + eye[3]) * 0.5D, stance.y,
                    (eye[2] + eye[5]) * 0.5D, stance.scale, stance.swims, ackedSequence, lastAcked,
                    stance.lastNanos);
        }
    }

    /** Where a client stood whose pose its packets do not tell, and the tick that ended with it there. */
    private static final class Stance {
        /** Its feet. */
        final double y;
        /** The least and the most its box and eye height may be multiplied by. */
        final double scaleLow;
        final double scale;
        /** It may have sprinted. */
        final boolean swims;
        final long lastNanos;

        Stance(double y, double scaleLow, double scale, boolean swims, long lastNanos) {
            this.y = y;
            this.scaleLow = scaleLow;
            this.scale = scale;
            this.swims = swims;
            this.lastNanos = lastNanos;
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

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final CameraWatch camera;
    private final SubCheck check = new SubCheck(CheckType.WALL_A);
    private final SubCheck beamCheck = new SubCheck(CheckType.WALL_C);
    private final SubCheck shapeCheck = new SubCheck(CheckType.WALL_D);
    private final ConcurrentLinkedQueue<Query> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    private final ArrayDeque<Pending> proven = new ArrayDeque<>();
    /** Network thread scratch. */
    private final Aabb box = new Aabb();
    /** Main thread scratch. */
    private final Aabb beamBox = new Aabb();
    private final Vec3 look = new Vec3();
    private final BlockCache cache = new BlockCache();
    // The previous tick-ending flying packet (network thread).
    private long ackedAtLastTick;
    private long lastTickNanos;
    private boolean spectatorAtLastTick;
    private long judged;
    private long beamJudged;
    private long shapeJudged;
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
    private final ArrayList<double[]> beamDirs = new ArrayList<>();
    private final ArrayList<WallGeometry.Proof> beamProofList = new ArrayList<>();
    /** Network thread scratch for {@link #looks}: every candidate direction, 3 numbers each. */
    private final double[] lookScratch = new double[3 * 3 * 3 * LookVector.TRIG_VARIANTS];
    /** Main thread scratch: the splits of {@link WallGeometry#prove}, WallA's proofs, WallC's eye and direction. */
    private final WallGeometry.Scratch proveScratch = new WallGeometry.Scratch();
    private WallGeometry.Proof[] proofScratch = new WallGeometry.Proof[TrackedPlayer.MAX_BRANCHES];
    private final double[] beamEyeScratch = new double[6];
    private final double[] beamDir = new double[3];
    private final double[] backScratch = new double[3 * 8];
    private final WallBlocker wallBlocker = new WallBlocker();
    private final BeamBlocker beamBlocker = new BeamBlocker();

    /** WallA's blocker ({@link WallGeometry#blockingPlane}), reused: set before each proof. */
    private static final class WallBlocker implements WallGeometry.Blocker {
        BlockView blocks;
        long ackedSequence;

        @Override
        public long block(double[] eye, double[] part) {
            return WallGeometry.blockingPlane(eye, part, blocks, ackedSequence);
        }
    }

    /** WallC's blocker ({@link BeamGeometry#blockingPlane}) along {@link #dir}, reused: set before each proof. */
    private static final class BeamBlocker implements WallGeometry.Blocker {
        double[] dir;
        BlockView blocks;
        long ackedSequence;

        @Override
        public long block(double[] eye, double[] part) {
            return BeamGeometry.blockingPlane(eye, part, dir, blocks, ackedSequence);
        }
    }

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
        ackedAtLastTick = player.latency().ackedSequence();
        lastTickNanos = nanos;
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
                || !(config.get().get(CheckType.WALL_A).enabled || config.get().get(CheckType.WALL_C).enabled
                || config.get().get(CheckType.WALL_D).enabled)) {
            return null;
        }
        TrackedPlayer target = player.entities().get(a.targetId);
        if (target == null) {
            return null;
        }
        double[] eye = eyeBox(a, a.eyeSlack, new double[6]);
        Stance stance = null;
        ModernSelf modern = player.modernSelf();
        if (a.poseByWorld && (modern == null || !modern.lowPosePossible(player.latency().sentSequence()))) {
            eye[1] = a.eyeY + a.eyeLowUpright - a.eyeSlack - EYE_SLACK;
            stance = new Stance(a.eyeY - a.eyeSlack, modern == null ? 1.0D : modern.scale().low(),
                    modern == null ? 1.0D : modern.scale().high(), a.eyeLow < a.eyeLowUpright, lastTickNanos);
        }
        double[][] targets = targetBoxes(target, box, a.targetBorder());
        if (!withinReach(eye, targets)) {
            // Beyond every reach (ReachA's attack, refused by hit validation): the proofs walk the block layers between
            // eye and target, so a far position the client claims would cost unbounded main-thread work.
            return null;
        }
        return new Query(a.arrivalNanos, a.targetId, eye, a.eyeY, stance, targets, looks(a), a.lookLimit(),
                // From 1.20.5 on blocks are traced as far as entities at least (Player.pick).
                a.ackedSequenceAtArrival, ackedAtLastTick, modern == null && a.reachLimit != AttackResult.SURVIVAL_REACH,
                player.uuid(), player.name(), player.latency().medianRttNanos());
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
     * The distinct look directions of {@link AttackGeometry}'s rotation candidates (every yaw with every pitch), each
     * through every trig implementation a client may use (vanilla table, OptiFine Fast Math, accurate sine): Fast Math
     * differs from the vanilla table by up to 3.2E-3 rad.
     */
    private double[] looks(AttackResult a) {
        double[] out = lookScratch;
        int n = 0;
        for (int y = 0; y < (a.oneLook ? 1 : 3); y++) {
            float yaw = y == 0 ? a.curYaw : y == 1 ? a.prevYaw : a.tickYaw;
            for (int p = 0; p < (a.oneLook ? 1 : 3); p++) {
                float pitch = p == 0 ? a.curPitch : p == 1 ? a.prevPitch : a.tickPitch;
                for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                    LookVector.variant(a.lookFormula, trig, yaw, pitch, look);
                    double dx = look.x;
                    double dy = look.y;
                    double dz = look.z;
                    boolean known = false;
                    for (int o = 0; o < n; o += 3) {
                        known |= out[o] == dx && out[o + 1] == dy && out[o + 2] == dz;
                    }
                    if (!known) {
                        out[n] = dx;
                        out[n + 1] = dy;
                        out[n + 2] = dz;
                        n += 3;
                    }
                }
            }
        }
        return java.util.Arrays.copyOf(out, n);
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
        int n = target.branchCount();
        double[][] targets = new double[n][];
        for (int c = 0; c < n; c++) {
            target.branchBox(c, scratch).expand(target.branchRadius(c) + border + AttackGeometry.NUMERIC_SLACK);
            targets[c] = new double[]{scratch.minX, scratch.minY, scratch.minZ, scratch.maxX, scratch.maxY,
                    scratch.maxZ};
        }
        return targets;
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
        CheckSettings s = config.get().get(CheckType.WALL_A);
        CheckSettings sc = config.get().get(CheckType.WALL_C);
        CheckSettings sd = config.get().get(CheckType.WALL_D);
        for (Iterator<Pending> it = proven.iterator(); it.hasNext(); ) {
            Pending p = it.next();
            CheckSettings ps = p.type == CheckType.WALL_A ? s : p.type == CheckType.WALL_C ? sc : sd;
            if (p.mark == 0) {
                // The server handed every block change made before the first proof to the network at the end of that
                // tick, so before this mark.
                p.mark = mark;
            }
            if (!ps.enabled || near(p.query.nanos, newWorldNanos) || now - p.query.nanos >= GRACE_NANOS) {
                // Disabled, a new world since, or the network thread is too far behind to tell: not judged.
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
            if (near(q.nanos, newWorldNanos)) {
                continue;
            }
            judge(s, sc, sd, q, blocks);
        }
    }

    /**
     * As {@link #drain}, through a view that knows every block as the client had it at the attack
     * ({@link BlockView#asOf}), a modern server's: each attack is judged at once and for good.
     */
    public void drainExact(BlockView blocks) {
        CheckSettings s = config.get().get(CheckType.WALL_A);
        CheckSettings sc = config.get().get(CheckType.WALL_C);
        CheckSettings sd = config.get().get(CheckType.WALL_D);
        Query q;
        while ((q = queue.poll()) != null) {
            queued.decrementAndGet();
            blocks.asOf(q.ackedSequence, q.nanos);
            judge(s, sc, sd, q, blocks);
            Pending p = proven.poll();
            if (p != null && hiddenFromBefore(p, blocks)) {
                confirm(p.type == CheckType.WALL_A ? s : p.type == CheckType.WALL_C ? sc : sd, p, blocks);
            }
        }
    }

    /** The walls hide the target also from wherever the client may have been put back to before it attacked. */
    private boolean hiddenFromBefore(Pending p, BlockView blocks) {
        int n = blocks.putBack(p.query.lastAcked, backScratch);
        if (n == 0) {
            return true;
        }
        BlockView cached = cache.reset(blocks).shapes(p.type == CheckType.WALL_D);
        for (int i = 0; i < n; i++) {
            Query q = p.query.from(backScratch, 3 * i);
            if ((p.proofs == null || wallProofs(q, cached) == null)
                    && beamProofs(q, beamEye(q, beamEyeScratch), cached) == BEAM_OPEN) {
                dropBeams();
                return false;
            }
        }
        dropBeams();
        return true;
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
        CheckSettings s = config.get().get(CheckType.WALL_A);
        CheckSettings sc = config.get().get(CheckType.WALL_C);
        int verdict = GATE_WALL;
        try {
            for (int i = 0; i < n; i++) {
                Query q = gateScratch[i].stance == null ? gateScratch[i] : gateScratch[i].lowered(BlockView.LYING);
                if (near(q.nanos, newWorldNanos)) {
                    return GATE_ALLOW;
                }
                BlockView cached = cache.reset(blocks);
                if (s.enabled && wallProofs(q, cached) != null) {
                    continue;
                }
                if (!sc.enabled) {
                    return GATE_ALLOW;
                }
                if (beamProofs(q, beamEye(q, beamEyeScratch), cached) != BEAM_PROVEN) {
                    return GATE_ALLOW;
                }
                verdict = GATE_AIM;
            }
        } finally {
            java.util.Arrays.fill(gateScratch, 0, n, null);
            dropBeams();
        }
        return verdict;
    }

    /** First look: passes the attack, or holds it for {@link #confirm} on a later drain. */
    private void judge(CheckSettings s, CheckSettings sc, CheckSettings sd, Query q, BlockView blocks) {
        BlockView cached = cache.reset(blocks);
        if (s.enabled) {
            WallGeometry.Proof[] proofs = wallProofs(q, cached);
            int pose = proofs == null ? BlockView.UPRIGHT : q.pose(cached);
            if (pose != BlockView.UPRIGHT) {
                q = q.lowered(pose);
                proofs = wallProofs(q, cached);
            }
            if (proofs != null) {
                if (proven.size() < MAX_QUEUED) {
                    proven.add(new Pending(CheckType.WALL_A, q, proofs));
                }
                // WallA's failure covers WallC and WallD.
                return;
            }
            judged++;
            check.pass(s);
        }
        double[] eye = sc.enabled || sd.enabled ? beamEye(q, beamEyeScratch) : null;
        // WallC's failure covers WallD.
        if ((!sc.enabled || beamJudge(sc, q, cached, eye) != BEAM_PROVEN) && sd.enabled) {
            shapeJudge(sd, q, eye);
        }
        dropBeams();
    }

    /** Lets the last attack's proofs go: up to 32 candidates times 64 parts a look, else held until the next attack. */
    private void dropBeams() {
        beamDirs.clear();
        beamProofList.clear();
    }

    /**
     * WallD: WallA's and WallC's proofs again, with the blocks' ray shapes counted too ({@link BlockCache#shapes}).
     * The full cubes' answers stay cached from WallA and WallC.
     */
    private void shapeJudge(CheckSettings sd, Query q, double[] eye) {
        BlockView shaped = cache.shapes(true);
        if (!shaped.shapes()) {
            return;
        }
        WallGeometry.Proof[] proofs = wallProofs(q, shaped);
        int pose = proofs == null ? BlockView.UPRIGHT : q.pose(shaped);
        if (pose != BlockView.UPRIGHT) {
            q = q.lowered(pose);
            eye = beamEye(q, eye);
            proofs = wallProofs(q, shaped);
        }
        if (proofs != null) {
            if (proven.size() < MAX_QUEUED) {
                proven.add(new Pending(CheckType.WALL_D, q, proofs));
            }
            return;
        }
        int r = beamProofs(q, eye, shaped);
        pose = r != BEAM_PROVEN ? BlockView.UPRIGHT : q.pose(shaped);
        if (pose != BlockView.UPRIGHT) {
            q = q.lowered(pose);
            eye = beamEye(q, eye);
            r = beamProofs(q, eye, shaped);
        }
        if (r == BEAM_PROVEN) {
            if (proven.size() < MAX_QUEUED) {
                proven.add(new Pending(CheckType.WALL_D, q, eye.clone(), beamDirs.toArray(new double[0][]),
                        beamProofList.toArray(new WallGeometry.Proof[0])));
            }
            return;
        }
        shapeJudged++;
        shapeCheck.pass(sd);
    }

    /** WallA's walls for every target candidate, or null if some candidate is not hidden. */
    private WallGeometry.Proof[] wallProofs(Query q, BlockView cached) {
        for (double[] target : q.targets) {
            if (q.creative && WallGeometry.maxDistance(q.eye, target) >= CREATIVE_BLOCK_REACH) {
                // The client's block trace may have ended before the wall.
                return null;
            }
            if (openLine(q.eye, target, cached, q.ackedSequence)) {
                return null;
            }
        }
        int n = q.targets.length;
        if (proofScratch.length < n) {
            proofScratch = new WallGeometry.Proof[n];
        }
        WallGeometry.Proof[] proofs = proofScratch;
        wallBlocker.blocks = cached;
        wallBlocker.ackedSequence = q.ackedSequence;
        try {
            for (int c = 0; c < n; c++) {
                proofs[c] = WallGeometry.prove(q.eye, q.targets[c], wallBlocker, true, proveScratch);
                if (proofs[c] == null) {
                    return null;
                }
            }
            return java.util.Arrays.copyOf(proofs, n);
        } finally {
            java.util.Arrays.fill(proofs, 0, n, null);
            wallBlocker.blocks = null;
        }
    }

    /**
     * True if a line from the eye box's centre to the target's middle or near its top meets nothing the proofs count
     * ({@link WallGeometry#clear}): then no proof exists, and the search is skipped. Most attacks see their target.
     */
    private static boolean openLine(double[] eye, double[] target, BlockView blocks, long ackedSequence) {
        double ex = (eye[0] + eye[3]) * 0.5D;
        double ey = (eye[1] + eye[4]) * 0.5D;
        double ez = (eye[2] + eye[5]) * 0.5D;
        double tx = (target[0] + target[3]) * 0.5D;
        double tz = (target[2] + target[5]) * 0.5D;
        return WallGeometry.clear(ex, ey, ez, tx, (target[1] + target[4]) * 0.5D, tz, blocks, ackedSequence)
                || WallGeometry.clear(ex, ey, ez, tx, target[1] + OPEN_LINE_TOP * (target[4] - target[1]), tz, blocks,
                ackedSequence);
    }

    /** Where {@link #openLine}'s second line meets the target, as a share of its height. */
    private static final double OPEN_LINE_TOP = 0.9D;

    /**
     * WallC: every look direction and target candidate whose rays reach the target within reach needs its own proof.
     * Not judged if no ray reaches the target (ReachA/HitboxA's attack).
     */
    private int beamJudge(CheckSettings sc, Query q, BlockView cached, double[] eye) {
        int r = beamProofs(q, eye, cached);
        int pose = r != BEAM_PROVEN ? BlockView.UPRIGHT : q.pose(cached);
        if (pose != BlockView.UPRIGHT) {
            q = q.lowered(pose);
            eye = beamEye(q, eye);
            r = beamProofs(q, eye, cached);
        }
        if (r == BEAM_NOT_AIMED) {
            return r;
        }
        if (r == BEAM_OPEN) {
            beamJudged++;
            beamCheck.pass(sc);
            return r;
        }
        if (proven.size() < MAX_QUEUED) {
            proven.add(new Pending(CheckType.WALL_C, q, eye.clone(), beamDirs.toArray(new double[0][]),
                    beamProofList.toArray(new WallGeometry.Proof[0])));
        }
        return r;
    }

    private static final int BEAM_NOT_AIMED = 0;
    private static final int BEAM_OPEN = 1;
    private static final int BEAM_PROVEN = 2;

    /**
     * WallA's eye box grown for float rounding: every trig implementation is tried exactly (looks); what is left is
     * float rounding of other accurate sines. Along a ray an angular error moves the point by at most the angle times
     * the distance, which growing the eye box covers.
     */
    private static double[] beamEye(Query q, double[] eye) {
        double far = 0.0D;
        for (double[] target : q.targets) {
            far = Math.max(far, WallGeometry.maxDistance(q.eye, target));
        }
        double slack = TRIG_ROUNDING_RAD * far + BEAM_SLACK;
        System.arraycopy(q.eye, 0, eye, 0, 6);
        for (int a = 0; a < 3; a++) {
            eye[a] -= slack;
            eye[a + 3] += slack;
        }
        return eye;
    }

    /**
     * WallC's proofs for {@code q} into {@link #beamDirs} and {@link #beamProofList}: {@link #BEAM_NOT_AIMED} if no look direction
     * reaches a target candidate, {@link #BEAM_OPEN} if one that does is not proven (or creative's block trace may end
     * first), else {@link #BEAM_PROVEN}.
     */
    private int beamProofs(Query q, double[] eye, BlockView cached) {
        ArrayList<double[]> dirs = beamDirs;
        ArrayList<WallGeometry.Proof> proofs = beamProofList;
        dirs.clear();
        proofs.clear();
        double[] dir = beamDir;
        beamBlocker.dir = dir;
        beamBlocker.blocks = cached;
        beamBlocker.ackedSequence = q.ackedSequence;
        try {
            for (int l = 0; l < q.looks.length; l += 3) {
                dir[0] = q.looks[l];
                dir[1] = q.looks[l + 1];
                dir[2] = q.looks[l + 2];
                double[] kept = null;
                for (double[] target : q.targets) {
                    if (!reaches(eye, target, dir, q.reach + AttackGeometry.NUMERIC_SLACK)) {
                        continue;
                    }
                    if (q.creative && WallGeometry.maxDistance(eye, target) >= CREATIVE_BLOCK_REACH) {
                        return BEAM_OPEN;
                    }
                    if (openRay(eye, target, dir, q.reach + AttackGeometry.NUMERIC_SLACK, cached, q.ackedSequence)) {
                        return BEAM_OPEN;
                    }
                    WallGeometry.Proof proof = WallGeometry.prove(eye, target, beamBlocker, true, proveScratch);
                    if (proof == null) {
                        return BEAM_OPEN;
                    }
                    if (kept == null) {
                        kept = dir.clone();
                    }
                    dirs.add(kept);
                    proofs.add(proof);
                }
            }
            return dirs.isEmpty() ? BEAM_NOT_AIMED : BEAM_PROVEN;
        } finally {
            beamBlocker.blocks = null;
        }
    }

    /**
     * True if the ray along {@code dir} from the eye box's centre enters {@code target} within {@code reach} and meets
     * nothing the proofs count on the way ({@link WallGeometry#clear}): then no beam proof exists.
     */
    private boolean openRay(double[] eye, double[] target, double[] dir, double reach, BlockView blocks,
                            long ackedSequence) {
        double ex = (eye[0] + eye[3]) * 0.5D;
        double ey = (eye[1] + eye[4]) * 0.5D;
        double ez = (eye[2] + eye[5]) * 0.5D;
        beamBox.set(target[0], target[1], target[2], target[3], target[4], target[5]);
        double t = Intersections.rayEntryDistance(ex, ey, ez, dir[0], dir[1], dir[2], beamBox);
        return t <= reach && WallGeometry.clear(ex, ey, ez, ex + dir[0] * t, ey + dir[1] * t, ez + dir[2] * t, blocks,
                ackedSequence);
    }

    /** True if some ray along {@code dir} from {@code eye} enters {@code target} within {@code reach}. */
    private boolean reaches(double[] eye, double[] target, double[] dir, double reach) {
        // From the eye box's centre into the target grown by the eye box's half size (their Minkowski sum).
        double hx = (eye[3] - eye[0]) * 0.5D;
        double hy = (eye[4] - eye[1]) * 0.5D;
        double hz = (eye[5] - eye[2]) * 0.5D;
        beamBox.set(target[0] - hx, target[1] - hy, target[2] - hz, target[3] + hx, target[4] + hy,
                target[5] + hz);
        return Intersections.rayEntryDistance(eye[0] + hx, eye[1] + hy, eye[2] + hz, dir[0], dir[1], dir[2], beamBox)
                <= reach;
    }

    /** Fails the attack if every wall of its proof still stands, with every block change before the proof known. */
    private void confirm(CheckSettings s, Pending p, BlockView blocks) {
        Query q = p.query;
        boolean shaped = p.type == CheckType.WALL_D;
        BlockView cached = cache.reset(blocks).shapes(shaped);
        SubCheck sub = shaped ? shapeCheck : p.type == CheckType.WALL_A ? check : beamCheck;
        String what = shaped ? "blocks the crosshair stops on" : "full blocks";
        if (shaped) {
            shapeJudged++;
        } else if (p.proofs == null) {
            beamJudged++;
        } else {
            judged++;
        }
        if (q.pose(cached) != BlockView.UPRIGHT) {
            // Water or a block above that was only now known.
            sub.pass(s);
            return;
        }
        if (p.proofs == null) {
            for (int i = 0; i < p.beamProofs.length; i++) {
                if (!BeamGeometry.holds(p.beamEye, p.beamProofs[i], p.beamDirs[i], cached, q.ackedSequence)) {
                    sub.pass(s);
                    return;
                }
            }
            WallGeometry.Proof last = p.beamProofs[p.beamProofs.length - 1];
            sub.fail(q.player, q.name, q.pingNanos, s, sink, 1.0D, String.format(
                    "attack #%d through %s along the look: every ray of %d look direction%s that reaches "
                            + "the target first crosses the %s at %s",
                    q.targetId, shaped ? "blocks" : "a solid wall", p.beamDirs.length,
                    p.beamDirs.length == 1 ? "" : "s", what, WallGeometry.describe(last.codes[0])));
            return;
        }
        for (WallGeometry.Proof proof : p.proofs) {
            if (!WallGeometry.holds(q.eye, proof, cached, q.ackedSequence)) {
                sub.pass(s);
                return;
            }
        }
        WallGeometry.Proof last = p.proofs[p.proofs.length - 1];
        sub.fail(q.player, q.name, q.pingNanos, s, sink, 1.0D, String.format(
                "attack #%d through %s: every line of sight crosses the %s at %s%s",
                q.targetId, shaped ? "blocks" : "a solid wall", what, WallGeometry.describe(last.codes[0]),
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

    // WallD

    public double shapeBuffer() {
        return shapeCheck.buffer();
    }

    public int shapeViolations() {
        return shapeCheck.violations();
    }

    public long shapeFailures() {
        return shapeCheck.failures();
    }

    public long shapeJudged() {
        return shapeJudged;
    }
}
