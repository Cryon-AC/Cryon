package com.rajozost.anticheat.core.movement;

/** What {@link Geysers} do to the client's own player at the end of its tick: its motion and the fall it counts. */
final class Thrown {

    /** A swimming player's height. */
    private static final double LOWEST = (double) 0.6F;

    private final PlayerPhysics p;
    private final Geysers geysers = new Geysers();

    Thrown(PlayerPhysics p) {
        this.p = p;
    }

    /** After a tick of a player whose place and motion are known. Where either speed may be the client's: not judged. */
    void push(BlockStates w) {
        if (Geysers.none(w, p.protocol) || !find(w, 0.0D)) {
            return;
        }
        double most = most(p.motionY, 0.0D);
        land(least(p.motionY, 0.0D), false, 0.0D);
        p.uncertain |= p.motionY != most;
    }

    /** Whether one may reach a player there in any pose, flying or not. */
    boolean near(BlockStates w, double slack) {
        return geysers.at(p.x, p.y, p.z, PlayerPhysics.HALF_WIDTH, LOWEST, PlayerPhysics.HEIGHT).find(w, slack);
    }

    /** Whether a geyser may reach the player, who is within {@code slack} of where it is now. None moves one that flies. */
    boolean find(BlockStates w, double slack) {
        if (p.flying) {
            return false;
        }
        boolean unsure = (p.body & Body.UNSURE) != 0;
        double height = p.box.height();
        return geysers.at(p.x, p.y, p.z, PlayerPhysics.HALF_WIDTH, unsure ? LOWEST : height,
                unsure ? PlayerPhysics.HEIGHT : height).find(w, slack);
    }

    /** The least an upward motion is after those {@link #find} found, where it is within {@code slack} of {@code motionY}. */
    double least(double motionY, double slack) {
        return geysers.pushed(motionY, false, slack);
    }

    double most(double motionY, double slack) {
        return geysers.pushed(motionY, true, slack);
    }

    /**
     * The player goes on with {@code motionY} and with the fall they leave it ({@code checkFallDistanceAccumulation}).
     * {@code doubted}: they may not have pushed it at all.
     */
    void land(double motionY, boolean doubted, double slack) {
        // The first push is enough for the second geyser to find it slow.
        p.motionY += geysers.several() ? Geysers.FORCE : 0.0D;
        if (doubted || geysers.doubted() || Math.abs(p.motionY + FallCount.SLOW) <= slack) {
            p.falls.mayGlide();
        } else {
            p.falls.glides();
        }
        p.motionY = motionY;
    }
}
