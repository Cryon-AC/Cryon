package com.rajozost.anticheat.core.check;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Hits on a cow east of the player on a modern server, whose client looks at it with yaw -90 and pitch 20. */
class ModernMobHitTest {

    private static final int COW = 7;
    private static final float ON = -90.0F;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final CombatChecks checks = new CombatChecks(CheckConfig::defaults, raised::add);
    private long t = 10;
    private short transaction = -1;

    private void join(double x, boolean mob) {
        ctx.serverVersion(0, Protocols.V1_21_11);
        ctx.clientVersion(0, Protocols.V1_21_11);
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverEntitySpawn(2, COW, ConnectionEvents.SPAWN_OTHER, x, 64, 0.5);
        ctx.serverEntityBody(2, COW, x, 64, 0.5, 0.45, 1.4);
        if (mob) {
            ctx.serverEntityPushes(2, COW);
        }
        for (int i = 0; i < 10; i++) {
            tick(ON);
        }
    }

    /** One tick whose answers are all there; an attack before it is judged with its look. */
    private void tick(float yaw) {
        ctx.serverTransaction(t++, 0, transaction, false);
        ctx.clientTransaction(t++, 0, transaction--, true);
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, yaw, 20.0F, true);
    }

    private void hits(int n, float yaw) {
        for (int i = 0; i < n; i++) {
            ctx.clientAttack(t++, COW);
            ctx.clientSwing(t++);
            tick(yaw);
        }
    }

    @Test
    void withinReachPasses() {
        join(3.7D, true); // 2.75 to its side
        hits(20, ON);
        assertEquals(Collections.emptyList(), raised);
        assertEquals(20, checks.evaluatedAttacks());
    }

    @Test
    void fromTooFarAwayIsReach() {
        join(5.0D, true); // 4.05
        hits(20, ON);
        assertTrue(checks.violations(CheckType.REACH_A) + checks.violations(CheckType.REACH_B) > 0, raised.toString());
    }

    @Test
    void withoutALookAtItIsHitbox() {
        join(3.0D, true);
        hits(20, 90.0F);
        assertTrue(checks.violations(CheckType.HITBOX_A) > 0, raised.toString());
    }

    @Test
    void whereItWasIsNoReach() {
        join(3.7D, true);
        // It walks off a quarter of a block a tick, and the client learns of it late.
        for (int i = 0; i < 12; i++) {
            ctx.serverTransaction(t++, 0, transaction--, false);
            ctx.serverEntityDelta(t++, COW, 1024, 0, 0, true);
            ctx.clientAttack(t++, COW);
            ctx.clientSwing(t++);
            ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, ON, 20.0F, true);
        }
        assertEquals(Collections.emptyList(), raised);
    }

    /** It is where the client steered it last, which the server never took over: it had put the player off before. */
    @Test
    void whatItJustGotOffIsWhereItWasSteered() {
        join(0.5D, true);
        ctx.serverAttachEntity(t++, 1, COW);
        double x = 0.5D;
        for (int i = 0; i < 40; i++) {
            boolean off = i >= 36; // the server has put it off, and the client does not know yet
            if (i == 36) {
                ctx.serverAttachEntity(t++, 1, -1);
            }
            ctx.serverTransaction(t++, 0, transaction--, false);
            if (!off) {
                ctx.clientTransaction(t++, 0, (short) (transaction + 1), true);
                ctx.serverEntityDelta(t++, COW, 1024, 0, 0, true);
            }
            x += 0.25D;
            ctx.clientFlying(t++, false, 0, 0, 0, true, ON, 20.0F, false);
            ctx.clientVehicleMove(t++, x, 64, 0.5, ON, 0.0F);
        }
        for (int i = 3; i >= 0; i--) {
            ctx.clientTransaction(t++, 0, (short) (transaction + 1 + i), true);
        }
        for (int i = 0; i < 20; i++) {
            ctx.serverTransaction(t++, 0, transaction, false);
            ctx.clientTransaction(t++, 0, transaction--, true);
            ctx.clientFlying(t++, true, x + 3.2D, 64, 0.5, true, -ON, 20.0F, true);
            ctx.clientAttack(t++, COW); // 2.75 to its side, and 3.75 to where the server has it
            ctx.clientSwing(t++);
        }
        assertEquals(Collections.emptyList(), raised);
        assertTrue(checks.evaluatedAttacks() > 10, checks.evaluatedAttacks() + " judged");
        for (int i = 0; i < 20; i++) {
            ctx.serverTransaction(t++, 0, transaction, false);
            ctx.clientTransaction(t++, 0, transaction--, true);
            ctx.clientFlying(t++, true, x + 4.2D, 64, 0.5, true, -ON, 20.0F, true);
            ctx.clientAttack(t++, COW);
            ctx.clientSwing(t++);
        }
        assertTrue(checks.violations(CheckType.REACH_A) + checks.violations(CheckType.REACH_B) > 0, raised.toString());
    }

    @Test
    void aBoatIsNotJudged() {
        join(5.0D, false);
        hits(20, 90.0F);
        assertEquals(Collections.emptyList(), raised);
        assertEquals(0, checks.evaluatedAttacks());
    }
}
