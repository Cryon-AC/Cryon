package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientBlocksTest {

    private static final BlockTable TABLE = BlocksPlay.TABLE;
    private static final int STONE = BlocksPlay.STONE;
    private static final int GRASS = BlocksPlay.GRASS;
    private static final int UNKNOWN = BlockStates.UNKNOWN;
    private static final long NOW = 1_000_000L;

    private final ClientBlocks blocks = new ClientBlocks(TABLE, true);

    private int state(int world, boolean unsent, long answered) {
        return blocks.state(1, 64, 1, world, unsent, answered, NOW);
    }

    private void join() {
        blocks.newWorld();
        blocks.chunk(0, 0, 0);
    }

    private static ClientBlocks.World world(int everywhere) {
        return new ClientBlocks.World() {
            @Override
            public int state(int x, int y, int z) {
                return everywhere;
            }

            @Override
            public boolean unsent(int x, int y, int z) {
                return false;
            }

            @Override
            public boolean breaks(int x, int y, int z) {
                return false;
            }
        };
    }

    @Test
    void aCellWithoutChangesIsTheWorlds() {
        join();
        assertEquals(STONE, state(STONE, false, 1));
        assertEquals(UNKNOWN, state(STONE, false, 0), "the chunk may not have arrived");
        assertEquals(UNKNOWN, blocks.state(17, 64, 1, STONE, false, 1, NOW), "no chunk there");
    }

    @Test
    void aChangeShowsOnceTheClientHasIt() {
        join();
        assertEquals(STONE, state(STONE, false, 3));
        assertEquals(STONE, state(0, true, 3), "not sent yet");
        blocks.sent(1, 64, 1, 0, 5);
        assertEquals(STONE, state(0, false, 4));
        assertEquals(STONE | BlockStates.OR_AIR, state(0, false, 5));
        assertEquals(0, state(0, false, 6));
    }

    @Test
    void twoChangesInFlight() {
        join();
        state(STONE, false, 3);
        blocks.sent(1, 64, 1, 0, 5);
        blocks.sent(1, 64, 1, GRASS, 7);
        assertEquals(STONE, state(GRASS, false, 4));
        assertEquals(0, state(GRASS, false, 6));
        assertEquals(GRASS | BlockStates.OR_AIR, state(GRASS, false, 7));
        assertEquals(GRASS, state(GRASS, false, 8));
    }

    @Test
    void aFinishedDigIsAirUntilTheServerAnswers() {
        join();
        blocks.act(ClientBlocks.GONE, 1, 64, 1, STONE, 0, 9, 100, 3, 3);
        // The server refuses: it sends the block again and the answer to the dig.
        assertEquals(0, blocks.state(1, 64, 1, STONE, false, 3, NOW));
        assertEquals(STONE, blocks.state(1, 64, 1, STONE, false, 3, 99), "the tick before the dig");
        blocks.sent(1, 64, 1, STONE, 5);
        blocks.answered(9, 5);
        assertEquals(0, state(STONE, false, 4));
        assertEquals(STONE | BlockStates.OR_AIR, state(STONE, false, 5));
        assertEquals(STONE, state(STONE, false, 6));
    }

    @Test
    void aRefusedBlockIsThereOnlyUntilTheServerAnswers() {
        join();
        blocks.act(ClientBlocks.MAYBE, 1, 64, 1, 0, STONE, 9, 100, 3, 3);
        blocks.answered(9, 5);
        assertEquals(STONE | BlockStates.OR_AIR, state(0, false, 4));
        assertEquals(0, state(0, false, 6));
    }

    @Test
    void aBlockOnlyThisClientWasShownStays() {
        join();
        state(0, false, 3);
        blocks.sent(1, 64, 1, STONE, 5);
        ClientBlocks.World world = world(0);
        blocks.settle(world, 9, NOW, true);
        blocks.settle(world, 9, NOW, true);
        assertEquals(STONE, state(0, false, 9));
        blocks.sent(1, 64, 1, 0, 12);
        blocks.settle(world, 13, NOW, true);
        blocks.settle(world, 13, NOW, true);
        assertEquals(0, state(0, false, 13));
    }

    @Test
    void ofFiveChangesInFlightTheFirstIsNotThereBeforeItWasSent() {
        join();
        state(STONE, false, 3);
        for (int i = 0; i < 5; i++) {
            blocks.sent(1, 64, 1, i % 2 == 0 ? 0 : GRASS, 5 + i);
        }
        assertEquals(UNKNOWN, state(0, false, 4), "stone, of which nothing is kept");
        assertEquals(UNKNOWN, state(0, false, 5));
        assertEquals(GRASS | BlockStates.OR_AIR, state(0, false, 6));
        assertEquals(0, state(0, false, 10));
    }

    @Test
    void aClickIsAboutTheBlockBeforeTheOneThatWasNotToldYet() {
        join();
        state(0, false, 3);
        assertEquals(0, blocks.peek(1, 64, 1, STONE, false, 3, 100));
        assertFalse(blocks.guessed());
    }

    @Test
    void aClickOnACellNobodyHadReadIsSettledOnceAllIsTold() {
        for (boolean onItsWay : new boolean[] {false, true}) {
            join();
            assertEquals(STONE, blocks.peek(1, 64, 1, STONE, false, 3, 100));
            assertTrue(blocks.guessed());
            blocks.act(ClientBlocks.LATE, 1, 64, 1, STONE, GRASS, 9, 100, 3, 4);
            if (onItsWay) {
                blocks.sent(1, 64, 1, STONE, 4);
            }
            blocks.settle(world(STONE), 3, NOW, true);
            blocks.answered(9, 5);
            assertEquals(onItsWay ? UNKNOWN : STONE, state(STONE, false, 3), "the grass if there was room for it");
            assertEquals(onItsWay ? BlockStates.either(STONE, GRASS) : STONE, state(STONE, false, 5));
            assertEquals(STONE, state(STONE, false, 6));
        }
    }

    @Test
    void moreCellsThanItFollowsAreNotKnownUntilTheirChunkIsSentAgain() {
        join();
        blocks.chunk(1, 0, 0);
        for (int i = 0; i <= ClientBlocks.MAX_CELLS; i++) {
            blocks.sent(i & 15, i >> 8, i >> 4 & 15, STONE, 5);
        }
        assertEquals(UNKNOWN, state(STONE, false, 9));
        assertEquals(STONE, blocks.state(17, 64, 1, STONE, false, 9, NOW));
        blocks.chunk(0, 0, 9);
        assertEquals(STONE, state(STONE, false, 10));
    }

    /**
     * Digs, blocks, buckets, fences that join, other players' changes, refused clicks, blocks shown to this client alone,
     * chunks sent again and dropped, over a line with jitter: whatever the client saw in a tick is what is said of it, or
     * it is said to be unknown, which is rare.
     */
    @Test
    void whatTheClientSeesIsNeverRuledOut() {
        long known = 0;
        long exact = 0;
        long all = 0;
        for (int seed = 0; seed < 300; seed++) {
            BlocksPlay p = new BlocksPlay(seed);
            p.run(1200);
            known += p.known;
            exact += p.exact;
            all += p.asked;
        }
        assertTrue(known > 0.87 * all, known + " of " + all);
        assertTrue(exact > 0.86 * all, exact + " of " + all);
    }
}
