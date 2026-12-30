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

    /** All a way no longer than this meets is near enough to its end for {@link BoatTicks} to note it. */
    private static final double SHORT = 4.0D;

    /** Where the last tick left the player, NaN before the first. */
    private final double[] last = {Double.NaN, 0.0D, 0.0D};
    /** Who only pushes. */
    final Pushers pushers = new Pushers();
    private final double[] way = new double[6];
    /** Where a teleport put it after that. */
    private final double[] put = new double[3];

    /**
     * The tick went from the last one's end, or from where a teleport or a block ({@code back}) put it, to where the
     * client says it is. False also if others only pushed it as {@link #pushers} says, or are boats at rest ({@link
     * Bodies#restingBoats}): the engine has those stand in its way.
     */
    boolean possible(PlayerContext player, boolean teleported, boolean back) {
        SelfState self = player.self();
        double x = self.x();
        double y = self.y();
        double z = self.z();
        if (Double.isNaN(last[0])) {
            ends(x, y, z);
            return true;
        }
        if (teleported) {
            put[0] = player.teleportAnswerX();
            put[1] = player.teleportAnswerY();
            put[2] = player.teleportAnswerZ();
        }
        double fromX = teleported ? put[0] : last[0];
        double fromY = teleported ? put[1] : last[1];
        double fromZ = teleported ? put[2] : last[2];
        ModernSelf own = player.modernSelf();
        // A position the client left out is this far from the one it gave.
        double v = Protocols.movementThreshold(player.protocol());
        double h = PlayerPhysics.HALF_WIDTH + v;
        double step = own.stepHeight().high();
        // Of a fall that ends on somebody it may still step up, at once.
        double down = self.sneaking() || self.sneakLate() ? SNEAK_DOWN : self.onGround() ? step + v : v;
        double up = PlayerPhysics.HEIGHT + step + v;
        way[0] = Math.min(fromX, x) - h;
        way[1] = Math.min(fromY, y) - down;
        way[2] = Math.min(fromZ, z) - h;
        way[3] = Math.max(fromX, x) + h;
        way[4] = Math.max(fromY, y) + up;
        way[5] = Math.max(fromZ, z) + h;
        boolean known = pushers.tick(player, last, teleported ? put : null, v, way);
        long sent = player.latency().sentSequence();
        // What pushed it before the teleport stood where it did then.
        known &= !teleported || player.bodies().free(last[0] - h, last[1] - v, last[2] - h, last[0] + h, last[1] + up,
                last[2] + h, last[1] + up, sent);
        ends(x, y, z);
        // Of a step the client asks nobody above its head who stands there (Entity.collide).
        double top = way[3] - way[0] < SHORT && way[4] - way[1] < SHORT && way[5] - way[2] < SHORT
                ? Math.max(fromY, y) + PlayerPhysics.HEIGHT : Double.NEGATIVE_INFINITY;
        // One that came to it put it in a pose that nothing it sends tells of. None lets it in by itself.
        return !known || (teleported || back) && pushers.any() || !player.bodies().free(way[0], way[1], way[2],
                way[3], way[4], way[5], top, sent) || player.bodies().inBoat(fromX, fromY, fromZ, v);
    }

    private void ends(double x, double y, double z) {
        last[0] = x;
        last[1] = y;
        last[2] = z;
    }
}
