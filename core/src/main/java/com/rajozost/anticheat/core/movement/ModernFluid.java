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

    private final BoxList boxes = new BoxList();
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
        double from = protocol >= Protocols.V26_1 ? minY : bottom;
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
                    double surface = top(y, fluidHeight(s, x, y, z));
                    if (surface < bottom) {
                        continue;
                    }
                    found = true;
                    height = Math.max(surface - from, height);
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
            boolean none = protocol >= Protocols.V26_1
                    && flowX * flowX + flowY * flowY + flowZ * flowZ < (double) 1.0E-5F;
            double mean = none ? 0.0D : 1.0D / (double) count;
            flowX *= mean;
            flowY *= mean;
            flowZ *= mean;
        }
        this.w = null;
    }

    /**
     * The surface of water in the block, or NaN if there is none; {@code eyes}: for the eye test. {@link #uncertain} if
     * not known.
     */
    double surface(BlockStates w, int x, int y, int z, boolean eyes) {
        this.w = w;
        this.lava = false;
        uncertain = false;
        int s = w.state(x, y, z);
        double h = !is(s) ? Double.NaN : eyes && roofed(s, x, y, z) ? (double) (y + 1)
                : top(y, fluidHeight(s, x, y, z));
        this.w = null;
        return h;
    }

    /** {@code Entity.updateFluidOnEyes}: whether water covers the eyes at {@code eye}. Or {@link #uncertain}. */
    boolean covers(BlockStates w, int protocol, double x, double eye, double z) {
        if (protocol >= Protocols.V1_16 && protocol < Protocols.V1_20_5) {
            eye -= (double) 0.11111111F;
        }
        double surface = surface(w, PlayerPhysics.floor(x), PlayerPhysics.floor(eye), PlayerPhysics.floor(z), true);
        if (protocol < Protocols.V1_16) {
            surface = (double) ((float) surface + 0.11111111F);
        }
        return eye < surface || eye == surface && protocol >= Protocols.V26_1;
    }

    /** The surface of lava in the block, or NaN if there is none. */
    double lavaSurface(BlockStates w, int x, int y, int z) {
        this.w = w;
        this.lava = true;
        uncertain = false;
        int s = w.state(x, y, z);
        double h = is(s) ? top(y, fluidHeight(s, x, y, z)) : Double.NaN;
        this.w = null;
        return h;
    }

    /** The surface of the block's water alone, with none above it; NaN if there is none. */
    double ownSurface(BlockStates w, int x, int y, int z) {
        this.w = w;
        this.lava = false;
        uncertain = false;
        int s = w.state(x, y, z);
        double h = is(s) ? top(y, ownHeight(s)) : Double.NaN;
        this.w = null;
        return h;
    }

    /** 26.4+ {@code FluidState.getHeightForCamera}: a source under a block with a whole underside is full. */
    private boolean roofed(int s, int x, int y, int z) {
        if (w.protocol() < Protocols.V26_4 || BlockEffects.level(w, BlockStates.first(s)) != 0) {
            return false;
        }
        boxes.clear();
        BlockShapes.collect(w, x, y + 1, z, x, y + 1, z, x + 1, y + 2, z + 1, boxes);
        uncertain |= boxes.uncertain();
        double covered = 0.0D;
        for (int i = 0; i < boxes.size(); i++) {
            if (boxes.minY(i) == y + 1) {
                covered += (boxes.maxX(i) - boxes.minX(i)) * (boxes.maxZ(i) - boxes.minZ(i));
            }
        }
        return covered > 1.0D - 1.0E-6D;
    }

    /** Whether the state is this liquid (not known: no, and the scan is {@link #uncertain}). */
    private boolean is(int s) {
        if (s == BlockStates.UNKNOWN) {
            uncertain = true;
            return false;
        }
        if (!BlockStates.twoStates(s)) {
            return kind(s);
        }
        boolean first = kind(BlockStates.first(s));
        if (first || kind(BlockStates.second(s))) {
            uncertain = true;
        }
        return first;
    }

    private boolean kind(int s) {
        return lava ? BlockEffects.lava(w, s) : BlockEffects.water(w, s);
    }

    /** The surface of a liquid in a cell at {@code y}: a float's sum until 26.1. */
    private double top(int y, float height) {
        return w.protocol() >= Protocols.V26_1 ? (double) y + (double) height : (double) ((float) y + height);
    }

    /** {@code FluidState.getHeight}: full with the same liquid above. */
    private float fluidHeight(int s, int x, int y, int z) {
        return is(w.state(x, y + 1, z)) ? 1.0F : ownHeight(s);
    }

    /** {@code getOwnHeight}: level 0 a source, 1-7 flowing, 8 and up falling. Of two states the one that {@link #is}. */
    private float ownHeight(int s) {
        int level = BlockEffects.level(w, BlockStates.first(s));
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
        if (BlockEffects.level(w, BlockStates.first(here)) >= 8) {
            for (int d = 0; d < 4; d++) {
                int ox = d == 1 ? 1 : d == 3 ? -1 : 0;
                int oz = d == 0 ? -1 : d == 2 ? 1 : 0;
                if (solidFace(x + ox, y, z + oz, d) || solidFace(x + ox, y + 1, z + oz, d)) {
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

    private boolean anyLiquid(int s) {
        boolean first = BlockEffects.liquid(w, BlockStates.first(s));
        if (BlockStates.twoStates(s) && first != BlockEffects.liquid(w, BlockStates.second(s))) {
            uncertain = true;
        }
        return first;
    }

    private boolean blocksMotion(int s) {
        boolean first = BlockEffects.blocksMotion(w, BlockStates.first(s));
        if (BlockStates.twoStates(s) && first != BlockEffects.blocksMotion(w, BlockStates.second(s))) {
            uncertain = true;
        }
        return first;
    }

    /**
     * {@code FlowingFluid.isSolidFace}: the side {@code d} (as in {@link #flow}) is sturdy and neither this liquid nor
     * ice.
     */
    private boolean solidFace(int x, int y, int z, int d) {
        int s = w.state(x, y, z);
        if (is(s) || s == BlockStates.UNKNOWN) {
            return false;
        }
        if (BlockStates.twoStates(s)) {
            uncertain = true;
            return false;
        }
        if (BlockEffects.tabled(w, s)) {
            return w.table().is(s, BlockTable.STURDY << d);
        }
        int id = s >>> 4;
        if (id == 0 || id == 79 || Materials.water(id) || Materials.lava(id)) {
            return false;
        }
        boxes.clear();
        boolean sturdy = BlockShapes.sturdySide(w, x, y, z, id, s & 15, d, boxes);
        uncertain |= boxes.uncertain();
        return sturdy;
    }

    private static int ceil(double v) {
        int i = (int) v;
        return v > (double) i ? i + 1 : i;
    }
}
