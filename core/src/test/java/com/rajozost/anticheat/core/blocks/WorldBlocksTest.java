package com.rajozost.anticheat.core.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.movement.BlockStates;
import org.junit.jupiter.api.Test;

class WorldBlocksTest {

    private static final int STONE = 1 << 4;
    private static final int WOOL = 35 << 4 | 1;

    private final TestWorld server = new TestWorld();

    @Test
    void aChangeIsSeenOnceItsPacketIsWritten() {
        WorldBlocks world = server.copy(10);
        server.set(3, 64, 5, STONE);
        assertEquals(0, world.at(3, 64, 5, 10));
        world.harvest(11);
        assertEquals(STONE, world.at(3, 64, 5, 11));
        assertEquals(0, world.at(3, 64, 5, 10), "a player whose packets of tick 11 are not written yet");
        server.set(3, 64, 5, WOOL);
        world.harvest(12);
        world.harvest(13);
        assertEquals(WOOL, world.at(3, 64, 5, 13));
        assertEquals(STONE, world.at(3, 64, 5, 11));
        assertEquals(0, world.at(3, 64, 5, 10));
    }

    @Test
    void aBlockTheServerHasYetToSendStays() {
        WorldBlocks world = server.copy(0);
        server.setUnsent(3, 64, 5, STONE);
        world.harvest(1);
        assertEquals(0, world.at(3, 64, 5, 1));
        server.sendAll();
        world.harvest(2);
        assertEquals(0, world.at(3, 64, 5, 1));
        assertEquals(STONE, world.at(3, 64, 5, 2));
    }

    @Test
    void anUnsentBlockIsNotKnownInANewCopy() {
        server.setUnsent(3, 64, 5, STONE);
        WorldBlocks world = server.copy(0);
        assertEquals(BlockStates.UNKNOWN, world.at(3, 64, 5, 0));
        assertEquals(0, world.at(4, 64, 5, 0));
        server.sendAll();
        world.harvest(1);
        assertEquals(STONE, world.at(3, 64, 5, 1));
    }

    @Test
    void nothingOfAChunkWithTooManyUnsentBlocksIsTakenOver() {
        WorldBlocks world = server.copy(0);
        server.set(3, 64, 5, STONE);
        server.any = true;
        world.harvest(1);
        assertEquals(0, world.at(3, 64, 5, 1));
        server.any = false;
        world.harvest(2);
        assertEquals(STONE, world.at(3, 64, 5, 2));
    }

    @Test
    void whatIsNotCopiedIsNotKnown() {
        WorldBlocks world = server.copy(100);
        assertEquals(BlockStates.UNKNOWN, world.at(200, 64, 5, 100), "no player near it");
        assertEquals(BlockStates.UNKNOWN, world.at(3, 64, 5, 99), "before the copy");
        assertEquals(BlockStates.UNKNOWN, world.at(3, 64, 5, 101), "after it");
        assertEquals(0, world.at(3, -1, 5, 100));
        assertEquals(0, world.at(3, 256, 5, 100));
        for (int t = 101; t <= 100 + WorldBlocks.HISTORY + 1; t++) {
            world.harvest(t);
            world.near(3, 64, 5);
        }
        assertEquals(BlockStates.UNKNOWN, world.at(3, 64, 5, 100), "further back than the history");
        assertEquals(0, world.at(3, 64, 5, 102));
    }

    @Test
    void aSkippedTickEndsTheHistory() {
        WorldBlocks world = server.copy(0);
        server.set(3, 64, 5, STONE);
        world.harvest(5);
        assertEquals(STONE, world.at(3, 64, 5, 5));
        assertEquals(BlockStates.UNKNOWN, world.at(3, 64, 5, 3));
    }

    @Test
    void anUnloadedChunkIsNotKnownUntilItIsCopiedAgain() {
        WorldBlocks world = server.copy(0);
        server.loaded = false;
        world.harvest(1);
        assertEquals(BlockStates.UNKNOWN, world.at(3, 64, 5, 1));
        server.loaded = true;
        server.set(3, 64, 5, STONE);
        world.near(3, 64, 5);
        assertEquals(STONE, world.at(3, 64, 5, 1));
    }

    @Test
    void whatWasNotSentIsNotTheClients() {
        server.set(3, 64, 5, STONE);
        WorldBlocks world = server.copy(0);
        server.set(3, 64, 5, WOOL);
        world.harvest(1, false);
        for (int t = 2; t <= 17; t++) {
            world.harvest(t, false);
        }
        assertEquals(STONE, world.at(3, 64, 5, 1), "nobody was told");
        assertEquals(BlockStates.UNKNOWN, world.at(3, 64, 5, 17), "found by the look at it every 16 ticks");
        world.sent(BlockKeys.key(3, 64, 5));
        world.harvest(18, false);
        assertEquals(BlockStates.UNKNOWN, world.at(3, 64, 5, 17));
        assertEquals(WOOL, world.at(3, 64, 5, 18));
    }

    @Test
    void sectionsNobodyIsNearAreDropped() {
        WorldBlocks world = server.copy(0);
        assertEquals(12, world.sections(), "two by two, three high");
        for (int t = 1; t <= 200; t++) {
            world.harvest(t);
        }
        assertEquals(0, world.sections());
    }

    /** Section 0, 0, 0 has the map's own key 0, outside its slots. */
    @Test
    void theSectionAtTheOriginIsDroppedToo() {
        WorldBlocks world = new WorldBlocks(server, 0);
        world.near(8, 16, 8);
        assertTrue(world.sections() > 0);
        server.loaded = false;
        for (int t = 1; t <= 200; t++) {
            world.harvest(t);
        }
        assertEquals(0, world.sections());
        assertTrue(world.left());
    }

    /** Players who travel leave several sections a tick behind. */
    @Test
    void whatTravellersLeaveDoesNotPileUp() {
        WorldBlocks world = new WorldBlocks(server, 0);
        int settled = 0;
        for (int t = 1; t <= 1_800; t++) {
            world.harvest(t);
            for (int i = 0; i < 32; i++) {
                world.near(1_000 + t / 4, 64, 64 * i);
            }
            if (t == 600) {
                settled = world.sections();
            }
        }
        assertTrue(world.sections() <= settled * 5 / 4, settled + " sections became " + world.sections());
        for (int t = 1_801; t <= 2_000; t++) {
            world.harvest(t);
        }
        assertEquals(0, world.sections());
    }

    @Test
    void theCopyStaysWhileAPlayerWaitsForItsChunk() {
        WorldBlocks world = server.copy(0);
        server.loaded = false;
        int t = 1;
        for (; t <= 200; t++) {
            // Teleported far away: the server loads the chunk when the client answers, at a high ping much later.
            world.harvest(t);
            world.near(3000, 64, 5);
        }
        assertEquals(0, world.sections());
        assertFalse(world.left(), "its client's blocks are read from this copy");
        for (; t <= 400; t++) {
            world.harvest(t);
        }
        assertTrue(world.left());
    }
}
