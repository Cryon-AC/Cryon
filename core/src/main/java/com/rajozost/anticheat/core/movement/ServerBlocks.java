package com.rajozost.anticheat.core.movement;

/**
 * The server's own blocks around a player ({@link PredictionWorld#serverState}), whatever the client may hold, with the
 * shapes the client's release gives them.
 */
public final class ServerBlocks implements BlockStates {

    private static final double HALF_WIDTH = (double) 0.6F / 2.0D;
    private static final double HEIGHT = (double) 1.8F;

    private PredictionWorld world;
    private final BoxList boxes = new BoxList();

    /**
     * True if a standing player at {@code x, y, z}, or up to {@code margin} from there, is inside a block the server
     * holds, or if that is not known.
     */
    public boolean around(PredictionWorld world, double x, double y, double z, double margin) {
        this.world = world;
        double half = HALF_WIDTH - 1.0E-7D + margin;
        double minY = y + 1.0E-7D - margin;
        double maxY = y + HEIGHT + margin;
        int highX = floor(x + half);
        int highY = floor(maxY);
        int highZ = floor(z + half);
        boxes.clear();
        for (int bx = floor(x - half); bx <= highX; bx++) {
            for (int bz = floor(z - half); bz <= highZ; bz++) {
                // From the cell below: fences, walls and gates reach half a block out of theirs.
                for (int by = floor(minY) - 1; by <= highY; by++) {
                    BlockShapes.collect(this, bx, by, bz, x - half, minY, z - half, x + half, maxY, z + half, boxes);
                    if (boxes.size() > 0 || boxes.uncertain()) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** A step up needs none of the box's lowest part free. */
    private static final double STEP = (double) 0.6F;
    /** Samples along a path: a box 0.6 wide cannot pass a wall, however thin, between two of them. */
    private static final double SAMPLE = 0.5D;
    private static final double FARTHEST = 16.0D;

    /**
     * True if a block the server holds is in the way from one place to the other, on the straight line and on both ways
     * round (across, then up or down, and the other way about), or if they are too far apart to tell. Steps up to 0.6
     * are not in the way. The player is taken as standing (1.8 high): one that crawls or swims under a block (1.13+) is
     * always told that the way is blocked.
     */
    public boolean between(PredictionWorld world, double x0, double y0, double z0, double x1, double y1, double z1) {
        if (Math.abs(x1 - x0) > FARTHEST || Math.abs(y1 - y0) > FARTHEST || Math.abs(z1 - z0) > FARTHEST) {
            return true;
        }
        this.world = world;
        return blocked(x0, y0, z0, x1, y1, z1)
                && (blocked(x0, y0, z0, x1, y0, z1) || blocked(x1, y0, z1, x1, y1, z1))
                && (blocked(x0, y0, z0, x0, y1, z0) || blocked(x0, y1, z0, x1, y1, z1));
    }

    private boolean blocked(double x0, double y0, double z0, double x1, double y1, double z1) {
        double far = Math.max(Math.abs(y1 - y0), Math.max(Math.abs(x1 - x0), Math.abs(z1 - z0)));
        int steps = Math.max(1, (int) Math.ceil(far / SAMPLE));
        for (int i = 0; i <= steps; i++) {
            double t = (double) i / steps;
            if (upperBodyIn(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t, z0 + (z1 - z0) * t)) {
                return true;
            }
        }
        return false;
    }

    private boolean upperBodyIn(double x, double y, double z) {
        double half = HALF_WIDTH - 1.0E-3D;
        double minY = y + STEP;
        double maxY = y + HEIGHT - 1.0E-3D;
        boxes.clear();
        int highX = floor(x + half);
        int highY = floor(maxY);
        int highZ = floor(z + half);
        for (int bx = floor(x - half); bx <= highX; bx++) {
            for (int bz = floor(z - half); bz <= highZ; bz++) {
                for (int by = floor(minY) - 1; by <= highY; by++) {
                    BlockShapes.collect(this, bx, by, bz, x - half, minY, z - half, x + half, maxY, z + half, boxes);
                }
            }
        }
        return boxes.size() > 0 || boxes.uncertain();
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }

    @Override
    public int state(int x, int y, int z) {
        return world.serverState(x, y, z);
    }

    @Override
    public BlockTable table() {
        return world.table();
    }

    @Override
    public int protocol() {
        return world.protocol();
    }

    @Override
    public boolean viaJoins() {
        return world.viaJoins();
    }
}
