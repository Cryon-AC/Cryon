package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientBlocksTest {

    private static final BlockTable TABLE = BlocksPlay.TABLE;
    private static final int STONE = BlocksPlay.STONE;
    private static final int GRASS = BlocksPlay.GRASS;
    private static final int UNKNOWN = BlockStates.UNKNOWN;
    private static final long NOW = 1_000_000L;

    private final ClientBlocks blocks = new ClientBlocks(TABLE);

    private int state(int world, boolean unsent, long answered) {
        return blocks.state(1, 64, 1, world, unsent, answered, NOW);
    }

    private void join() {
        blocks.newWorld();
        blocks.chunk(0, 0, 0);
    }

    /** The same block everywhere, and every packet handled. */
    private static class Around implements ClientBlocks.World {
        private final int state;
        int handled = Integer.MAX_VALUE;

        Around(int state) {
            this.state = state;
        }

        @Override
        public int state(int x, int y, int z) {
            return state;
        }

        @Override
        public boolean unsent(int x, int y, int z) {
            return false;
        }

        @Override
        public boolean breaks(int x, int y, int z) {
            return false;
        }

        @Override
        public int block(int x, int y, int z) {
            return state;
        }

        @Override
        public int handled() {
            return handled;
        }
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

    /**
     * The client sets a fence with nothing beside it. In the same tick, before or after that, another player sets a stone
     * there: the server's fence joins it, the client's does not until it has the answer.
     */
    @Test
    void aFenceIsNotTheServersWhereSomebodyElseSetABlockBesideItInTheSameTick() {
        for (boolean stone : new boolean[] {false, true}) {
            join();
            int fence = BlocksPlay.FENCE + (stone ? 1 : 0);
            state(0, false, 3);
            blocks.act(ClientBlocks.MAYBE, 1, 64, 1, 0, ClientBlocks.stateOf(BlocksPlay.FENCE), 9, 100, 3, 3);
            blocks.settle(new Around(0) {
                @Override
                public int state(int x, int y, int z) {
                    return y != 64 || z != 1 ? 0 : x == 1 ? fence : x == 2 && stone ? STONE : 0;
                }

                @Override
                public boolean unsent(int x, int y, int z) {
                    return state(x, y, z) != 0;
                }

                @Override
                public int block(int x, int y, int z) {
                    return BlocksPlay.FENCE;
                }
            }, 3, true, Long.MAX_VALUE);
            blocks.sent(1, 64, 1, fence, 4);
            blocks.answered(9, 4);
            assertEquals(stone ? UNKNOWN : BlockStates.either(0, fence), state(fence, false, 3));
            assertEquals(fence, state(fence, false, 5));
        }
    }

    @Test
    void aClickCountsOnceTheServerSaysThatItHandledIt() {
        join();
        state(0, false, 3);
        blocks.act(ClientBlocks.MAYBE, 1, 64, 1, 0, ClientBlocks.stateOf(STONE), 9, 100, 3, 3);
        Around world = new Around(0);
        world.handled = 8;
        blocks.settle(world, 3, true, Long.MAX_VALUE);
        assertEquals(UNKNOWN, state(0, false, 3), "it came just before the tick, and the world does not show it yet");
        world = new Around(STONE);
        world.handled = 9;
        blocks.settle(world, 3, true, Long.MAX_VALUE);
        assertEquals(BlockStates.either(0, STONE), state(STONE, true, 3));
    }

    @Test
    void aBlockOnlyThisClientWasShownStays() {
        join();
        state(0, false, 3);
        blocks.sent(1, 64, 1, STONE, 5);
        ClientBlocks.World world = new Around(0);
        blocks.settle(world, 9, true, Long.MAX_VALUE);
        blocks.settle(world, 9, true, Long.MAX_VALUE);
        assertEquals(STONE, state(0, false, 9));
        blocks.sent(1, 64, 1, 0, 12);
        blocks.settle(world, 13, true, Long.MAX_VALUE);
        blocks.settle(world, 13, true, Long.MAX_VALUE);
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
            blocks.settle(new Around(STONE), 3, true, Long.MAX_VALUE);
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
     * A client decides how many own digs and clicks are kept: it need only leave the transactions unanswered. What a
     * read costs then may grow with their number, but not with its square.
     */
    @Test
    void aReadGoesThroughTheKeptActionsAFewTimesAtMost() {
        long most = 0;
        for (int layout = 0; layout < 24; layout++) {
            boolean silent = layout % 2 == 0;
            int perTick = layout % 3 == 0 ? 1 : layout % 3 == 1 ? 25 : 60;
            int kind = layout / 6 == 0 ? ClientBlocks.MAYBE : layout / 6 == 1 ? ClientBlocks.AS_SERVER
                    : layout / 6 == 2 ? ClientBlocks.START : ClientBlocks.GONE;
            ClientBlocks c = new ClientBlocks(TABLE);
            ClientBlocks.World fences = new Around(BlocksPlay.FENCE);
            c.newWorld();
            for (int i = 0; i < 9; i++) {
                c.chunk(i / 3 - 1, i % 3 - 1, 0);
            }
            Random random = new Random(layout);
            int number = 0;
            for (long tick = 1; tick < 200; tick++) {
                long answered = silent ? 1 : tick;
                for (int i = 0; i < perTick; i++) {
                    c.act(kind, random.nextInt(5), 64 + random.nextInt(5), random.nextInt(5), BlocksPlay.FENCE,
                            kind == ClientBlocks.AS_SERVER ? UNKNOWN : 0, ++number, 100 * tick + i, answered, tick);
                }
                c.ticked(answered);
                c.settle(fences, answered, true, Long.MAX_VALUE);
                c.answered(number, tick);
                for (int i = 0; i < 20; i++) {
                    long before = c.steps;
                    c.state(random.nextInt(5), 64 + random.nextInt(5), random.nextInt(5), BlocksPlay.FENCE, false,
                            answered, 100 * tick + 95);
                    most = Math.max(most, c.steps - before);
                }
            }
        }
        assertTrue(most <= 4 * OwnActions.MAX + 20, "steps: " + most);
        assertTrue(most > OwnActions.MAX, "the actions were kept: " + most);
    }

    /**
     * Digs, blocks, buckets, fences that join, other players' changes, refused clicks, blocks shown to this client alone,
     * chunks sent again and dropped, over a line with jitter: whatever the client saw in a tick is what is said of it, or
     * it is said to be unknown, which is rare. Where it may be either of two states, those said to change together do.
     */
    @Test
    void whatTheClientSeesIsNeverRuledOut() {
        long known = 0;
        long exact = 0;
        long all = 0;
        long together = 0;
        for (int seed = 0; seed < 300; seed++) {
            BlocksPlay p = new BlocksPlay(seed);
            p.run(1200);
            together += p.together;
            known += p.known;
            exact += p.exact;
            all += p.asked;
        }
        assertTrue(known > 0.89 * all, known + " of " + all);
        assertTrue(exact > 0.89 * all, exact + " of " + all);
        assertTrue(together > 4_000L, together + " of " + (known - exact));
    }

    /** The same for a second reader some ticks behind the first, which costs neither of them much. */
    @Test
    void norForAReaderSomeTicksBehind() {
        long known = 0;
        long all = 0;
        long slowKnown = 0;
        long slow = 0;
        for (int seed = 0; seed < 300; seed++) {
            BlocksPlay p = new BlocksPlay(seed);
            p.slowly = true;
            p.run(1200);
            known += p.known;
            all += p.asked;
            slowKnown += p.slowKnown;
            slow += p.slowAsked;
        }
        assertTrue(known > 0.89 * all, known + " of " + all);
        assertTrue(slowKnown > 0.88 * slow, slowKnown + " of " + slow);
    }

    /** Nor when the server hangs for up to two seconds, and the client goes on. */
    @Test
    void norWhileTheServerHangs() {
        long known = 0;
        long all = 0;
        for (int seed = 0; seed < 100; seed++) {
            BlocksPlay p = new BlocksPlay(seed);
            p.hangs = true;
            p.run(1200);
            known += p.known;
            all += p.asked;
        }
        assertTrue(known > 0.86 * all, known + " of " + all);
    }

    /** Nor is it for a client before 1.19, which shows at once what it does and is told. */
    @Test
    void norOfAClientThatKeepsNothingToItself() {
        long known = 0;
        long exact = 0;
        long all = 0;
        for (int seed = 0; seed < 300; seed++) {
            BlocksPlay p = new BlocksPlay(seed, false);
            p.hangs = seed % 3 == 0;
            p.run(1200);
            known += p.known;
            exact += p.exact;
            all += p.asked;
        }
        assertTrue(known > 0.86 * all, known + " of " + all);
        assertTrue(exact > 0.86 * all, exact + " of " + all);
    }
}
