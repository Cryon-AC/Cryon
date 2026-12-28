package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.sight.RayShapes;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A test world of block states ({@code id << 4 | data}) for WallD: stone counts as {@link #solid}, every other block
 * by its {@link RayShapes} shape, fences, panes and walls with their neighbours, doors with their other half. Cells
 * never set are air the client certainly has.
 */
public final class ShapedWorld implements BlockView {

    public static final int STONE = 1 << 4;

    private final Map<Long, Integer> states = new HashMap<>();
    /** Answers nothing (no wall at all) while false, as a view of blocks the client may not have had. */
    public boolean known = true;
    /** The release whose outlines the shapes follow, and what ViaVersion joins for it. */
    int protocol = 47;
    int links = RayShapes.LINKS_ALL;

    public void set(int x, int y, int z, int state) {
        if (state == 0) {
            states.remove(key(x, y, z));
        } else {
            states.put(key(x, y, z), state);
        }
    }

    public void clear() {
        states.clear();
    }

    int state(int x, int y, int z) {
        Integer s = states.get(key(x, y, z));
        return s == null ? 0 : s;
    }

    @Override
    public boolean solid(int x, int y, int z, long ackedSequence) {
        return known && state(x, y, z) == STONE;
    }

    @Override
    public boolean shapes() {
        return true;
    }

    @Override
    public int rayShape(int x, int y, int z, long ackedSequence) {
        return known ? shapeAt(x, y, z) : RayShapes.NONE;
    }

    @Override
    public int type(int x, int y, int z, long ackedSequence) {
        return known ? state(x, y, z) >>> 4 : -1;
    }

    public int shapeAt(int x, int y, int z) {
        int state = state(x, y, z);
        if (state <= 0 || state == STONE) {
            return RayShapes.NONE;
        }
        if (RayShapes.door(state >>> 4)) {
            int other = state(x, (state & 8) != 0 ? y - 1 : y + 1, z);
            return RayShapes.door(state, other, protocol, links);
        }
        if (RayShapes.connects(state >>> 4)) {
            return RayShapes.connected(state, state(x, y, z - 1), state(x, y, z + 1), state(x - 1, y, z),
                    state(x + 1, y, z), protocol, links);
        }
        if (RayShapes.stair(state >>> 4)) {
            return RayShapes.stairs(state, state(x + RayShapes.stairAhead(state, false), y,
                    z + RayShapes.stairAhead(state, true)), protocol);
        }
        if (RayShapes.gate(state >>> 4)) {
            int dx = 1 - (state & 1);
            int dz = state & 1;
            return RayShapes.gate(state, state(x - dx, y, z - dz), state(x + dx, y, z + dz), protocol);
        }
        return RayShapes.shape(state, protocol);
    }

    /** Every box that stops the ray, in world coordinates: stone cubes and the shapes' boxes. */
    public List<double[]> boxes() {
        List<double[]> out = new ArrayList<>();
        for (Map.Entry<Long, Integer> e : states.entrySet()) {
            long k = e.getKey();
            int x = (int) (k >> 42 << 43 >> 43);
            int y = (int) ((k >> 21 & 0x1FFFFF) << 43 >> 43);
            int z = (int) ((k & 0x1FFFFF) << 43 >> 43);
            double[] local = e.getValue() == STONE ? new double[]{0, 0, 0, 1, 1, 1} : RayShapes.boxes(shapeAt(x, y, z));
            for (int i = 0; i < local.length; i += 6) {
                out.add(new double[]{x + local[i], y + local[i + 1], z + local[i + 2], x + local[i + 3],
                        y + local[i + 4], z + local[i + 5]});
            }
        }
        return out;
    }

    /** Segment parameter (0..1 from e to p) where it enters {@code box}, or NaN if it does not. */
    public static double entry(double[] e, double[] p, double[] box) {
        double t0 = 0.0D;
        double t1 = 1.0D;
        for (int a = 0; a < 3; a++) {
            double d = p[a] - e[a];
            if (d == 0.0D) {
                if (e[a] < box[a] || e[a] > box[a + 3]) {
                    return Double.NaN;
                }
                continue;
            }
            double ta = (box[a] - e[a]) / d;
            double tb = (box[a + 3] - e[a]) / d;
            t0 = Math.max(t0, Math.min(ta, tb));
            t1 = Math.min(t1, Math.max(ta, tb));
        }
        return t0 <= t1 ? t0 : Double.NaN;
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x1FFFFF) << 42 | ((long) y & 0x1FFFFF) << 21 | ((long) z & 0x1FFFFF);
    }
}
