package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.replay.NoOpConnectionEvents;
import com.rajozost.anticheat.replay.TraceReader;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The blocks in a trace of a modern server: does the player stand on one of them wherever it says it is on the ground? */
final class TracedBlocks extends NoOpConnectionEvents {

    private static final double HALF_WIDTH = 0.3D;
    private static final double CLOSE = 1.0E-4D;

    /** Blocks written, and those of a state that the trace had not said what it is. */
    int blocks;
    int unnamed;
    /** Positions on the ground, and those with a block's top right under them. */
    int stands;
    int held;
    private final BlockTable.Builder states = new BlockTable.Builder();
    private BlockTable table = states.build();
    private final Map<List<Integer>, Integer> cells = new HashMap<>();
    /** Read by the last scan: a server that hangs has not looked where the player is by now. */
    private int[] box = {0, 0, 0, -1, -1, -1};

    TracedBlocks(Path trace) throws IOException {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(trace))) {
            new TraceReader(in).replay(this);
        }
    }

    @Override
    public void traceScan(long nanos, boolean reset, int x0, int y0, int z0, int x1, int y1, int z1) {
        if (reset) {
            cells.clear();
        }
        box = new int[] {x0, y0, z0, x1, y1, z1};
    }

    @Override
    public void traceBlockState(long nanos, int state, double[] boxes, double[] outline, float friction, float speed,
                                float jump, int fluid, int traits) {
        states.put(state, boxes, outline, friction, speed, jump, fluid, traits);
        table = states.build();
    }

    @Override
    public void traceBlock(long nanos, int x, int y, int z, int state) {
        blocks++;
        if (BlockTable.holds(state) && (state - BlockTable.FIRST >= table.size() || table.is(state, BlockTable.UNSURE)
                && table.friction(state) == 0.0F)) {
            unnamed++;
            return;
        }
        cells.put(Arrays.asList(x, y, z), state);
    }

    @Override
    public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw,
                             float pitch, boolean onGround) {
        if (hasPos && onGround && scanned(x, y, z)) {
            stands++;
            held += stands(x, y, z) ? 1 : 0;
        }
    }

    private boolean scanned(double x, double y, double z) {
        return floor(x - HALF_WIDTH) >= box[0] && floor(x + HALF_WIDTH) <= box[3] && floor(y) - 1 >= box[1]
                && floor(y) <= box[4] && floor(z - HALF_WIDTH) >= box[2] && floor(z + HALF_WIDTH) <= box[5];
    }

    private boolean stands(double x, double y, double z) {
        for (int bx = floor(x - HALF_WIDTH); bx <= floor(x + HALF_WIDTH); bx++) {
            for (int bz = floor(z - HALF_WIDTH); bz <= floor(z + HALF_WIDTH); bz++) {
                for (int by = floor(y) - 1; by <= floor(y); by++) {
                    int state = cells.getOrDefault(Arrays.asList(bx, by, bz), 0);
                    if (BlockTable.holds(state) && holds(table.boxes(state), x - bx, y - by, z - bz)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean holds(double[] boxes, double x, double y, double z) {
        for (int i = 0; i < boxes.length; i += 6) {
            if (Math.abs(boxes[i + 4] - y) < CLOSE && boxes[i] < x + HALF_WIDTH && boxes[i + 3] > x - HALF_WIDTH
                    && boxes[i + 2] < z + HALF_WIDTH && boxes[i + 5] > z - HALF_WIDTH) {
                return true;
            }
        }
        return false;
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }
}
