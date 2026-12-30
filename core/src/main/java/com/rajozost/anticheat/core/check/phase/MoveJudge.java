package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.LegacyBlocks;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.version.Protocols;

/** Main thread: which of the four rules a move fails, from the reference or where the client may have been put back. */
final class MoveJudge {
    static final int INTO_CUBE = 0;
    static final int THROUGH_CUBE = 1;
    static final int INTO_SHAPE = 2;
    static final int THROUGH_SHAPE = 3;
    /** How many references a client that may be put back is known by. */
    private static final int STOOD = 64;

    private final PlayerBox box;
    private final Reference reference;
    private final Reference keptReference;
    private final BlockHit hit;
    private final BlockHit keptHit = new BlockHit();
    private final CubeSweep cubes;
    private final ShapeSweep shapes;
    private final ArrivedBlock arrived;
    /** The shapes a 1.9+ client's release has, over the platform's world. */
    private final ModernBlocks modernWorld = new ModernBlocks();
    /** The blocks a 1.7 client was sent, with its own shapes (a carpet has none). */
    private final LegacyBlocks legacyWorld = new LegacyBlocks();
    /** The last references of a client that may be put back. */
    private final RecentPlaces stood = new RecentPlaces(STOOD);
    /** Scratch: the places of {@link PredictionWorld#returns}. */
    private double[] returns = new double[3 * 8];

    // This drain's.
    private final CheckSettings[] settings = new CheckSettings[4];
    private BlockView view;
    private PredictionWorld world;
    private PredictionWorld shapeWorld;
    private boolean judgesShapes;
    private boolean remembers;
    /** The world's shapes and the client's returns are known (a modern server). */
    private boolean tabled;
    /** How far a position the client left out may be from the last one. */
    private double omitted;
    /** What the client had answered by the position before the one that is judged, and by that one. */
    private long answeredBefore = Long.MIN_VALUE;
    private long answeredNow = Long.MIN_VALUE;
    private long now = Long.MIN_VALUE;

    MoveJudge(PlayerBox box, Reference reference, BlockHit hit, CubeSweep cubes, ShapeSweep shapes,
              ArrivedBlock arrived) {
        this.box = box;
        this.reference = reference;
        this.keptReference = new Reference(box);
        this.hit = hit;
        this.cubes = cubes;
        this.shapes = shapes;
        this.arrived = arrived;
    }

    void beginDrain(CheckConfig config, BlockView blocks, PredictionWorld blockWorld, int version) {
        settings[INTO_CUBE] = config.get(CheckType.PHASE_A);
        settings[THROUGH_CUBE] = config.get(CheckType.PHASE_B);
        settings[INTO_SHAPE] = config.get(CheckType.PHASE_C);
        settings[THROUGH_SHAPE] = config.get(CheckType.PHASE_D);
        view = blocks;
        world = blockWorld;
        tabled = blockWorld != null && blockWorld.table() != null;
        boolean modern = Protocols.newerThan18(version);
        omitted = modern ? Protocols.movementThreshold(version) : SelfState.OMITTED_POSITION_RADIUS;
        shapeWorld = clientWorld(blockWorld, version);
        judgesShapes = blockWorld != null
                && (settings[INTO_SHAPE].enabled || settings[THROUGH_SHAPE].enabled);
        arrived.beginDrain(blocks, blockWorld, shapeWorld, omitted);
        remembers = Protocols.putsBack(version);
        box.version(version);
    }

    /** The move is looked at now, in the order they came. */
    void next(SentMove move) {
        if (move.nanos != now) {
            // Not a teleport's position and the move from it, which came with one tick.
            answeredBefore = answeredNow;
            now = move.nanos;
        }
        answeredNow = move.acked;
    }

    /** {@code blockWorld} with the blocks and shapes the client's release has. */
    PredictionWorld clientWorld(PredictionWorld blockWorld, int version) {
        if (Protocols.legacy(version)) {
            return blockWorld == null ? null : legacyWorld.of(blockWorld);
        }
        return Protocols.newerThan18(version) && blockWorld != null && blockWorld.table() == null
                ? modernWorld.of(blockWorld, version) : blockWorld;
    }

    CheckSettings settings(int rule) {
        return settings[rule];
    }

    boolean judgesShapes() {
        return judgesShapes;
    }

    boolean judgesAny() {
        return settings[INTO_CUBE].enabled || settings[THROUGH_CUBE].enabled || judgesShapes;
    }

    /** How far a cell must reach into the move's sweep to count. */
    double slack(int flags) {
        return (flags & SentMove.AFTER_OMITTED) != 0 ? omitted + Sweep.EPSILON : Sweep.EPSILON;
    }

    /** The client stood at the reference, as far as is known. */
    void stood() {
        if (remembers) {
            stood.add(reference.x, reference.y, reference.z);
        }
    }

    /** The rule the move fails from the reference and where it may have been put back, or {@link SentMove#NONE}. */
    int failed(SentMove move) {
        arrived.judging(move);
        int failed = failed(move, move.x, move.y, move.z, move.flags);
        if (failed != SentMove.NONE && move.has(SentMove.BACK) && stood.contains(move.backX, move.backY, move.backZ)
                && cleanFromBack(move)) {
            return SentMove.NONE;
        }
        if (failed != SentMove.NONE && move.has(SentMove.SENT) && reachesBack(move) && cleanFromBack(move)) {
            return SentMove.NONE;
        }
        return failed;
    }

    /** The rule the move to {@code x, y, z} fails from the reference, its block in {@link #hit}. */
    private int failed(SentMove move, double x, double y, double z, int flags) {
        double slack = slack(flags);
        boolean step = (flags & SentMove.STEP) != 0;
        if (tabled) {
            world.peek(move.acked, move.nanos); // the view as well
        }
        view.readAt(move.nanos);
        cubes.in(view, move.acked);
        if (settings[INTO_CUBE].enabled && cubes.into(x, y, z, settings[INTO_CUBE].margin)) {
            return INTO_CUBE;
        }
        if (settings[THROUGH_CUBE].enabled && !reference.held && cubes.through(x, y, z, slack, step)) {
            return THROUGH_CUBE;
        }
        if (judgesShapes) {
            world.peek(move.acked, move.nanos);
            shapes.in(view, shapeWorld, move.acked);
            if (settings[INTO_SHAPE].enabled && shapes.into(x, y, z, settings[INTO_SHAPE].margin)) {
                return INTO_SHAPE;
            }
            if (settings[THROUGH_SHAPE].enabled && !reference.held && shapes.through(x, y, z, slack, step)) {
                return THROUGH_SHAPE;
            }
        }
        return SentMove.NONE;
    }

    /** True if no rule fails the move from where it may have been put back either. The hit stays the reference's. */
    private boolean cleanFromBack(SentMove move) {
        keptReference.set(reference);
        keptHit.set(hit);
        reference.place(move.backX, move.backY, move.backZ);
        reference.held = false;
        boolean clean = failed(move, move.x, move.y, move.z, move.flags & SentMove.STEP | SentMove.AFTER_OMITTED)
                == SentMove.NONE;
        reference.set(keptReference);
        hit.set(keptHit);
        return clean;
    }

    /** {@link SentMove#SENT}: true if the way from the reference to the last position sent as a move is clean. */
    private boolean reachesBack(SentMove move) {
        if (reference.held) {
            return false;
        }
        keptHit.set(hit);
        boolean clean = failed(move, move.backX, move.backY, move.backZ, SentMove.STEP | SentMove.AFTER_OMITTED)
                == SentMove.NONE;
        hit.set(keptHit);
        return clean;
    }

    /**
     * A move that no check passes from the reference: true if it passes them all from a place the client may have put
     * its player back to by itself ({@link PredictionWorld#returns}). It is the new reference then. Where the player
     * stood is known as far as a position that the client left out.
     */
    boolean wentBack(SentMove move) {
        if (!tabled) {
            return false;
        }
        keptReference.set(reference);
        keptHit.set(hit);
        double slack = omitted + Sweep.EPSILON;
        boolean step = move.has(SentMove.STEP);
        view.readAt(move.nanos);
        cubes.in(view, move.acked);
        shapes.in(view, world, move.acked);
        int back = world.returns(answeredBefore, returns);
        while (3 * back > returns.length) {
            returns = new double[3 * back];
            back = world.returns(answeredBefore, returns);
        }
        for (int i = back - 1; i >= 0; i--) {
            reference.place(returns[3 * i], returns[3 * i + 1], returns[3 * i + 2]);
            if (!cubes.into(move.x, move.y, move.z, settings[INTO_CUBE].margin)
                    && !cubes.through(move.x, move.y, move.z, slack, step)
                    && !shapes.into(move.x, move.y, move.z, settings[INTO_SHAPE].margin)
                    && !shapes.through(move.x, move.y, move.z, slack, step)) {
                reference.moveTo(move.x, move.y, move.z);
                return true;
            }
        }
        reference.set(keptReference);
        hit.set(keptHit);
        return false;
    }
}
