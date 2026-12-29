package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.sight.LowPose;
import com.rajozost.anticheat.core.sight.Stance;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;

import java.util.Arrays;
import java.util.UUID;

/** One attack as the walls are judged for it, frozen on the network thread for the main thread. */
final class WallQuery {

    /** The least a modern client moves before it sends a position. */
    private static final double LEFT_OUT = 2.0E-4D;

    final long nanos;
    final int targetId;
    final double[] eye;
    /**
     * The bottom of the eye box in the lowest pose, or NaN if {@link #eye} covers every pose: {@link #eye} has the ones
     * the client's packets say, and an attack it proves is judged again with {@link #lowered} if {@link LowPose}
     * allows it for its {@code stance}.
     */
    final double lowEye;
    /** The top of it then: above {@link #eye}'s for one that sneaks and is stuck in a block. */
    private final double highEye;
    final Stance stance;
    /** {@link AttackResult#returns}, or null. */
    private final double[] returns;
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
        this.highEye = eye[4] + Math.max(0.0D, a.eyeHighest - a.eyeHigh);
        this.stance = new Stance(a);
        this.returns = a.returnCount == 0 ? null : Arrays.copyOf(a.returns, 3 * a.returnCount);
        this.targets = targets;
        this.looks = looks;
        this.reach = a.lookLimit();
        this.ackedSequence = a.ackedSequenceAtArrival;
        // From 1.20.5 on blocks are traced as far as entities at least (Player.pick).
        this.creative = (player.modernSelf() == null || player.protocol() < Protocols.V1_20_5)
                && a.reachLimit != AttackResult.SURVIVAL_REACH;
        this.player = player.uuid();
        this.name = player.name();
        this.pingNanos = player.latency().medianRttNanos();
    }

    /** The same attack from other eyes, which cover every pose. */
    private WallQuery(WallQuery q, double[] eye, double[] returns) {
        this.nanos = q.nanos;
        this.targetId = q.targetId;
        this.eye = eye;
        this.lowEye = Double.NaN;
        this.highEye = eye[4];
        this.stance = q.stance;
        this.returns = returns;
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
        if (Double.isNaN(lowEye)) {
            return this;
        }
        double[] all = eye.clone();
        all[1] = Math.min(all[1], lowEye);
        all[4] = Math.max(all[4], highEye);
        return new WallQuery(this, all, returns);
    }

    /** True if the client may have picked from a lower pose than {@link #eye} covers. */
    boolean mayLie(BlockView blocks) {
        return !Double.isNaN(lowEye) && blocks.lowestPose(stance) != SwimPose.OWN;
    }

    /** The places the client may have put its player back to ({@link #returned}). */
    int returns() {
        return returns == null ? 0 : returns.length / 3;
    }

    /** The same attack from the {@code i}th of them, in any pose; it left that place by less than it sends at most. */
    WallQuery returned(int i) {
        double[] moved = lowered().eye.clone();
        double[] by = {returns[3 * i] - stance.x, returns[3 * i + 1] - stance.y, returns[3 * i + 2] - stance.z};
        for (int k = 0; k < 6; k++) {
            moved[k] += by[k % 3] + (k < 3 ? -LEFT_OUT : LEFT_OUT);
        }
        return new WallQuery(this, moved, null);
    }
}
