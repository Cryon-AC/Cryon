package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;

/** Where KillAuraL's copy of a guard stands for one client: behind the guard as that client sees it, or below, waiting. */
final class LastHitPlace {

    /**
     * How far below its place the copy waits: out of sight under the ground and out of reach, but loaded, moving and
     * ageing like the guard.
     */
    static final double WAITS_BELOW = 10.0D;
    /** Closer than this (horizontally, eye to guard) "behind" has no direction: the copy stands inside the guard. */
    private static final double MIN_DISTANCE = 0.6D;
    private static final double HALF_HEIGHT = 0.9D;

    private LastHitPlace() {
    }

    /** The copy's feet into {@code out}; false while the client's position or the guard is not known. */
    static boolean find(PlayerContext player, int guardId, double depth, boolean waits, double[] out) {
        SelfState self = player.self();
        TrackedPlayer guard = player.entities().get(guardId);
        if (!self.hasPosition() || guard == null || guard.destroyWritten()) {
            return false;
        }
        double eye = self.sneaking() ? Protocols.sneakEyeHeight(player.protocol()) : SelfState.EYE_HEIGHT;
        behind(self.x(), self.y() + eye, self.z(), guard.serverX(), guard.serverY(), guard.serverZ(), depth,
                Protocols.pickBorder(player.protocol()), out);
        if (waits) {
            out[1] -= WAITS_BELOW;
        }
        return true;
    }

    /**
     * {@code depth} blocks straight behind the guard at {@code gx, gy, gz} (feet). The guard's box scaled about the eye by
     * {@code (l + depth) / l} (l: horizontal distance) holds a box of the same size at the scaled centre, so every line
     * from the eye to the copy enters the guard first. With the eye within the guard's height the guard's own feet height
     * keeps that too.
     */
    static void behind(double ex, double ey, double ez, double gx, double gy, double gz, double depth, double border,
                       double[] out) {
        double hx = gx - ex;
        double hz = gz - ez;
        double l = Math.sqrt(hx * hx + hz * hz);
        double k = l < MIN_DISTANCE ? 0.0D : depth / l;
        out[0] = gx + hx * k;
        out[2] = gz + hz * k;
        out[1] = ey >= gy - border && ey <= gy + 2.0D * HALF_HEIGHT + border ? gy
                : ey + (1.0D + k) * (gy + HALF_HEIGHT - ey) - HALF_HEIGHT;
    }

    /** 1/32 block fixed point as the 1.8 server encodes entity positions ({@code MathHelper.floor_double}). */
    static int fixed(double blocks) {
        return (int) Math.floor(blocks * 32.0D);
    }
}
