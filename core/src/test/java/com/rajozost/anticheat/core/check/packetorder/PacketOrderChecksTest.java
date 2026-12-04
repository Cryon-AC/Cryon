package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PacketOrderA/B on hand-written 1.8.9 tick contents. */
class PacketOrderChecksTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final PacketOrderChecks checks = new PacketOrderChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;

    PacketOrderChecksTest() {
        ctx.addDigListener(checks);
        ctx.addPlaceListener(checks);
        ctx.addInteractListener(checks);
        ctx.addFlagListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(0, 1);
        tick();
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 30F, true);
        t += 50 * MS;
    }

    private void swing() {
        ctx.clientSwing(t);
    }

    private void attack(int id) {
        ctx.clientSwing(t);
        ctx.clientAttack(t, id);
    }

    private void dig(int action, int x, int y, int z) {
        ctx.clientDigging(t, action);
        if (action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH) {
            ctx.digTarget(t, x, y, z, 1, 0, 0);
        }
    }

    private void place(int x, int y, int z) {
        ctx.clientBlockPlace(t, 1);
        ctx.placeTarget(t, x, y, z, 8, 16, 8);
    }

    private void use() {
        ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    private long count(CheckType type) {
        return raised.stream().filter(v -> v.check == type).count();
    }

    @Test
    void vanillaTicksPass() {
        for (int i = 0; i < 20; i++) {
            // clickMouse on a block, then the held button: swing, START, swing.
            swing();
            dig(ConnectionEvents.DIG_START, 1, 63, 1);
            swing();
            tick();
            // Held button: progress swings, FINISH with its swing.
            swing();
            tick();
            dig(ConnectionEvents.DIG_FINISH, 1, 63, 1);
            swing();
            tick();
            // Attack, then right click on the same player (blockhit: C02 interact + use), then use alone.
            attack(7);
            ctx.clientInteractEntity(t, 7, true, 0.1F, 1.0F, 0.2F);
            ctx.clientInteractEntity(t, 7, false, 0F, 0F, 0F);
            use();
            tick();
            // Dig then right click the same block (instant break, stale pick), and block click + use.
            swing();
            dig(ConnectionEvents.DIG_START, 2, 63, 1);
            place(2, 63, 1);
            use();
            tick();
            // ABORT names the old block next to a START on the new one.
            dig(ConnectionEvents.DIG_ABORT, 2, 63, 1);
            swing();
            dig(ConnectionEvents.DIG_START, 3, 63, 1);
            tick();
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(100, checks.judgedTargetTicks());
        assertEquals(80, checks.judgedDigTicks());
    }

    @Test
    void entityAndBlockInOneTickFail() {
        // Aura hits while Scaffold clicks a block in the same tick.
        for (int i = 0; i < 2; i++) {
            attack(7);
            place(0, 63, i);
            tick();
        }
        // Aura hits while Nuker digs.
        swing();
        dig(ConnectionEvents.DIG_START, 4, 63, 4);
        attack(8);
        tick();
        assertEquals(3, count(CheckType.PACKETORDER_A));
        assertTrue(raised.get(0).detail.contains("attacked entity 7 and clicked block"), raised.get(0).detail);
        assertTrue(raised.get(1).confirmed);
    }

    @Test
    void twoEntitiesOrBlocksAcrossKindsFail() {
        attack(7);
        ctx.clientInteractEntity(t, 9, false, 0F, 0F, 0F);
        tick();
        swing();
        dig(ConnectionEvents.DIG_START, 1, 63, 1);
        place(5, 63, 5);
        tick();
        assertEquals(2, count(CheckType.PACKETORDER_A));
        // Same-kind pairs belong to KillAuraB, NukerA and FastPlaceB.
        attack(7);
        attack(9);
        tick();
        place(1, 63, 1);
        place(2, 63, 1);
        tick();
        assertEquals(2, count(CheckType.PACKETORDER_A));
    }

    @Test
    void digWithoutSwingFails() {
        dig(ConnectionEvents.DIG_START, 1, 63, 1);
        tick();
        dig(ConnectionEvents.DIG_FINISH, 1, 63, 1);
        tick();
        // Swing after the flying (next tick) does not count for the tick before.
        dig(ConnectionEvents.DIG_START, 2, 63, 1);
        tick();
        swing();
        tick();
        assertEquals(3, count(CheckType.PACKETORDER_B));
        assertTrue(raised.get(1).confirmed);
        // ABORT and release are not judged.
        dig(ConnectionEvents.DIG_ABORT, 2, 63, 1);
        dig(ConnectionEvents.DIG_RELEASE_USE_ITEM, 0, 0, 0);
        tick();
        assertEquals(3, checks.judgedDigTicks());
    }
}
