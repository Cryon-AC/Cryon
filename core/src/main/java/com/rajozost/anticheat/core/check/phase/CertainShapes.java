package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.PredictionWorld;

/** Main thread: the collision boxes of a block whose shape is certain, in the client's world or the server's. */
final class CertainShapes {
    private static final int CHEST = 54;
    private static final int TRAPPED_CHEST = 146;
    private static final int ANVIL = 145;

    /** Scratch: the boxes of the last block read. */
    final BoxList boxes = new BoxList();
    private final ServerStates server = new ServerStates();
    /**
     * The glitch guard's view: only the cells the client may hold either way (its own click or dig, maybe cancelled by
     * the server; another player's change in flight), read as the server holds them.
     */
    boolean openCellsOfServer;

    /** {@link PredictionWorld#serverState} as {@link BlockStates}. */
    private static final class ServerStates implements BlockStates {
        PredictionWorld world;

        @Override
        public int state(int x, int y, int z) {
            return world.serverState(x, y, z);
        }

        @Override
        public boolean legacy() {
            return world.legacy();
        }
    }

    /**
     * Fills {@link #boxes} with the collision boxes of the block at {@code bx, by, bz} that meet the query box; false
     * if there are none or the client's shape there is not certain (unknown, one of two states, a guessed shape).
     */
    boolean collect(PredictionWorld world, int bx, int by, int bz, double qMinX, double qMinY, double qMinZ,
                    double qMaxX, double qMaxY, double qMaxZ) {
        int wall = world.borderWall(bx, bz);
        if (wall != 0) {
            // The world border's wall: stone to the client (not a cell it may hold either way).
            if (openCellsOfServer || wall < 0) {
                return false;
            }
            boxes.clear();
            boxes.add(bx, by, bz, bx + 1.0D, by + 1.0D, bz + 1.0D);
            return true;
        }
        int state = world.state(bx, by, bz);
        BlockStates states = world;
        if (openCellsOfServer) {
            // In a chunk on its way the client sinks into the ground by itself (0.1 a tick), as after a login.
            if (!BlockStates.twoStates(state) || world.columnInFlight(bx, bz)) {
                return false;
            }
            server.world = world;
            states = server;
            state = world.serverState(bx, by, bz);
        }
        if (state <= 0 || BlockStates.twoStates(state)) {
            return false;
        }
        boxes.clear();
        int id = state >>> 4;
        if (isDoor(id) && BlockStates.twoStates(states.state(bx, (state & 8) != 0 ? by - 1 : by + 1, bz))) {
            // A door's shape is its lower half's: one the client may hold open or closed is not certain.
            return false;
        }
        if (id == CHEST || id == TRAPPED_CHEST) {
            // Every chest variant holds this part (BlockShapes.chestBox).
            boxes.add(bx + 0.0625D, by, bz + 0.0625D, bx + 0.9375D, by + 0.875D, bz + 0.9375D);
            return true;
        }
        if (id == ANVIL) {
            boxes.add(bx + 0.125D, by, bz + 0.125D, bx + 0.875D, by + 1.0D, bz + 0.875D);
            return true;
        }
        if (BlockShapes.joins(id) && besideOpen(states, bx, by, bz)) {
            return false;
        }
        BlockShapes.collect(states, bx, by, bz, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, boxes);
        return !boxes.uncertain() && boxes.size() > 0;
    }

    /** True if a block beside the cell is not known or one of two states: so is the shape that joins it then. */
    private static boolean besideOpen(BlockStates states, int bx, int by, int bz) {
        return open(states.state(bx - 1, by, bz)) || open(states.state(bx + 1, by, bz))
                || open(states.state(bx, by, bz - 1)) || open(states.state(bx, by, bz + 1));
    }

    private static boolean open(int state) {
        return state == BlockStates.UNKNOWN || BlockStates.twoStates(state);
    }

    /** True if the server holds a collision box in the cell (any non-air state with a shape). */
    boolean serverHolds(PredictionWorld world, int bx, int by, int bz) {
        int state = world.serverState(bx, by, bz);
        if (state <= 0 || BlockStates.twoStates(state)) {
            return false;
        }
        server.world = world;
        boxes.clear();
        BlockShapes.collect(server, bx, by, bz, bx - 1.0D, by - 1.0D, bz - 1.0D, bx + 2.0D, by + 2.0D, bz + 2.0D,
                boxes);
        return boxes.size() > 0;
    }

    private static boolean isDoor(int id) {
        return id == 64 || id == 71 || id >= 193 && id <= 197;
    }
}
