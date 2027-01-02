package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAcknowledgeBlockChanges;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.PacketBlocks;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;

/** The bridge gives the feed the packets it reads, also those that something else reads too. */
class BlockFeedTest {

    private static final int AIR = 0;
    private static final int STONE = BlockTable.FIRST;
    private static final int WOOL = STONE + 1;
    private static final int STONES = 70;

    /** Without the answer the client may go on seeing its own block, and no tick near it can be judged. */
    @Test
    void theServersAnswerToAClickEndsWhatTheClientFigured() {
        for (int release : new int[] {Protocols.V1_21, Protocols.V1_21_11}) {
            ModernWire wire = new ModernWire(release, release, 7, violation -> { }, null, blocks());
            ClientBlocks client = wire.session.blocks().client();
            client.chunk(0, 0, 0L);
            client.act(ClientBlocks.GONE, 1, 64, 1, STONE, AIR, 3, 1L, 1L, 1L);
            wire.send(new WrapperPlayServerAcknowledgeBlockChanges(2), 2L);
            assertNotEquals(STONE, seen(client), "another click's answer");
            wire.send(new WrapperPlayServerAcknowledgeBlockChanges(3), 3L);
            assertEquals(STONE, seen(client), Protocols.name(release));
        }
    }

    /** A plugin's block for one player: that one breaks as fast as what it sees there, not as what the server has. */
    @Test
    void aDigOfABlockThatOnlyThisClientHasIsNotTimed() {
        for (int around : new int[] {0, 1000}) {
            ModernWire wire = new ModernWire(Protocols.V1_21_11, Protocols.V1_21_11, 7, violation -> { }, null, blocks());
            BlockFeed feed = wire.session.blocks();
            feed.client().chunk(0, 0, 0L);
            for (int n = 0; n <= around; n++) {
                wire.send(new WrapperPlayServerBlockChange(new Vector3i(n % 16, n == 0 ? 64 : 80, n / 16 % 16), 1), 1L);
            }
            wire.session.packets.pings.make((short) (-1));
            wire.send(new WrapperPlayServerPing(-1), 1L);
            wire.receive(PacketType.Play.Client.PONG, 2L, b -> b.writeInt(-1));
            wire.session.packets.pings.make((short) (-2));
            wire.send(new WrapperPlayServerPing(-2), 2L);
            wire.receive(PacketType.Play.Client.PONG, 2L, b -> b.writeInt(-2));
            assertFalse(feed.dug(null, new Vector3i(0, 64, 0), false, 1, 3L), around + " changes since");
            assertTrue(feed.dug(null, new Vector3i(3, 64, 3), false, 2, 3L), "air is what both have there");
        }
    }

    /**
     * A server that hangs still has the stone that the client dug out: what the client places there and digs again
     * meanwhile breaks as fast as that, until the server tells it of the stone.
     */
    @Test
    void aDigOfWhatTheClientPlacedIsNotTimedAsTheServersBlock() {
        ModernWire wire = new ModernWire(Protocols.V1_21_11, Protocols.V1_21_11, 7, violation -> { }, null, blocks());
        BlockFeed feed = wire.session.blocks();
        Vector3i at = new Vector3i(1, STONES, 1);
        wire.send(new WrapperPlayServerBlockChange(at, 1), 1L);
        answered(wire, -1);
        feed.client().chunk(0, 0, 0L);
        assertTrue(feed.dug(null, at, false, 1, 2L), "the server's stone");
        assertTrue(feed.dug(null, at, true, 2, 3L), "the server's stone");
        feed.usedOn(null, 0, new Vector3i(1, STONES - 1, 1), 1, 3, 4L);
        assertFalse(feed.dug(null, at, false, 4, 5L), "the client's wool");
        assertFalse(feed.dug(null, at, true, 5, 6L), "the client's wool");
        wire.send(new WrapperPlayServerBlockChange(at, 1), 7L);
        assertFalse(feed.dug(null, at, false, 6, 8L), "the stone is on its way");
        answered(wire, -2);
        assertTrue(feed.dug(null, at, false, 7, 9L), "the server's stone again");
    }

    /** Work for the client: lag checks and Timer wait for a frame that had it. */
    @Test
    void theChecksHearOfAChunk() {
        ModernWire wire = new ModernWire(Protocols.V1_21_11, Protocols.V1_21_11, 7, violation -> { }, null, blocks());
        answered(wire, -1);
        long later = 11_000_000_000L; // any packet may be work in the first ten seconds
        wire.session.packets.pings.make((short) (-2));
        wire.send(new WrapperPlayServerPing(-2), later);
        long before = wire.session.context().latency().sentSequence();
        assertFalse(wire.session.context().hadToLoad(before));
        wire.send(PacketType.Play.Server.CHUNK_DATA, later + 1L, buf -> buf.writeInt(3).writeInt(-4), event -> { });
        assertTrue(wire.session.context().hadToLoad(before));
        wire.session.packets.pings.make((short) (-3));
        wire.send(new WrapperPlayServerPing(-3), later + 2L);
        assertFalse(wire.session.context().hadToLoad(before + 1));
    }

    private static void answered(ModernWire wire, int id) {
        wire.session.packets.pings.make((short) id);
        wire.send(new WrapperPlayServerPing(id), 1L);
        wire.receive(PacketType.Play.Client.PONG, 1L, b -> b.writeInt(id));
    }

    private static int seen(ClientBlocks client) {
        return client.state(1, 64, 1, STONE, false, 5L, 4L);
    }

    /** A server with stone at one height only, and a client that places wool. */
    private static PacketBlocks blocks() {
        BlockTable.Builder table = new BlockTable.Builder();
        double[] cube = {0, 0, 0, 1, 1, 1};
        table.add(cube, cube, 0.6F, 1F, 1F, 0, 0);
        BlockTable stone = table.build();
        return (PacketBlocks) Proxy.newProxyInstance(PacketBlocks.class.getClassLoader(), new Class<?>[] {PacketBlocks.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "table":
                            return stone;
                        case "seenBy":
                            return proxy;
                        case "stateOfBlock":
                        case "state":
                            return (int) args[0] == 0 ? AIR : STONE;
                        case "at":
                        case "stateOfBlockAt":
                            return (int) args[2] == STONES ? STONE : AIR;
                        case "remains":
                            return AIR;
                        case "placedBy":
                            return STONE;
                        case "blockPlacedBy":
                            return WOOL;
                        case "turnedBy":
                            return PacketBlocks.NOTHING;
                        case "door":
                        case "unsent":
                            return false;
                        default:
                            throw new UnsupportedOperationException(method.toString());
                    }
                });
    }
}
