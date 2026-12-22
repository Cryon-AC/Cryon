package com.rajozost.anticheat.core.check.packetorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.tracking.SkippedTicks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** PacketOrder's version branches for 1.9+ clients (docs/CLIENT-1.9.md, "BadPackets and PacketOrder"). */
class PacketOrderVersionTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final PacketOrderChecks checks = new PacketOrderChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;

    PacketOrderVersionTest() {
        ctx.addDigListener(checks);
        ctx.addPlaceListener(checks);
        ctx.addInteractListener(checks);
        ctx.addFlagListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(0, 1);
    }

    private void start(int protocol) {
        ctx.clientVersion(0, protocol);
        for (int i = 0; i < 5; i++) {
            tick(1);
        }
    }

    /** A flying packet (with a turn, so never a translator's idle filler) after {@code ticks} client ticks. */
    private void tick(int ticks) {
        t += (ticks - 1) * 50 * MS;
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, t / (float) MS, 30F, true);
        t += 50 * MS;
    }

    /** A second of packets a tick apart: spans are proven one tick again ({@link SkippedTicks}). */
    private void oneSecond() {
        for (int i = 0; i < SkippedTicks.WINDOW; i++) {
            tick(1);
        }
    }

    private void attack(int id) {
        ctx.clientAttack(t, id);
        ctx.clientSwing(t);
    }

    private void place(int x, int y, int z) {
        ctx.clientBlockPlace(t, 1);
        ctx.placeTarget(t, x, y, z, 8, 16, 8);
    }

    private void dig(int x, int y, int z) {
        ctx.clientDigging(t, ConnectionEvents.DIG_START);
        ctx.digTarget(t, x, y, z, 1, 0, 0);
    }

    @Test
    void targetsOfSkippedTicksAreNotJudgedA() {
        start(340); // 1.12.2
        attack(7); // a tick without a move or a turn: no flying packet
        place(0, 63, 0); // a later tick
        tick(3);
        assertEquals(0, checks.failures(CheckType.PACKETORDER_A));
        oneSecond();
        attack(7);
        place(0, 63, 0);
        tick(1);
        assertEquals(1, checks.failures(CheckType.PACKETORDER_A));
    }

    @Test
    void slotChangeAtTheStartOfASkippedTickIsNotJudgedC() {
        start(340);
        attack(2);
        ctx.clientHeldItemChange(t, 3); // updateController of the next tick, which sent no flying packet before it
        tick(2);
        assertEquals(0, checks.failures(CheckType.PACKETORDER_C));
        oneSecond();
        attack(2);
        ctx.clientHeldItemChange(t, 4);
        tick(1);
        assertEquals(1, checks.failures(CheckType.PACKETORDER_C));
    }

    @Test
    void digInAServerWindowViaVersionMayHaveDroppedTheSwingOfIsNotJudgedB() {
        start(735); // 1.16: cancel-swing-in-inventory
        ctx.serverOpenWindow(t, 5); // written; the client digs before it processed it, ViaVersion drops the swing
        dig(1, 63, 1);
        tick(1);
        ctx.clientCloseWindow(t, 5);
        dig(1, 63, 2);
        tick(1);
        assertEquals(0, checks.failures(CheckType.PACKETORDER_B));
        dig(1, 63, 3);
        tick(1);
        assertEquals(1, checks.failures(CheckType.PACKETORDER_B));
    }

    @Test
    void digWithoutSwingInAWindowFailsBeforeSixteen() {
        start(578); // 1.15.2: ViaVersion passes every swing
        ctx.serverOpenWindow(t, 5);
        dig(1, 63, 1);
        tick(1);
        assertEquals(1, checks.failures(CheckType.PACKETORDER_B));
    }

    /** ViaVersion's idle filler: a status-only packet with the ground last sent, between any two packets. */
    private void filler() {
        ctx.clientFlying(t, false, 0, 0, 0, false, 0, 0, true);
    }

    @Test
    void swingBehindTheIdleFillerIsTheDigsB() {
        start(340);
        for (int i = 0; i < 20; i++) {
            dig(1, 63, i);
            filler();
            if (i % 3 == 0) {
                filler();
            }
            ctx.clientSwing(t);
            if (i % 2 == 0) {
                filler();
            } else {
                tick(1);
            }
        }
        assertEquals(0, checks.failures(CheckType.PACKETORDER_B));
        assertEquals(20, checks.judgedDigTicks());
    }

    @Test
    void digsWithoutSwingFailThroughTheIdleFillerB() {
        start(340);
        for (int i = 0; i < 5; i++) {
            dig(1, 63, i);
            filler();
        }
        tick(1);
        assertEquals(5, checks.failures(CheckType.PACKETORDER_B));
        // The swing of an attack is not the dig's: the attack came first.
        dig(1, 63, 6);
        filler();
        attack(7);
        tick(1);
        assertEquals(6, checks.failures(CheckType.PACKETORDER_B));
        assertEquals(6, checks.judgedDigTicks());
    }
}
