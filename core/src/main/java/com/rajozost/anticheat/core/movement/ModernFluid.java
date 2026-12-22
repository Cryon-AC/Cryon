package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * Water or lava around a 1.14+ player's box ({@code Entity.updateFluidHeightAndDoFluidPushing}, 1.14
 * {@code checkAndHandleWater}): how high it stands in the box and where its flow pushes. The same code in every release
 * from 1.14 to 1.21.11 but for {@code Vec3.normalize}. One scan's result is kept, nothing is allocated per scan.
 */
final class ModernFluid {

    /** A source's or falling liquid's own height, {@code 8 / 9.0F}. */
    private static final float FULL = 8 / 9.0F;

    /** The box touches the liquid's surface or stands in it. */
    boolean found;
    /** How high the liquid stands above the box's bottom (0.001 up), 0 without it. */
    double height;
    /** The mean of the flows met, scaled down below 0.4 deep. */
    double flowX;
    double flowY;
    double flowZ;
    /** A block that decides it is not known. */
    boolean uncertain;

    private BlockStates w;
    private boolean lava;
    private int protocol;
    private double fx;
    private double fy;
    private double fz;

    /** Scans the box ({@code min}, {@code max}); {@code push} false while flying (the flows are not read). */
    void scan(BlockStates w, int protocol, boolean lava, double minX, double minY, double minZ, double maxX,
              double maxY, double maxZ, boolean push) {
        this.w = w;
        this.protocol = protocol;
        this.lava = lava;
        found = false;
        uncertain = false;
        height = 0.0D;
        flowX = 0.0D;
        flowY = 0.0D;
        flowZ = 0.0D;
        double bottom = minY + 0.001D;
        int x0 = PlayerPhysics.floor(minX + 0.001D);
        int x1 = ceil(maxX - 0.001D);
        int y0 = PlayerPhysics.floor(bottom);
        int y1 = ceil(maxY - 0.001D);
        int z0 = PlayerPhysics.floor(minZ + 0.001D);
        int z1 = ceil(maxZ - 0.001D);
        int count = 0;
        for (int x = x0; x < x1; x++) {
            for (int y = y0; y < y1; y++) {
                for (int z = z0; z < z1; z++) {
                    int s = w.state(x, y, z);
                    if (!is(s)) {
                        continue;
                    }
                    double surface = (double) ((float) y + fluidHeight(s, x, y, z));
                    if (surface < bottom) {
                        continue;
                    }
                    found = true;
                    height = Math.max(surface - bottom, height);
                    if (push) {
                        flow(s, x, y, z);
                        if (height < 0.4D) {
                            fx *= height;
                            fy *= height;
                            fz *= height;
                        }
                        flowX += fx;
                        flowY += fy;
                        flowZ += fz;
                        count++;
                    }
                }
            }
        }
        if (count > 0) {
            double mean = 1.0D / (double) count;
            flowX *= mean;
            flowY *= mean;
            flowZ *= mean;
        }
        this.w = null;
    }

    /**
     * The surface of water in the block, or NaN if there is none, for the eye test; {@link #uncertain} if not known.
     */
    double surface(BlockStates w, int x, int y, int z) {
        this.w = w;
        this.lava = false;
        uncertain = false;
        int s = w.state(x, y, z);
        double h = is(s) ? (double) ((float) y + fluidHeight(s, x, y, z)) : Double.NaN;
        this.w = null;
        return h;
    }

    /** Whether the state is this liquid (not known: no, and the scan is {@link #uncertain}). */
    private boolean is(int s) {
        if (s == BlockStates.UNKNOWN) {
            uncertain = true;
            return false;
        }
        if (s <= 0xFFF) {
            return kind(s);
        }
        boolean first = kind(BlockStates.first(s));
        if (first || kind(BlockStates.second(s))) {
            uncertain = true;
        }
        return first;
    }

    private boolean kind(int s) {
        return lava ? PlayerPhysics.lava(s >>> 4) : PlayerPhysics.water(s >>> 4);
    }

    /** {@code FluidState.getHeight}: full with the same liquid above. */
    private float fluidHeight(int s, int x, int y, int z) {
        return is(w.state(x, y + 1, z)) ? 1.0F : ownHeight(s);
    }

    /** {@code getOwnHeight}: level 0 a source, 1-7 flowing, 8 and up falling. */
    private static float ownHeight(int s) {
        int level = s & 15;
        return level == 0 || level >= 8 ? FULL : (float) (8 - level) / 9.0F;
    }

    /** {@code FlowingFluid.getFlow} into {@link #fx}, {@link #fy}, {@link #fz}. */
    private void flow(int here, int x, int y, int z) {
        float own = ownHeight(here);
        fx = 0.0D;
        fy = 0.0D;
        fz = 0.0D;
        // Direction.Plane.HORIZONTAL: north, east, south, west.
        for (int d = 0; d < 4; d++) {
            int ox = d == 1 ? 1 : d == 3 ? -1 : 0;
            int oz = d == 0 ? -1 : d == 2 ? 1 : 0;
            int s = w.state(x + ox, y, z + oz);
            float drop = 0.0F;
            if (is(s)) {
                drop = own - ownHeight(s);
            } else if (s != BlockStates.UNKNOWN && !anyLiquid(s) && !blocksMotion(s)) {
                int below = w.state(x + ox, y - 1, z + oz);
                if (is(below)) {
                    drop = own - (ownHeight(below) - 0.8888889F);
                }
            }
            if (drop != 0.0F) {
                fx += (double) ((float) ox * drop);
                fz += (double) ((float) oz * drop);
            }
        }
        if ((here & 15) >= 8) {
            for (int d = 0; d < 4; d++) {
                int ox = d == 1 ? 1 : d == 3 ? -1 : 0;
                int oz = d == 0 ? -1 : d == 2 ? 1 : 0;
                if (solidFace(x + ox, y, z + oz) || solidFace(x + ox, y + 1, z + oz)) {
                    normalize();
                    fy -= 6.0D;
                    break;
                }
            }
        }
        normalize();
    }

    private void normalize() {
        double lsq = fx * fx + fy * fy + fz * fz;
        double len = length(lsq);
        if (len < (protocol >= Protocols.V1_21_2 ? (double) 1.0E-5F : 1.0E-4D)) {
            fx = 0.0D;
            fy = 0.0D;
            fz = 0.0D;
            return;
        }
        fx /= len;
        fy /= len;
        fz /= len;
    }

    /** {@code Vec3.length}: a float's root before 1.17. */
    private double length(double lsq) {
        return protocol >= Protocols.V1_17 ? Math.sqrt(lsq) : (double) (float) Math.sqrt(lsq);
    }

    private static boolean anyLiquid(int s) {
        int id = BlockStates.first(s) >>> 4;
        return PlayerPhysics.water(id) || PlayerPhysics.lava(id);
    }

    private boolean blocksMotion(int s) {
        boolean first = BlockShapes.blocksMovement(BlockStates.first(s) >>> 4);
        if (BlockStates.twoStates(s) && first != BlockShapes.blocksMovement(BlockStates.second(s) >>> 4)) {
            uncertain = true;
        }
        return first;
    }

    /**
     * {@code FlowingFluid.isSolidFace}: a sturdy side that is neither this liquid nor ice. Known for full cubes and for
     * blocks without a box; the others leave the scan {@link #uncertain}.
     */
    private boolean solidFace(int x, int y, int z) {
        int s = w.state(x, y, z);
        if (is(s) || s == BlockStates.UNKNOWN) {
            return false;
        }
        int id = BlockStates.first(s) >>> 4;
        if (id == 0 || id == 79 || PlayerPhysics.water(id) || PlayerPhysics.lava(id)) {
            uncertain |= BlockStates.twoStates(s);
            return false;
        }
        if (BlockStates.twoStates(s) || id == 18 || id == 161) {
            // Leaves: sturdy or not by release.
            uncertain = true;
            return false;
        }
        if (id == 88 || BlockShapes.fullCube(id)) {
            return true;
        }
        if (!BlockShapes.passable(id)) {
            uncertain = true;
        }
        return false;
    }

    private static int ceil(double v) {
        int i = (int) v;
        return v > (double) i ? i + 1 : i;
    }
}
