package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.movement.PredictionWorld;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The blocks of a trace for PredictionA. A trace from 2026-11-17 on carries the server's blocks around the player
 * ({@code traceBlock}): a cell is known once it was written or lies well inside the area scanned around a position the
 * player sent (air is not written). Older traces carry none: the floor is inferred from where the client stood (a whole
 * or half block under a position it reported on the ground), every other cell near a position is taken as air and
 * cells at a non-block height under the feet are unknown. The inferred world misses walls, so it measures the model in
 * open play, not the check's verdicts.
 */
final class TraceWorld implements PredictionWorld {

    private final Map<Long, Integer> blocks = new HashMap<>();
    private final Set<Long> covered = new HashSet<>();
    private final Set<Long> unknown = new HashSet<>();
    private boolean recorded;

    void block(int x, int y, int z, int state) {
        recorded = true;
        blocks.put(key(x, y, z), state);
    }

    boolean recorded() {
        return recorded;
    }

    /** A position the client sent: the server scanned around it (traces with blocks), or the floor under it. */
    void position(double x, double y, double z, boolean onGround) {
        int bx = floor(x);
        int by = floor(y);
        int bz = floor(z);
        if (recorded) {
            for (int i = -3; i <= 3; i++) {
                for (int j = -2; j <= 3; j++) {
                    for (int k = -3; k <= 3; k++) {
                        covered.add(key(bx + i, by + j, bz + k));
                    }
                }
            }
            return;
        }
        for (int i = -2; i <= 2; i++) {
            for (int j = -1; j <= 3; j++) {
                for (int k = -2; k <= 2; k++) {
                    covered.add(key(bx + i, by + j, bz + k));
                }
            }
        }
        if (!onGround) {
            return;
        }
        double frac = y - by;
        // Only a floor all four corners stand over is certain; a corner over another cell may hang over air.
        int c0x = floor(x - 0.3D);
        int c1x = floor(x + 0.3D);
        int c0z = floor(z - 0.3D);
        int c1z = floor(z + 0.3D);
        boolean one = c0x == c1x && c0z == c1z;
        for (int cx = c0x; cx <= c1x; cx++) {
            for (int cz = c0z; cz <= c1z; cz++) {
                long under = key(cx, by - 1, cz);
                long at = key(cx, by, cz);
                if (one && frac == 0.0D) {
                    blocks.put(under, 1 << 4);
                    unknown.remove(under);
                } else if (one && frac == 0.5D) {
                    blocks.put(at, 44 << 4);
                    unknown.remove(at);
                } else {
                    if (!blocks.containsKey(at)) {
                        unknown.add(at);
                    }
                    if (!blocks.containsKey(under)) {
                        unknown.add(under);
                    }
                }
            }
        }
    }

    @Override
    public int state(int x, int y, int z) {
        long k = key(x, y, z);
        Integer s = blocks.get(k);
        if (s != null) {
            return s;
        }
        if (unknown.contains(k) || !covered.contains(k)) {
            return UNKNOWN;
        }
        return 0;
    }

    @Override
    public void at(long ackedSequence) {
    }

    @Override
    public boolean mayFly() {
        return false;
    }

    @Override
    public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return true;
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
