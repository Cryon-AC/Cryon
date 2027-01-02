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
import com.rajozost.anticheat.core.sight.AttackBoxes;
import com.rajozost.anticheat.core.sight.AttackLooks;
import com.rajozost.anticheat.core.sight.BlockCache;
import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.sight.BlockWalls;
import com.rajozost.anticheat.core.sight.Settling;
import com.rajozost.anticheat.core.sight.WallGeometry;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.util.Stamps;
import com.rajozost.anticheat.geometry.Aabb;

import java.util.ArrayDeque;
import java.util.Iterator;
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
 * when the answer is held back. A server-set rotation needs none either: WallA holds for every rotation, and WallC
 * tries the rotation before a teleport answer as HitboxA does.
 *
 * <p>WallC judges the attacks WallA passes (or all, with WallA off) with the look directions the client may have aimed
 * along ({@link AttackGeometry}'s rotation candidates): for every direction and target candidate whose rays from the
 * eye box reach the target within reach, every ray must hit full blocks first ({@link BlockWalls}). A target that
 * peeks over the edge of a wall passes WallA, which considers every rotation, but fails WallC when the client aimed
 * through the wall at it. It is confirmed on a later drain like WallA.
 *
 * <p>WallD judges the attacks WallA and WallC pass (or all, with them off) with the same two proofs, rotation-free and
 * along the look, through a view that also counts blocks the 1.8.9 ray stops on although they are not full cubes:
 * slabs, stairs, fences, panes, walls, gates, doors, trapdoors, signs, plants, cobwebs ({@code RayShapes}). It is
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
    public static final long GRACE_NANOS = Settling.GRACE_NANOS;
    /** Captured attacks are judged no earlier than this after they arrived. */
    public static final long SETTLE_NANOS = Settling.SETTLE_NANOS;
    /** "No such event yet" for {@link #drain}'s {@code newWorldNanos}. */
    public static final long NEVER = Stamps.NEVER;
    private static final int MAX_QUEUED = 64;
    private static final double[][] NO_LOOKS = new double[0][];

    private final CameraWatch camera;
    private final ConcurrentLinkedQueue<WallQuery> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    private final ArrayDeque<WallHold> proven = new ArrayDeque<>();
    // Main thread.
    private final BlockCache cache = new BlockCache();
    private final WallProofs proofs = new WallProofs();
    private final HitGate gate = new HitGate(proofs, cache);
    // The previous tick-ending flying packet (network thread).
    private long ackedAtLastTick;
    private boolean spectatorAtLastTick;
    /** Main thread, by {@link #index}. */
    private final long[] judged = new long[3];
    // Network thread scratch.
    private final Aabb box = new Aabb();
    private final AttackLooks looks = new AttackLooks();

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
        WallQuery q = capture(player, a, true);
        if (q != null && queued.get() < MAX_QUEUED) {
            queue.add(q);
            queued.incrementAndGet();
        }
        // Every attack, judgeable or not: an attack without a query keeps the hit gate open for its target.
        gate.remember(a.serial, a.targetId, a.arrivalNanos, q);
    }

    /**
     * Network thread: {@code a} ({@link PlayerContext#attackIfIdle}) goes to the server before its tick is over, so the
     * server may apply it before {@link #onAttack} tells how it was aimed. Until then the hit gate only refuses it if a
     * wall hides the whole target.
     */
    public void onEarlyAttack(PlayerContext player, AttackResult a) {
        gate.remember(a.serial, a.targetId, a.arrivalNanos, capture(player, a, false));
    }

    /**
     * The attack's query, or null if WallA, WallC and WallD would not judge it. {@code aimed}: with how it was aimed, for
     * WallC.
     */
    private WallQuery capture(PlayerContext player, AttackResult a, boolean aimed) {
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
        double[] eye = AttackBoxes.eyeBox(a, a.eyeSlack, new double[6]);
        double lowEye = Double.NaN;
        if (!a.lying && (a.eyeLowest < a.eyeLow || a.maySwim)) {
            eye[1] = a.eyeY + a.eyeLowUpright - a.eyeSlack - AttackBoxes.EYE_SLACK;
            lowEye = a.eyeY + a.eyeLowest - a.eyeSlack - AttackBoxes.EYE_SLACK;
        }
        double[][] targets = AttackBoxes.targetBoxes(target, box, a.targetBorder());
        if (!AttackBoxes.withinReach(eye, targets)) {
            // Beyond every reach (ReachA's attack, refused by hit validation): the proofs walk the block layers between
            // eye and target, so a far position the client claims would cost unbounded main-thread work.
            return null;
        }
        looks.fill(a);
        return new WallQuery(player, a, eye, lowEye, targets, aimed ? looks.copy() : NO_LOOKS);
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
        for (Iterator<WallHold> it = proven.iterator(); it.hasNext(); ) {
            WallHold p = it.next();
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
        WallQuery q;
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
     * {@link #drain} on a modern server, through a view that has every block as the client saw it when it attacked: each
     * attack is judged at once and for good. The walls must hide the target also from wherever the client may have put its
     * player back to ({@link AttackResult#returns}).
     */
    public void drainExact(BlockView blocks) {
        WallQuery q;
        while ((q = queue.poll()) != null) {
            queued.decrementAndGet();
            judge(q, blocks);
            WallHold p = proven.poll();
            if (p == null) {
                continue;
            }
            if (hiddenFromReturns(p, blocks)) {
                confirm(p, blocks);
            } else {
                pass(p.type);
            }
        }
    }

    private boolean hiddenFromReturns(WallHold p, BlockView blocks) {
        WallQuery q = p.query;
        boolean hidden = true;
        BlockView view = cache.reset(blocks, q.nanos).shapes(p.type == CheckType.WALL_D);
        for (int i = 0; i < q.returns() && hidden; i++) {
            WallQuery from = q.returned(i);
            hidden = p.dirs == null && proofs.prove(from, view, false) == WallProofs.PROVEN
                    || proofs.prove(from, view, true) != WallProofs.OPEN;
        }
        proofs.drop();
        return hidden;
    }

    /**
     * True if attacks wait for {@link #drain}; lets the platform skip players with nothing to judge. Main thread
     * only.
     */
    public boolean hasQueued() {
        return queued.get() > 0 || !proven.isEmpty();
    }

    /** True if {@code event} happened less than {@link #GRACE_NANOS} before {@code nanos}, or at any time after it. */
    static boolean near(long nanos, long event) {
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
     * holds is not known, so every attack on that target in the last {@link HitGate#WINDOW_NANOS} is judged, and the
     * hit is refused only if each of them is: proven hidden by WallA's walls (with WallA enabled) or, along every look
     * that reaches the target, by WallC's (with WallC enabled). Any attack that cannot be judged, or no attack at all,
     * lets the hit land, and so does an attack the ring overwrote within the window (it may have been that one).
     * Unlike {@link #drain}, the wall is not confirmed on a later tick: the hit is decided now. {@code newWorldNanos}
     * as for {@link #drain}.
     *
     * @return {@link HitGate#ALLOW}, {@link HitGate#WALL} or {@link HitGate#AIM}
     */
    public int refuseHit(int targetId, BlockView blocks, long now, long newWorldNanos) {
        return gate.refuse(targetId, blocks, now, newWorldNanos, settings(CheckType.WALL_A).enabled,
                settings(CheckType.WALL_C).enabled);
    }

    /** First look: passes the attack, or holds it for {@link #confirm} on a later drain. */
    private void judge(WallQuery q, BlockView blocks) {
        BlockCache cached = cache.reset(blocks, q.nanos);
        // One rule's failure covers the ones after it.
        boolean held = false;
        if (settings(CheckType.WALL_A).enabled) {
            q = prove(q, cached, false);
            held = settle(CheckType.WALL_A, q, false);
        }
        if (!held && settings(CheckType.WALL_C).enabled) {
            held = settle(CheckType.WALL_C, prove(q, cached, true), true);
        }
        if (!held && settings(CheckType.WALL_D).enabled && cached.shapes(true).shapes()) {
            // WallA's and WallC's proofs again, with the blocks' ray shapes counted too; full cubes stay cached.
            q = prove(q, cached, false);
            if (proofs.result() == WallProofs.PROVEN) {
                settle(CheckType.WALL_D, q, false);
            } else {
                settle(CheckType.WALL_D, prove(q, cached, true), true);
            }
        }
        proofs.drop();
    }

    /** {@link WallProofs#prove}, from the lowest pose where the client may have had it: the query it holds for. */
    private WallQuery prove(WallQuery q, BlockView view, boolean aimed) {
        if (proofs.prove(q, view, aimed) != WallProofs.PROVEN || !q.mayLie(view)) {
            return q;
        }
        WallQuery low = q.lowered();
        proofs.prove(low, view, aimed);
        return low;
    }

    /** Holds the attack for {@link #confirm} if {@link #prove} just proved it (true), else passes {@code type}. */
    private boolean settle(CheckType type, WallQuery q, boolean aimed) {
        if (proofs.result() == WallProofs.PROVEN) {
            if (proven.size() < MAX_QUEUED) {
                proven.add(proofs.hold(type, q, aimed));
            }
            return true;
        }
        if (proofs.result() == WallProofs.OPEN || type != CheckType.WALL_C) {
            pass(type);
        }
        return false;
    }

    private void pass(CheckType type) {
        judged[index(type)]++;
        sub(type).pass();
    }

    /** Fails the attack if every wall of its proof still stands, with every block change before the proof known. */
    private void confirm(WallHold p, BlockView blocks) {
        WallQuery q = p.query;
        boolean shaped = p.type == CheckType.WALL_D;
        BlockView cached = cache.reset(blocks, q.nanos).shapes(shaped);
        // Water or a block above may be known only now.
        if (q.mayLie(cached) || !proofs.stands(p, cached)) {
            pass(p.type);
            return;
        }
        judged[index(p.type)]++;
        int n = p.proofs.length;
        WallGeometry.Proof last = p.proofs[n - 1];
        String through = shaped ? "blocks" : "a solid wall";
        String at = (shaped ? "blocks the crosshair stops on" : "full blocks") + " at "
                + BlockWalls.describe(last.firstPlane());
        sub(p.type).fail(q.player, q.name, q.pingNanos, settings(p.type), sink, 1.0D, p.dirs != null
                ? "attack #" + q.targetId + " through " + through + " along the look: every ray of " + n
                + " look direction" + (n == 1 ? "" : "s") + " that reaches the target first crosses the " + at
                : "attack #" + q.targetId + " through " + through + ": every line of sight crosses the " + at
                + (last.planes() > 1 ? " and " + (last.planes() - 1) + " more planes" : ""));
    }

    /** Attacks {@code type} (WallA, WallC or WallD) judged. Main thread. */
    public long judged(CheckType type) {
        return judged[index(type)];
    }

    private static int index(CheckType type) {
        return type == CheckType.WALL_A ? 0 : type == CheckType.WALL_C ? 1 : 2;
    }
}
