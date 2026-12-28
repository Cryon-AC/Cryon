package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.sight.LowPose;
import com.rajozost.anticheat.core.version.SwimPose;

import java.util.UUID;

/** One attack as the walls are judged for it, frozen on the network thread for the main thread. */
final class WallQuery {
    final long nanos;
    final int targetId;
    final double[] eye;
    /**
     * The bottom of the eye box in the lowest pose, or NaN if {@link #eye} covers every pose: {@link #eye} has the ones
     * the client's packets say, and an attack it proves is judged again with {@link #lowered} if {@link LowPose}
     * allows it for the feet at {@code feetY}, {@code slack} off.
     */
    final double lowEye;
    final double feetY;
    final double slack;
    final boolean maySwim;
    final double[][] targets;
    /** Unit look directions the client may have aimed along. */
    final double[][] looks;
    final double reach;
    final long ackedSequence;
    final boolean creative;
    final UUID player;
    final String name;
    final long pingNanos;

    WallQuery(PlayerContext player, AttackResult a, double[] eye, double lowEye, double[][] targets, double[][] looks) {
        this.nanos = a.arrivalNanos;
        this.targetId = a.targetId;
        this.eye = eye;
        this.lowEye = lowEye;
        this.feetY = a.eyeY;
        this.slack = a.eyeSlack;
        this.maySwim = a.maySwim;
        this.targets = targets;
        this.looks = looks;
        this.reach = a.lookLimit();
        this.ackedSequence = a.ackedSequenceAtArrival;
        this.creative = a.reachLimit != AttackResult.SURVIVAL_REACH;
        this.player = player.uuid();
        this.name = player.name();
        this.pingNanos = player.latency().medianRttNanos();
    }

    /** {@link #lowered}. */
    private WallQuery(WallQuery q) {
        this.nanos = q.nanos;
        this.targetId = q.targetId;
        this.eye = q.eye.clone();
        this.eye[1] = Math.min(q.eye[1], q.lowEye);
        this.lowEye = Double.NaN;
        this.feetY = q.feetY;
        this.slack = q.slack;
        this.maySwim = q.maySwim;
        this.targets = q.targets;
        this.looks = q.looks;
        this.reach = q.reach;
        this.ackedSequence = q.ackedSequence;
        this.creative = q.creative;
        this.player = q.player;
        this.name = q.name;
        this.pingNanos = q.pingNanos;
    }

    /** The same attack with the lowest pose among the ones the client may have picked from. */
    WallQuery lowered() {
        return Double.isNaN(lowEye) ? this : new WallQuery(this);
    }

    /** True if the client may have picked from a lower pose than {@link #eye} covers. */
    boolean mayLie(BlockView blocks) {
        return !Double.isNaN(lowEye) && LowPose.lowest(blocks, (eye[0] + eye[3]) * 0.5D, feetY,
                (eye[2] + eye[5]) * 0.5D, maySwim, slack, ackedSequence) != SwimPose.OWN;
    }
}
