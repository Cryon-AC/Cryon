package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.AttackResult.Status;
import com.rajozost.anticheat.core.combat.PickView;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.tracking.PickTarget;

/**
 * A client puts its own player back to where it stood when it broke or placed a block that the server then refused, and no
 * packet tells before that tick is over ({@link ClientBlocks#returns}). So an attack that nothing explains from where
 * the last packet left the player is measured from those places too. Network thread, modern servers only.
 */
final class ReturnedEyes {

    /** As many as a client changes blocks from within a round trip; more only after the server hung. */
    private static final int USUAL = 8;

    private final Attacker attacker;
    private final AttackResult again = new AttackResult();

    ReturnedEyes(Attacker attacker) {
        this.attacker = attacker;
    }

    /** Fills {@link AttackResult#returns}, and measures {@code r} from there where it needs it. */
    void judge(AttackResult r, PendingAttack a, PickTarget target, ClientBlocks blocks) {
        if (r.returns == null) {
            r.returns = new double[3 * USUAL];
        }
        r.returnCount = blocks.returns(r.tickAcked, a.acked, a.nanos, r.returns);
        while (3 * r.returnCount > r.returns.length) {
            r.returns = new double[3 * r.returnCount];
            r.returnCount = blocks.returns(r.tickAcked, a.acked, a.nanos, r.returns);
        }
        if (r.returnCount == 0) {
            return;
        }
        if (r.status != Status.OK && r.status != Status.HELD) {
            // Known by a distance alone: it may have been as much nearer as those places lie away.
            r.minPointDistance = Math.max(0.0D, r.minPointDistance - farthest(r));
        } else if (r.swimEye || r.minRayDistance > r.reachLimit || r.freshRayDistance > r.reachLimit) {
            for (int i = 0; i < r.returnCount; i++) {
                // The place is the last one sent, which the player may have left by less than it sends.
                PickView eye = attacker.eye(a).at(r.returns[3 * i], r.returns[3 * i + 1], r.returns[3 * i + 2], false);
                attacker.geometry.evaluate(attacker.look(eye), target, attacker.geometry.border(), r.reachLimit, again);
                r.alsoFrom(again);
            }
        }
    }

    /** How far the farthest of the places lies from where the client was last. */
    private double farthest(AttackResult r) {
        PickView at = attacker.eye();
        double most = 0.0D;
        for (int i = 0; i < r.returnCount; i++) {
            most = Math.max(most, at.distanceTo(r.returns[3 * i], r.returns[3 * i + 1], r.returns[3 * i + 2]));
        }
        return most;
    }
}
