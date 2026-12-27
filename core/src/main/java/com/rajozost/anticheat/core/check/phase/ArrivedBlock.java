package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.PredictionWorld;

/**
 * Main thread: blocks that came to the client while it left its positions out. It may have been inside one already when
 * it came, up to {@code omitted} from the last position it sent, and a client inside a block walks on.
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

    ArrivedBlock(PlayerBox box, Reference from) {
        this.box = box;
        this.from = from;
    }

    void beginDrain(BlockView blocks, PredictionWorld blockWorld, BlockStates shapeWorld, double omittedRadius) {
        view = blocks;
        world = blockWorld;
        states = shapeWorld;
        omitted = omittedRadius;
    }

    void judging(SentMove judged) {
        move = judged;
    }

    /** True if the full cube was not certainly there yet, and the client may have been in it. */
    boolean cube(int bx, int by, int bz) {
        if (!mayHaveEntered(bx, by, bz, bx + 1.0D, by + 1.0D, bz + 1.0D)) {
            return false;
        }
        view.readAt(move.sentNanos);
        boolean there = view.solid(bx, by, bz, move.sentAcked);
        view.readAt(move.nanos);
        return !there;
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
        return move.has(SentMove.AFTER_OMITTED) && !from.held
                && Sweep.span(from.x - box.half, from.x + box.half, x0, x1) > -omitted
                && Sweep.span(from.y, from.y + box.standing, y0, y1) > -omitted
                && Sweep.span(from.z - box.half, from.z + box.half, z0, z1) > -omitted;
    }
}
