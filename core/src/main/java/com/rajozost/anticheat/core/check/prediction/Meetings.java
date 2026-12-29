package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.Bodies;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * On a modern server: whether another entity may have met the client's player on its way through a tick ({@link Bodies}),
 * and so pushed it, stopped it or carried it. Network thread.
 */
final class Meetings {

    /** A sneaking client looks for something to stand on this far down before it moves off an edge. */
    private static final double SNEAK_DOWN = 1.0D;

    /** Where the last tick left the player, NaN before the first. */
    private double lastX = Double.NaN;
    private double lastY;
    private double lastZ;

    /** The tick went from the last one's end, or from where a teleport put it, to where the client says it is. */
    boolean possible(PlayerContext player, boolean teleported) {
        SelfState self = player.self();
        double x = self.x();
        double y = self.y();
        double z = self.z();
        double fromX = teleported ? player.teleportAnswerX() : lastX;
        double fromY = teleported ? player.teleportAnswerY() : lastY;
        double fromZ = teleported ? player.teleportAnswerZ() : lastZ;
        lastX = x;
        lastY = y;
        lastZ = z;
        if (Double.isNaN(fromX)) {
            return true;
        }
        ModernSelf own = player.modernSelf();
        // A position the client left out is this far from the one it gave.
        double v = Protocols.movementThreshold(player.protocol());
        double h = PlayerPhysics.HALF_WIDTH + v;
        double down = self.sneaking() || self.sneakLate() ? SNEAK_DOWN : v;
        double up = PlayerPhysics.HEIGHT + own.stepHeight().high() + v;
        return !player.bodies().free(Math.min(fromX, x) - h, Math.min(fromY, y) - down, Math.min(fromZ, z) - h,
                Math.max(fromX, x) + h, Math.max(fromY, y) + up, Math.max(fromZ, z) + h,
                player.latency().sentSequence());
    }
}
