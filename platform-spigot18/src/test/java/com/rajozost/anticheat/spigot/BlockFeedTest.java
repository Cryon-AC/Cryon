package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAcknowledgeBlockChanges;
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

    private static int seen(ClientBlocks client) {
        return client.state(1, 64, 1, STONE, false, 5L, 4L);
    }

    /** A server with one block. */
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
                            return AIR;
                        default:
                            throw new UnsupportedOperationException(method.toString());
                    }
                });
    }
}
