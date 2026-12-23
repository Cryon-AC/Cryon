package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;

/**
 * The block a click goes to ({@code BlockGetter.clip} over the outlines of a {@link BlockTable}), for the items that aim
 * by themselves: buckets and lily pads. Rare, so nothing is prepared; one instance per thread.
 */
public final class BlockRay {

    /** The states along the ray. */
    public interface Cells {
        int state(int x, int y, int z);
    }

    /** The cell hit and the side of it: 0 down, 1 up, 2 north, 3 south, 4 west, 5 east. */
    public int x;
    public int y;
    public int z;
    public int face;
    /** How far along {@code d}; 0 if the ray begins inside it. */
    public double nearest;

    /** Casts from the eye along {@code d}, its whole length; {@code fluids}: a fluid's source stops it too. */
    public boolean cast(BlockTable table, Cells cells, boolean fluids, double ex, double ey, double ez, double dx,
                        double dy, double dz) {
        int cx = (int) Math.floor(ex);
        int cy = (int) Math.floor(ey);
        int cz = (int) Math.floor(ez);
        while (true) {
            int state = cells.state(cx, cy, cz);
            if (state == BlockStates.UNKNOWN) {
                return false;
            }
            if (state != 0) {
                nearest = Double.MAX_VALUE;
                if (table.is(state, BlockTable.UNSURE)) {
                    box(0, 0, 0, 1, 1, 1, ex - cx, ey - cy, ez - cz, dx, dy, dz);
                }
                double[] b = table.outline(state);
                for (int i = 0; i < b.length; i += 6) {
                    box(b[i], b[i + 1], b[i + 2], b[i + 3], b[i + 4], b[i + 5], ex - cx, ey - cy, ez - cz, dx, dy, dz);
                }
                int fluid = table.fluid(state);
                if (fluids && (fluid & (BlockTable.AMOUNT | BlockTable.FALLING)) == 8) {
                    box(0, 0, 0, 1, 8 / 9.0D, 1, ex - cx, ey - cy, ez - cz, dx, dy, dz);
                }
                if (nearest <= 1.0D) {
                    x = cx;
                    y = cy;
                    z = cz;
                    return true;
                }
            }
            double tx = dx == 0 ? Double.MAX_VALUE : (cx + (dx > 0 ? 1 : 0) - ex) / dx;
            double ty = dy == 0 ? Double.MAX_VALUE : (cy + (dy > 0 ? 1 : 0) - ey) / dy;
            double tz = dz == 0 ? Double.MAX_VALUE : (cz + (dz > 0 ? 1 : 0) - ez) / dz;
            if (!(Math.min(tx, Math.min(ty, tz)) <= 1.0D)) {
                return false;
            }
            if (tx <= ty && tx <= tz) {
                cx += dx > 0 ? 1 : -1;
            } else if (ty <= tz) {
                cy += dy > 0 ? 1 : -1;
            } else {
                cz += dz > 0 ? 1 : -1;
            }
        }
    }

    /** {@code AABB.clip} of one box, all relative to the cell: the side the ray enters by, or its own if it starts inside. */
    private void box(double x0, double y0, double z0, double x1, double y1, double z1, double ex, double ey, double ez,
                     double dx, double dy, double dz) {
        double in = Double.NEGATIVE_INFINITY;
        double out = Double.POSITIVE_INFINITY;
        int side = 0;
        for (int axis = 0; axis < 3; axis++) {
            double from = axis == 0 ? x0 : axis == 1 ? y0 : z0;
            double to = axis == 0 ? x1 : axis == 1 ? y1 : z1;
            double e = axis == 0 ? ex : axis == 1 ? ey : ez;
            double d = axis == 0 ? dx : axis == 1 ? dy : dz;
            if (d == 0) {
                if (e < from || e > to) {
                    return;
                }
                continue;
            }
            double t0 = ((d > 0 ? from : to) - e) / d;
            if (t0 > in) {
                in = t0;
                side = (axis == 0 ? 4 : axis == 1 ? 0 : 2) + (d > 0 ? 0 : 1);
            }
            out = Math.min(out, ((d > 0 ? to : from) - e) / d);
        }
        if (in > out || out < 0) {
            return;
        }
        if (in < 0) {
            // Inside: vanilla takes the side the look is most against.
            in = 0;
            side = Math.abs(dy) >= Math.abs(dx) && Math.abs(dy) >= Math.abs(dz) ? dy > 0 ? 0 : 1
                    : Math.abs(dx) >= Math.abs(dz) ? dx > 0 ? 4 : 5 : dz > 0 ? 2 : 3;
        }
        if (in < nearest) {
            nearest = in;
            face = side;
        }
    }
}
