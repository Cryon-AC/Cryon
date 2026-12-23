package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.movement.PredictionWorld;

/**
 * Main thread: moves a legit client may make in its own world that the server's does not allow: into or through a block
 * the client may hold either way (a door it clicked or a block it dug, which the server may refuse: WorldGuard, a spawn
 * protection; a change by another player in flight) where the server holds a collision box. The client is not cheating
 * (its world showed the way open), so nothing is reported; a knockback into a door the server never opened is how a
 * glitch phase works. Kept until {@link #confirmed}.
 */
final class GlitchGuard {
    private static final int GLITCHES = 4;

    private final CertainShapes shapes;
    private final ShapeSweep sweep;
    private final BlockHit hit;
    private final int[] cell = new int[3 * GLITCHES];
    private final long[] at = new long[GLITCHES];
    private final int[] state = new int[GLITCHES];
    private int count;
    private boolean seen;
    private long setbacks;

    GlitchGuard(CertainShapes shapes, ShapeSweep sweep, BlockHit hit) {
        this.shapes = shapes;
        this.sweep = sweep;
        this.hit = hit;
    }

    /** Judges a move that no rule failed. */
    void look(PredictionWorld world, SentMove move, double slack) {
        shapes.openCellsOfServer = true;
        try {
            sweep.in(null, world, 0L);
            if (!sweep.into(move.x, move.y, move.z, 0.0D)
                    && !sweep.through(move.x, move.y, move.z, slack, move.has(SentMove.STEP)) || count == GLITCHES) {
                return;
            }
            int k = count++;
            cell[3 * k] = hit.x;
            cell[3 * k + 1] = hit.y;
            cell[3 * k + 2] = hit.z;
            at[k] = move.nanos;
            state[k] = world.serverState(hit.x, hit.y, hit.z);
            seen = true;
        } finally {
            shapes.openCellsOfServer = false;
        }
    }

    /** True once since a glitch was seen. */
    boolean takeSeen() {
        boolean was = seen;
        seen = false;
        return was;
    }

    /** See {@link PhaseChecks#glitchConfirmed}. */
    boolean confirmed(PredictionWorld world, long now) {
        boolean confirmed = false;
        int kept = 0;
        for (int k = 0; k < count; k++) {
            if (now - at[k] < PhaseChecks.GLITCH_CONFIRM_NANOS) {
                if (kept != k) {
                    System.arraycopy(cell, 3 * k, cell, 3 * kept, 3);
                    at[kept] = at[k];
                    state[kept] = state[k];
                }
                kept++;
                continue;
            }
            int x = cell[3 * k];
            int y = cell[3 * k + 1];
            int z = cell[3 * k + 2];
            if (!confirmed && world.serverState(x, y, z) == state[k] && shapes.serverHolds(world, x, y, z)) {
                confirmed = true;
            }
        }
        count = kept;
        if (confirmed) {
            setbacks++;
        }
        return confirmed;
    }

    boolean pending() {
        return count > 0;
    }

    long setbacks() {
        return setbacks;
    }
}
