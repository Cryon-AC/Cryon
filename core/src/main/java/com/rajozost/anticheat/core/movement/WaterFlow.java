package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** The 1.8 water and lava tests, and the push of a flow. */
final class WaterFlow {

    private final PlayerPhysics p;
    private final PlayerBox box;

    /** What {@link #waterPush} last added to the motion. */
    boolean flows;
    double flowedX;
    double flowedY;
    double flowedZ;
    private double flowX;
    private double flowY;
    private double flowZ;

    WaterFlow(PlayerPhysics p, PlayerBox box) {
        this.p = p;
        this.box = box;
    }

    /** {@code Entity.isInLava}: lava anywhere in the box shrunk by 0.1 sideways and 0.4 vertically. */
    boolean inLava() {
        return p.inLava;
    }

    private boolean lavaAround(BlockStates w) {
        box.build();
        return anyMaterial(w, box.minX + 0.10000000149011612D, box.minY + 0.4000000059604645D, box.minZ
                + 0.10000000149011612D,
                box.maxX - 0.10000000149011612D, box.maxY - 0.4000000059604645D, box.maxZ - 0.10000000149011612D, true);
    }

    private boolean anyMaterial(BlockStates w, double minX, double minY, double minZ, double maxX, double maxY,
                                double maxZ, boolean lavaWanted) {
        int x0 = PlayerPhysics.floor(minX);
        int x1 = PlayerPhysics.floor(maxX + 1.0D);
        int y0 = PlayerPhysics.floor(minY);
        int y1 = PlayerPhysics.floor(maxY + 1.0D);
        int z0 = PlayerPhysics.floor(minZ);
        int z1 = PlayerPhysics.floor(maxZ + 1.0D);
        for (int i = x0; i < x1; i++) {
            for (int j = y0; j < y1; j++) {
                for (int k = z0; k < z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        p.uncertain = true;
                        continue;
                    }
                    int id = s >>> 4;
                    if (lavaWanted ? Materials.lava(id) : Materials.water(id)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * {@code Entity.handleWaterMovement} at the start of the tick (onEntityUpdate): water reaching the box shrunk by
     * 0.4 vertically and 0.001 everywhere, up to its surface height; adds 0.014 along the normalised sum of the flows.
     * Also decides lava for this tick.
     */
    boolean handleWater(BlockStates w, boolean pushed) {
        p.inLava = lavaAround(w);
        box.build();
        return waterPush(w, pushed);
    }

    /**
     * {@code Entity.handleWaterMovement} without the lava test: the water test and its push, for the current box. The
     * push only if {@code pushed} ({@code isPushedByWater}: not flying); the water counts either way.
     */
    boolean waterPush(BlockStates w, boolean pushed) {
        double minX = box.minX + 0.001D;
        double minY = box.minY + 0.4000000059604645D + 0.001D;
        double minZ = box.minZ + 0.001D;
        double maxX = box.maxX - 0.001D;
        double maxY = box.maxY - 0.4000000059604645D - 0.001D;
        double maxZ = box.maxZ - 0.001D;
        int x0 = PlayerPhysics.floor(minX);
        int x1 = PlayerPhysics.floor(maxX + 1.0D);
        int y0 = PlayerPhysics.floor(minY);
        int y1 = PlayerPhysics.floor(maxY + 1.0D);
        int z0 = PlayerPhysics.floor(minZ);
        int z1 = PlayerPhysics.floor(maxZ + 1.0D);
        boolean found = false;
        double fx = 0.0D;
        double fy = 0.0D;
        double fz = 0.0D;
        for (int i = x0; i < x1; i++) {
            for (int j = y0; j < y1; j++) {
                for (int k = z0; k < z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        p.uncertain = true;
                        continue;
                    }
                    if (!Materials.water(s >>> 4)) {
                        continue;
                    }
                    int level = s & 15;
                    double surface = (double) ((float) (j + 1) - Materials.liquidHeight(level));
                    // World.handleMaterialAcceleration compares the block-rounded top, floor(maxY + 1).
                    if ((double) y1 >= surface) {
                        found = true;
                        flow(w, i, j, k);
                        fx += flowX;
                        fy += flowY;
                        fz += flowZ;
                    }
                }
            }
        }
        double len = (double) (float) Math.sqrt(fx * fx + fy * fy + fz * fz);
        flows = false;
        if (len > 0.0D && pushed) {
            if (len < 1.0E-4D) {
                fx = fy = fz = 0.0D;
            } else {
                fx /= len;
                fy /= len;
                fz /= len;
            }
            flows = true;
            flowedX = fx * 0.014D;
            flowedY = fy * 0.014D;
            flowedZ = fz * 0.014D;
            p.motionX += flowedX;
            p.motionY += flowedY;
            p.motionZ += flowedZ;
        }
        return found;
    }

    /** {@code BlockLiquid.getFlowVector} for water, normalised (Vec3.normalize with a float length). */
    private void flow(BlockStates w, int x, int y, int z) {
        int here = w.state(x, y, z);
        int decay = Materials.decay(here);
        double vx = 0.0D;
        double vy = 0.0D;
        double vz = 0.0D;
        // EnumFacing.Plane.HORIZONTAL: north, east, south, west.
        for (int f = 0; f < 4; f++) {
            int ox = f == 1 ? 1 : f == 3 ? -1 : 0;
            int oz = f == 0 ? -1 : f == 2 ? 1 : 0;
            int s = w.state(x + ox, y, z + oz);
            if (s == BlockStates.UNKNOWN) {
                p.uncertain = true;
                continue;
            }
            int j = Materials.decay(s);
            if (j < 0) {
                if (!Materials.blocksMovement(s >>> 4)) {
                    int below = w.state(x + ox, y - 1, z + oz);
                    if (below == BlockStates.UNKNOWN) {
                        p.uncertain = true;
                        continue;
                    }
                    j = Materials.decay(below);
                    if (j >= 0) {
                        int k = j - (decay - 8);
                        vx += ox * k;
                        vz += oz * k;
                    }
                }
            } else {
                int l = j - decay;
                vx += ox * l;
                vz += oz * l;
            }
        }
        if ((here & 15) >= 8) {
            for (int f = 0; f < 4; f++) {
                int ox = f == 1 ? 1 : f == 3 ? -1 : 0;
                int oz = f == 0 ? -1 : f == 2 ? 1 : 0;
                if (solidSide(w, x + ox, y, z + oz) || solidSide(w, x + ox, y + 1, z + oz)) {
                    double len = (double) (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
                    if (len < 1.0E-4D) {
                        vx = vy = vz = 0.0D;
                    } else {
                        vx /= len;
                        vy /= len;
                        vz /= len;
                    }
                    vy += -6.0D;
                    break;
                }
            }
        }
        double len = (double) (float) Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (len < 1.0E-4D) {
            flowX = flowY = flowZ = 0.0D;
        } else {
            flowX = vx / len;
            flowY = vy / len;
            flowZ = vz / len;
        }
    }

    /**
     * {@code BlockLiquid.isBlockSolid} for a horizontal side: a solid material that is neither water nor ice. 1.12+: by
     * {@code Block.getBlockFaceShape}, only opaque cubes ({@link BlockShapes#solidFace}).
     */
    private boolean solidSide(BlockStates w, int x, int y, int z) {
        int s = w.state(x, y, z);
        if (s == BlockStates.UNKNOWN) {
            p.uncertain = true;
            return false;
        }
        int id = s >>> 4;
        return p.protocol >= Protocols.V1_12 ? BlockShapes.solidFace(id) : !Materials.water(id) && id != 79
                && Materials.solidMaterial(id);
    }
}
