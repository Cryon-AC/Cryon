package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.util.Vector3i;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import org.junit.jupiter.api.Test;

/** What a 1.8.8 server writes about the block that a client with lag digs, through {@link OutboundBridge}. */
class DugCellsTest {

    private static final int DIRT = 3;
    private static final int STONE = 1;
    private static final int X = -5;
    private static final int Y = 64;
    private static final int Z = 20;
    private static final Vector3i AT = new Vector3i(X, Y, Z);

    private final SlotWire wire = new SlotWire();
    private final Session session = wire.session;
    private short id = -100;

    DugCellsTest() {
        session.register(new PredictionChecks(CheckConfig::defaults, v -> { }));
        transaction();
        answer();
    }

    private void transaction() {
        session.sink().serverTransaction(wire.now, 0, ++id, false);
    }

    private void answer() {
        session.sink().clientTransaction(wire.now, 0, id, true);
    }

    private void change(int block) {
        wire.write(PacketType.Play.Server.BLOCK_CHANGE, buf -> {
            buf.writeLong((X & 0x3FFFFFFL) << 38 | (Y & 0xFFFL) << 26 | Z & 0x3FFFFFFL);
            ByteBufHelper.writeVarInt(buf, block << 4);
        });
    }

    private void changes(int block) {
        wire.write(PacketType.Play.Server.MULTI_BLOCK_CHANGE, buf -> {
            buf.writeInt(X >> 4).writeInt(Z >> 4);
            ByteBufHelper.writeVarInt(buf, 1);
            buf.writeShort((X & 15) << 12 | (Z & 15) << 8 | Y);
            ByteBufHelper.writeVarInt(buf, block << 4);
        });
    }

    private void sections() {
        wire.write(PacketType.Play.Server.CHUNK_DATA, buf -> {
            buf.writeInt(X >> 4).writeInt(Z >> 4).writeBoolean(false).writeShort(1 << (Y >> 4));
            ByteBufHelper.writeVarInt(buf, 0);
        });
    }

    private boolean digs(int block) {
        session.dugCells.dug(AT, block, false);
        transaction();
        answer();
        return session.dugCells.dug(AT, block, true);
    }

    @Test
    void aBlockReplacedOnItsWayIsNotTheServers() {
        assertTrue(digs(DIRT));
        change(STONE);
        assertFalse(digs(STONE), "the client began on dirt");
        assertTrue(digs(STONE));
        changes(DIRT);
        assertFalse(digs(DIRT), "and on stone");
        assertTrue(digs(DIRT));
    }

    @Test
    void anotherBlockForAMomentIsNotTheServersEither() {
        session.dugCells.dug(AT, STONE, false);
        transaction();
        change(DIRT);
        change(STONE);
        answer();
        assertFalse(session.dugCells.dug(AT, STONE, true));
    }

    @Test
    void theSameBlockSentAgainIsNoChange() {
        session.dugCells.dug(AT, STONE, false);
        transaction();
        change(STONE);
        answer();
        assertTrue(session.dugCells.dug(AT, STONE, true));
    }

    @Test
    void chunkSectionsMayBringAnotherBlock() {
        sections();
        assertFalse(digs(STONE));
        assertTrue(digs(STONE));
        change(DIRT);
        wire.write(PacketType.Play.Server.RESPAWN, buf -> {
            buf.writeInt(0).writeByte(0).writeByte(0);
            ByteBufHelper.writeVarInt(buf, 7);
            buf.writeBytes("default".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        });
        assertTrue(digs(STONE), "a new world");
    }
}
