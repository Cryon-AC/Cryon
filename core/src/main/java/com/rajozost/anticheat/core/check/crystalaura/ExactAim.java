package com.rajozost.anticheat.core.check.crystalaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.BlockPick;

/**
 * Hits on end crystals with a look that goes through the middle of the crystal: its base, its centre or its top, which is
 * what a module turns to. A crystal never moves, so where they are is known exactly.
 *
 * <p>A look that a module works out is off by a thousandth of a degree, one it rounds to the steps of a mouse (0.15
 * degrees at the default sensitivity) by half a step at most. A hand's look is spread around the spot it hits: with a
 * standard deviation of only one degree both ways it still comes within {@value #CLOSE} degrees of one of the points, on
 * both axes, in less than 3 % of its hits, and within {@value #EXACT} degrees in one of 10,000. Hits count only if the
 * crystal lies {@value #ANEW} degrees from where the one judged before lay: a hand that keeps still on one spot aims once.
 */
final class ExactAim {

    private static final double EXACT = 0.005D;
    private static final double CLOSE = 0.1D;
    private static final double ANEW = 1D;
    /** Shares of hits that are exact, close and neither: a module's (it may turn late, or to other spots) to a hand's. */
    private static final double ON = Math.log(0.3D / 0.0005D);
    private static final double NEAR = Math.log(0.2D / 0.02D);
    private static final double OFF = Math.log(0.5D / 0.9795D);
    /** From here on (squared) a crystal's points lie far enough away for their angles to mean something. */
    private static final double NEAREST = 1D;
    private static final int HITS = 4;

    private final BlockPick pick = new BlockPick();
    private final double[] eyes = new double[BlockPick.MAX_EYES];
    // Crystals hit in the running tick: the middle of the base, and the eye and look the client had last reported.
    private final double[] at = new double[3 * HITS];
    private int hits;
    private double eyeX;
    private double eyeY;
    private double eyeZ;
    private float yaw;
    private float pitch;
    private double lastYaw = Double.NaN;
    private double lastPitch;

    private int met;
    private int judged;

    void hit(PlayerContext player, TrackedPlayer crystal) {
        SelfState self = player.self();
        if (hits == HITS || !self.hasPosition() || !self.hasLook() || player.pendingTeleports() > 0) {
            return;
        }
        if (hits == 0) {
            eyeX = self.baseX();
            eyeY = self.baseY();
            eyeZ = self.baseZ();
            yaw = self.yaw();
            pitch = self.pitch();
        }
        at[3 * hits] = crystal.serverX();
        at[3 * hits + 1] = crystal.serverY();
        at[3 * hits + 2] = crystal.serverZ();
        hits++;
    }

    /** The tick of the hits is over, with the look and the position it ended with. */
    double tick(PlayerContext player) {
        if (hits == 0) {
            return 0D;
        }
        SelfState self = player.self();
        pick.follow(player);
        int heights = pick.eyes(player, eyes, 0);
        double scale = player.modernSelf() == null ? 1D
                : player.modernSelf().eyeScale(self.sneaking(), player.latency());
        double value = 0D;
        for (int i = 0; i < hits; i++) {
            if (!anew(i, self.baseX(), self.baseY() + eyes[0] * scale, self.baseZ())) {
                continue;
            }
            double off = Double.POSITIVE_INFINITY;
            for (int h = 0; h < heights; h++) {
                double eye = eyes[h] * scale;
                // Turned before the tick's movement or after it, with a look that came before the hit or after it.
                off = Math.min(off, off(i, eyeX, eyeY + eye, eyeZ, yaw, pitch));
                off = Math.min(off, off(i, eyeX, eyeY + eye, eyeZ, self.yaw(), self.pitch()));
                off = Math.min(off, off(i, self.baseX(), self.baseY() + eye, self.baseZ(), self.yaw(), self.pitch()));
            }
            judged++;
            met += off <= CLOSE ? 1 : 0;
            value += off <= EXACT ? ON : off <= CLOSE ? NEAR : OFF;
        }
        hits = 0;
        return value;
    }

    /** The crystal is far enough away, and not where the last one judged lay. */
    private boolean anew(int i, double x, double y, double z) {
        double dx = at[3 * i] - x;
        double dz = at[3 * i + 2] - z;
        double flat = dx * dx + dz * dz;
        if (!(flat >= NEAREST)) {
            return false;
        }
        double toYaw = Math.toDegrees(Math.atan2(dz, dx));
        double toPitch = Math.toDegrees(Math.atan2(at[3 * i + 1] - y, Math.sqrt(flat)));
        if (Math.abs(Math.IEEEremainder(toYaw - lastYaw, 360D)) < ANEW && Math.abs(toPitch - lastPitch) < ANEW) {
            return false;
        }
        lastYaw = toYaw;
        lastPitch = toPitch;
        return true;
    }

    /** How far the look goes past the nearest of the crystal's points, in degrees on the worse of the two axes. */
    private double off(int i, double x, double y, double z, float yaw, float pitch) {
        double dx = at[3 * i] - x;
        double dz = at[3 * i + 2] - z;
        double offYaw = Math.abs(Math.IEEEremainder(yaw + 90D - Math.toDegrees(Math.atan2(dz, dx)), 360D));
        if (offYaw > CLOSE) {
            return Double.POSITIVE_INFINITY;
        }
        double flat = Math.sqrt(dx * dx + dz * dz);
        double off = Double.POSITIVE_INFINITY;
        for (int part = 0; part < 3; part++) {
            double toPitch = -Math.toDegrees(Math.atan2(at[3 * i + 1] + part - y, flat));
            off = Math.min(off, Math.max(offYaw, Math.abs(pitch - toPitch)));
        }
        return off;
    }

    void restart() {
        met = 0;
        judged = 0;
    }

    /** Hits through a middle since {@link #restart}, and all hits. */
    int met() {
        return met;
    }

    int judged() {
        return judged;
    }
}
