package com.rajozost.anticheat.core.check.automine;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.SelfState;

/**
 * Where the turns of a mining player end: a macro on a fixed route turns to the same few rotations over and over, to the
 * last digit. A mouse adds whole steps to where the look happened to be, and moves both axes: it comes back to an
 * earlier rotation on both only by chance (0 of 264 turns on the recorded traces came back even to an earlier yaw).
 *
 * <p>A turn is {@value #TURN_DEGREES}+ degrees of yaw between two rests of {@value #REST_TICKS} ticks. Rotations the
 * server sets are none.
 */
final class TurnRoute {

    /** {@link #tick}: no turn ended. */
    static final int NONE = 0;
    static final int NEW = 1;
    static final int REPEATED = 2;

    private static final double TURN_DEGREES = 30.0D;
    private static final int REST_TICKS = 5;
    /** A turn belongs to mining if the player dug at most this many ticks before it ended. */
    private static final int DIG_TICKS = 100;
    /** Adding whole turns to a yaw rounds it in the last digits a float has. */
    private static final double SAME_DEGREES = 0.001D;
    private static final int KEPT = 8;

    private final double[] yaws = new double[KEPT];
    private final float[] pitches = new float[KEPT];
    private int kept;
    private int next;

    private boolean looking;
    private float yaw;
    private float pitch;
    /** Where the look rested last. */
    private float restYaw;
    private int still;
    private long turns;

    void lookSet() {
        looking = false;
    }

    int tick(PlayerContext player) {
        SelfState self = player.self();
        if (!self.hasLook() || player.pendingTeleports() > 0) {
            looking = false;
            return NONE;
        }
        float toYaw = self.yaw();
        float toPitch = self.pitch();
        if (!looking) {
            looking = true;
            yaw = toYaw;
            pitch = toPitch;
            restYaw = toYaw;
            still = REST_TICKS;
            return NONE;
        }
        if (toYaw != yaw || toPitch != pitch) {
            yaw = toYaw;
            pitch = toPitch;
            still = 0;
            return NONE;
        }
        if (still >= REST_TICKS) {
            return NONE;
        }
        // A client that leaves out idle ticks rests in the ones it did not send, too.
        still += 1 + Math.min(player.spans().tickGap(), REST_TICKS);
        if (still < REST_TICKS) {
            return NONE;
        }
        boolean turned = Math.abs((double) yaw - restYaw) >= TURN_DEGREES;
        restYaw = yaw;
        return turned && player.digs().ticksSinceDig() <= DIG_TICKS ? ended() : NONE;
    }

    private int ended() {
        turns++;
        double at = Math.IEEEremainder(yaw, 360.0D);
        boolean repeated = false;
        for (int i = 0; i < kept; i++) {
            repeated |= pitches[i] == pitch && Math.abs(Math.IEEEremainder(yaws[i] - at, 360.0D)) < SAME_DEGREES;
        }
        yaws[next] = at;
        pitches[next] = pitch;
        next = (next + 1) % KEPT;
        kept = Math.min(kept + 1, KEPT);
        return repeated ? REPEATED : NEW;
    }

    long turns() {
        return turns;
    }
}
