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
        ctx.addWindowListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverTransaction(1, 0, (short) -1, false);
        ctx.clientTransaction(2, 0, (short) -1, true); // it has processed the join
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

    /** A mod that removes a crystal at the hit picks again: the tick's next click meets what is behind it. */
    @Test
    void aCrystalThatWasHitOpensUpWhatIsBehindItA() {
        start(340);
        ctx.serverEntitySpawn(t, 70, ConnectionEvents.SPAWN_END_CRYSTAL, 3.5D, 64D, 0.5D);
        ctx.serverTransaction(t, 0, (short) -2, false);
        ctx.clientTransaction(t, 0, (short) -2, true);
        for (int i = 0; i < 4; i++) {
            oneSecond();
            attack(70);
            place(3, 63, 0);
            tick(1);
            oneSecond();
            attack(70);
            ctx.clientInteractEntity(t, 9, false, 0F, 0F, 0F);
            tick(1);
        }
        assertEquals(0, checks.failures(CheckType.PACKETORDER_A));
        // What is behind the crystal is one thing.
        oneSecond();
        attack(70);
        ctx.clientInteractEntity(t, 9, false, 0F, 0F, 0F);
        place(3, 63, 0);
        tick(1);
        assertEquals(1, checks.failures(CheckType.PACKETORDER_A));
        // A block clicked before the hit was not behind anything.
        oneSecond();
        place(3, 63, 0);
        attack(70);
        tick(1);
        assertEquals(2, checks.failures(CheckType.PACKETORDER_A));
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

    /** Up to 1.12.2 the wheel turns inside the tick; from 1.13 between two ticks, so the next one may start with it. */
    @Test
    void slotChangeInTheTickAfterAClickFailsUpTo1122C() {
        for (int[] c : new int[][]{{340, 1}, {393, 0}, {774, 0}}) {
            PacketOrderVersionTest one = new PacketOrderVersionTest();
            one.start(c[0]);
            one.oneSecond();
            one.attack(2);
            one.tick(1);
            one.ctx.clientHeldItemChange(one.t, 3);
            one.tick(1);
            assertEquals(c[1], one.checks.failures(CheckType.PACKETORDER_C), c[0] + "");
        }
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

    private void close() {
        ctx.clientCloseWindow(t, 0);
    }

    private void click() {
        ctx.clientWindowClick(t, 0, 36, 40, 2);
    }

    @Test
    void attackInTheTickAWindowClosedFailsUpToTwelve() {
        start(340);
        close();
        attack(7);
        tick(3); // the attack may be a later tick's
        assertEquals(0, checks.failures(CheckType.PACKETORDER_D));
        oneSecond();
        close();
        attack(7);
        tick(1);
        assertEquals(1, checks.failures(CheckType.PACKETORDER_D));
        // 1.9+ reads the held use key again as the screen closes (KeyBinding.updateKeyBindState).
        close();
        place(0, 63, 0);
        ctx.clientSwing(t);
        tick(1);
        assertEquals(1, checks.failures(CheckType.PACKETORDER_D));
    }

    @Test
    void attackBehindAClosedWindowNeedsAWindowClickFromThirteen() {
        start(774); // 1.21.11: ends every tick with a packet
        for (int i = 0; i < 20; i++) {
            click();
            tick(1);
            close();
            attack(7); // a mod without the click delay: the inventory key and a click between two ticks
            tick(1);
        }
        assertEquals(0, checks.failures(CheckType.PACKETORDER_D));
        click();
        close();
        attack(7);
        tick(1);
        assertEquals(1, checks.failures(CheckType.PACKETORDER_D));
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
            tick(1);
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
        assertEquals(1, checks.failures(CheckType.PACKETORDER_B));
        assertEquals(1, checks.judgedDigTicks());
    }

    /** An anchor aura's glowstone and trigger click on the anchor in one tick, the slot switched in between. */
    @Test
    void slotChangeBetweenTwoUsesFailsC() {
        start(774); // 1.21.11
        ctx.clientTickEnd(t);
        ctx.clientHeldItemChange(t, 1); // a hotbar key, then the click: vanilla
        place(2, 64, 0);
        tick(1);
        assertEquals(0, checks.failures(CheckType.PACKETORDER_C));
        ctx.clientHeldItemChange(t, 2);
        place(2, 64, 0);
        ctx.clientHeldItemChange(t, 3);
        place(2, 64, 0);
        tick(1);
        assertEquals(1, checks.failures(CheckType.PACKETORDER_C));
    }

    @Test
    void slotChangeBetweenTwoAttacksFailsC() {
        start(774);
        ctx.clientTickEnd(t);
        ctx.clientHeldItemChange(t, 1);
        attack(7);
        tick(1);
        attack(7);
        ctx.clientHeldItemChange(t, 2);
        attack(7);
        tick(1);
        assertEquals(1, checks.failures(CheckType.PACKETORDER_C));
    }

    /** Attack, pick block, held use: the pick changes the client's slot up to 1.21.3, the server's from 1.21.4. */
    @Test
    void pickBlockBetweenAttackAndHeldUsePassesUpTo1213() {
        for (int protocol : new int[]{340, 768, 769}) {
            PacketOrderVersionTest run = new PacketOrderVersionTest();
            run.start(protocol);
            run.oneSecond();
            run.attack(7);
            run.ctx.clientHeldItemChange(run.t, 4);
            run.ctx.clientBlockPlace(run.t, 255);
            run.tick(1);
            assertEquals(protocol == 769 ? 1 : 0, run.checks.failures(CheckType.PACKETORDER_C), "protocol " + protocol);
        }
    }

    /** A drop does not sync the slot, so the slot of a hotbar key of the same tick follows it. */
    @Test
    void hotbarKeyAndDropBeforeTheAttackPass() {
        start(774);
        ctx.clientTickEnd(t);
        ctx.clientDigging(t, ConnectionEvents.DIG_DROP_ITEM);
        ctx.clientHeldItemChange(t, 5);
        attack(7);
        tick(1);
        assertEquals(0, checks.failures(CheckType.PACKETORDER_C));
    }
}
