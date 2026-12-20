package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.velocity.MotionView;

/**
 * What a trace says about the player's surroundings beyond its blocks, for the corpus replay's {@link MotionView}s.
 *
 * <ul>
 *   <li><b>Walls in traces without blocks.</b> A client stopped by a wall ends the move with its box exactly on the
 *   block face ({@code Entity.moveEntity} clips the box, the position is its centre), so a reported x or z exactly 0.3
 *   from a whole number shows a block on that face, in one of the cells the box touched along it. A box that reaches
 *   through the face beside one of those cells is not clear. Without this, a player knocked back
 *   along a wall fails VelocityB/C/F on the blocked axis, which the plugin, seeing the wall, never judges.</li>
 *   <li><b>Flight.</b> The plugin's views refuse every box while the player may fly. The replay follows the trace's
 *   {@code S39} abilities, or, in a trace that holds none (the session missed the join packets), the client's own
 *   {@code C13}: a vanilla client sends it only when it starts or stops flying.</li>
 * </ul>
 */
final class TraceHints {

    /** Positions closer than this to a block face (blocks) count as stopped on it. */
    static final double ON_FACE = 1.0E-7D;
    private static final double HALF_WIDTH = 0.3D;
    private static final double HEIGHT = 1.8D;

    /** Faces seen: axis, whole-number coordinate, and the cell beside the box along the other two axes. */
    private final java.util.HashSet<Long> faces = new java.util.HashSet<>();

    private boolean serverAbilities;
    private boolean clientFlight;

    void serverAbilities() {
        serverAbilities = true;
    }

    void clientAbilities(int flags) {
        clientFlight = (flags & 6) != 0;
    }

    boolean mayFly(PlayerContext ctx) {
        return serverAbilities ? ctx.possiblyMayFly() : clientFlight;
    }

    /** A position the client reported, in a trace without blocks. */
    void position(double x, double y, double z) {
        face(false, x - HALF_WIDTH, z, y);
        face(false, x + HALF_WIDTH, z, y);
        face(true, z - HALF_WIDTH, x, y);
        face(true, z + HALF_WIDTH, x, y);
    }

    private void face(boolean alongZ, double edge, double other, double y) {
        double plane = Math.rint(edge);
        if (Math.abs(edge - plane) > ON_FACE) {
            return;
        }
        // The block that stopped the box lies in one of the cells the box touches along the face.
        for (int o = floor(other - HALF_WIDTH); o <= floor(other + HALF_WIDTH); o++) {
            for (int h = floor(y); h <= floor(y + HEIGHT); h++) {
                faces.add(key(alongZ, (int) plane, o, h));
            }
        }
    }

    /** True if the box reaches through a face the player was seen stopped on, beside a cell it was stopped at. */
    boolean crossesWall(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        if (faces.isEmpty()) {
            return false;
        }
        return crosses(false, minX, maxX, minZ, maxZ, minY, maxY) || crosses(true, minZ, maxZ, minX, maxX, minY, maxY);
    }

    private boolean crosses(boolean alongZ, double min, double max, double otherMin, double otherMax, double minY,
                            double maxY) {
        for (int p = (int) Math.floor(min) + 1; p < max; p++) {
            for (int o = floor(otherMin); o <= floor(otherMax); o++) {
                for (int h = floor(minY); h <= floor(maxY); h++) {
                    if (faces.contains(key(alongZ, p, o, h))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static long key(boolean alongZ, int plane, int other, int y) {
        return (alongZ ? 1L << 62 : 0L) | ((long) plane & 0x3FFFFFFL) << 36 | ((long) other & 0x3FFFFFFL) << 10
                | ((long) y & 0x3FFL);
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }

    /** {@code base} that also refuses boxes while the player may fly and, with {@code walls}, boxes through a wall. */
    MotionView view(MotionView base, PlayerContext ctx, boolean walls) {
        return new MotionView() {
            @Override
            public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
                return !mayFly(ctx) && !(walls && crossesWall(a, b, c, d, e, f)) && base.clear(a, b, c, d, e, f, acked);
            }

            @Override
            public boolean calm(double a, double b, double c, double d, double e, double f, long acked) {
                return !mayFly(ctx) && base.calm(a, b, c, d, e, f, acked);
            }

            @Override
            public boolean plainFloor(double x, double y, double z, long acked) {
                return base.plainFloor(x, y, z, acked);
            }

            @Override
            public boolean alone(double a, double b, double c, double d, double e, double f) {
                return base.alone(a, b, c, d, e, f);
            }

            @Override
            public boolean stuck(double x, double y, double z, long acked) {
                return base.stuck(x, y, z, acked);
            }

            @Override
            public boolean unsupported(double a, double b, double c, double d, double e, double f, long acked) {
                return !mayFly(ctx) && base.unsupported(a, b, c, d, e, f, acked);
            }

            @Override
            public boolean solidFloor(double a, double b, double c, double d, double feetY, long acked) {
                return !mayFly(ctx) && base.solidFloor(a, b, c, d, feetY, acked);
            }
        };
    }
}
