package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.BlockPick;

/**
 * Clicks with a look that goes through the middle of what they click, which is what a module turns to: the base, the
 * centre or the top of an end crystal, or for a block its centre, that of the clicked face or that of the cell before it,
 * where the new block goes. Neither ever moves, so where they are is known exactly.
 *
 * <p>A look that a module works out is off by a thousandth of a degree, one it rounds to the steps of a mouse (0.15
 * degrees at the default sensitivity) by half a step at most. A hand's look is spread around the spot it hits: with a
 * standard deviation of only one degree both ways it still comes within {@value #CLOSE} degrees of one of the points, on
 * both axes, in less than 3 % of its hits, and within {@value #EXACT} degrees in one of 10,000. A click counts only if
 * both its target and the look are {@value #ANEW} degrees from those of the one judged before: a hand that keeps still
 * aims once, however many things come and go under its crosshair. No allocation.
 */
public final class ExactAim {

    private static final double EXACT = 0.005D;
    private static final double CLOSE = 0.1D;
    private static final double ANEW = 1D;
    /** Shares of hits that are exact, close and neither: a module's (it may turn late, or to other spots) to a hand's. */
    private static final double ON = Math.log(0.3D / 0.0005D);
    private static final double NEAR = Math.log(0.2D / 0.02D);
    private static final double OFF = Math.log(0.5D / 0.9795D);
    /** From here on (squared) the points lie far enough away for their angles to mean something. */
    private static final double NEAREST = 1D;
    private static final int CLICKS = 4;
    /** Points per click, in a line. */
    private static final int POINTS = 3;

    private final BlockPick pick = new BlockPick();
    private final double[] eyes = new double[BlockPick.MAX_EYES];
    // Clicks of the running tick: the first point and the way to the next, and what the client had last reported.
    private final double[] at = new double[3 * CLICKS];
    private final double[] step = new double[3 * CLICKS];
    private int clicks;
    /** The eye's place at the end of the last tick and of the one before. */
    private double lastX;
    private double lastY;
    private double lastZ;
    private double beforeX;
    private double beforeY;
    private double beforeZ;
    private float yaw;
    private float pitch;
    // The click judged last: the way to it, and the looks around it.
    private double judgedYaw = Double.NaN;
    private double judgedPitch;
    private float judgedLookYaw = Float.NaN;
    private float judgedLookPitch;
    private float judgedEndYaw;
    private float judgedEndPitch;

    private int met;
    private int judged;

    /** A hit on an end crystal. */
    public void crystal(PlayerContext player, TrackedPlayer crystal) {
        click(player, crystal.serverX(), crystal.serverY(), crystal.serverZ(), 0D, 1D, 0D);
    }

    /** A right click on this face of a block. */
    public void block(PlayerContext player, int x, int y, int z, int face) {
        double dx = face == 4 ? -0.5D : face == 5 ? 0.5D : 0D;
        double dy = face == 0 ? -0.5D : face == 1 ? 0.5D : 0D;
        double dz = face == 2 ? -0.5D : face == 3 ? 0.5D : 0D;
        click(player, x + 0.5D, y + 0.5D, z + 0.5D, dx, dy, dz);
    }

    private void click(PlayerContext player, double x, double y, double z, double dx, double dy, double dz) {
        SelfState self = player.self();
        if (clicks == CLICKS || !self.hasPosition() || !self.hasLook() || player.pendingTeleports() > 0) {
            return;
        }
        if (clicks == 0) {
            yaw = self.yaw();
            pitch = self.pitch();
        }
        int i = 3 * clicks++;
        at[i] = x;
        at[i + 1] = y;
        at[i + 2] = z;
        step[i] = dx;
        step[i + 1] = dy;
        step[i + 2] = dz;
    }

    /** Every tick, at its end, with the look and the position it ended with: what its clicks say, as a log. */
    public double tick(PlayerContext player) {
        SelfState self = player.self();
        double value = clicks == 0 ? 0D : judge(player, self);
        clicks = 0;
        beforeX = lastX;
        beforeY = lastY;
        beforeZ = lastZ;
        lastX = self.baseX();
        lastY = self.baseY();
        lastZ = self.baseZ();
        return value;
    }

    private double judge(PlayerContext player, SelfState self) {
        pick.follow(player);
        int heights = pick.eyes(player, eyes, 0);
        double scale = player.modernSelf() == null ? 1D
                : player.modernSelf().eyeScale(self.sneaking(), player.latency());
        double value = 0D;
        for (int i = 0; i < clicks; i++) {
            if (!anew(i, self, self.baseY() + eyes[0] * scale)) {
                continue;
            }
            double off = Double.POSITIVE_INFINITY;
            for (int h = 0; h < heights; h++) {
                double eye = eyes[h] * scale;
                // Turned before the tick's movement or after it, with a look that came before the click or after it;
                // a click that waits for the look's packet comes a movement later than the look was worked out.
                off = Math.min(off, off(i, beforeX, beforeY + eye, beforeZ, yaw, pitch));
                off = Math.min(off, off(i, lastX, lastY + eye, lastZ, yaw, pitch));
                off = Math.min(off, off(i, lastX, lastY + eye, lastZ, self.yaw(), self.pitch()));
                off = Math.min(off, off(i, self.baseX(), self.baseY() + eye, self.baseZ(), self.yaw(), self.pitch()));
            }
            judged++;
            met += off <= CLOSE ? 1 : 0;
            value += off <= EXACT ? ON : off <= CLOSE ? NEAR : OFF;
        }
        return value;
    }

    /** What was clicked is far enough away, and neither it nor the look is where it was for the one judged last. */
    private boolean anew(int i, SelfState self, double eyeY) {
        double dx = at[3 * i] - self.baseX();
        double dz = at[3 * i + 2] - self.baseZ();
        double flat = dx * dx + dz * dz;
        if (!(flat >= NEAREST)) {
            return false;
        }
        double toYaw = Math.toDegrees(Math.atan2(dz, dx));
        double toPitch = Math.toDegrees(Math.atan2(at[3 * i + 1] - eyeY, Math.sqrt(flat)));
        boolean still = near(yaw, pitch, judgedLookYaw, judgedLookPitch)
                && near(self.yaw(), self.pitch(), judgedEndYaw, judgedEndPitch);
        if (still || near(toYaw, toPitch, judgedYaw, judgedPitch)) {
            return false;
        }
        judgedYaw = toYaw;
        judgedPitch = toPitch;
        judgedLookYaw = yaw;
        judgedLookPitch = pitch;
        judgedEndYaw = self.yaw();
        judgedEndPitch = self.pitch();
        return true;
    }

    private static boolean near(double yaw, double pitch, double otherYaw, double otherPitch) {
        return Math.abs(Math.IEEEremainder(yaw - otherYaw, 360D)) < ANEW && Math.abs(pitch - otherPitch) < ANEW;
    }

    /** How far the look goes past the nearest of the click's points, in degrees on the worse of the two axes. */
    private double off(int i, double x, double y, double z, float yaw, float pitch) {
        double best = Double.POSITIVE_INFINITY;
        for (int part = 0; part < POINTS; part++) {
            double dx = at[3 * i] + part * step[3 * i] - x;
            double dz = at[3 * i + 2] + part * step[3 * i + 2] - z;
            double offYaw = Math.abs(Math.IEEEremainder(yaw + 90D - Math.toDegrees(Math.atan2(dz, dx)), 360D));
            if (offYaw > CLOSE) {
                continue;
            }
            double dy = at[3 * i + 1] + part * step[3 * i + 1] - y;
            double toPitch = -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
            best = Math.min(best, Math.max(offYaw, Math.abs(pitch - toPitch)));
        }
        return best;
    }

    public void restart() {
        met = 0;
        judged = 0;
    }

    /** Clicks through a middle since {@link #restart}, and all judged. */
    public int met() {
        return met;
    }

    public int judged() {
        return judged;
    }
}
