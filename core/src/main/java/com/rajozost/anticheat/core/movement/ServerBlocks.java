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

    private static int floor(double v) {
        return (int) Math.floor(v);
    }

    @Override
    public int state(int x, int y, int z) {
        return world.serverState(x, y, z);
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
