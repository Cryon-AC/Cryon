package com.rajozost.anticheat.core.tracking;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** A player with lag digs a block that the server replaces meanwhile: its time is only judged by a block it surely had. */
class DugCellTest {

    private static final int AIR = 0;
    private static final int SAND = 1;
    private static final int STONE = 2;

    private final DugCell cell = new DugCell(AIR);

    private boolean start(int block, long answered, long sent) {
        return cell.start(1, 64, 1, block, false, answered, sent);
    }

    private boolean finish(int block, long answered) {
        return cell.finish(1, 64, 1, block, answered);
    }

    private void sent(int block, long sequence) {
        cell.sent(1, 64, 1, block, sequence);
    }

    @Test
    void aBlockThatNeverChangedIsTheClientsToo() {
        cell.sent(1, 64, 2, SAND, 12);
        assertTrue(start(STONE, 10, 12));
        cell.sent(2, 64, 1, SAND, 13);
        assertTrue(finish(STONE, 14));
    }

    @Test
    void oneSentBeforeItsAnswerMayNotHaveArrived() {
        sent(STONE, 11);
        assertFalse(start(STONE, 11, 14));
        assertFalse(finish(STONE, 13));
        assertTrue(start(STONE, 14, 16), "it has it by now");
        assertTrue(finish(STONE, 15));
    }

    @Test
    void oneThatIsOnItsWayOutAtTheStartHadNotArrived() {
        assertFalse(cell.start(1, 64, 1, STONE, true, 10, 12), "nobody was sent it yet");
        assertTrue(start(STONE, 10, 12));
        sent(STONE, 12);
        assertFalse(finish(STONE, 14), "written after the START was read");
    }

    @Test
    void oneThatWasAnotherForAWhileIsNotTimed() {
        assertTrue(start(STONE, 10, 12));
        sent(SAND, 13);
        sent(STONE, 14);
        assertFalse(finish(STONE, 16));
    }

    @Test
    void theSameBlockSentAgainIsNoChange() {
        assertTrue(start(STONE, 10, 12));
        sent(STONE, 13); // a plugin's refusal, or an ore that lights up
        assertTrue(finish(STONE, 12));
        sent(STONE, 14); // refused
        assertTrue(start(STONE, 13, 15));
        assertTrue(finish(STONE, 16));
    }

    @Test
    void nothingIsDugInTheAirBetweenTwoBlocks() {
        assertTrue(start(SAND, 10, 12));
        assertTrue(finish(SAND, 12));
        // The button is held, and a generator sets the next block: no START.
        sent(AIR, 13);
        sent(STONE, 14);
        assertTrue(finish(STONE, 18));
        sent(AIR, 19);
        sent(SAND, 20);
        sent(STONE, 21);
        assertFalse(finish(STONE, 24), "sand for a while");
        sent(AIR, 25);
        assertFalse(start(STONE, 24, 26), "its block is not sent yet");
        sent(STONE, 27);
        assertTrue(start(STONE, 27, 29), "air or stone, and it hits something");
    }

    @Test
    void oneThatAPluginShowsThisClientAloneIsNotTheServers() {
        sent(SAND, 5);
        assertFalse(start(STONE, 50, 52));
        cell.chunk(0, 0, 60);
        assertFalse(start(STONE, 60, 62), "the chunk may still be on its way");
        assertTrue(start(STONE, 61, 62));
    }

    @Test
    void aChunkHasTheServersBlockUnlessThatChangedSince() {
        assertTrue(start(STONE, 10, 12));
        cell.chunk(0, 0, 13);
        assertTrue(finish(STONE, 15));
        assertTrue(start(STONE, 16, 18));
        cell.chunk(0, 0, 19);
        sent(STONE, 20);
        assertFalse(finish(STONE, 21), "something else came with the chunk");
    }

    @Test
    void moreChangesThanAreKeptLeaveItOpenUntilTheyHaveArrived() {
        assertTrue(start(STONE, 10, 12));
        for (int i = 0; i <= DugCell.KEPT; i++) {
            cell.sent(i, 5, 9, SAND, 13);
        }
        assertFalse(finish(STONE, 13));
        assertTrue(start(STONE, 14, 15));
    }

    /** Against a client that gets every packet late: never sure of a block that it did not have all the time. */
    @Test
    void neverSureOfABlockTheClientHadNotAllTheTime() {
        int sure = 0;
        int other = 0;
        for (int seed = 0; seed < 400; seed++) {
            Random random = new Random(seed);
            DugCell known = new DugCell(AIR);
            ArrayDeque<long[]> way = new ArrayDeque<>();
            int server = STONE;
            int client = STONE;
            long answered = 0;
            boolean digging = false;
            boolean told = false;
            boolean mixed = false;
            for (long tick = 1; tick < 400; tick++) {
                if (random.nextInt(12) == 0) {
                    server = random.nextInt(4);
                    known.sent(1, 64, 1, server, tick - 1);
                    way.add(new long[] {tick - 1, server});
                }
                long arrived = Math.max(answered, tick - 1 - random.nextInt(8));
                while (!way.isEmpty() && (way.peek()[0] < arrived || way.peek()[0] == arrived && random.nextBoolean())) {
                    int before = client;
                    client = (int) way.poll()[1];
                    mixed |= digging && client != before && client != AIR && before != AIR;
                }
                answered = arrived;
                if (!digging && client != AIR && random.nextInt(3) == 0) {
                    digging = true;
                    mixed = false;
                    told = known.start(1, 64, 1, server, false, answered, tick);
                    assertTrue(!told || server == client, "seed " + seed + " start at " + tick);
                } else if (digging && client == AIR) {
                    digging = false;
                } else if (digging && random.nextInt(4) == 0) {
                    boolean had = known.finish(1, 64, 1, server, answered) && told;
                    assertTrue(!had || !mixed && client == server, "seed " + seed + " finish at " + tick);
                    sure += had ? 1 : 0;
                    other += mixed || client != server ? 1 : 0;
                    digging = false;
                }
            }
        }
        assertTrue(sure > 5_000 && other > 1_000, sure + " sure, " + other + " others");
    }
}
