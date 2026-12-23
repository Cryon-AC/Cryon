package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/** The blocks the player's box is in: cobwebs, and what 1.14+ meets on its way. */
final class InsideBlocks {

    private final PlayerPhysics p;
    private final PlayerBox box;

    InsideBlocks(PlayerPhysics p, PlayerBox box) {
        this.p = p;
        this.box = box;
    }

    /**
     * {@code Entity.doBlockCollisions}: soul sand slows, cobweb catches (not a flying player:
     * {@code EntityPlayer.setInWeb}), for blocks inside the box shrunk by 0.001.
     */
    void blockCollisions(BlockStates w) {
        int x0 = PlayerPhysics.floor(box.minX + 0.001D);
        int y0 = PlayerPhysics.floor(box.minY + 0.001D);
        int z0 = PlayerPhysics.floor(box.minZ + 0.001D);
        int x1 = PlayerPhysics.floor(box.maxX - 0.001D);
        int y1 = PlayerPhysics.floor(box.maxY - 0.001D);
        int z1 = PlayerPhysics.floor(box.maxZ - 0.001D);
        for (int i = x0; i <= x1; i++) {
            for (int j = y0; j <= y1; j++) {
                for (int k = z0; k <= z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        p.uncertain = true;
                        continue;
                    }
                    int id = s >>> 4;
                    if (id == 88 && p.protocol < Protocols.V1_15) {
                        // From 1.15 soul sand slows by its speed factor instead (speedFactor).
                        p.motionX *= 0.4D;
                        p.motionZ *= 0.4D;
                    } else if (id == 30 && !p.flying) {
                        // BlockWeb calls setInWeb, which EntityPlayer ignores while flying.
                        p.inWeb = true;
                    }
                }
            }
        }
    }

    /**
     * The cobweb test of {@code Entity.doBlockCollisions} for the box at {@link PlayerPhysics#x}, {@link
     * PlayerPhysics#y}, {@link PlayerPhysics#z}: 1 in a web, 0 not (or flying: {@code EntityPlayer.setInWeb} ignores
     * the web), -1 a block there is unknown. For a position moved after the tick (the client's, sent).
     */
    public int webAt(BlockStates w) {
        if (p.flying) {
            return 0;
        }
        if (Protocols.modernCollision(p.protocol)) {
            box.build();
            double e = insideMargin();
            boolean wasUncertain = p.uncertain;
            p.uncertain = false;
            int b = p.body;
            boolean web = touchBlocks(w, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, e, false);
            boolean unknown = p.uncertain;
            p.uncertain = wasUncertain;
            p.body = b;
            return web ? 1 : unknown ? -1 : 0;
        }
        int x0 = PlayerPhysics.floor(p.x - PlayerPhysics.HALF_WIDTH + 0.001D);
        int y0 = PlayerPhysics.floor(p.y + 0.001D);
        int z0 = PlayerPhysics.floor(p.z - PlayerPhysics.HALF_WIDTH + 0.001D);
        int x1 = PlayerPhysics.floor(p.x + PlayerPhysics.HALF_WIDTH - 0.001D);
        int y1 = PlayerPhysics.floor(p.y + box.height() - 0.001D);
        int z1 = PlayerPhysics.floor(p.z + PlayerPhysics.HALF_WIDTH - 0.001D);
        int result = 0;
        for (int i = x0; i <= x1; i++) {
            for (int j = y0; j <= y1; j++) {
                for (int k = z0; k <= z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        result = -1;
                    } else if (s >>> 4 == 30) {
                        return 1;
                    }
                }
            }
        }
        return result;
    }

    /** True if a cobweb is within {@code m} of the box. */
    public boolean webNear(BlockStates w, double m) {
        int x0 = PlayerPhysics.floor(p.x - PlayerPhysics.HALF_WIDTH - m);
        int y0 = PlayerPhysics.floor(p.y - m);
        int z0 = PlayerPhysics.floor(p.z - PlayerPhysics.HALF_WIDTH - m);
        int x1 = PlayerPhysics.floor(p.x + PlayerPhysics.HALF_WIDTH + m);
        int y1 = PlayerPhysics.floor(p.y + PlayerPhysics.HEIGHT + m);
        int z1 = PlayerPhysics.floor(p.z + PlayerPhysics.HALF_WIDTH + m);
        for (int i = x0; i <= x1; i++) {
            for (int j = y0; j <= y1; j++) {
                for (int k = z0; k <= z1; k++) {
                    int s = w.state(i, j, k);
                    if (s != BlockStates.UNKNOWN && (s & ~BlockStates.OR_AIR) >>> 4 == 30) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * 1.14+ {@code Entity.checkInsideBlocks} after a move from {@code x0, y0, z0}: a cobweb holds the next move, soul
     * sand slows (1.14), lava sets the flag (1.14, 1.15). The box less 0.001 (1.19.3: 1.0E-7, 1.21.2: 1.0E-5) and
     * {@link #webOnTheWay}.
     */
    void enter(BlockStates w, double x0, double y0, double z0) {
        p.body &= ~Body.TOUCHED_LAVA;
        double e = insideMargin();
        boolean web = touchBlocks(w, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, e, true);
        if (!web && p.protocol >= Protocols.V1_21_2 && !p.flying && !dryOfWebs(w, x0, y0, z0)) {
            web = webOnTheWay(w, x0, y0, z0, e);
        }
        if (web && !p.flying) {
            p.inWeb = true;
            p.fallDistance = 0.0D;
            p.fallSlack = 0.0D;
        }
    }

    /**
     * 1.21.2+: a cobweb the move touched before its end. Up to 1.21.4 only a move of a block or more looks; 1.21.5+
     * takes the axes in turn (in the order of the collision) and looks where each ends; 1.21.9+ also where the first
     * began. What a part longer than the box crossed is not played.
     */
    private boolean webOnTheWay(BlockStates w, double x0, double y0, double z0, double e) {
        if (p.protocol < Protocols.V1_21_5) {
            p.uncertain |= lsq(p.x - x0, p.y - y0, p.z - z0) >= 0.9999D;
            return false;
        }
        double h = box.height();
        boolean first = p.protocol >= Protocols.V1_21_9;
        boolean zFirst = p.protocol >= Protocols.V1_21_9 ? Math.abs(p.wantedX) < Math.abs(p.wantedZ)
                : Math.abs(p.x - x0) < Math.abs(p.z - z0);
        double px = x0;
        double py = y0;
        double pz = z0;
        boolean gap = false;
        for (int i = 0; i < 3; i++) {
            boolean alongY = i == 0;
            boolean alongZ = !alongY && (i == 1) == zFirst;
            double d = alongY ? p.y - y0 : alongZ ? p.z - z0 : p.x - x0;
            if (d == 0.0D) {
                continue;
            }
            if (first && Math.abs(d) >= (double) 1.0E-5F && webIn(w, px, py, pz, h, e)) {
                return true;
            }
            first = false;
            gap |= Math.abs(d) >= (alongY ? Math.min(h, 0.9999D) : 0.6D);
            if (alongY) {
                py = p.y;
            } else if (alongZ) {
                pz = p.z;
            } else {
                px = p.x;
            }
            if (webIn(w, px, py, pz, h, e)) {
                return true;
            }
        }
        p.uncertain |= gap;
        return false;
    }

    private boolean webIn(BlockStates w, double px, double py, double pz, double h, double e) {
        return touchBlocks(w, px - PlayerPhysics.HALF_WIDTH, py, pz - PlayerPhysics.HALF_WIDTH, px
                + PlayerPhysics.HALF_WIDTH, py + h, pz + PlayerPhysics.HALF_WIDTH, e, false);
    }

    double insideMargin() {
        return Protocols.insideMargin(p.protocol);
    }

    private static double lsq(double dx, double dy, double dz) {
        return dx * dx + dy * dy + dz * dz;
    }

    /** No cobweb in the box around the whole move. */
    private boolean dryOfWebs(BlockStates w, double x0, double y0, double z0) {
        int ax = PlayerPhysics.floor(Math.min(x0, p.x) - PlayerPhysics.HALF_WIDTH);
        int bx = PlayerPhysics.floor(Math.max(x0, p.x) + PlayerPhysics.HALF_WIDTH);
        int ay = PlayerPhysics.floor(Math.min(y0, p.y));
        int by = PlayerPhysics.floor(Math.max(y0, p.y) + box.height());
        int az = PlayerPhysics.floor(Math.min(z0, p.z) - PlayerPhysics.HALF_WIDTH);
        int bz = PlayerPhysics.floor(Math.max(z0, p.z) + PlayerPhysics.HALF_WIDTH);
        for (int i = ax; i <= bx; i++) {
            for (int j = ay; j <= by; j++) {
                for (int k = az; k <= bz; k++) {
                    int s = w.state(i, j, k);
                    if (s != BlockStates.UNKNOWN && s >>> 4 == 30) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** The cells of the box less {@code e}: true if one is a cobweb; the other effects only if {@code all}. */
    boolean touchBlocks(BlockStates w, double minX, double minY, double minZ, double maxX, double maxY,
                                double maxZ, double e, boolean all) {
        int x0 = PlayerPhysics.floor(minX + e);
        int y0 = PlayerPhysics.floor(minY + e);
        int z0 = PlayerPhysics.floor(minZ + e);
        int x1 = PlayerPhysics.floor(maxX - e);
        int y1 = PlayerPhysics.floor(maxY - e);
        int z1 = PlayerPhysics.floor(maxZ - e);
        boolean web = false;
        for (int i = x0; i <= x1; i++) {
            for (int j = y0; j <= y1; j++) {
                for (int k = z0; k <= z1; k++) {
                    int s = w.state(i, j, k);
                    if (s == BlockStates.UNKNOWN) {
                        p.uncertain = true;
                        continue;
                    }
                    int id = s >>> 4;
                    if (id == 30) {
                        web = true;
                    } else if (all && id == 88 && p.protocol < Protocols.V1_15) {
                        // From 1.15 soul sand slows by its speed factor instead (speedFactor).
                        p.motionX *= 0.4D;
                        p.motionZ *= 0.4D;
                    } else if (all && Materials.lava(id) && p.protocol < Protocols.V1_16) {
                        p.body |= Body.TOUCHED_LAVA;
                    }
                }
            }
        }
        return web;
    }
}
