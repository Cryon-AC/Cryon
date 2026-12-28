package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.blocks.ClickEffects;
import com.rajozost.anticheat.core.movement.BlockStates;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockSyncTest {

    private static final long S = 1_000_000_000L;
    private static final long LATER = 10 * S;

    private final BlockSync sync = new BlockSync();

    @Test
    void blocksOfAChunkTheClientHasAreStable() {
        sync.chunkLoaded(0, 0, 4, 0);
        assertTrue(sync.stable(3, 64, 5, 5, LATER));
    }

    @Test
    void aChunkTheClientHasNotProcessedOrNeverGotIsNotStable() {
        sync.chunkLoaded(0, 0, 4, 0);
        // Written after transaction 4: only an answer to transaction 5 or later proves the client processed it.
        assertFalse(sync.stable(3, 64, 5, 4, LATER));
        assertFalse(sync.stable(16, 64, 5, 5, LATER));
        assertFalse(sync.stable(-1, 64, 5, 5, LATER));
    }

    @Test
    void negativeCoordinatesMapToTheirOwnChunk() {
        sync.chunkLoaded(-1, -1, 4, 0);
        assertTrue(sync.stable(-1, 64, -16, 5, LATER));
        assertFalse(sync.stable(-17, 64, -1, 5, LATER));
    }

    @Test
    void recentChunkDataIsNotStableEvenWhenProcessed() {
        sync.chunkLoaded(0, 0, 4, LATER - S);
        assertFalse(sync.stable(3, 64, 5, 5, LATER));
        assertTrue(sync.stable(3, 64, 5, 5, LATER + 2 * S));
    }

    @Test
    void sectionUpdatesMakeTheChunkUnsettledAgain() {
        sync.chunkLoaded(0, 0, 4, 0);
        sync.chunkUpdated(0, 0, GhostBlocks.ALL_SECTIONS, 9, S);
        assertFalse(sync.stable(3, 64, 5, 9, LATER));
        assertTrue(sync.stable(3, 64, 5, 10, LATER));
        // Sections for a chunk the client does not have load nothing.
        sync.chunkUpdated(5, 5, GhostBlocks.ALL_SECTIONS, 9, S);
        assertFalse(sync.stable(80, 64, 80, 10, LATER));
    }

    @Test
    void unloadedChunksAreNotStable() {
        sync.chunkLoaded(0, 0, 4, 0);
        sync.chunkUnloaded(0, 0);
        assertFalse(sync.stable(3, 64, 5, 5, LATER));
    }

    @Test
    void changedBlocksSettleOnceProcessedAndOld() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockChanged(3, 64, 5, 7, S, 2);
        assertFalse(sync.stable(3, 64, 5, 7, LATER));
        assertTrue(sync.stable(3, 64, 5, 8, LATER));
        assertTrue(sync.stable(3, 65, 5, 7, LATER));
        sync.blockChanged(3, 64, 5, 8, LATER - S, 7);
        assertFalse(sync.stable(3, 64, 5, 9, LATER));
        assertTrue(sync.stable(3, 64, 5, 9, LATER + 2 * S));
    }

    @Test
    void clearDropsEveryChunk() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.clear();
        assertFalse(sync.stable(3, 64, 5, 5, LATER));
    }

    @Test
    void processedOldChangesArePruned() {
        sync.chunkLoaded(0, 0, 1, 0);
        for (int i = 0; i < BlockSync.PRUNE_AT + BlockSync.PRUNE_AT / 4; i++) {
            sync.blockChanged(i % 16, 64 + i / 256, (i / 16) % 16, 2, 0, 1);
        }
        int before = sync.trackedBlocks();
        for (int i = 0; i < BlockSync.PRUNE_AT / 4; i++) {
            sync.blockChanged(i % 16, 100, (i / 16) % 16, 10, LATER, 3);
        }
        assertTrue(sync.trackedBlocks() < before, sync.trackedBlocks() + " >= " + before);
        assertFalse(sync.stable(0, 100, 0, 10, LATER + 5 * S));
        assertTrue(sync.stable(0, 64, 0, 10, LATER + 5 * S));
    }

    @Test
    void overflowMakesEverythingUnsettledUntilTheClientCaughtUp() {
        sync.chunkLoaded(0, 0, 1, 0);
        int n = BlockSync.MAX_BLOCKS + BlockSync.PRUNE_AT;
        for (int i = 0; i < n; i++) {
            // Nothing is prunable: the client has not answered anything since.
            sync.blockChanged(i % 16, i / 256, (i / 16) % 16, 5, LATER, 1);
        }
        assertTrue(sync.trackedBlocks() <= BlockSync.MAX_BLOCKS);
        assertFalse(sync.stable(15, 255, 15, 5, LATER + 5 * S));
        assertFalse(sync.stable(15, 255, 15, 6, LATER + S));
        assertTrue(sync.stable(15, 255, 15, 6, LATER + 5 * S));
    }

    // ---- ghosts: blocks sent that the world does not hold ----------------------------------------------------------

    private static final int GLASS = 20 << 4;
    /** A world of air with one glass block placed for real at (1, 64, 1). */
    private static final BlockSync.WorldStates AIR = (x, y, z) -> x == 1 && y == 64 && z == 1 ? GLASS : 0;

    @Test
    void aFakeBlockIsNeverStableWhileTheClientHasIt() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockSent(3, 64, 5, GLASS, 2, 0, 1);
        sync.reconcile(AIR);
        assertTrue(sync.ghost(3, 64, 5));
        // Long acknowledged and outside the window: a real change would be stable by now, the fake one is not.
        assertFalse(sync.stable(3, 64, 5, 50, 100 * S));
        assertTrue(sync.stable(4, 64, 5, 50, 100 * S));
    }

    @Test
    void sendingTheWorldsStateAgainEndsTheGhost() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockSent(3, 64, 5, GLASS, 2, 0, 1);
        sync.reconcile(AIR);
        sync.blockSent(3, 64, 5, 0, 3, S, 2);
        sync.reconcile(AIR);
        assertFalse(sync.ghost(3, 64, 5));
        assertTrue(sync.stable(3, 64, 5, 50, 100 * S));
    }

    @Test
    void realChangesAreNoGhosts() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockSent(1, 64, 1, GLASS, 2, 0, 1);
        sync.blockSent(2, 64, 1, 0, 2, 0, 1);
        sync.reconcile(AIR);
        assertEquals(0, sync.ghostCount());
    }

    @Test
    void negativeCoordinatesRoundTrip() {
        sync.chunkLoaded(-1, -1, 1, 0);
        sync.blockSent(-3, 70, -5, GLASS, 2, 0, 1);
        int[] seen = new int[3];
        sync.reconcile((x, y, z) -> {
            seen[0] = x;
            seen[1] = y;
            seen[2] = z;
            return 0;
        });
        assertEquals(-3, seen[0]);
        assertEquals(70, seen[1]);
        assertEquals(-5, seen[2]);
        assertTrue(sync.ghost(-3, 70, -5));
        assertFalse(sync.ghost(-3, 70, -4));
    }

    @Test
    void chunkDataReplacesOnlyItsSections() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockSent(3, 64, 5, GLASS, 2, 0, 1);
        sync.blockSent(3, 10, 5, GLASS, 2, 0, 1);
        sync.blockSent(20, 64, 5, GLASS, 2, 0, 1);
        sync.reconcile(AIR);
        sync.chunkUpdated(0, 0, 1 << 4, 3, S);
        sync.reconcile(AIR);
        assertFalse(sync.ghost(3, 64, 5));
        assertTrue(sync.ghost(3, 10, 5));
        assertTrue(sync.ghost(20, 64, 5));
        sync.chunkUnloaded(1, 0);
        sync.reconcile(AIR);
        assertFalse(sync.ghost(20, 64, 5));
    }

    @Test
    void aNewWorldDropsTheGhosts() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockSent(3, 64, 5, GLASS, 2, 0, 1);
        sync.reconcile(AIR);
        sync.clear();
        sync.reconcile(AIR);
        assertEquals(0, sync.ghostCount());
    }

    @Test
    void aFloodOfChangesLosesOnlyItsSections() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.chunkLoaded(1, 0, 1, 0);
        sync.reconcile(AIR);
        for (int i = 0; i < GhostBlocks.MAX_QUEUE; i++) {
            sync.blockSent(i % 16, 64, 0, 0, 2, 0, 1);
        }
        sync.blockSent(20, 64, 0, 0, 2, 0, 1);
        sync.reconcile(AIR);
        // The section the dropped events were in may hold anything; the rest of the world is known.
        assertTrue(sync.ghost(20, 70, 5));
        assertFalse(sync.ghost(8, 100, 8));
        assertFalse(sync.ghost(3, 64, 0));
        // A later reconcile does not forget it; chunk data for the section does.
        sync.reconcile(AIR);
        assertTrue(sync.ghost(20, 70, 5));
        sync.chunkUpdated(1, 0, 1 << 4, 3, S);
        sync.reconcile(AIR);
        assertFalse(sync.ghost(20, 70, 5));
    }

    @Test
    void aFloodInEverySectionMakesEveryBlockUnknownUntilANewWorld() {
        sync.chunkLoaded(0, 0, 1, 0);
        for (int i = 0; i < GhostBlocks.MAX_QUEUE; i++) {
            sync.blockSent(0, 64, 0, 0, 2, 0, 1);
        }
        for (int i = 0; i <= GhostBlocks.MAX_LOST_SECTIONS; i++) {
            sync.blockSent(16 * i, 64, 0, 0, 2, 0, 1);
        }
        sync.reconcile(AIR);
        assertTrue(sync.ghost(8, 100, 8));
        sync.clear();
        sync.reconcile(AIR);
        assertFalse(sync.ghost(8, 100, 8));
    }

    @Test
    void tooManyGhostsLoseOnlyTheirSection() {
        sync.chunkLoaded(0, 0, 1, 0);
        for (int i = 0; i < GhostBlocks.MAX_GHOSTS; i++) {
            sync.blockSent(i % 256, 64 + i / 256 % 64, i / 16384, GLASS, 2, 0, 1);
        }
        sync.blockSent(1000, 64, 1000, GLASS, 2, 0, 1);
        sync.reconcile(AIR);
        assertTrue(sync.ghost(1001, 70, 1001));
        assertFalse(sync.ghost(2000, 70, 2000));
    }

    private static final int WEB = 30 << 4;

    @Test
    void ownDigLeavesTheWorldStateOrAir() {
        sync.chunkLoaded(0, 0, 1, 0);
        long dig = LATER;
        sync.blockDug(3, 64, 5, true, true, -1, 7, dig, 2);
        // Before the dig the client held the block; from it on, the block or air (WorldGuard may restore it).
        assertEquals(WEB, sync.clientState(3, 64, 5, WEB, null, 7, dig + S, dig - 1));
        assertEquals(WEB | BlockSync.OR_AIR, sync.clientState(3, 64, 5, WEB, null, 7, dig + S, dig + 1));
        // The server's restore of the same block changes nothing.
        sync.blockSent(3, 64, 5, WEB, 8, dig + S / 10, 7);
        assertEquals(WEB | BlockSync.OR_AIR, sync.clientState(3, 64, 5, WEB, null, 8, dig + S, dig + 1));
        // Before the dig is not sure once something was sent (it may have replaced another state).
        assertEquals(-1, sync.clientState(3, 64, 5, WEB, null, 8, dig + S, dig - 1));
        // Settled once processed and old.
        assertEquals(WEB, sync.clientState(3, 64, 5, WEB, null, 9, dig + 4 * S, dig + 4 * S));
    }

    @Test
    void ownDigTheServerAllowedIsAirAfterIt() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockDug(3, 64, 5, true, true, -1, 7, LATER, 2);
        sync.blockSent(3, 64, 5, 0, 8, LATER + S / 10, 7);
        assertEquals(0, sync.clientState(3, 64, 5, 0, null, 8, LATER + S, LATER + 1));
        assertEquals(-1, sync.clientState(3, 64, 5, 0, null, 8, LATER + S, LATER - 1));
        // Air was sent but the world holds a block again: not known.
        assertEquals(-1, sync.clientState(3, 64, 5, WEB, null, 8, LATER + S, LATER + 1));
    }

    /**
     * 1.19+ behind ViaVersion on the proxy: it answers the dig before the server has handled it, so the block comes back
     * until the server's own packet.
     */
    @Test
    void digAnsweredEarlyMayHaveBroughtTheBlockBack() {
        sync.predicts(true, true);
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockDug(3, 64, 5, true, true, SANDSTONE, 7, LATER, 2);
        sync.blockSent(3, 64, 5, 0, 8, LATER + S / 10, 7);
        assertEquals(SANDSTONE | BlockSync.OR_AIR, sync.clientState(3, 64, 5, 0, null, 8, LATER + S, LATER + 1));
        assertEquals(0, sync.clientState(3, 64, 5, 0, null, 14, LATER + S, LATER + 1));
        // ViaVersion on the server answers after the server's packet.
        sync.predicts(true, false);
        assertEquals(0, sync.clientState(3, 64, 5, 0, null, 8, LATER + S, LATER + 1));
    }

    /** 1.19+: a gate it opened stays open, whatever the server's packet says, until the answer to the click. */
    @Test
    void ownFlipIsHeldUntilTheAnswer() {
        int closed = 107 << 4;
        int either = com.rajozost.anticheat.core.movement.BlockStates.either(closed | 4, closed);
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockClicked(3, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        sync.blockSent(3, 64, 5, closed, 8, LATER + S / 20, 7);
        // Up to 1.18.2 the packet that refuses it closes the gate.
        assertEquals(closed, sync.clientState(3, 64, 5, closed, null, 9, LATER + S, LATER + S / 5));
        sync.predicts(true, false);
        assertEquals(closed, sync.clientState(3, 64, 5, closed, null, 9, LATER + S, LATER - 1));
        assertEquals(either, sync.clientState(3, 64, 5, closed, null, 9, LATER + S, LATER + S / 5));
        assertEquals(either, sync.clientState(3, 64, 5, closed, null, 13, LATER + S, LATER + S / 5));
        assertEquals(closed, sync.clientState(3, 64, 5, closed, null, 14, LATER + S, LATER + S / 5));
    }

    @Test
    void anyOtherChangeMakesADugBlockUnknown() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockDug(3, 64, 5, true, true, -1, 7, LATER, 2);
        sync.blockChanged(3, 64, 5, 7, LATER + 1, 2); // a block click
        assertEquals(-1, sync.clientState(3, 64, 5, WEB, null, 7, LATER + S, LATER + 2));
        // A change before the dig that has not settled keeps it unknown too.
        sync.blockChanged(4, 64, 5, 7, LATER, 2);
        sync.blockDug(4, 64, 5, true, true, -1, 7, LATER + 1, 2);
        assertEquals(-1, sync.clientState(4, 64, 5, WEB, null, 7, LATER + S, LATER + 2));
        // A different state sent.
        sync.blockDug(5, 64, 5, true, true, -1, 7, LATER, 2);
        sync.blockSent(5, 64, 5, 1 << 4, 8, LATER + 1, 2);
        assertEquals(-1, sync.clientState(5, 64, 5, WEB, null, 8, LATER + S, LATER + 2));
        // Untouched blocks are the world's.
        assertEquals(WEB, sync.clientState(6, 64, 5, WEB, null, 8, LATER + S, LATER + 2));
    }

    @Test
    void aDigAfterTheBlockSettledStartsAfresh() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockChanged(3, 64, 5, 7, S, 2);
        sync.blockDug(3, 64, 5, true, true, -1, 9, LATER, 8);
        assertEquals(WEB | BlockSync.OR_AIR, sync.clientState(3, 64, 5, WEB, null, 9, LATER + S, LATER + 1));
    }

    @Test
    void startedDigsAtAWebLeaveTheWeb() {
        sync.chunkLoaded(0, 0, 1, 0);
        BlockSync.StartBreaks survival = state -> com.rajozost.anticheat.core.movement.BlockHardness
                .mayBreakAtStart(state >> 4, -1);
        // NoWeb that keeps starting digs at the web it stands in: still a web on the client.
        sync.blockDug(3, 64, 5, false, true, -1, 7, LATER, 2);
        sync.blockDug(3, 64, 5, false, true, -1, 7, LATER + 1, 2);
        assertEquals(WEB, sync.clientState(3, 64, 5, WEB, survival, 7, LATER + S, LATER + 2));
        // Tall grass breaks at the start.
        sync.blockDug(4, 64, 5, false, true, -1, 7, LATER, 2);
        assertEquals(31 << 4 | 1 | BlockSync.OR_AIR,
                sync.clientState(4, 64, 5, 31 << 4 | 1, survival, 7, LATER + S, LATER + 2));
        // Finished: broken whatever the block.
        sync.blockDug(3, 64, 5, true, true, -1, 7, LATER + 2, 2);
        assertEquals(WEB | BlockSync.OR_AIR, sync.clientState(3, 64, 5, WEB, survival, 7, LATER + S, LATER + 3));
    }

    private static final int SANDSTONE = 179 << 4;

    @Test
    void aMinedBlockIsThereUntilTheFinishAfterTheServerBrokeIt() {
        sync.chunkLoaded(0, 0, 1, 0);
        BlockSync.StartBreaks survival = state -> com.rajozost.anticheat.core.movement.BlockHardness
                .mayBreakAtStart(state >> 4, -1);
        long finish = LATER + S / 2;
        // Walking along a tunnel wall while mining the block in it: START, FINISH half a second later, the server
        // breaks it and sends air. A tick judged after that, from before the FINISH, still had the wall.
        sync.blockDug(3, 64, 5, false, true, SANDSTONE, 7, LATER, 2);
        sync.blockDug(3, 64, 5, true, true, SANDSTONE, 7, finish, 2);
        sync.blockSent(3, 64, 5, 0, 8, finish + S / 20, 7);
        assertEquals(SANDSTONE, sync.clientState(3, 64, 5, 0, survival, 8, LATER + S, LATER - 1));
        assertEquals(SANDSTONE, sync.clientState(3, 64, 5, 0, survival, 8, LATER + S, LATER + S / 4));
        assertEquals(0, sync.clientState(3, 64, 5, 0, survival, 8, LATER + S, finish + 1));
        // Not drained yet when the server handles the FINISH: the world's block before it, the block or air after.
        sync.blockDug(4, 64, 5, false, true, SANDSTONE, 7, LATER, 2);
        sync.blockDug(4, 64, 5, true, true, SANDSTONE, 7, finish, 2);
        assertEquals(SANDSTONE, sync.clientState(4, 64, 5, SANDSTONE, survival, 7, LATER + S, LATER + S / 4));
        assertEquals(SANDSTONE | BlockSync.OR_AIR,
                sync.clientState(4, 64, 5, SANDSTONE, survival, 7, LATER + S, finish + 1));
        // The state was not read, or two reads differ (a race with the main thread): not known before the break.
        sync.blockDug(5, 64, 5, false, true, -1, 7, LATER, 2);
        sync.blockDug(5, 64, 5, true, true, -1, 7, finish, 2);
        sync.blockDug(6, 64, 5, false, true, SANDSTONE, 7, LATER, 2);
        sync.blockDug(6, 64, 5, true, true, STONE, 7, finish, 2);
        for (int x = 5; x <= 6; x++) {
            sync.blockSent(x, 64, 5, 0, 8, finish + S / 20, 7);
            assertEquals(-1, sync.clientState(x, 64, 5, 0, survival, 8, LATER + S, LATER + S / 4));
            assertEquals(0, sync.clientState(x, 64, 5, 0, survival, 8, LATER + S, finish + 1));
        }
        // Tall grass breaks at the START (no FINISH): air from it on, the grass before it.
        int grass = 31 << 4 | 1;
        sync.blockDug(7, 64, 5, false, true, grass, 7, LATER, 2);
        sync.blockSent(7, 64, 5, 0, 8, LATER + S / 20, 7);
        assertEquals(grass, sync.clientState(7, 64, 5, 0, survival, 8, LATER + S, LATER - 1));
        assertEquals(0, sync.clientState(7, 64, 5, 0, survival, 8, LATER + S, LATER + 1));
    }

    private static final int STONE = 1 << 4;
    private static final int DOOR = 64 << 4;

    @Test
    void anInertClickAndItsEchoKeepTheWorldsState() {
        sync.chunkLoaded(0, 0, 1, 0);
        // Sword at the floor: the clicked block and the air above it, both echoed on the next server tick.
        sync.blockClicked(3, 64, 5, BlockSync.ACTIVATE_UNKNOWN, 7, LATER, 2);
        sync.blockClicked(3, 65, 5, BlockSync.ACTIVATE_UNKNOWN, 7, LATER, 2);
        sync.blockSent(3, 64, 5, STONE, 7, LATER + S / 20, 2);
        sync.blockSent(3, 65, 5, 0, 7, LATER + S / 20, 2);
        assertEquals(STONE, sync.clientState(3, 64, 5, STONE, null, 2, LATER + S / 10, LATER - 1));
        assertEquals(STONE, sync.clientState(3, 64, 5, STONE, null, 8, LATER + S, LATER + 1));
        assertEquals(0, sync.clientState(3, 65, 5, 0, null, 8, LATER + S, LATER + 1));
        // The world no longer holds what was echoed: something else changed it.
        assertEquals(-1, sync.clientState(3, 64, 5, 0, null, 8, LATER + S, LATER + 1));
        assertEquals(-1, sync.clientState(3, 65, 5, STONE, null, 8, LATER + S, LATER + 1));
    }

    @Test
    void aClickedDoorOrALateChangeIsUnknown() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockClicked(3, 64, 5, BlockSync.ACTIVATE_UNKNOWN, 7, LATER, 2);
        assertEquals(-1, sync.clientState(3, 64, 5, DOOR, null, 8, LATER + S, LATER + 1));
        // A change long after the click is no echo.
        sync.blockClicked(4, 64, 5, BlockSync.ACTIVATE_UNKNOWN, 7, LATER, 2);
        sync.blockSent(4, 64, 5, STONE, 9, LATER + BlockSync.ECHO_NANOS + 1, 2);
        assertEquals(-1, sync.clientState(4, 64, 5, STONE, null, 10, LATER + S, LATER + 1));
        // A placing click, a dig or a second different echo.
        sync.blockClicked(5, 64, 5, BlockSync.ACTIVATE_UNKNOWN, 7, LATER, 2);
        sync.blockChanged(5, 64, 5, 7, LATER, 2);
        assertEquals(-1, sync.clientState(5, 64, 5, STONE, null, 8, LATER + S, LATER + 1));
        sync.blockClicked(6, 64, 5, BlockSync.ACTIVATE_UNKNOWN, 7, LATER, 2);
        sync.blockDug(6, 64, 5, true, true, -1, 7, LATER + 1, 2);
        assertEquals(-1, sync.clientState(6, 64, 5, STONE, null, 8, LATER + S, LATER + 2));
        sync.blockClicked(7, 64, 5, BlockSync.ACTIVATE_UNKNOWN, 7, LATER, 2);
        sync.blockSent(7, 64, 5, STONE, 7, LATER + 1, 2);
        sync.blockSent(7, 64, 5, 0, 7, LATER + 2, 2);
        assertEquals(-1, sync.clientState(7, 64, 5, STONE, null, 8, LATER + S, LATER + 3));
        assertEquals(-1, sync.clientState(7, 64, 5, 0, null, 7, LATER + S, LATER + 3));
        // Both handled: the last one it is.
        assertEquals(0, sync.clientState(7, 64, 5, 0, null, 8, LATER + S, LATER + 3));
    }

    @Test
    void aClickOnADugBlockKeepsTheDigButNotOnADoor() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockDug(3, 64, 5, true, true, -1, 7, LATER, 2);
        sync.blockClicked(3, 64, 5, BlockSync.ACTIVATE_UNKNOWN, 7, LATER + 1, 2);
        assertEquals(WEB | BlockSync.OR_AIR, sync.clientState(3, 64, 5, WEB, null, 7, LATER + S, LATER + 2));
        assertEquals(-1, sync.clientState(3, 64, 5, DOOR, null, 7, LATER + S, LATER + 2));
    }

    @Test
    void clickEffects() {
        assertTrue(ClickEffects.inert(0));
        assertTrue(ClickEffects.inert(276));
        assertFalse(ClickEffects.inert(-1));
        assertFalse(ClickEffects.inert(1));
        assertFalse(ClickEffects.inert(295));
        assertFalse(ClickEffects.inert(326));
        assertFalse(ClickEffects.inert(351));
        assertFalse(ClickEffects.inert(290));
        assertTrue(ClickEffects.twoHigh(324));
        assertTrue(ClickEffects.twoHigh(175));
        assertTrue(ClickEffects.twoHigh(-1));
        assertFalse(ClickEffects.twoHigh(65));
        assertFalse(ClickEffects.twoHigh(44));
        assertTrue(ClickEffects.activatable(64));
        assertTrue(ClickEffects.activatable(92));
        assertFalse(ClickEffects.activatable(1));
        assertFalse(ClickEffects.activatable(0));
    }

    @Test
    void anOwnPlacementOverAirIsAirBeforeTheClickBothUntilTheEchoAndThenTheBlock() {
        sync.chunkLoaded(0, 0, 1, 0);
        // Bridging: the side of the last block (3,64,5) clicked, stone placed at (4,64,5).
        sync.blockPlaced(3, 64, 5, -1, BlockSync.ACTIVATE_NONE, 7, LATER, 2);
        sync.blockPlaced(4, 64, 5, -1, BlockSync.ACTIVATE_NONE, 7, LATER, 2);
        assertEquals(-1, sync.clientState(4, 64, 5, STONE, null, 7, LATER + 1, LATER + 1));
        sync.placeConfirmed(4, 64, 5, true, -1);
        sync.blockSent(3, 64, 5, STONE, 8, LATER + S / 20, 2);
        sync.blockSent(4, 64, 5, STONE, 8, LATER + S / 20, 2);
        assertEquals(0, sync.clientState(4, 64, 5, STONE, null, 7, LATER + S / 10, LATER - 1));
        assertEquals(STONE | BlockSync.OR_AIR, sync.clientState(4, 64, 5, STONE, null, 7, LATER + S / 10, LATER + 1));
        assertEquals(STONE | BlockSync.OR_AIR, sync.clientState(4, 64, 5, STONE, null, 8, LATER + S / 10, LATER + 2));
        assertEquals(STONE, sync.clientState(4, 64, 5, STONE, null, 9, LATER + S / 10, LATER + 3));
        // The clicked block took nothing: the client could not place into stone.
        assertEquals(STONE, sync.clientState(3, 64, 5, STONE, null, 7, LATER + S / 10, LATER + 1));
        // Broken again by someone: the echo no longer matches.
        assertEquals(-1, sync.clientState(4, 64, 5, 0, null, 9, LATER + S / 10, LATER + 3));
    }

    @Test
    void unconfirmedRefusedOrOverAnotherBlockPlacementsAreUnknown() {
        sync.chunkLoaded(0, 0, 1, 0);
        // Refused (tower lag, protection): the client may stand on its own block until the air echo.
        sync.blockPlaced(4, 64, 5, -1, BlockSync.ACTIVATE_NONE, 7, LATER, 2);
        sync.blockSent(4, 64, 5, 0, 8, LATER + S / 20, 2);
        assertEquals(-1, sync.clientState(4, 64, 5, 0, null, 9, LATER + S / 10, LATER + 1));
        // Placed into water.
        sync.blockPlaced(5, 64, 5, -1, BlockSync.ACTIVATE_NONE, 7, LATER, 2);
        sync.placeConfirmed(5, 64, 5, false, -1);
        sync.blockSent(5, 64, 5, STONE, 8, LATER + S / 20, 2);
        assertEquals(-1, sync.clientState(5, 64, 5, STONE, null, 8, LATER + S / 10, LATER + 1));
        // A clicked block that could have taken the placement.
        sync.blockPlaced(6, 64, 5, -1, BlockSync.ACTIVATE_NONE, 7, LATER, 2);
        sync.blockSent(6, 64, 5, 31 << 4, 8, LATER + S / 20, 2);
        assertEquals(-1, sync.clientState(6, 64, 5, 31 << 4, null, 9, LATER + S / 10, LATER + 1));
        // No echo yet.
        sync.blockPlaced(7, 64, 5, -1, BlockSync.ACTIVATE_NONE, 7, LATER, 2);
        assertEquals(-1, sync.clientState(7, 64, 5, STONE, null, 7, LATER + 1, LATER + 1));
        // Dug and placed again before settling.
        sync.blockDug(8, 64, 5, true, true, -1, 7, LATER, 2);
        sync.blockPlaced(8, 64, 5, -1, BlockSync.ACTIVATE_NONE, 7, LATER + 1, 2);
        sync.placeConfirmed(8, 64, 5, true, -1);
        sync.blockSent(8, 64, 5, STONE, 8, LATER + S / 20, 2);
        assertEquals(-1, sync.clientState(8, 64, 5, STONE, null, 8, LATER + S / 10, LATER + 2));
    }

    @Test
    void aBlockChangeTheClientHandledEndsWhatItsClickLeftUnknown() {
        sync.chunkLoaded(0, 0, 1, 0);
        // A ladder on a floor: refused, and what the client made of the click is not followed.
        sync.blockChanged(3, 64, 5, BlockSync.ACTIVATE_NONE, 7, LATER, 2);
        assertEquals(-1, sync.clientState(3, 64, 5, 0, null, 8, LATER + 1, LATER + 1));
        sync.blockSent(3, 64, 5, 0, 8, LATER + S / 20, 2);
        assertEquals(-1, sync.clientState(3, 64, 5, 0, null, 8, LATER + S / 10, LATER + S / 10));
        assertEquals(0, sync.clientState(3, 64, 5, 0, null, 9, LATER + S / 10, LATER + S / 10));
        // The world changed since, and that is not sent yet.
        assertEquals(-1, sync.clientState(3, 64, 5, STONE, null, 9, LATER + S / 10, LATER + S / 10));
        // A tick from before the change was written, judged late.
        assertEquals(-1, sync.clientState(3, 64, 5, 0, null, 9, LATER + S / 10, LATER + 1));
        // Clicked again: unknown until the next block change is handled.
        sync.blockChanged(3, 64, 5, BlockSync.ACTIVATE_NONE, 9, LATER + S / 5, 9);
        assertEquals(-1, sync.clientState(3, 64, 5, 0, null, 10, LATER + S / 4, LATER + S / 4));
        sync.blockSent(3, 64, 5, 0, 10, LATER + S / 4, 9);
        assertEquals(0, sync.clientState(3, 64, 5, 0, null, 11, LATER + S / 3, LATER + S / 3));
        // Set by a command, without a click: the wool's colour does not matter, a stair's side does.
        sync.blockSent(4, 64, 5, 35 << 4 | 3, 8, LATER, 2);
        assertEquals(-1, sync.clientState(4, 64, 5, 35 << 4, null, 8, LATER + 1, LATER + 1));
        assertEquals(35 << 4, sync.clientState(4, 64, 5, 35 << 4, null, 9, LATER + 1, LATER + 1));
        sync.blockSent(5, 64, 5, 53 << 4 | 3, 8, LATER, 2);
        assertEquals(-1, sync.clientState(5, 64, 5, 53 << 4 | 2, null, 9, LATER + 1, LATER + 1));
        // A moving piston's block is placed by the client itself.
        sync.blockSent(6, 64, 5, 36 << 4, 8, LATER, 2);
        assertEquals(-1, sync.clientState(6, 64, 5, 36 << 4, null, 9, LATER + 1, LATER + 1));
        // Chunk data after it may have brought another block, which a change not sent yet took back.
        sync.chunkLoaded(1, 0, 1, 0);
        sync.blockChanged(20, 64, 5, BlockSync.ACTIVATE_NONE, 7, LATER, 2);
        sync.blockSent(20, 64, 5, 0, 8, LATER + 1, 2);
        assertEquals(0, sync.clientState(20, 64, 5, 0, null, 10, LATER + 2, LATER + 2));
        sync.chunkLoaded(1, 0, 9, LATER + 2);
        assertEquals(-1, sync.clientState(20, 64, 5, 0, null, 10, LATER + 3, LATER + 3));
        // 1.19+ keeps its own block until the answer to its action.
        sync.predicts(true, false);
        assertEquals(-1, sync.clientState(3, 64, 5, 0, null, 11, LATER + S / 3, LATER + S / 3));
    }

    @Test
    void whoeverChangedABlockTheLastChangeTheClientHandledIsWhatItHolds() {
        sync.chunkLoaded(0, 0, 1, 0);
        assertFalse(sync.answered(3, 64, 5, STONE, 9, LATER, LATER));
        // Placed, broken and placed again by others within a second.
        sync.blockSent(3, 64, 5, STONE, 5, LATER, 2);
        sync.blockSent(3, 64, 5, 0, 6, LATER + S / 4, 2);
        sync.blockSent(3, 64, 5, STONE, 7, LATER + S / 2, 2);
        assertFalse(sync.answered(3, 64, 5, STONE, 7, LATER + S, LATER + S));
        assertTrue(sync.answered(3, 64, 5, STONE, 8, LATER + S, LATER + S));
        assertFalse(sync.answered(3, 64, 5, 0, 8, LATER + S, LATER + S));
        // The player clicks it with a slab.
        sync.blockChanged(3, 64, 5, BlockSync.ACTIVATE_NONE, 8, LATER + S, 8);
        assertFalse(sync.answered(3, 64, 5, STONE, 9, LATER + S, LATER + S));
    }

    @Test
    void aRefusedPlacementIsTheBlockOrAirFromTheClickUntilItsEchoIsHandled() {
        sync.chunkLoaded(0, 0, 1, 0);
        // Refused (protection): the client may stand on its own block until it handles the air echo.
        sync.blockPlaced(4, 64, 5, STONE, BlockSync.ACTIVATE_NONE, 7, LATER, 2);
        assertTrue(sync.placing(4, 64, 5));
        assertEquals(0, sync.clientState(4, 64, 5, 0, null, 7, LATER + 1, LATER - 1));
        assertEquals(STONE | BlockSync.OR_AIR, sync.clientState(4, 64, 5, 0, null, 7, LATER + 1, LATER + 1));
        sync.blockSent(4, 64, 5, 0, 8, LATER + S / 20, 2);
        assertEquals(STONE | BlockSync.OR_AIR, sync.clientState(4, 64, 5, 0, null, 8, LATER + S / 10, LATER + 2));
        assertEquals(0, sync.clientState(4, 64, 5, 0, null, 9, LATER + S / 10, LATER + 3));
        // Clicked again: that click's echo decides.
        sync.blockPlaced(4, 64, 5, STONE, BlockSync.ACTIVATE_NONE, 9, LATER + S / 5, 9);
        assertEquals(STONE | BlockSync.OR_AIR, sync.clientState(4, 64, 5, 0, null, 9, LATER + S / 5, LATER + S / 5));
        sync.blockSent(4, 64, 5, 0, 10, LATER + S / 4, 9);
        assertEquals(0, sync.clientState(4, 64, 5, 0, null, 11, LATER + S / 4, LATER + S / 4 + 1));
        // Into tall grass (moved through as air).
        sync.blockPlaced(6, 64, 5, STONE, BlockSync.ACTIVATE_NONE, 7, LATER, 2);
        sync.blockSent(6, 64, 5, 31 << 4 | 1, 8, LATER + S / 20, 2);
        assertEquals(STONE | BlockSync.OR_AIR, sync.clientState(6, 64, 5, 31 << 4 | 1, null, 8, LATER + S / 10,
                LATER + 1));
        assertEquals(31 << 4 | 1, sync.clientState(6, 64, 5, 31 << 4 | 1, null, 9, LATER + S / 10, LATER + 2));
        // Two different blocks clicked, or another state sent: not known.
        sync.blockPlaced(7, 64, 5, STONE, BlockSync.ACTIVATE_NONE, 7, LATER, 2);
        sync.blockPlaced(7, 64, 5, 20 << 4, BlockSync.ACTIVATE_NONE, 7, LATER + 1, 2);
        assertFalse(sync.placing(7, 64, 5));
        assertEquals(-1, sync.clientState(7, 64, 5, 0, null, 7, LATER + 2, LATER + 2));
        sync.blockPlaced(8, 64, 5, STONE, BlockSync.ACTIVATE_NONE, 7, LATER, 2);
        sync.blockSent(8, 64, 5, STONE, 8, LATER + S / 20, 2);
        assertEquals(-1, sync.clientState(8, 64, 5, 0, null, 9, LATER + S / 10, LATER + 3));
    }

    @Test
    void placeEffects() {
        assertTrue(ClickEffects.simplePlace(1));
        assertTrue(ClickEffects.simplePlace(35));
        assertFalse(ClickEffects.simplePlace(44));
        assertFalse(ClickEffects.simplePlace(53));
        assertFalse(ClickEffects.simplePlace(12));
        assertFalse(ClickEffects.simplePlace(85));
        assertFalse(ClickEffects.simplePlace(276));
        assertTrue(ClickEffects.airLike(0));
        assertFalse(ClickEffects.airLike(9));
    }

    @Test
    void anotherPlayersChangeIsEitherStateUntilTheClientHandledIt() {
        sync.chunkLoaded(0, 0, 1, 0);
        long change = LATER;
        // Not sent yet (the end of the server tick).
        assertEquals(0, sync.otherChange(3, 64, 5, STONE, -1, change, 7, LATER + 1));
        sync.blockSent(3, 64, 5, STONE, 8, LATER + S / 50, 7);
        assertEquals(0, sync.otherChange(3, 64, 5, STONE, -1, change, 8, LATER + S / 10));
        assertEquals(1, sync.otherChange(3, 64, 5, STONE, -1, change, 9, LATER + S / 10));
        // The world changed again without this client being sent it.
        assertEquals(-1, sync.otherChange(3, 64, 5, 0, -1, change, 9, LATER + S / 10));
        // A break: air sent.
        sync.blockSent(4, 64, 5, 0, 8, LATER + S / 50, 7);
        assertEquals(1, sync.otherChange(4, 64, 5, 0, -1, change, 9, LATER + S / 10));
        assertEquals(-1, sync.otherChange(4, 64, 5, STONE, -1, change, 9, LATER + S / 10));
    }

    @Test
    void anotherPlayersChangeOnABlockThisClientTouchedIsUnknown() {
        sync.chunkLoaded(0, 0, 1, 0);
        // Dug by this client before.
        sync.blockDug(3, 64, 5, true, true, -1, 7, LATER - S, 2);
        assertEquals(-1, sync.otherChange(3, 64, 5, 0, -1, LATER, 8, LATER + 1));
        // Only an inert click before: the old state.
        sync.blockClicked(4, 64, 5, BlockSync.ACTIVATE_UNKNOWN, 7, LATER - S, 2);
        assertEquals(0, sync.otherChange(4, 64, 5, STONE, -1, LATER, 8, LATER + 1));
        // Clicked after the change.
        sync.blockSent(5, 64, 5, STONE, 8, LATER + 1, 7);
        sync.blockClicked(5, 64, 5, BlockSync.ACTIVATE_UNKNOWN, 8, LATER + 2, 7);
        assertEquals(-1, sync.otherChange(5, 64, 5, STONE, -1, LATER, 9, LATER + 3));
        // Two different states sent.
        sync.blockSent(6, 64, 5, STONE, 8, LATER + 1, 7);
        sync.blockSent(6, 64, 5, 0, 8, LATER + 2, 7);
        assertEquals(-1, sync.otherChange(6, 64, 5, 0, -1, LATER, 9, LATER + 3));
    }

    @Test
    void aPistonIsBeforeMovingThenDoneThreeTicksAfterTheClientCertainlyHadIt() {
        assertEquals(BlockSync.PISTON_NONE, sync.pistonPhase(1, 64, 1, 5));
        sync.pistonSent(1, 64, 1, 7, null, 0L);
        sync.clientTick();
        assertEquals(BlockSync.PISTON_BEFORE, sync.pistonPhase(1, 64, 1, 6));
        sync.clientTick();
        assertEquals(BlockSync.PISTON_MOVING, sync.pistonPhase(1, 64, 1, 7));
        sync.clientTick();
        assertEquals(BlockSync.PISTON_MOVING, sync.pistonPhase(1, 64, 1, 8));
        sync.clientTick();
        assertEquals(BlockSync.PISTON_MOVING, sync.pistonPhase(1, 64, 1, 9));
        sync.clientTick();
        assertEquals(BlockSync.PISTON_MOVING, sync.pistonPhase(1, 64, 1, 10));
        sync.clientTick();
        assertEquals(BlockSync.PISTON_DONE, sync.pistonPhase(1, 64, 1, 11));
        // The newest move of that piston counts.
        sync.pistonSent(1, 64, 1, 12, null, 0L);
        assertEquals(BlockSync.PISTON_BEFORE, sync.pistonPhase(1, 64, 1, 11));
        sync.clear();
        assertEquals(BlockSync.PISTON_NONE, sync.pistonPhase(1, 64, 1, 11));
    }

    @Test
    void aMovedCellIsSettledUnlessAMovingBlockWasSentAndNotYetReplaced() {
        sync.chunkLoaded(0, 0, 1, 0);
        assertTrue(sync.pistonSettled(3, 64, 5, STONE, 8));
        sync.blockSent(3, 64, 5, 0, 7, LATER, 2);
        assertTrue(sync.pistonSettled(3, 64, 5, STONE, 8));
        sync.blockSent(4, 64, 5, 36 << 4 | 5, 7, LATER, 2);
        assertFalse(sync.pistonSettled(4, 64, 5, STONE, 8));
        sync.blockSent(4, 64, 5, STONE, 9, LATER + S / 10, 2);
        assertFalse(sync.pistonSettled(4, 64, 5, STONE, 9));
        assertTrue(sync.pistonSettled(4, 64, 5, STONE, 10));
        // An own click there.
        sync.blockClicked(5, 64, 5, BlockSync.ACTIVATE_UNKNOWN, 7, LATER, 2);
        assertFalse(sync.pistonSettled(5, 64, 5, STONE, 8));
    }

    // ---- ScaffoldF click targets ---------------------------------------------------------------------------------

    private final java.util.List<int[]> judged = new java.util.ArrayList<>();
    private final java.util.Map<Long, Integer> world = new java.util.HashMap<>();
    private final java.util.Set<Long> eventChanged = new java.util.HashSet<>();

    private static long k(int x, int y, int z) {
        return ((long) x << 40) ^ ((long) y << 20) ^ z;
    }

    private void drainClicks() {
        sync.drainClickTargets((x, y, z) -> world.getOrDefault(k(x, y, z), 0),
                (x, y, z) -> eventChanged.contains(k(x, y, z)), (x, y, z, s) -> judged.add(new int[] {x, y, z, s}));
    }

    /** A click with an inert item, as ClientBlockChanges marks it, and the server's echo. */
    private void inertClick(int x, int y, int z, long seq, long now, long acked) {
        sync.clickTarget(x, y, z, -1, now, acked);
        for (int dy = -1; dy <= 1; dy++) {
            sync.blockClicked(x, y + dy, z, BlockSync.ACTIVATE_UNKNOWN, seq, now, acked);
        }
        sync.blockClicked(x, y + 1, z, BlockSync.ACTIVATE_UNKNOWN, seq, now, acked);
    }

    private void placeClick(int x, int y, int z, long seq, long now, long acked) {
        sync.clickTarget(x, y, z, -1, now, acked);
        sync.blockClicked(x, y - 1, z, BlockSync.ACTIVATE_UNKNOWN, seq, now, acked);
        sync.blockClicked(x, y + 1, z, BlockSync.ACTIVATE_UNKNOWN, seq, now, acked);
        sync.blockPlaced(x, y, z, -1, BlockSync.ACTIVATE_NONE, seq, now, acked);
        sync.blockPlaced(x, y + 1, z, -1, BlockSync.ACTIVATE_NONE, seq, now, acked);
    }

    @Test
    void anAirClickOnASettledBlockIsReportedAsAir() {
        sync.chunkLoaded(0, 0, 4, 0);
        inertClick(3, 64, 5, 9, LATER, 5);
        sync.blockSent(3, 64, 5, 0, 9, LATER + 1, 5);
        drainClicks();
        assertEquals(1, judged.size());
        assertEquals(0, judged.get(0)[3]);
        // Drained once.
        drainClicks();
        assertEquals(1, judged.size());
    }

    @Test
    void aBlockClickReportsTheWorldsBlock() {
        sync.chunkLoaded(0, 0, 4, 0);
        world.put(k(3, 63, 5), 1 << 4);
        placeClick(3, 63, 5, 9, LATER, 5);
        sync.blockSent(3, 63, 5, 1 << 4, 9, LATER + 1, 5);
        drainClicks();
        assertEquals(1, judged.size());
        assertEquals(1 << 4, judged.get(0)[3]);
    }

    @Test
    void aClickOnItsOwnUnconfirmedBlockIsNotJudged() {
        sync.chunkLoaded(0, 0, 4, 0);
        world.put(k(3, 63, 5), 1 << 4);
        // Places on top of 3,63,5 into 3,64,5; the server refuses (air echo), the client clicks its ghost block.
        placeClick(3, 63, 5, 9, LATER, 5);
        drainClicks();
        judged.clear();
        sync.blockSent(3, 64, 5, 0, 9, LATER + 1, 5);
        placeClick(3, 64, 5, 10, LATER + 50_000_000L, 6);
        drainClicks();
        assertEquals(0, judged.size());
    }

    /** Everything in {@code gone} was changed by the server and maybe not sent when the click was made. */
    private void drainClicksUnsent(long gone) {
        sync.drainClickTargets((x, y, z) -> world.getOrDefault(k(x, y, z), 0), new BlockSync.MainThreadChanges() {
            @Override
            public boolean changed(int x, int y, int z) {
                return false;
            }

            @Override
            public boolean unsent(int x, int y, int z) {
                return k(x, y, z) == gone;
            }
        }, (x, y, z, s) -> judged.add(new int[] {x, y, z, s}));
    }

    @Test
    void aBlockTheServerBrokeAsTheClientClickedItIsNotJudged() {
        // A trapdoor without the block it hangs on: the click makes the server break it, with no block event, and the
        // answer to the click already says air.
        sync.chunkLoaded(0, 0, 4, 0);
        inertClick(3, 64, 5, 9, LATER, 5);
        sync.blockSent(3, 64, 5, 0, 9, LATER + 1, 5);
        drainClicksUnsent(k(3, 64, 5));
        assertEquals(0, judged.size());
        // Air beside it that the server did not change is still judged.
        inertClick(8, 64, 5, 10, LATER, 5);
        drainClicksUnsent(k(3, 64, 5));
        assertEquals(1, judged.size());
        assertEquals(0, judged.get(0)[3]);
    }

    @Test
    void aLiquidThePlacementReplacedIsReportedThoughThePlacedBlockIsUnsent() {
        sync.chunkLoaded(0, 0, 4, 0);
        world.put(k(3, 64, 5), 1 << 4);
        placeClick(3, 64, 5, 9, LATER, 5);
        sync.placeConfirmed(3, 64, 5, false, 9 << 4);
        drainClicksUnsent(k(3, 64, 5));
        assertEquals(1, judged.size());
        assertEquals(9 << 4, judged.get(0)[3]);
    }

    @Test
    void aDigAtABlockTheServerBrokeAndHadNotSentIsNotJudged() {
        sync.chunkLoaded(0, 0, 4, 0);
        int[] dug = {0};
        BlockSync.ClickJudge judge = new BlockSync.ClickJudge() {
            @Override
            public void clicked(int x, int y, int z, int state) {
            }

            @Override
            public void dug(int x, int y, int z, int state, boolean finish) {
                dug[0]++;
            }
        };
        for (int x = 3; x <= 4; x++) {
            boolean unsent = x == 3;
            sync.digTarget(x, 64, 5, false, 0, LATER, 5);
            sync.blockDug(x, 64, 5, false, true, 0, 9, LATER, 5);
            sync.drainClickTargets((a, b, c) -> 0, new BlockSync.MainThreadChanges() {
                @Override
                public boolean changed(int a, int b, int c) {
                    return false;
                }

                @Override
                public boolean unsent(int a, int b, int c) {
                    return unsent;
                }
            }, judge);
            assertEquals(unsent ? 0 : 1, dug[0]);
        }
    }

    @Test
    void aLiquidThePlacementReplacedIsReported() {
        sync.chunkLoaded(0, 0, 4, 0);
        world.put(k(3, 64, 5), 1 << 4);
        placeClick(3, 64, 5, 9, LATER, 5);
        sync.placeConfirmed(3, 64, 5, false, 9 << 4);
        sync.blockSent(3, 64, 5, 1 << 4, 9, LATER + 1, 5);
        drainClicks();
        assertEquals(1, judged.size());
        assertEquals(9 << 4, judged.get(0)[3]);
    }

    @Test
    void anythingElseOnTheBlockLeavesTheClickUnjudged() {
        sync.chunkLoaded(0, 0, 4, 0);
        // A block change the client had not processed at the click.
        sync.blockChanged(3, 64, 5, 8, LATER - 100, 5);
        inertClick(3, 64, 5, 9, LATER, 5);
        // A dig after the click.
        inertClick(4, 64, 5, 9, LATER, 5);
        sync.blockDug(4, 64, 5, true, true, -1, 9, LATER + 1, 5);
        // A block event on the main thread.
        inertClick(5, 64, 5, 9, LATER, 5);
        eventChanged.add(k(5, 64, 5));
        // Two different states sent.
        inertClick(6, 64, 5, 9, LATER, 5);
        sync.blockSent(6, 64, 5, 0, 9, LATER + 1, 5);
        sync.blockSent(6, 64, 5, 1 << 4, 9, LATER + 2, 5);
        // The world no longer holds the state the echo sent.
        inertClick(7, 64, 5, 9, LATER, 5);
        sync.blockSent(7, 64, 5, 0, 9, LATER + 1, 5);
        world.put(k(7, 64, 5), 1 << 4);
        // A chunk the client has not settled.
        sync.chunkLoaded(1, 0, 4, LATER - S);
        inertClick(17, 64, 5, 9, LATER, 5);
        drainClicks();
        assertEquals(0, judged.size(), () -> java.util.Arrays.deepToString(judged.toArray()));
    }

    // ---- ScaffoldH: clicks on the client's own placed block ------------------------------------------------------

    private static final int EAST = 5;
    private final java.util.List<int[]> own = new java.util.ArrayList<>();

    private void drainOwn() {
        sync.drainClickTargets((x, y, z) -> world.getOrDefault(k(x, y, z), 0),
                (x, y, z) -> eventChanged.contains(k(x, y, z)), new BlockSync.ClickJudge() {
                    @Override
                    public void clicked(int x, int y, int z, int state) {
                        judged.add(new int[] {x, y, z, state});
                    }

                    @Override
                    public void ownClicked(int x, int y, int z, int state, int info) {
                        own.add(new int[] {x, y, z, state, info});
                    }
                });
    }

    /** A bridging click with a block (as ClientBlockChanges marks it) on the east face of {@code x, y, z}. */
    private void bridgeClick(int x, int y, int z, int state, long seq, long now, long acked) {
        sync.clickTarget(x, y, z, EAST << 24 | 16 << 16 | 8 << 8 | 8, now, acked);
        sync.blockClicked(x, y - 1, z, BlockSync.ACTIVATE_UNKNOWN, seq, now, acked);
        sync.blockClicked(x, y + 1, z, BlockSync.ACTIVATE_UNKNOWN, seq, now, acked);
        sync.blockPlaced(x, y, z, state, BlockSync.ACTIVATE_NONE, seq, now, acked);
        sync.blockPlaced(x + 1, y, z, state, BlockSync.ACTIVATE_NONE, seq, now, acked);
    }

    @Test
    void aClickOnTheOwnPlacedBlockIsReportedWithItsFaceAndCursor() {
        sync.chunkLoaded(0, 0, 4, 0);
        int wool = 35 << 4;
        world.put(k(3, 63, 5), wool);
        world.put(k(4, 63, 5), wool | 14);
        bridgeClick(3, 63, 5, wool, 9, LATER, 5);
        sync.placeConfirmed(4, 63, 5, true, 0);
        sync.blockSent(4, 63, 5, wool | 14, 9, LATER + 1, 5);
        drainOwn();
        own.clear();
        // The next click, 5 ticks later, on the block just placed: not settled, but only the own placement changed it.
        bridgeClick(4, 63, 5, wool, 10, LATER + S / 4, 6);
        drainOwn();
        assertEquals(1, own.size());
        assertEquals(wool | 14, own.get(0)[3]);
        assertEquals(EAST << 24 | 16 << 16 | 8 << 8 | 8, own.get(0)[4]);
    }

    @Test
    void anOwnBlockOverAnotherStateOrChangedSinceIsNotReported() {
        sync.chunkLoaded(0, 0, 4, 0);
        int wool = 35 << 4;
        // Placed into tall grass: the client may still show the grass.
        world.put(k(4, 63, 5), wool);
        bridgeClick(3, 63, 5, wool, 9, LATER, 5);
        sync.placeConfirmed(4, 63, 5, true, 31 << 4 | 1);
        // Not confirmed (refused or not handled yet).
        world.put(k(4, 63, 6), wool);
        bridgeClick(3, 63, 6, wool, 9, LATER, 5);
        // Air sent after the placement.
        world.put(k(4, 63, 7), wool);
        bridgeClick(3, 63, 7, wool, 9, LATER, 5);
        sync.placeConfirmed(4, 63, 7, true, 0);
        sync.blockSent(4, 63, 7, 0, 9, LATER + 1, 5);
        // Another block sent than the one placed.
        world.put(k(4, 63, 8), 1 << 4);
        bridgeClick(3, 63, 8, wool, 9, LATER, 5);
        sync.placeConfirmed(4, 63, 8, true, 0);
        sync.blockSent(4, 63, 8, 1 << 4, 9, LATER + 1, 5);
        // A block event by someone else.
        world.put(k(4, 63, 9), wool);
        bridgeClick(3, 63, 9, wool, 9, LATER, 5);
        sync.placeConfirmed(4, 63, 9, true, 0);
        eventChanged.add(k(4, 63, 9));
        drainOwn();
        own.clear();
        for (int z = 5; z <= 9; z++) {
            bridgeClick(4, 63, z, wool, 10, LATER + S / 4, 6);
        }
        drainOwn();
        assertEquals(0, own.size(), () -> java.util.Arrays.deepToString(own.toArray()));
    }

    // ---- Blocks the client changes itself by clicking (onBlockActivated) ------------------------------------------

    private static final int OPEN = DOOR | 4;
    private static final int UPPER = DOOR | 8;
    private static final int TRAPDOOR = 96 << 4;
    private static final int GATE = 107 << 4;
    private static final int CAKE = 92 << 4;

    private void act(int x, int y, int z, int activation, long seq, long nanos, long acked) {
        sync.blockClicked(x, y, z, activation, seq, nanos, acked);
    }

    @Test
    void aClickedDoorIsTheOldStateBeforeTheClickTheToggledOneAfterAndTheWorldsOnceTheEchoIsHandled() {
        sync.chunkLoaded(0, 0, 1, 0);
        act(3, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        // Not handled by the server yet: the world still holds the closed door.
        assertEquals(DOOR, sync.clientState(3, 64, 5, DOOR, null, 2, LATER + 1, LATER - 1));
        assertEquals(OPEN, sync.clientState(3, 64, 5, DOOR, null, 2, LATER + 1, LATER + 1));
        // The server opens it (the event sees the closed door) and echoes it.
        sync.activationSeen(3, 64, 5, DOOR);
        sync.blockSent(3, 64, 5, OPEN, 8, LATER + S / 20, 2);
        assertEquals(DOOR, sync.clientState(3, 64, 5, OPEN, null, 2, LATER + S / 10, LATER - 1));
        assertEquals(OPEN, sync.clientState(3, 64, 5, OPEN, null, 2, LATER + S / 10, LATER + 1));
        assertEquals(OPEN, sync.clientState(3, 64, 5, OPEN, null, 7, LATER + S / 10, LATER + 1));
        // The echo may be handled: open either way.
        assertEquals(OPEN, sync.clientState(3, 64, 5, OPEN, null, 8, LATER + S / 10, LATER + 1));
        assertEquals(OPEN, sync.clientState(3, 64, 5, OPEN, null, 9, LATER + S / 10, LATER + 1));
        // The world no longer holds either state: something else changed it.
        assertEquals(-1, sync.clientState(3, 64, 5, STONE, null, 9, LATER + S / 10, LATER + 1));
    }

    @Test
    void aRefusedDoorIsOpenOnTheClientUntilItHandledTheEcho() {
        sync.chunkLoaded(0, 0, 1, 0);
        // WorldGuard: the server keeps it shut and sends it back.
        act(3, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        sync.blockSent(3, 64, 5, DOOR, 8, LATER + S / 20, 2);
        assertEquals(OPEN, sync.clientState(3, 64, 5, DOOR, null, 7, LATER + S / 10, LATER + 1));
        assertEquals(OPEN | BlockStates.OR_STATE | DOOR << 16,
                sync.clientState(3, 64, 5, DOOR, null, 8, LATER + S / 10, LATER + 1));
        assertEquals(DOOR, sync.clientState(3, 64, 5, DOOR, null, 9, LATER + S / 10, LATER + 1));
        // No echo yet and handled everything sent before it: still open.
        act(4, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        assertEquals(OPEN, sync.clientState(4, 64, 5, DOOR, null, 9, LATER + S / 10, LATER + 1));
    }

    @Test
    void theUpperHalfTogglesTheLowerOneButOnlyForADoor() {
        sync.chunkLoaded(0, 0, 1, 0);
        act(3, 65, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        act(3, 64, 5, BlockSync.ACTIVATE_BELOW, 7, LATER, 2);
        assertEquals(OPEN, sync.clientState(3, 64, 5, DOOR, null, 7, LATER + 1, LATER + 1));
        assertEquals(UPPER, sync.clientState(3, 65, 5, UPPER, null, 7, LATER + 1, LATER + 1));
        // The block under a clicked trapdoor, gate or stone keeps its state, a trapdoor too.
        act(4, 64, 5, BlockSync.ACTIVATE_BELOW, 7, LATER, 2);
        assertEquals(TRAPDOOR, sync.clientState(4, 64, 5, TRAPDOOR, null, 7, LATER + 1, LATER + 1));
        // An iron door and an iron trapdoor do not open by hand.
        act(5, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        assertEquals(71 << 4, sync.clientState(5, 64, 5, 71 << 4, null, 7, LATER + 1, LATER + 1));
        act(6, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        assertEquals(167 << 4, sync.clientState(6, 64, 5, 167 << 4, null, 7, LATER + 1, LATER + 1));
    }

    @Test
    void aLegacyClientOpensAnIronTrapdoorItSeesAsAWoodenOne() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.legacyClient(true);
        act(3, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        assertEquals(167 << 4 | 4, sync.clientState(3, 64, 5, 167 << 4, null, 7, LATER + 1, LATER + 1));
        sync.blockSent(3, 64, 5, 167 << 4, 8, LATER + S / 20, 2);
        assertEquals(167 << 4, sync.clientState(3, 64, 5, 167 << 4, null, 9, LATER + S / 10, LATER + 1));
        sync.legacyClient(false);
        act(4, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        assertEquals(167 << 4, sync.clientState(4, 64, 5, 167 << 4, null, 7, LATER + 1, LATER + 1));
    }

    @Test
    void trapdoorsAndGatesToggleWhereClicked() {
        sync.chunkLoaded(0, 0, 1, 0);
        act(3, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        assertEquals(TRAPDOOR | 4, sync.clientState(3, 64, 5, TRAPDOOR, null, 7, LATER + 1, LATER + 1));
        act(4, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        assertEquals(GATE | 4, sync.clientState(4, 64, 5, GATE, null, 7, LATER + 1, LATER + 1));
        // Opened towards the player: the server's gate faces the other way along the same axis, no box either way.
        sync.activationSeen(4, 64, 5, GATE);
        sync.blockSent(4, 64, 5, GATE | 4 | 2, 8, LATER + S / 20, 2);
        assertEquals(GATE | 4, sync.clientState(4, 64, 5, GATE | 4 | 2, null, 7, LATER + S / 10, LATER + 1));
        assertEquals(GATE | 4 | 2, sync.clientState(4, 64, 5, GATE | 4 | 2, null, 9, LATER + S / 10, LATER + 1));
        // Turned across: not the same shape.
        assertEquals(-1, sync.clientState(4, 64, 5, GATE | 1, null, 9, LATER + S / 10, LATER + 1));
    }

    @Test
    void twoClicksBeforeTheEchoCloseItAgainAndBetweenThemItIsEither() {
        sync.chunkLoaded(0, 0, 1, 0);
        act(3, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        act(3, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER + S / 20, 2);
        assertEquals(DOOR, sync.clientState(3, 64, 5, DOOR, null, 7, LATER + S / 10, LATER + S / 10));
        assertEquals(OPEN | BlockStates.OR_STATE | DOOR << 16,
                sync.clientState(3, 64, 5, DOOR, null, 7, LATER + S / 10, LATER + 1));
        // The upper half and the lower half clicked once each: two toggles of the lower half.
        act(4, 65, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        act(4, 64, 5, BlockSync.ACTIVATE_BELOW, 7, LATER, 2);
        act(4, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER + S / 20, 2);
        assertEquals(DOOR, sync.clientState(4, 64, 5, DOOR, null, 7, LATER + S / 10, LATER + S / 10));
    }

    @Test
    void aClickThatDoesNotActivateLeavesTheDoorAsItWas() {
        sync.chunkLoaded(0, 0, 1, 0);
        // Sneaking with an item: onBlockActivated does not run; the echo carries the shut door.
        act(3, 64, 5, BlockSync.ACTIVATE_NONE, 7, LATER, 2);
        assertEquals(DOOR, sync.clientState(3, 64, 5, DOOR, null, 7, LATER + 1, LATER + 1));
        sync.blockSent(3, 64, 5, DOOR, 8, LATER + S / 20, 2);
        assertEquals(DOOR, sync.clientState(3, 64, 5, DOOR, null, 8, LATER + S / 10, LATER + 1));
        // A click with an item that may change the block: unknown, as before.
        sync.blockChanged(4, 64, 5, BlockSync.ACTIVATE_UNKNOWN, 7, LATER, 2);
        assertEquals(-1, sync.clientState(4, 64, 5, DOOR, null, 7, LATER + 1, LATER + 1));
        // The same click when it activates the door: the item is not used.
        sync.blockChanged(5, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        assertEquals(OPEN, sync.clientState(5, 64, 5, DOOR, null, 7, LATER + 1, LATER + 1));
        // A placing click on a door opens it and places nothing.
        sync.blockPlaced(6, 64, 5, STONE, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        assertEquals(OPEN, sync.clientState(6, 64, 5, DOOR, null, 7, LATER + 1, LATER + 1));
    }

    @Test
    void aCakeIsEitherOneSliceLessOrNotAndTwoBitesAreNotKnown() {
        sync.chunkLoaded(0, 0, 1, 0);
        act(3, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        assertEquals(CAKE, sync.clientState(3, 64, 5, CAKE, null, 7, LATER + 1, LATER - 1));
        assertEquals((CAKE | 1) | BlockStates.OR_STATE | CAKE << 16,
                sync.clientState(3, 64, 5, CAKE, null, 7, LATER + 1, LATER + 1));
        // The last slice: air or the cake.
        act(4, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        assertEquals(CAKE | 6 | BlockStates.OR_AIR, sync.clientState(4, 64, 5, CAKE | 6, null, 7, LATER + 1,
                LATER + 1));
        act(5, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        act(5, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER + 1, 2);
        assertEquals(-1, sync.clientState(5, 64, 5, CAKE, null, 7, LATER + 2, LATER + 2));
    }

    @Test
    void anActivatingClickOnAnotherPlayersChangeIsOnlyTheOldStateIfItCouldNotChangeIt() {
        sync.chunkLoaded(0, 0, 1, 0);
        // Stone clicked by hand, then broken by someone else.
        act(3, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER - S, 2);
        assertEquals(0, sync.otherChange(3, 64, 5, 0, STONE, LATER, 8, LATER + 1));
        assertEquals(-1, sync.otherChange(3, 64, 5, 0, -1, LATER, 8, LATER + 1));
        // A door clicked open, then broken.
        act(4, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER - S, 2);
        assertEquals(-1, sync.otherChange(4, 64, 5, 0, DOOR, LATER, 8, LATER + 1));
    }

    // ---- Chunk columns the client has --------------------------------------------------------------------------

    @Test
    void aColumnIsLoadedOnceHandledAndEmptyOnceTheUnloadOrTheNewWorldIs() {
        // Before the first world: not known.
        assertEquals(BlockSync.COLUMN_UNKNOWN, sync.column(3, 5, 100));
        sync.clear(10);
        assertEquals(BlockSync.COLUMN_UNKNOWN, sync.column(3, 5, 10));
        assertEquals(BlockSync.COLUMN_EMPTY, sync.column(3, 5, 11));
        sync.chunkLoaded(0, 0, 12, 0);
        assertEquals(BlockSync.COLUMN_UNKNOWN, sync.column(3, 5, 12));
        assertEquals(BlockSync.COLUMN_LOADED, sync.column(3, 5, 13));
        assertEquals(BlockSync.COLUMN_EMPTY, sync.column(-1, 5, 13));
        sync.chunkUnloaded(0, 0, 14, 13);
        assertEquals(BlockSync.COLUMN_UNKNOWN, sync.column(3, 5, 14));
        assertEquals(BlockSync.COLUMN_EMPTY, sync.column(3, 5, 15));
        // Sent again before the unload was handled.
        sync.chunkUnloaded(1, 0, 16, 15);
        sync.chunkLoaded(1, 0, 17, 0);
        assertEquals(BlockSync.COLUMN_UNKNOWN, sync.column(16, 0, 17));
        assertEquals(BlockSync.COLUMN_LOADED, sync.column(16, 0, 18));
        // A new world without a sequence (wall checks off): not known until the next.
        sync.clear();
        assertEquals(BlockSync.COLUMN_UNKNOWN, sync.column(3, 5, 1000));
    }

    /** #190: the join's world, followed from right after the join: chunks sent meanwhile stay, a followed world too. */
    @Test
    void theJoinsWorldIsFollowedFromTheSessionsStart() {
        sync.chunkLoaded(0, 0, 0, 0);
        assertTrue(sync.followJoin(0));
        assertEquals(BlockSync.COLUMN_UNKNOWN, sync.column(100, 5, 0));
        assertEquals(BlockSync.COLUMN_EMPTY, sync.column(100, 5, 1));
        assertEquals(BlockSync.COLUMN_LOADED, sync.column(3, 5, 1));
        sync.clear(10);
        assertFalse(sync.followJoin(4));
        assertEquals(BlockSync.COLUMN_UNKNOWN, sync.column(100, 5, 10));
        assertEquals(BlockSync.COLUMN_EMPTY, sync.column(100, 5, 11));
    }

    /** #174: a trace starts with the columns as followed here, each marked if the client had answered it. */
    @Test
    void theColumnsAreWrittenForATracesStart() {
        java.util.List<String> written = new java.util.ArrayList<>();
        com.rajozost.anticheat.core.ConnectionEvents w = (com.rajozost.anticheat.core.ConnectionEvents)
                java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                        new Class<?>[] {com.rajozost.anticheat.core.ConnectionEvents.class}, (proxy, m, a) -> {
                            if (m.getName().equals("traceChunk")) {
                                written.add(a[1] + " " + a[2] + " " + a[3]);
                            }
                            return null;
                        });
        sync.clear();
        sync.traceColumns(w, 0L, 5L);
        assertEquals(java.util.Collections.singletonList("4 0 0"), written, "join not followed");
        written.clear();
        sync.clear(10);
        sync.chunkLoaded(0, 0, 11, 0);
        sync.chunkLoaded(-3, 7, 14, 0);
        sync.chunkUnloaded(2, -2, 14, 12);
        sync.traceColumns(w, 0L, 13L);
        java.util.Collections.sort(written);
        assertEquals(java.util.Arrays.asList("0 2 -2", "1 -3 7", "10 0 0", "9 0 0"), written);
    }

    @Test
    void tooManyPendingUnloadsMakeEveryMissingColumnUnknownUntilTheNextWorld() {
        sync.clear(1);
        for (int i = 0; i <= BlockSync.MAX_UNLOADS; i++) {
            sync.chunkUnloaded(i, 0, 5, 2);
        }
        assertEquals(BlockSync.COLUMN_UNKNOWN, sync.column(-100, 0, 1000));
        sync.clear(6);
        assertEquals(BlockSync.COLUMN_EMPTY, sync.column(-100, 0, 7));
    }

    @Test
    void handledUnloadsArePruned() {
        sync.clear(1);
        for (int i = 0; i < 4 * BlockSync.MAX_UNLOADS; i++) {
            sync.chunkUnloaded(i, 0, 5 + i, 5 + i);
        }
        assertEquals(BlockSync.COLUMN_EMPTY, sync.column(-100, 0, 10 + 4 * BlockSync.MAX_UNLOADS));
    }

    // ---- Resends of the world's state (setback resync) ---------------------------------------------------------

    @Test
    void aResendOfASettledBlockLeavesItSettled() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.resent(3, 64, 5, STONE, LATER);
        sync.blockSent(3, 64, 5, STONE, 7, LATER + 1, 2);
        assertTrue(sync.stable(3, 64, 5, 2, LATER + 2));
        assertEquals(STONE, sync.clientState(3, 64, 5, STONE, null, 2, LATER + 2, LATER + 2));
        assertFalse(sync.lastTimed());
        // Only once: the next write counts.
        sync.blockSent(3, 64, 5, STONE, 8, LATER + 3, 2);
        assertFalse(sync.stable(3, 64, 5, 2, LATER + 4));
    }

    /** Setbacks every 300 ms right after the block was placed: it settles all the same, 3 s after its change. */
    @Test
    void resendsDoNotPutOffWhenAChangedBlockSettles() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockSent(3, 64, 5, STONE, 7, LATER, 2);
        long at = LATER;
        for (int i = 1; i <= 9; i++) {
            at = LATER + i * 300_000_000L;
            sync.resent(3, 64, 5, STONE, at);
            sync.blockSent(3, 64, 5, STONE, 7 + i, at + 1, 6 + i);
            assertFalse(sync.stable(3, 64, 5, 7 + i, at + 2));
        }
        assertTrue(sync.stable(3, 64, 5, 16, LATER + BlockSync.WINDOW_NANOS));
        // The client dug at it in between, or it was last sent as another state: that write counts.
        sync.blockSent(4, 64, 5, STONE, 7, LATER, 2);
        sync.blockDug(4, 64, 5, true, true, -1, 8, LATER + 1, 7);
        sync.resent(4, 64, 5, STONE, LATER + 2);
        sync.blockSent(4, 64, 5, STONE, 8, LATER + 3, 7);
        assertFalse(sync.stable(4, 64, 5, 16, LATER + BlockSync.WINDOW_NANOS + 2));
        sync.blockSent(5, 64, 5, STONE, 7, LATER, 2);
        sync.resent(5, 64, 5, 0, LATER + 2);
        sync.blockSent(5, 64, 5, 0, 8, LATER + 3, 7);
        assertFalse(sync.stable(5, 64, 5, 16, LATER + BlockSync.WINDOW_NANOS + 2));
    }

    @Test
    void aResendOfAnotherStateALateOneOrOfAnUnsettledBlockCounts() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.resent(3, 64, 5, STONE, LATER);
        sync.blockSent(3, 64, 5, 0, 7, LATER + 1, 2);
        assertFalse(sync.stable(3, 64, 5, 2, LATER + 2));
        sync.resent(4, 64, 5, STONE, LATER);
        sync.blockSent(4, 64, 5, STONE, 7, LATER + 2 * Resends.RESEND_NANOS, 2);
        assertFalse(sync.stable(4, 64, 5, 2, LATER + 2 * Resends.RESEND_NANOS));
        sync.blockDug(5, 64, 5, true, true, -1, 7, LATER, 2);
        sync.resent(5, 64, 5, STONE, LATER);
        sync.blockSent(5, 64, 5, STONE, 7, LATER + 1, 2);
        assertEquals(STONE | BlockSync.OR_AIR, sync.clientState(5, 64, 5, STONE, null, 7, LATER + 2, LATER + 2));
        assertEquals(STONE, sync.clientState(5, 64, 5, STONE, null, 8, LATER + 2, LATER + 2));
        // A chunk the client has not handled yet.
        sync.chunkLoaded(1, 0, 9, LATER);
        int tracked = sync.trackedBlocks();
        sync.resent(20, 64, 5, STONE, LATER);
        sync.blockSent(20, 64, 5, STONE, 9, LATER + 1, 2);
        assertEquals(tracked + 1, sync.trackedBlocks());
    }

    @org.junit.jupiter.api.Test
    void pistonMovesAreListedWithTheirEvents() {
        com.rajozost.anticheat.core.movement.PistonMove m = new com.rajozost.anticheat.core.movement.PistonMove(
                0, 64, 0, 5, true, false, new int[] {1, 64, 0, 1 << 4});
        long t = 1_000_000_000L;
        sync.pistonSent(0, 64, 0, 10, m, t);
        // The echo (moving blocks at the moved block's destination and the head's cell), then the end.
        sync.blockSent(2, 64, 0, 36 << 4 | 5, 11, t + 50_000_000L, 9);
        sync.blockSent(1, 64, 0, 36 << 4 | 5, 11, t + 50_000_000L, 9);
        sync.blockSent(5, 64, 5, 1 << 4, 11, t + 50_000_000L, 9); // not a cell of the move
        sync.blockSent(2, 64, 0, 1 << 4, 13, t + 150_000_000L, 11);
        sync.blockSent(1, 64, 0, 34 << 4 | 5, 13, t + 150_000_000L, 11);
        com.rajozost.anticheat.core.movement.PistonMove[] moves = new com.rajozost.anticheat.core.movement.PistonMove[4];
        int[] events = new int[12];
        long now = t + 200_000_000L;
        assertEquals(1, sync.pistonList(9, now, moves, events, 4));
        assertEquals(m, moves[0]);
        assertEquals("000", "" + events[0] + events[1] + events[2]);
        assertEquals(1, sync.pistonList(10, now, moves, events, 4));
        assertEquals("100", "" + events[0] + events[1] + events[2]);
        assertEquals(1, sync.pistonList(11, now, moves, events, 4));
        assertEquals("210", "" + events[0] + events[1] + events[2]);
        assertEquals(1, sync.pistonList(13, now, moves, events, 4));
        assertEquals("221", "" + events[0] + events[1] + events[2]);
        // The end certainly handled: the client holds the world's blocks.
        assertEquals(0, sync.pistonList(14, now, moves, events, 4));
        // A newer S24 for the same piston replaces it; a 1.7 client follows it too (a straight row).
        sync.pistonSent(0, 64, 0, 20, m, t + 300_000_000L);
        assertEquals(1, sync.pistonList(14, now, moves, events, 4));
        sync.legacyClient(true);
        assertEquals(1, sync.pistonList(14, now, moves, events, 4));
        // A slime block pushed: 1.7 sees stained glass that pulls nothing along, so its move is left out.
        com.rajozost.anticheat.core.movement.PistonMove slime = new com.rajozost.anticheat.core.movement.PistonMove(
                0, 64, 0, 5, true, false, new int[] {1, 64, 0, 165 << 4, 1, 65, 0, 1 << 4});
        sync.pistonSent(0, 64, 0, 30, slime, t + 300_000_000L);
        assertEquals(0, sync.pistonList(14, now + 100_000_000L, moves, events, 4));
        sync.legacyClient(false);
        assertEquals(1, sync.pistonList(14, now + 100_000_000L, moves, events, 4));
        // Out of the window.
        assertEquals(0, sync.pistonList(14, t + 400_000_000L + BlockSync.WINDOW_NANOS, moves, events, 4));
    }

    // ---- held: own clicks and digs leave a wall standing ------------------------------------------------------------

    private static final int STONE_ID = 1;

    /** A start that cannot break the block at once, or its cancel. */
    private void harmlessDig(int x, int y, int z, long seq, long now, long acked) {
        sync.blockDug(x, y, z, false, false, STONE, seq, now, acked);
    }

    @Test
    void aBlockTheClientOnlyClicksIsHeldOnceItHandledTheFirstEcho() {
        sync.chunkLoaded(0, 0, 1, 0);
        long at = LATER;
        // A sword click on the wall every 500 ms, each echoed on the next server tick: never stable, always held.
        for (int i = 0; i < 12; i++) {
            at = LATER + i * S / 2;
            long seq = 10 + i * 10;
            sync.blockClicked(3, 64, 5, BlockSync.ACTIVATE_HERE, seq, at, seq - 1);
            sync.blockSent(3, 64, 5, STONE, seq, at + S / 20, seq - 1);
            // An attack right after the click: its echo is still under way.
            assertFalse(sync.stable(3, 64, 5, seq, at + S / 10));
            assertEquals(i > 0, sync.held(3, 64, 5, STONE_ID, seq, at + S / 10), "click " + i);
            assertTrue(sync.held(3, 64, 5, STONE_ID, seq + 1, at + S / 10));
        }
        // Held means the block the world holds: not another one.
        assertFalse(sync.held(3, 64, 5, 2, 200, at + S / 10));
        assertFalse(sync.held(3, 64, 5, 0, 200, at + S / 10));
    }

    @Test
    void aBlockBeingMinedIsHeldUntilTheFinish() {
        sync.chunkLoaded(0, 0, 1, 0);
        // The server answers neither a start nor a cancel: nothing to wait for.
        harmlessDig(3, 64, 5, 9, LATER, 8);
        assertFalse(sync.stable(3, 64, 5, 9, LATER + S / 10));
        assertTrue(sync.held(3, 64, 5, STONE_ID, 9, LATER + S / 10));
        sync.blockDug(3, 64, 5, false, false, -1, 9, LATER + S / 2, 8);
        assertTrue(sync.held(3, 64, 5, STONE_ID, 9, LATER + S));
        // The finish breaks it on the client, whatever the server says (WorldGuard sends it back).
        sync.blockDug(3, 64, 5, true, true, STONE, 9, LATER + S, 8);
        assertFalse(sync.held(3, 64, 5, STONE_ID, 20, LATER + S + 1));
        sync.blockSent(3, 64, 5, STONE, 9, LATER + S + 2, 8);
        assertFalse(sync.held(3, 64, 5, STONE_ID, 20, LATER + 2 * S));
        // Another start before it settled does not make it certain again, nor puts that off.
        harmlessDig(3, 64, 5, 21, LATER + 3 * S, 20);
        assertFalse(sync.held(3, 64, 5, STONE_ID, 30, LATER + 3 * S + 1));
        assertTrue(sync.held(3, 64, 5, STONE_ID, 30, LATER + 5 * S));
    }

    @Test
    void aStartThatMayBreakAtOnceOrIsNotKnownIsAChange() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.blockDug(3, 64, 5, false, true, STONE, 9, LATER, 8);
        assertFalse(sync.held(3, 64, 5, STONE_ID, 9, LATER + 1));
        // Without word on it (every caller before the wall checks asked).
        sync.blockDug(4, 64, 5, false, true, STONE, 9, LATER, 8);
        assertFalse(sync.held(4, 64, 5, STONE_ID, 9, LATER + 1));
        // Also after harmless ones.
        harmlessDig(5, 64, 5, 9, LATER, 8);
        sync.blockDug(5, 64, 5, false, true, STONE, 9, LATER + 1, 8);
        assertFalse(sync.held(5, 64, 5, STONE_ID, 9, LATER + 2));
    }

    @Test
    void clicksAndDigsMixedAreHeldToo() {
        sync.chunkLoaded(0, 0, 1, 0);
        // A block-hitting player mines the wall: starts, cancels and sword clicks in any order.
        harmlessDig(3, 64, 5, 9, LATER, 8);
        sync.blockClicked(3, 64, 5, BlockSync.ACTIVATE_HERE, 9, LATER + 1, 8);
        sync.blockSent(3, 64, 5, STONE, 9, LATER + S / 20, 8);
        harmlessDig(3, 64, 5, 12, LATER + S / 2, 11);
        assertTrue(sync.held(3, 64, 5, STONE_ID, 10, LATER + S));
        sync.blockClicked(4, 64, 5, BlockSync.ACTIVATE_HERE, 9, LATER, 8);
        sync.blockSent(4, 64, 5, STONE, 9, LATER + S / 20, 8);
        harmlessDig(4, 64, 5, 12, LATER + S / 2, 11);
        assertTrue(sync.held(4, 64, 5, STONE_ID, 10, LATER + S));
    }

    @Test
    void anythingThatMayHaveChangedTheBlockMakesItUnsure() {
        sync.chunkLoaded(0, 0, 1, 0);
        // A hoe, a bucket, a slab.
        sync.blockClicked(3, 64, 5, BlockSync.ACTIVATE_HERE, 9, LATER, 8);
        sync.blockChanged(3, 64, 5, BlockSync.ACTIVATE_HERE, 9, LATER + 1, 8);
        assertFalse(sync.held(3, 64, 5, STONE_ID, 20, LATER + S));
        // A block in hand: the server may have placed it there.
        sync.blockClicked(4, 64, 5, BlockSync.ACTIVATE_HERE, 9, LATER, 8);
        sync.blockPlaced(4, 64, 5, STONE, BlockSync.ACTIVATE_NONE, 9, LATER + 1, 8);
        assertFalse(sync.held(4, 64, 5, STONE_ID, 20, LATER + S));
        harmlessDig(5, 64, 5, 9, LATER, 8);
        sync.blockPlaced(5, 64, 5, STONE, BlockSync.ACTIVATE_NONE, 9, LATER + 1, 8);
        assertFalse(sync.held(5, 64, 5, STONE_ID, 20, LATER + S));
        // A door opens.
        sync.blockClicked(6, 64, 5, BlockSync.ACTIVATE_HERE, 9, LATER, 8);
        assertFalse(sync.held(6, 64, 5, 64, 20, LATER + S));
        // The server took the block away and put it back, or first sent another.
        sync.blockClicked(7, 64, 5, BlockSync.ACTIVATE_HERE, 9, LATER, 8);
        sync.blockSent(7, 64, 5, 0, 9, LATER + 1, 8);
        sync.blockSent(7, 64, 5, STONE, 9, LATER + 2, 8);
        assertFalse(sync.held(7, 64, 5, STONE_ID, 20, LATER + S));
        harmlessDig(8, 64, 5, 9, LATER, 8);
        sync.blockSent(8, 64, 5, 2 << 4, 9, LATER + 1, 8);
        sync.blockSent(8, 64, 5, STONE, 9, LATER + 2, 8);
        assertFalse(sync.held(8, 64, 5, STONE_ID, 20, LATER + S));
        // The server changed it first, the click came after: as before, only time settles it.
        sync.blockSent(9, 64, 5, STONE, 9, LATER, 8);
        sync.blockClicked(9, 64, 5, BlockSync.ACTIVATE_HERE, 9, LATER + 1, 8);
        assertFalse(sync.held(9, 64, 5, STONE_ID, 20, LATER + S));
        assertTrue(sync.held(9, 64, 5, STONE_ID, 20, LATER + 4 * S));
    }

    /**
     * A wall built, mined or broken just before (or while) the client clicks it is unsure for 3 s, as without the clicks.
     * They used to renew that each time, so an aura through a fresh wall was never judged (live test, 2026-12-23).
     */
    @Test
    void noTouchPutsOffWhenAChangeSettles() {
        sync.chunkLoaded(0, 0, 1, 0);
        // Built by someone else.
        sync.blockSent(3, 64, 5, STONE, 9, LATER, 8);
        // Mined by the client, refused by the server.
        sync.blockDug(4, 64, 5, true, true, STONE, 9, LATER, 8);
        sync.blockSent(4, 64, 5, STONE, 9, LATER, 8);
        // Built by the client.
        sync.blockPlaced(5, 64, 5, STONE, BlockSync.ACTIVATE_NONE, 9, LATER, 8);
        sync.placeConfirmed(5, 64, 5, true, 0);
        sync.blockSent(5, 64, 5, STONE, 9, LATER, 8);
        // Broken and built again by someone else, long after the clicks on it began.
        sync.blockClicked(6, 64, 5, BlockSync.ACTIVATE_HERE, 9, LATER - 2 * S, 8);
        sync.blockSent(6, 64, 5, STONE, 9, LATER - 2 * S + 1, 8);
        assertTrue(sync.held(6, 64, 5, STONE_ID, 10, LATER - S));
        sync.blockSent(6, 64, 5, 0, 9, LATER - 1, 8);
        sync.blockSent(6, 64, 5, STONE, 9, LATER, 8);
        for (int i = 1; i <= 20; i++) {
            long at = LATER + i * S / 4;
            long seq = 10 + i;
            for (int x = 3; x <= 6; x++) {
                if (i % 2 == 0) {
                    sync.blockClicked(x, 64, 5, BlockSync.ACTIVATE_HERE, seq, at, seq - 1);
                    sync.blockSent(x, 64, 5, STONE, seq, at + S / 20, seq - 1);
                } else {
                    harmlessDig(x, 64, 5, seq, at, seq - 1);
                }
                assertFalse(sync.stable(x, 64, 5, seq, at + S / 10));
                assertEquals(at + S / 10 - LATER >= BlockSync.WINDOW_NANOS,
                        sync.held(x, 64, 5, STONE_ID, seq, at + S / 10), "block " + x + " after " + i * 0.25D + " s");
            }
        }
    }

    @Test
    void aWallAPluginSetsJustAfterTheClickIsNotHeldBeforeTheClientHasIt() {
        sync.chunkLoaded(0, 0, 1, 0);
        // The click marks the cell next to the clicked face (air); a plugin closes a gate there without an event.
        sync.blockClicked(3, 64, 5, BlockSync.ACTIVATE_NONE, 9, LATER, 8);
        sync.blockSent(3, 64, 5, STONE, 12, LATER + S / 10, 8);
        assertFalse(sync.held(3, 64, 5, STONE_ID, 12, LATER + S / 2));
        assertTrue(sync.held(3, 64, 5, STONE_ID, 13, LATER + S / 2));
    }

    @Test
    void airNextToAClickedBlockIsHeldAsAir() {
        sync.chunkLoaded(0, 0, 1, 0);
        assertTrue(sync.held(3, 64, 5, 0, 9, LATER));
        sync.blockClicked(3, 64, 5, BlockSync.ACTIVATE_NONE, 9, LATER, 8);
        sync.blockSent(3, 64, 5, 0, 9, LATER + S / 20, 8);
        assertTrue(sync.held(3, 64, 5, 0, 10, LATER + S));
        assertFalse(sync.held(3, 64, 5, STONE_ID, 10, LATER + S));
        assertFalse(sync.held(3, 64, 5, -1, 10, LATER + S));
    }

    @Test
    void heldNeedsTheChunkAsStableDoes() {
        assertFalse(sync.held(3, 64, 5, STONE_ID, 9, LATER));
        sync.chunkLoaded(0, 0, 4, LATER - S);
        harmlessDig(3, 64, 5, 9, LATER, 8);
        assertFalse(sync.held(3, 64, 5, STONE_ID, 9, LATER));
        assertFalse(sync.held(3, 64, 5, STONE_ID, 4, LATER + 2 * S));
        assertTrue(sync.held(3, 64, 5, STONE_ID, 9, LATER + 2 * S));
        // A ghost is never held.
        sync.blockSent(3, 64, 5, 2 << 4, 9, LATER + 1, 8);
        sync.reconcile((x, y, z) -> STONE);
        assertFalse(sync.held(3, 64, 5, STONE_ID, 20, LATER + 9 * S));
    }

    /**
     * A snow layer against a block in water ends two blocks from it on the client ({@code ItemSnow.onItemUse}). A server
     * that refuses it sends the first two back only: the client keeps the layer until that block is sent.
     */
    @Test
    void aRefusedSnowLayerStaysTwoBlocksFromTheClickedOne() {
        int water = 9 << 4;
        int layer = 78 << 4;
        BlockSync.WorldStates pool = (x, y, z) -> y < 64 || x == 3 ? STONE : water;
        sync.chunkLoaded(0, 0, 1, 0);
        sync.snowClicked(3, 64, 5, 5, 7, LATER, 2);
        sync.reconcile(pool);
        assertEquals(water, sync.clientState(5, 64, 5, water, null, 7, LATER + 1, LATER - 1));
        for (long at : new long[] {1, S, 60 * S}) {
            assertEquals(BlockStates.either(layer, water), sync.clientState(5, 64, 5, water, null, 99, LATER + at,
                    LATER + at));
        }
        sync.blockSent(5, 64, 5, water, 100, LATER + 60 * S, 99);
        assertEquals(water, sync.clientState(5, 64, 5, water, null, 101, LATER + 64 * S, LATER + 64 * S));
    }

    /** Where vanilla puts no layer two blocks on, or one that changes no movement, the cell is the world's at once. */
    @Test
    void aSnowLayerIsNotHeldWhereTheClientHasNoneOrItChangesNothing() {
        int water = 9 << 4;
        int layer = 78 << 4;
        int[][] cells = {
            // The clicked block, the one next to it, the one two on, the one below that.
            {STONE, 31 << 4 | 1, water, STONE},
            {STONE, water, 0, STONE},
            {STONE, water, water, 0},
            {STONE, water, water, water},
            {STONE, water, water, 79 << 4},
            {STONE, water, water, 174 << 4},
            {STONE, water, water, 20 << 4},
            {water, water, water, STONE},
            {0, water, water, STONE},
            {layer, water, water, STONE},
        };
        sync.chunkLoaded(0, 0, 1, 0);
        for (int i = 0; i < cells.length; i++) {
            int[] c = cells[i];
            int z = i;
            sync.snowClicked(3, 64, z, 5, 7, LATER, 2);
            for (long at : new long[] {1, S, 60 * S}) {
                sync.reconcile((x, y, zz) -> y < 64 ? c[3] : x == 3 ? c[0] : x == 4 ? c[1] : c[2]);
                assertEquals(c[2], sync.clientState(5, 64, z, c[2], null, 99, LATER + at, LATER + at), "cells " + i);
            }
        }
    }

    /** Snow layers held all over a pool floor do not fill the table, which would leave every block unknown. */
    @Test
    void heldSnowLayersNeverMakeTheOtherBlocksUnknown() {
        int[] floor = {64};
        BlockSync.WorldStates pool = (x, y, z) -> x == 0 || y < floor[0] ? STONE : 9 << 4;
        for (int z = 0; z < 2048; z += 16) {
            sync.chunkLoaded(0, z >> 4, 1, 0);
        }
        long now = LATER;
        for (int i = 0; i < 3 * BlockSync.MAX_BLOCKS; i++) {
            now += S / 100;
            floor[0] = 64 + (i >> 11);
            sync.snowClicked(0, floor[0], i & 2047, 5, 7 + i, now, 6 + i);
            sync.reconcile(pool);
            assertEquals(STONE, sync.clientState(8, 63, 8, STONE, null, 6 + i, now, now));
        }
        assertTrue(sync.trackedBlocks() <= 2 * BlockSync.PRUNE_AT, sync.trackedBlocks() + " blocks");
    }

    /** More clicks than are looked at in a tick hold nothing. */
    @Test
    void aSnowLayerNotLookedAtIsNotHeld() {
        int water = 9 << 4;
        sync.chunkLoaded(0, 0, 1, 0);
        for (int i = 0; i < 40; i++) {
            sync.snowClicked(3, 64, 5, 5, 7, LATER, 2);
        }
        sync.snowClicked(3, 64, 6, 5, 7, LATER, 2);
        sync.reconcile((x, y, z) -> y < 64 || x == 3 ? STONE : water);
        assertEquals(water, sync.clientState(5, 64, 6, water, null, 99, LATER + 1, LATER + 1));
        assertEquals(BlockStates.either(78 << 4, water), sync.clientState(5, 64, 5, water, null, 99, LATER + 1,
                LATER + 1));
    }

    /** {@link BlockSync#clientState} (PredictionA) answers as before whichever way the dig was reported. */
    @Test
    void theHarmlessMarkDoesNotChangeWhatPredictionSees() {
        sync.chunkLoaded(0, 0, 1, 0);
        BlockSync before = new BlockSync();
        before.chunkLoaded(0, 0, 1, 0);
        sync.blockDug(3, 64, 5, false, false, WEB, 7, LATER, 2);
        before.blockDug(3, 64, 5, false, true, WEB, 7, LATER, 2);
        for (int world : new int[]{WEB, 0, STONE}) {
            for (long tick : new long[]{LATER - 1, LATER + 1}) {
                assertEquals(before.clientState(3, 64, 5, world, null, 7, LATER + S, tick),
                        sync.clientState(3, 64, 5, world, null, 7, LATER + S, tick));
            }
        }
        // Another player's change after clicks that set nothing: still the old state until the client handled it.
        sync.blockClicked(4, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 2);
        assertEquals(0, sync.otherChange(4, 64, 5, 0, STONE, LATER + 1, 7, LATER + S));
    }

    /** A plugin opens an iron door or trapdoor on the click, a tick after the server sent the clicked half back shut. */
    @Test
    void anIronDoorAPluginOpensLateIsShutUntilTheChangeIsSent() {
        for (int shut : new int[] {71 << 4 | 1, 167 << 4 | 1}) {
            int open = shut | 4;
            BlockSync sync = new BlockSync();
            sync.chunkLoaded(0, 0, 1, 0);
            sync.blockClicked(3, 64, 5, BlockSync.ACTIVATE_HERE, 7, LATER, 6);
            sync.activationSeen(3, 64, 5, shut);
            assertEquals(shut, sync.clientState(3, 64, 5, open, null, 7, LATER + 1, LATER - 1));
            sync.blockSent(3, 64, 5, shut, 8, LATER + S / 20, 7);
            assertEquals(shut, sync.clientState(3, 64, 5, open, null, 9, LATER + S / 10, LATER + S / 10));
            sync.blockSent(3, 64, 5, open, 10, LATER + S / 10, 9);
            assertEquals(BlockStates.either(shut, open),
                    sync.clientState(3, 64, 5, open, null, 10, LATER + S / 5, LATER + S / 5));
            assertEquals(open, sync.clientState(3, 64, 5, open, null, 11, LATER + S / 5, LATER + S / 5));
        }
    }
}
