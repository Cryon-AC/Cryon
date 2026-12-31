package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.MoveOwner;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * Phase for one player: PhaseA (moved into a solid block) and PhaseB (moved through one), and PhaseC/PhaseD, the same
 * two rules over every collision shape (doors, trapdoors, gates, fences, walls, panes, slabs, stairs, ...). See
 * {@code docs/checks/phase.md}.
 *
 * <p>The network thread ({@link MoveReader}) queues each sent position; {@link #drain} judges them on the main thread,
 * in order ({@link MoveJudge}). The server's world may be ahead of the client's, so a failure counts only on a later
 * drain, once a mark queued on the network thread behind the packets of that world tick has run ({@link Marks}), and
 * only if the same block still explains it ({@link WaitingMoves}).
 */
public final class PhaseChecks extends CheckFamily implements PlayerContext.TickListener, MoveOwner {

    /**
     * A claimed position beyond these (CrasherD's bounds: the 30,000,000 world border, y within +-1,000,000) or not
     * finite is not judged and leaves the reference where it was. Block cells there would not fit an int.
     */
    private static final double MAX_XZ = 3.0E7D;
    private static final double MAX_Y = 1.0E6D;
    /**
     * Buffer added per failure: the default threshold 2.5, so every failure is confirmed (and sets back) at once. A
     * phase needs only one tick inside the wall; a higher threshold in config.yml asks for more failures.
     */
    static final double FAIL_WEIGHT = 2.5D;

    /** What the network thread has recorded of the packets written to this player ({@code WallChecks.drain}). */
    public interface Marks {
        /** Queues the next mark (counted from 1) on the network thread, behind every packet written so far. */
        long queue();

        /** The last mark that has run. */
        long done();
    }

    /** How long a glitch waits for the server's own answer (a dig or click it allows) before it sets back. */
    public static final long GLITCH_CONFIRM_NANOS = 500_000_000L;
    /** How many failed positions PredictionA can ask about ({@link #owns}). */
    private static final int OWNED = 16;

    // Network thread writes, main thread reads.
    private final MoveQueue queue = new MoveQueue();
    private volatile int protocol = Protocols.V1_8;
    private volatile UUID uuid;
    private volatile String name;
    private volatile long pingNanos;

    // Network thread.
    private final MoveReader reader = new MoveReader(queue);

    // Main thread.
    private final PlayerBox box = new PlayerBox();
    private final Reference reference = new Reference(box);
    private final BlockHit hit = new BlockHit();
    private final CertainShapes certain = new CertainShapes();
    private final ArrivedBlock arrived = new ArrivedBlock(box, reference);
    private final ShapeSweep shapes = new ShapeSweep(box, reference, hit, certain, arrived);
    private final MoveJudge judge = new MoveJudge(box, reference, hit,
            new CubeSweep(box, reference, hit, arrived), shapes, arrived);
    private final WaitingMoves waiting = new WaitingMoves(reference, box);
    private final GlitchGuard glitches = new GlitchGuard(certain, shapes, hit);
    private final RecentPlaces owned = new RecentPlaces(OWNED);
    /** Scratch: the move being looked at. */
    private final SentMove move = new SentMove();
    private long judged;

    // This drain's.
    private Marks marks;
    /** The mark queued by this drain and the last one that has run, if moves wait. */
    private long mark;
    private long markDone;
    /** The world to look for glitch phases in, or null. */
    private PredictionWorld glitchWorld;

    public PhaseChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.PHASE_A, CheckType.PHASE_B, CheckType.PHASE_C, CheckType.PHASE_D);
    }

    /** Network thread. */
    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (uuid == null) {
            uuid = player.uuid();
            name = player.name();
        }
        pingNanos = player.latency().medianRttNanos();
        protocol = player.protocol();
        reader.onClientTick(player, nanos);
    }

    /**
     * Main thread, for {@code ClientBlocks.settle}: what the client had answered at the last position it sent before the
     * first that {@link #drain} has still to read. A block may have come to it since then ({@link ArrivedBlock}).
     */
    public long answeredBefore(long now) {
        long last = reader.answeredBefore(now); // first: what it sends meanwhile comes after that
        return Math.min(last, queue.answeredBefore(now));
    }

    public boolean hasQueued() {
        return waiting() || !queue.isEmpty();
    }

    /**
     * Main thread: judges every queued position against {@code view}. {@code frozen}: the platform cannot judge now
     * (the player is or was just in bed, or is offline); the queue is dropped and the reference forgotten.
     */
    public void drain(BlockView view, boolean frozen) {
        drain(view, null, frozen);
    }

    /**
     * As {@link #drain(BlockView, boolean)}, with PhaseC/PhaseD judged through {@code world} (null: not judged). The
     * world must be set up for this player ({@code at} is called per position with its answered transaction).
     */
    public void drain(BlockView view, PredictionWorld world, boolean frozen) {
        drain(view, world, frozen, false);
    }

    /**
     * As {@link #drain(BlockView, PredictionWorld, boolean)}; {@code guard}: also look for glitch phases (see
     * {@link #glitchConfirmed}).
     */
    public void drain(BlockView view, PredictionWorld world, boolean frozen, boolean guard) {
        drain(view, world, frozen, guard, null);
    }

    /**
     * As {@link #drain(BlockView, PredictionWorld, boolean, boolean)}, once per server tick, and a failure counts only
     * on a later drain (see the class text). {@code marks} null: {@code view} and {@code world} are never ahead of the
     * client (a replay), so a failure counts at once.
     */
    public void drain(BlockView view, PredictionWorld world, boolean frozen, boolean guard, Marks marks) {
        int version = protocol;
        judge.beginDrain(config.get(), view, world, version);
        glitchWorld = guard && !Protocols.newerThan18(version) ? judge.clientWorld(world, version) : null;
        this.marks = marks;
        // The moves that wait first (they are older), then the new ones.
        int before = waiting.size();
        mark = 0L;
        markDone = 0L;
        if (before > 0 && marks != null) {
            markDone = marks.done();
            mark = marks.queue();
        }
        waiting.beginDrain();
        for (int next = 0; ; next++) {
            if (next < before) {
                move.set(waiting.get(next));
            } else if (waiting.full() || !queue.take(move)) {
                break;
            }
            if (frozen) {
                reference.forget();
            } else {
                box.size(move.scale, move.step);
                look();
            }
        }
        waiting.endDrain();
    }

    /** Judges {@link #move}, and makes it the reference unless it fails. */
    private void look() {
        judge.next(move);
        // Outside the world (or NaN): neither judged nor a reference. The next position in the world is judged
        // against the last one, so this cannot skip a wall.
        boolean inWorld = Math.abs(move.x) <= MAX_XZ && Math.abs(move.z) <= MAX_XZ && Math.abs(move.y) <= MAX_Y;
        if (move.has(SentMove.RESET)) {
            reference.forget();
            inWorld &= move.has(SentMove.START);
        }
        boolean judges = inWorld && !move.has(SentMove.START) && reference.valid && judge.judgesAny();
        int failed = judges ? judge.failed(move) : SentMove.NONE;
        if (failed != SentMove.NONE) {
            if (judge.wentBack(move)) {
                judged++;
            } else {
                failed(failed);
            }
            return;
        }
        if (waiting.waits()) {
            move.passed();
            waiting.add(move);
        } else if (judges) {
            passed();
        }
        if (inWorld) {
            if (move.has(SentMove.ANSWER)) {
                reference.answered(move.x, move.y, move.z, move.has(SentMove.RELATIVE));
            }
            reference.moveTo(move.x, move.y, move.z);
            if (!waiting.waits()) {
                judge.stood();
            }
        }
    }

    /** Counts the failure of {@link #move}, or lets it wait. The reference is held either way. */
    private void failed(int rule) {
        boolean same = move.failedAt(rule, hit);
        if (move.rule == SentMove.NONE) {
            // Phase's move for PredictionA from the first look on.
            owned.add(move.x, move.y, move.z);
        }
        if (waiting.waits() || marks != null && !(same && move.mark != 0L && markDone >= move.mark)) {
            // The mark of the drain after the first look: the block it saw is written to the client in between.
            move.failed(rule, hit, !same ? 0L : move.mark != 0L ? move.mark : mark);
            waiting.add(move);
        } else {
            judged++;
            count(rule);
        }
        reference.held = true;
    }

    private void passed() {
        judged++;
        pass(MoveJudge.INTO_CUBE);
        pass(MoveJudge.THROUGH_CUBE);
        if (judge.judgesShapes()) {
            pass(MoveJudge.INTO_SHAPE);
            pass(MoveJudge.THROUGH_SHAPE);
            if (glitchWorld != null) {
                glitches.look(glitchWorld, move, judge.slack(move.flags));
            }
        }
    }

    /** Counts a failure of the rule for {@link #move}; the rules before it passed. */
    private void count(int rule) {
        for (int i = 0; i < rule; i++) {
            pass(i);
        }
        boolean cube = rule == MoveJudge.INTO_CUBE || rule == MoveJudge.THROUGH_CUBE;
        String block = (cube ? "solid block " : "the shape of block ") + hit.x + "," + hit.y + "," + hit.z;
        if (rule == MoveJudge.INTO_CUBE || rule == MoveJudge.INTO_SHAPE) {
            fail(rule, hit.depth, String.format("moved %.4f into %s", hit.depth, block));
            return;
        }
        double dx = move.x - reference.x;
        double dy = move.y - reference.y;
        double dz = move.z - reference.z;
        fail(rule, 1.0D, String.format("moved %.3f through %s", Math.sqrt(dx * dx + dy * dy + dz * dz), block));
    }

    private void pass(int rule) {
        checks[rule].pass(judge.settings(rule));
    }

    private void fail(int rule, double magnitude, String detail) {
        checks[rule].failWeighted(uuid, name, pingNanos, judge.settings(rule), sink, FAIL_WEIGHT, magnitude, detail);
    }

    /**
     * Main thread: a failure waits for a later drain. The platform holds the safe position where it was meanwhile, so
     * the setback still reaches the near side.
     */
    public boolean waiting() {
        return waiting.size() > 0;
    }

    /** True for a move that failed: Phase's, not PredictionA's (main thread). */
    @Override
    public boolean owns(double x, double y, double z) {
        return owned.contains(x, y, z);
    }

    /**
     * Main thread: true once since a glitch was seen (the platform holds the safe position where it was, so a setback
     * still reaches the near side).
     */
    public boolean takeGlitchSeen() {
        return glitches.takeSeen();
    }

    /**
     * Main thread: true if a glitch seen {@link #GLITCH_CONFIRM_NANOS} or longer before {@code now} still stands: the
     * server still holds the block in the state the client went into or through (it refused the click or the dig). Then
     * the platform sets the player back. A glitch whose block the server let go (it opened the door, the dig broke it)
     * is dropped.
     */
    public boolean glitchConfirmed(PredictionWorld world, long now) {
        if (!glitches.confirmed(judge.clientWorld(world, protocol), now)) {
            return false;
        }
        // The reference is where the client went: the setback's answer starts a new one.
        reference.valid = false;
        return true;
    }

    /** Main thread: a glitch waits for {@link #glitchConfirmed}. */
    public boolean glitchPending() {
        return glitches.pending();
    }

    /** Glitch phases set back (main thread). */
    public long glitchSetbacks() {
        return glitches.setbacks();
    }

    /** Moves judged (main thread). */
    public long judged() {
        return judged;
    }
}
