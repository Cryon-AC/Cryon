package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.sight.BlockView;

/**
 * Main thread: blocks that came to the client after the last position it sent. It may have been inside one already when
 * it came, and a client inside a block walks on: up to {@code omitted} from that position if it left positions out
 * since, else only where that position itself reaches into the block. That may be by less than {@link Sweep#EPSILON},
 * which {@link Reference#touches} takes for a claim: {@code pushOutOfBlocks} moves by 0.1F, so a client that sank into
 * the ground at the edge of a chunk it lacks stops 1.5E-8 inside that chunk.
 */
final class ArrivedBlock {
    private final PlayerBox box;
    private final Reference from;
    private BlockView view;
    private PredictionWorld world;
    /** {@link #world} as the client's release has it. */
    private BlockStates states;
    private SentMove move;
    private double omitted;
    /** The shapes and the view are one ({@link #look}). */
    private boolean tabled;

    ArrivedBlock(PlayerBox box, Reference from) {
        this.box = box;
        this.from = from;
    }

    void beginDrain(BlockView blocks, PredictionWorld blockWorld, BlockStates shapeWorld, double omittedRadius) {
        view = blocks;
        world = blockWorld;
        states = shapeWorld;
        omitted = omittedRadius;
        tabled = blockWorld != null && blockWorld.table() != null;
    }

    void judging(SentMove judged) {
        move = judged;
    }

    /** True if the full cube was not certainly there yet, and the client may have been in it. */
    boolean cube(int bx, int by, int bz) {
        if (!mayHaveEntered(bx, by, bz, bx + 1.0D, by + 1.0D, bz + 1.0D)) {
            return false;
        }
        look(move.sentAcked, move.sentNanos);
        boolean there = view.solid(bx, by, bz, move.sentAcked);
        look(move.acked, move.nanos);
        return !there;
    }

    private void look(long acked, long nanos) {
        if (tabled) {
            world.peek(acked, nanos); // the view as well
        }
        view.readAt(nanos);
    }

    /** True if the block may have turned around the client ({@link TurnedShapes}). */
    boolean turned(int bx, int by, int bz) {
        double height = TurnedShapes.height(states, states.state(bx, by, bz));
        return height > 0.0D && mayHaveEntered(bx, by, bz, bx + 1.0D, by + height, bz + 1.0D)
                && (from.arrived() || TurnedShapes.putInto(from, states, bx, by, bz, height)
                || TurnedShapes.anotherNear(states, bx, by, bz));
    }

    /** As {@link #cube} for box {@code i} of the block. */
    boolean shape(int bx, int by, int bz, BoxList boxes, int i) {
        if (!mayHaveEntered(boxes.minX(i), boxes.minY(i), boxes.minZ(i), boxes.maxX(i), boxes.maxY(i), boxes.maxZ(i))) {
            return false;
        }
        int state = states.state(bx, by, bz);
        // The blocks beside it, where they are part of its shape.
        boolean joins = BlockShapes.joins(state >>> 4);
        int west = joins ? states.state(bx - 1, by, bz) : 0;
        int east = joins ? states.state(bx + 1, by, bz) : 0;
        int north = joins ? states.state(bx, by, bz - 1) : 0;
        int south = joins ? states.state(bx, by, bz + 1) : 0;
        world.peek(move.sentAcked, move.sentNanos);
        boolean there = states.state(bx, by, bz) == state
                && (!joins || states.state(bx - 1, by, bz) == west && states.state(bx + 1, by, bz) == east
                && states.state(bx, by, bz - 1) == north && states.state(bx, by, bz + 1) == south);
        world.peek(move.acked, move.nanos);
        return !there;
    }

    private boolean mayHaveEntered(double x0, double y0, double z0, double x1, double y1, double z1) {
        boolean hidden = move.has(SentMove.AFTER_OMITTED);
        if (from.held || !hidden && !box.walksIn || tabled && move.nanos - move.sentNanos > MoveReader.HIDES_NANOS) {
            return false;
        }
        double least = hidden ? -omitted : 0.0D;
        return Sweep.span(from.x - box.half, from.x + box.half, x0, x1) > least
                && Sweep.span(from.y, from.y + box.standing, y0, y1) > least
                && Sweep.span(from.z - box.half, from.z + box.half, z0, z1) > least;
    }
}
