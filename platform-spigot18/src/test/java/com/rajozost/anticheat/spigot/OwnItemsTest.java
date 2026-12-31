package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import io.netty.buffer.ByteBuf;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A right click while the server's inventory and the client's differ: what it does is the client's to say. */
class OwnItemsTest {

    private static final int BOW = 261;
    private static final int ARROW = 262;
    private static final int PEARL = 368;

    private final List<Violation> raised = new ArrayList<>();
    private final SlotWire wire = new SlotWire();

    OwnItemsTest() {
        wire.session.register(new AutoBlockChecks(CheckConfig::defaults, raised::add));
        wire.engine.mainHand = BOW;
    }

    private static Consumer<ByteBuf> stack(int id, int count) {
        return buf -> buf.writeShort(id).writeByte(count).writeShort(0).writeByte(0);
    }

    /** The server's tick: its first packet to the client. */
    private void serverTick() {
        wire.session.packets.sendTransaction();
        wire.session.packets.tickBegan(wire.session.packets.tick() + 1);
    }

    private void rightClick(int item) {
        wire.receive(PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT, buf -> {
            buf.writeLong(-1L).writeByte(ConnectionEvents.PLACE_FACE_USE_ITEM);
            stack(item, 1).accept(buf);
            buf.writeByte(0).writeByte(0).writeByte(0);
        });
    }

    /** The use key held on an item that is not in use clicks again every fourth tick. */
    private int clicksAgain(int item) {
        rightClick(item);
        for (int i = 0; i < 4; i++) {
            wire.clientTick();
        }
        rightClick(item);
        wire.clientTick();
        return (int) raised.stream().filter(v -> v.check == CheckType.AUTOBLOCK_A).count();
    }

    @Test
    void aBowWithArrowsIsDrawn() {
        wire.engine.use = ConnectionEvents.USE_BOW;
        wire.inventory(stack(ARROW, 5));
        serverTick();
        wire.answer();
        assertEquals(1, clicksAgain(BOW));
    }

    /** It picked up its first arrow, which is on its way. */
    @Test
    void aBowWhoseFirstArrowIsOnItsWay() {
        noArrows();
        wire.slot(9, stack(ARROW, 1));
        serverTick();
        assertEquals(0, clicksAgain(BOW));
        wire.answer();
        assertEquals(1, clicksAgain(BOW));
    }

    /** The main thread has picked it up in this tick, and writes the slot at its end. */
    @Test
    void aBowWhoseFirstArrowIsNotWrittenYet() {
        noArrows();
        assertEquals(0, clicksAgain(BOW));
    }

    /** One arrow more changes nothing for a client that has some. */
    @Test
    void anotherArrowOnItsWayHidesNothing() {
        noArrows();
        wire.slot(9, stack(ARROW, 1));
        serverTick();
        wire.answer();
        wire.slot(10, stack(ARROW, 1));
        serverTick();
        assertEquals(1, clicksAgain(BOW));
    }

    /** Its last arrow is gone for the client as it shoots, for the server two ticks later. */
    @Test
    void aBowThatShotItsLastArrow() {
        wire.lastArrow = true;
        assertEquals(0, shootAndClickAgain(0));
        assertEquals(1, shootAndClickAgain(2));
    }

    @Test
    void aBowWithArrowsLeft() {
        assertEquals(1, shootAndClickAgain(0));
    }

    private int shootAndClickAgain(int serverTicks) {
        raised.clear();
        wire.engine.use = ConnectionEvents.USE_BOW;
        wire.inventory(stack(ARROW, 1));
        serverTick();
        wire.answer();
        rightClick(BOW);
        wire.clientTick();
        wire.receive(PacketType.Play.Client.PLAYER_DIGGING, buf -> buf.writeByte(5).writeLong(0L).writeByte(0));
        wire.clientTick();
        for (int i = 0; i < serverTicks; i++) {
            serverTick();
        }
        return clicksAgain(BOW);
    }

    /** A pearl goes into the hand in place of the sword, and is thrown before the server has read of either. */
    @Test
    void anItemMovedIntoTheHand() {
        wire.engine.mainHand = SlotWire.SWORD;
        wire.engine.use = ConnectionEvents.USE_BLOCK;
        serverTick();
        swapIntoHand();
        serverTick();
        assertEquals(0, clicksAgain(PEARL));
        serverTick();
        assertEquals(1, clicksAgain(PEARL), "the server has moved it, and still has the sword there");
    }

    @Test
    void theItemNamedIsNotTakenFromTheClientWithoutAClick() {
        wire.engine.mainHand = SlotWire.SWORD;
        wire.engine.use = ConnectionEvents.USE_BLOCK;
        serverTick();
        assertEquals(1, clicksAgain(PEARL));
    }

    @Test
    void theSameItemAfterAClickIsJudged() {
        wire.engine.mainHand = SlotWire.SWORD;
        wire.engine.use = ConnectionEvents.USE_BLOCK;
        serverTick();
        swapIntoHand();
        assertEquals(1, clicksAgain(SlotWire.SWORD));
    }

    private void noArrows() {
        wire.inventory(stack(BOW, 1));
        serverTick();
        wire.answer();
        wire.engine.use = ConnectionEvents.USE_BOW;
    }

    /** {@code C0E}: number key 1 on slot 9. */
    private void swapIntoHand() {
        wire.receive(PacketType.Play.Client.CLICK_WINDOW, buf -> {
            buf.writeByte(0).writeShort(9).writeByte(0).writeShort(1).writeByte(2);
            stack(PEARL, 1).accept(buf);
        });
        wire.receive(PacketType.Play.Client.CLOSE_WINDOW, buf -> buf.writeByte(0));
        wire.clientTick();
    }
}
