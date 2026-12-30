package com.rajozost.anticheat.core.check.automine;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.BlockPick;

/**
 * How close the look at each newly dug block goes to the middle of the block or of one of its faces: the points a bot
 * works its rotation out for. A hand's look is spread over the block. Of 734 blocks dug by hand on the recorded traces
 * 9.5 % were within half a degree of one of the seven points on both axes and none within {@value #CLOSE_DEGREES}, where
 * the same spread leaves 1 in 250; within {@value #EXACT_DEGREES} it leaves 1 in 100,000.
 *
 * <p>A block counts once, and only if the player turned since the last one: walking straight on aims nothing anew.
 */
final class MiddleAim {

    /** {@link #tick}: no block to judge. */
    static final int NONE = 0;
    static final int OFF = 1;
    /** A rotation rounded to the steps of a mouse: half a step at the default sensitivity. */
    static final int CLOSE = 2;
    /** A rotation used as it was worked out. */
    static final int EXACT = 3;

    private static final double EXACT_DEGREES = 0.005D;
    private static final double CLOSE_DEGREES = 0.1D;
    /** A turn of less since the last judged block, on both axes, aims at nothing new. */
    private static final double TURNED_DEGREES = 1.0D;
    /** Closer than this a point straight above or below has no yaw to speak of (squared). */
    private static final double NEAREST = 0.25D;

    private final BlockPick pick = new BlockPick();
    private final double[] eyes = new double[BlockPick.MAX_EYES];
    private boolean waiting;
    private int x;
    private int y;
    private int z;
    private double eyeX;
    private double eyeY;
    private double eyeZ;
    private float yaw;
    private float pitch;
    private float judgedYaw = Float.NaN;
    private float judgedPitch;
    private boolean unturned;
    private double off;
    /** {@link #ways}. */
    private int ways;
    private long judged;

    /** The client started to dig this block; its look comes with the tick's flying packet. */
    void dug(PlayerContext player, int x, int y, int z) {
        SelfState self = player.self();
        if (waiting || !self.hasPosition() || !self.hasLook() || player.pendingTeleports() > 0
                || this.x == x && this.y == y && this.z == z) {
            return;
        }
        waiting = true;
        this.x = x;
        this.y = y;
        this.z = z;
        eyeX = self.baseX();
        eyeY = self.baseY();
        eyeZ = self.baseZ();
        yaw = self.yaw();
        pitch = self.pitch();
    }

    /** The server set the look: what the player digs before it turns by itself is not aimed. */
    void lookSet() {
        waiting = false;
        unturned = true;
    }

    int tick(PlayerContext player) {
        SelfState self = player.self();
        if (unturned && self.hasLook() && player.pendingTeleports() == 0) {
            unturned = false;
            judgedYaw = self.yaw();
            judgedPitch = self.pitch();
            waiting = false;
        }
        if (!waiting) {
            return NONE;
        }
        waiting = false;
        if (Math.abs(Math.IEEEremainder((double) self.yaw() - judgedYaw, 360.0D)) < TURNED_DEGREES
                && Math.abs(self.pitch() - judgedPitch) < TURNED_DEGREES) {
            return NONE;
        }
        judgedYaw = self.yaw();
        judgedPitch = self.pitch();
        pick.follow(player);
        int heights = pick.eyes(player, eyes, 0);
        off = Double.POSITIVE_INFINITY;
        ways = 0;
        for (int h = 0; h < heights; h++) {
            // Worked out before the tick's movement or after it, and sent before the dig or after it.
            nearest(eyeX, eyeY + eyes[h], eyeZ, yaw, pitch, 1 << 3 * h);
            nearest(eyeX, eyeY + eyes[h], eyeZ, self.yaw(), self.pitch(), 2 << 3 * h);
            nearest(self.baseX(), self.baseY() + eyes[h], self.baseZ(), self.yaw(), self.pitch(), 4 << 3 * h);
        }
        judged++;
        return off > CLOSE_DEGREES ? OFF : off > EXACT_DEGREES ? CLOSE : EXACT;
    }

    private void nearest(double fromX, double fromY, double fromZ, float yaw, float pitch, int way) {
        double before = off;
        off = Double.POSITIVE_INFINITY;
        double dx = x + 0.5D - fromX;
        double dy = y + 0.5D - fromY;
        double dz = z + 0.5D - fromZ;
        point(dx, dy, dz, yaw, pitch);
        point(dx - 0.5D, dy, dz, yaw, pitch);
        point(dx + 0.5D, dy, dz, yaw, pitch);
        point(dx, dy - 0.5D, dz, yaw, pitch);
        point(dx, dy + 0.5D, dz, yaw, pitch);
        point(dx, dy, dz - 0.5D, yaw, pitch);
        point(dx, dy, dz + 0.5D, yaw, pitch);
        if (off <= CLOSE_DEGREES) {
            ways |= way;
        }
        off = Math.min(off, before);
    }

    private void point(double dx, double dy, double dz, float yaw, float pitch) {
        double flat = dx * dx + dz * dz;
        if (flat < NEAREST) {
            return;
        }
        double offYaw = Math.abs(Math.IEEEremainder(yaw + 90.0D - Math.toDegrees(Math.atan2(dz, dx)), 360.0D));
        if (offYaw > CLOSE_DEGREES) {
            return;
        }
        double offPitch = Math.abs(pitch + Math.toDegrees(Math.atan2(dy, Math.sqrt(flat))));
        off = Math.min(off, Math.max(offYaw, offPitch));
    }

    /** Degrees past the nearest point, on the worse axis, for the last judged block. */
    double off() {
        return off;
    }

    /**
     * The ways to work the look out that fit the last judged block, a bit each: from which eye height, before or after
     * the tick's movement, sent before or after the dig. A bot always does it in the same one.
     */
    int ways() {
        return ways;
    }

    long judged() {
        return judged;
    }
}
