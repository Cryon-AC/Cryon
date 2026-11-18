package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Vehicles exempt attacks; the arrival-time distance bound decides hit cancellation. */
class VehicleAndArrivalTest {

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<AttackResult.Status> statuses = new ArrayList<>();
    private short nextTx = -1;

    VehicleAndArrivalTest() {
        ctx.addAttackListener((p, a) -> statuses.add(a.status));
        ctx.serverJoinGame(0, 1);
    }

    /** Writes a transaction and has the client answer it, so everything written before is certainly applied. */
    private void sync(long t) {
        short id = nextTx--;
        ctx.serverTransaction(t, 0, id, false);
        ctx.clientTransaction(t, 0, id, true);
    }

    /** Target at x = {@code blocks} from the attacker at the origin, then an attack in the next tick. */
    private double attackAt(double blocks) {
        ctx.serverSpawnPlayer(10, 7, (int) Math.round(blocks * 32), 64 * 32, 0);
        sync(11);
        ctx.clientFlying(12, true, 0, 64, 0, true, -90F, 0F, true);
        sync(13);
        ctx.clientFlying(14, true, 0, 64, 0, true, -90F, 0F, true);
        ctx.clientAttack(15, 7);
        double excess = ctx.lastAttackPointExcess();
        ctx.clientFlying(16, false, 0, 0, 0, true, -90F, 0F, true);
        return excess;
    }

    @Test
    void closeHitIsNotImpossible() {
        double excess = attackAt(3.0);
        assertTrue(excess < 0, "nearest point is ~2.6 blocks away: " + excess);
        assertEquals(AttackResult.Status.OK, statuses.get(0));
    }

    @Test
    void farHitIsImpossibleAtArrival() {
        // Box half width 0.3 + border 0.1: the nearest point of a target 5 blocks away is 4.6 away.
        double excess = attackAt(5.0);
        assertEquals(5.0 - 0.4 - 3.0 - AttackGeometry.REACH_SLACK, excess, 1e-6);
    }

    @Test
    void riderIsNotJudged() {
        ctx.serverAttachEntity(5, 1, 99);
        double excess = attackAt(5.0);
        assertTrue(Double.isNaN(excess));
        assertEquals(AttackResult.Status.VEHICLE, statuses.get(0));
    }

    @Test
    void dismountStaysUncertainUntilAcknowledged() {
        ctx.serverAttachEntity(1, 7, 99);
        sync(2);
        ctx.serverAttachEntity(3, 7, -1);
        assertTrue(ctx.riding().possiblyRiding(7, ctx.latency().ackedSequence()));
        sync(4);
        assertEquals(AttackResult.Status.OK, statusOfFarAttack());
    }

    private AttackResult.Status statusOfFarAttack() {
        attackAt(5.0);
        return statuses.get(0);
    }
}
