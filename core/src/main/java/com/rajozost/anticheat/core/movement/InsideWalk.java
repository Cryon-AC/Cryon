package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * What the blocks a 1.14+ player is in do to it ({@code Entity.checkInsideBlocks}): a cobweb and the like hold its next
 * move, bubbles carry it, honey slows its fall. Up to 1.21.1 those its move ended in; from 1.21.2 also those on the way,
 * by the release's own search, for some of them count each block and in its order. One visit per block and tick.
 */
final class InsideWalk {

    /** {@link PlayerPhysics#stuckIn}: a cobweb with Weaving, beside the {@link BlockTable#kind}s. */
    static final int WEAVING_WEB = 31;

    /** Taken off the box ({@code deflate(1.0E-5F)}), and how near a side a hit counts in its block. */
    private static final double HAIR = (double) 1.0E-5F;
    private static final double CLIP = 1.0E-7D;
    /** 1.21.9+: a move looks at no more blocks along its way than this, which only a very long one has. */
    private static final int STEPS = 16;
    /** No longer move is looked through: what it met is not known. A client may send any, so this bounds the work. */
    private static final int LONGEST = 16;

    private final PlayerPhysics p;
    private final PlayerBox box;
    private final SpecialMotion honey = new SpecialMotion();
    private final long[] met = new long[64];
    private int count;
    private boolean goesOn;
    private BlockStates w;

    /** The box at the end of the part of the move looked at, less a hair. */
    private double minX;
    private double minY;
    private double minZ;
    private double maxX;
    private double maxY;
    private double maxZ;
    /** The part of the move looked at. */
    private double fromX;
    private double fromY;
    private double fromZ;
    private double wayX;
    private double wayY;
    private double wayZ;
    /** 1.21.9+: a part of a block or more counts for every block on it, a shorter one where it ends. */
    private boolean far;
    private boolean directed;
    /** {@link #held}: the other blocks do nothing. */
    private boolean onlyHolds;

    InsideWalk(PlayerPhysics p, PlayerBox box) {
        this.p = p;
        this.box = box;
    }

    /** The next move is one more of the same tick. */
    void goesOn() {
        goesOn = true;
    }

    /** The move that ended at the player's position came from {@code x0, y0, z0}. */
    void pass(BlockStates w, double x0, double y0, double z0) {
        count = goesOn ? count : 0;
        goesOn = false;
        if (p.flying) {
            return;
        }
        if (!(Math.abs(p.x - x0) + Math.abs(p.y - y0) + Math.abs(p.z - z0) <= LONGEST)) {
            p.uncertain = true;
            return;
        }
        if (!actsNear(w, x0, y0, z0)) {
            return;
        }
        this.w = w;
        directed = p.protocol >= Protocols.V1_21_9;
        if (p.protocol < Protocols.V1_21_2) {
            ended();
        } else if (p.protocol < Protocols.V1_21_5) {
            part(x0, y0, z0, p.x, p.y, p.z);
        } else {
            axes(x0, y0, z0);
        }
        this.w = null;
    }

    /**
     * What holds the player after the move that ended at its position from {@code x0, y0, z0}, and nothing else of it:
     * as {@link InsideBlocks#webAt}.
     */
    int held(BlockStates w, double x0, double y0, double z0) {
        boolean web = p.inWeb;
        boolean uncertain = p.uncertain;
        p.inWeb = false;
        p.uncertain = false;
        onlyHolds = true;
        pass(w, x0, y0, z0);
        onlyHolds = false;
        int held = p.inWeb ? 1 : p.uncertain ? -1 : 0;
        p.inWeb = web;
        p.uncertain = uncertain;
        return held;
    }

    /** A block that acts, or one not known, in the box around the whole move. */
    private boolean actsNear(BlockStates w, double x0, double y0, double z0) {
        boolean ends = p.protocol >= Protocols.V26_4 && (p.y < y0 || p.fallDistance != 0.0D);
        int bx = PlayerPhysics.floor(Math.max(x0, p.x) + PlayerPhysics.HALF_WIDTH);
        int by = PlayerPhysics.floor(Math.max(y0, p.y) + box.height());
        int bz = PlayerPhysics.floor(Math.max(z0, p.z) + PlayerPhysics.HALF_WIDTH);
        for (int i = PlayerPhysics.floor(Math.min(x0, p.x) - PlayerPhysics.HALF_WIDTH); i <= bx; i++) {
            for (int j = PlayerPhysics.floor(Math.min(y0, p.y)); j <= by; j++) {
                for (int k = PlayerPhysics.floor(Math.min(z0, p.z) - PlayerPhysics.HALF_WIDTH); k <= bz; k++) {
                    int s = w.state(i, j, k);
                    if (s != 0 && (s < 0 || ends && FallCount.mayEnd(w, s) || BlockEffects.actsInside(w, BlockStates.first(s))
                            || BlockStates.twoStates(s) && BlockEffects.actsInside(w, BlockStates.second(s)))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Up to 1.21.1: the blocks the box is in now. */
    private void ended() {
        endBox(p.x, p.y, p.z, Protocols.insideMargin(p.protocol));
        for (int i = PlayerPhysics.floor(minX); i <= PlayerPhysics.floor(maxX); i++) {
            for (int j = PlayerPhysics.floor(minY); j <= PlayerPhysics.floor(maxY); j++) {
                for (int k = PlayerPhysics.floor(minZ); k <= PlayerPhysics.floor(maxZ); k++) {
                    meet(i, j, k);
                }
            }
        }
    }

    /**
     * 1.21.5+: one axis after the other, up or down first, then the longer way of the move ({@code axisStepOrder}: 1.21.9+
     * of the one it wanted).
     */
    private void axes(double x0, double y0, double z0) {
        double dx = p.x - x0;
        double dy = p.y - y0;
        double dz = p.z - z0;
        if (dx * dx + dy * dy + dz * dz <= 0.0D) {
            part(x0, y0, z0, p.x, p.y, p.z);
            return;
        }
        boolean zFirst = directed ? Math.abs(p.wantedX) < Math.abs(p.wantedZ) : Math.abs(dx) < Math.abs(dz);
        double y = y0 + dy;
        int steps = 0;
        if (dy != 0.0D) {
            steps += part(x0, y0, z0, x0, y, z0);
        }
        double x = x0;
        double z = z0;
        if (zFirst && dz != 0.0D) {
            steps += part(x, y, z, x, y, z + dz);
            z += dz;
        }
        if (dx != 0.0D) {
            steps += part(x, y, z, x + dx, y, z);
            x += dx;
        }
        if (!zFirst && dz != 0.0D) {
            steps += part(x, y, z, x, y, z + dz);
        }
        p.uncertain |= directed && steps >= STEPS;
    }

    /** One straight part of the move. Answers its steps, one more where the client may count one less. */
    private int part(double fromX, double fromY, double fromZ, double toX, double toY, double toZ) {
        double dx = toX - fromX;
        double dy = toY - fromY;
        double dz = toZ - fromZ;
        this.fromX = fromX;
        this.fromY = fromY;
        this.fromZ = fromZ;
        wayX = dx;
        wayY = dy;
        wayZ = dz;
        double lsq = dx * dx + dy * dy + dz * dz;
        endBox(toX, toY, toZ, HAIR);
        far = lsq > 0.9999900000002526D * 0.9999900000002526D;
        if (lsq < (double) (directed ? 1.0E-5F * 1.0E-5F : 0.99999F * 0.99999F)) {
            endCells();
            return 1;
        }
        if (!directed) {
            along(minX, minY, minZ, dx, dy, dz, -1, -1, -1);
            endCells();
            return 1;
        }
        towards(PlayerPhysics.floor(minX - dx), PlayerPhysics.floor(minY - dy), PlayerPhysics.floor(minZ - dz),
                PlayerPhysics.floor(maxX - dx), PlayerPhysics.floor(maxY - dy), PlayerPhysics.floor(maxZ - dz),
                dx, dy, dz);
        int steps = alongCorner(dx, dy, dz);
        towards(PlayerPhysics.floor(minX), PlayerPhysics.floor(minY), PlayerPhysics.floor(minZ),
                PlayerPhysics.floor(maxX), PlayerPhysics.floor(maxY), PlayerPhysics.floor(maxZ), dx, dy, dz);
        return steps + 2;
    }

    private void endBox(double x, double y, double z, double less) {
        minX = x - PlayerPhysics.HALF_WIDTH + less;
        minY = y + less;
        minZ = z - PlayerPhysics.HALF_WIDTH + less;
        maxX = x + PlayerPhysics.HALF_WIDTH - less;
        maxY = y + box.height() - less;
        maxZ = z + PlayerPhysics.HALF_WIDTH - less;
    }

    /** {@code BlockPos.betweenClosed}. */
    private void endCells() {
        for (int k = PlayerPhysics.floor(minZ); k <= PlayerPhysics.floor(maxZ); k++) {
            for (int j = PlayerPhysics.floor(minY); j <= PlayerPhysics.floor(maxY); j++) {
                for (int i = PlayerPhysics.floor(minX); i <= PlayerPhysics.floor(maxX); i++) {
                    meet(i, j, k);
                }
            }
        }
    }

    /** {@code BlockPos.betweenCornersInDirection}: from the side the move comes from. */
    private void towards(int ax, int ay, int az, int bx, int by, int bz, double dx, double dy, double dz) {
        int x = dx >= 0.0D ? Math.min(ax, bx) : Math.max(ax, bx);
        int y = dy >= 0.0D ? Math.min(ay, by) : Math.max(ay, by);
        int z = dz >= 0.0D ? Math.min(az, bz) : Math.max(az, bz);
        int sx = dx >= 0.0D ? 1 : -1;
        int sy = dy >= 0.0D ? 1 : -1;
        int sz = dz >= 0.0D ? 1 : -1;
        boolean zFirst = Math.abs(dx) < Math.abs(dz);
        int second = Math.abs(zFirst ? bz - az : bx - ax);
        int third = Math.abs(zFirst ? bx - ax : bz - az);
        for (int j = 0; j <= Math.abs(by - ay); j++) {
            for (int a = 0; a <= second; a++) {
                for (int b = 0; b <= third; b++) {
                    meet(x + sx * (zFirst ? b : a), y + sy * j, z + sz * (zFirst ? a : b));
                }
            }
        }
    }

    /** 1.21.9+: along the way of the corner that goes in front ({@code getFurthestCorner}). */
    private int alongCorner(double dx, double dy, double dz) {
        int sx = dx >= 0.0D ? 1 : -1;
        int sy = dy >= 0.0D ? 1 : -1;
        int sz = dz >= 0.0D ? 1 : -1;
        double ax = Math.abs(dx);
        double ay = Math.abs(dy);
        double az = Math.abs(dz);
        int cx = ax <= ay && ax <= az ? -sx : ay <= az ? sz : -sy;
        int cy = ax <= ay && ax <= az ? -sz : ay <= az ? -sy : sx;
        int cz = ax <= ay && ax <= az ? sy : ay <= az ? -sx : -sz;
        double x = minX + (maxX - minX) * 0.5D + (maxX - minX) * 0.5D * (double) cx;
        double y = minY + (maxY - minY) * 0.5D + (maxY - minY) * 0.5D * (double) cy;
        double z = minZ + (maxZ - minZ) * 0.5D + (maxZ - minZ) * 0.5D * (double) cz;
        return along(x, y, z, dx, dy, dz, cx, cy, cz);
    }

    /**
     * {@code BlockGetter.addCollisionsAlongTravel}: the blocks the corner {@code cx, cy, cz} of the box enters on its way
     * to {@code x, y, z}, each with those the rest of the box is in then.
     */
    private int along(double x, double y, double z, double dx, double dy, double dz, int cx, int cy, int cz) {
        double fromX = x - dx;
        double fromY = y - dy;
        double fromZ = z - dz;
        int bx = PlayerPhysics.floor(fromX);
        int by = PlayerPhysics.floor(fromY);
        int bz = PlayerPhysics.floor(fromZ);
        int sx = (int) Math.signum(dx);
        int sy = (int) Math.signum(dy);
        int sz = (int) Math.signum(dz);
        double stepX = step(dx);
        double stepY = step(dy);
        double stepZ = step(dz);
        double tx = stepX * (sx > 0 ? 1.0D - (fromX - bx) : fromX - bx);
        double ty = stepY * (sy > 0 ? 1.0D - (fromY - by) : fromY - by);
        double tz = stepZ * (sz > 0 ? 1.0D - (fromZ - bz) : fromZ - bz);
        int hits = 0;
        for (int steps = 0; tx <= 1.0D || ty <= 1.0D || tz <= 1.0D; steps++) {
            if (tx < ty && tx < tz) {
                bx += sx;
                tx += stepX;
            } else if (tx >= ty && ty < tz) {
                by += sy;
                ty += stepY;
            } else {
                bz += sz;
                tz += stepZ;
            }
            if (steps > (directed ? 2 * LONGEST : STEPS)) {
                break;
            }
            double t = enters(bx, by, bz, fromX, fromY, fromZ, x - fromX, y - fromY, z - fromZ);
            if (t != t) {
                continue;
            }
            hits++;
            int ox = PlayerPhysics.floor(inCell(fromX + t * (x - fromX), bx) - (maxX - minX) * (double) cx);
            int oy = PlayerPhysics.floor(inCell(fromY + t * (y - fromY), by) - (maxY - minY) * (double) cy);
            int oz = PlayerPhysics.floor(inCell(fromZ + t * (z - fromZ), bz) - (maxZ - minZ) * (double) cz);
            if (directed) {
                towards(bx, by, bz, ox, oy, oz, dx, dy, dz);
            } else {
                block(bx, by, bz, ox, oy, oz);
            }
        }
        return hits;
    }

    private void block(int ax, int ay, int az, int bx, int by, int bz) {
        for (int i = ax; i <= bx; i++) {
            for (int j = ay; j <= by; j++) {
                for (int k = az; k <= bz; k++) {
                    meet(i, j, k);
                }
            }
        }
    }

    private static double step(double d) {
        return d == 0.0D ? Double.MAX_VALUE : Math.signum(d) / d;
    }

    private static double inCell(double v, int cell) {
        double low = (double) cell + HAIR;
        return v < low ? low : Math.min(v, (double) cell + 1.0D - HAIR);
    }

    /** {@code AABB.clip} of a block: how far along the way it is entered, NaN if it is not. */
    private static double enters(int bx, int by, int bz, double x, double y, double z, double dx, double dy,
                                 double dz) {
        double t = 1.0D;
        t = side(t, dx, dy, dz, bx, by, bz, x, y, z);
        t = side(t, dy, dz, dx, by, bz, bx, y, z, x);
        t = side(t, dz, dx, dy, bz, bx, by, z, x, y);
        return t < 1.0D ? t : Double.NaN;
    }

    private static double side(double best, double d, double d1, double d2, int cell, int cell1, int cell2, double v,
                               double v1, double v2) {
        if (!(Math.abs(d) > CLIP)) {
            return best;
        }
        double t = ((double) (d > 0.0D ? cell : cell + 1) - v) / d;
        double at1 = v1 + t * d1;
        double at2 = v2 + t * d2;
        return 0.0D < t && t < best && cell1 - CLIP < at1 && at1 < cell1 + 1 + CLIP && cell2 - CLIP < at2
                && at2 < cell2 + 1 + CLIP ? t : best;
    }

    private void meet(int x, int y, int z) {
        int s = w.state(x, y, z);
        if (s == 0) {
            return;
        }
        if (s == BlockStates.UNKNOWN) {
            p.uncertain = true;
            return;
        }
        int kind = BlockEffects.kind(w, BlockStates.first(s));
        p.uncertain |= BlockStates.twoStates(s) && kind != BlockEffects.kind(w, BlockStates.second(s));
        if (kind == BlockTable.POWDER_SNOW && PlayerShapes.overSnow(p, Math.min(fromY, fromY + wayY), y)) {
            // Not in it, and not met either: a cobweb met after it ends the fall, and the next look is in it.
            return;
        }
        boolean ends = !onlyHolds && p.protocol >= Protocols.V26_4 && FallCount.mayEnd(w, s);
        if (!ends && !BlockEffects.actsInside(w, BlockStates.first(s)) || seen(x, y, z)) {
            return;
        }
        if (ends) {
            p.falls.meet(w, s, x, y, z, fromX, fromY, fromZ, wayX, wayY, wayZ);
        }
        if (onlyHolds && !BlockEffects.mayStick(w, s)) {
            return;
        }
        if (kind == BlockTable.HONEY) {
            slide(x, y, z);
        } else if (kind == BlockTable.BUBBLES_UP || kind == BlockTable.BUBBLES_DOWN) {
            if (!directed || far || minX < x + 1 && maxX > x && minY < y + 1 && maxY > y && minZ < z + 1 && maxZ > z) {
                bubbles(x, y, z, kind == BlockTable.BUBBLES_DOWN);
            }
        } else if (kind == BlockTable.POWDER_SNOW) {
            snow();
        } else if (kind == BlockTable.COBWEB || kind == BlockTable.BERRY_BUSH) {
            stick(kind == BlockTable.COBWEB && p.own.weaving ? WEAVING_WEB : kind);
        }
    }

    private boolean seen(int x, int y, int z) {
        long key = ((long) x & 0x3FFFFFFL) << 38 | ((long) z & 0x3FFFFFFL) << 12 | (long) y & 0xFFFL;
        for (int i = 0; i < count; i++) {
            if (met[i] == key) {
                return true;
            }
        }
        if (count == met.length) {
            p.uncertain = true;
            return true;
        }
        met[count++] = key;
        return false;
    }

    /** {@code Player.makeStuckInBlock}: the last one counts. */
    private void stick(int kind) {
        p.inWeb = true;
        p.stuckIn = kind;
        p.falls.reset();
    }

    /** Powder snow holds only who has its feet in it. */
    private void snow() {
        p.body |= Body.IN_SNOW;
        int feet = w.state(PlayerPhysics.floor(p.x), PlayerPhysics.floor(p.y), PlayerPhysics.floor(p.z));
        if (feet == BlockStates.UNKNOWN || BlockStates.twoStates(feet)) {
            p.uncertain = true;
        } else if (BlockEffects.kind(w, feet) == BlockTable.POWDER_SNOW) {
            stick(BlockTable.POWDER_SNOW);
        }
    }

    private void slide(int x, int y, int z) {
        if (SpecialMotion.honeySliding(p.protocol, p.onGround, p.x, p.y, p.z, p.motionY, x, y, z, 0.6F)) {
            honey.set(p.motionX, p.motionY, p.motionZ).honeySlide(p.protocol);
            p.motionX = honey.motionX;
            p.motionY = honey.motionY;
            p.motionZ = honey.motionZ;
            p.falls.reset();
        }
    }

    private void bubbles(int x, int y, int z, boolean down) {
        int above = w.state(x, y + 1, z);
        if (above == BlockStates.UNKNOWN || BlockStates.twoStates(above)) {
            p.uncertain = true;
            return;
        }
        BlockTable table = w.table();
        boolean nothing = above == 0 || table.boxes(above).length == 0 && table.fluid(above) == BlockTable.DRY;
        if (SpecialMotion.bubbleColumnTop(p.protocol, above == 0, nothing)) {
            p.motionY = SpecialMotion.bubbleAbove(p.motionY, down);
            return;
        }
        p.motionY = SpecialMotion.bubbleInside(p.motionY, down);
        p.falls.reset();
    }
}
