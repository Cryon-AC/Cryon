package com.rajozost.anticheat.core.check.blockhit;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BlockHitA on hand-written block, hold and burst sequences. */
class BlockHitChecksTest {

    private static final long MS = 1_000_000L;
    private static final int SELF = 1;
    private static final int TARGET = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final BlockHitChecks checks = new BlockHitChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;
    private short nextId = -1;
    private final List<long[]> pending = new ArrayList<>();

    BlockHitChecksTest() {
        ctx.addItemUseListener(checks);
        ctx.addFlagListener(checks);
        ctx.addMotionListener(checks);
        ctx.addTransactionListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(0, SELF);
        ctx.serverSpawnPlayer(0, TARGET, 80, 64 * 32, 16);
        for (int i = 0; i < 20; i++) {
            tick(true);
        }
    }

    /** One server tick: a transaction; then the client's tick (answers on time when {@code live}). */
    private void tick(boolean live) {
        ctx.serverTransaction(t, 0, nextId, false);
        pending.add(new long[]{nextId--, t});
        if (live) {
            flush(t + 10 * MS);
            ctx.clientFlying(t + 10 * MS, true, 0.5, 64, 0.5, true, 0F, 0F, true);
        }
        t += 50 * MS;
    }

    private void flush(long at) {
        for (long[] p : pending) {
            ctx.clientTransaction(at, 0, (short) p[0], true);
        }
        pending.clear();
    }

    private void block() {
        ctx.traceItemUse(t, ConnectionEvents.USE_BLOCK);
        ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    private void hit() {
        ctx.serverEntityVelocity(t, SELF, 1000, 3000, 0);
    }

    /** Blocks, holds its packets for 6 ticks while being hit, then releases and attacks in the burst. */
    private void heldBlockHit(boolean releaseAndAttack) {
        heldBlock(releaseAndAttack, true);
    }

    private void heldBlock(boolean releaseAndAttack, boolean isHit) {
        block();
        tick(true);
        for (int i = 0; i < 6; i++) {
            if (i == 2 && isHit) {
                hit();
            }
            tick(false);
        }
        flush(t);
        if (releaseAndAttack) {
            ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 0F, true);
            ctx.clientSwing(t);
            ctx.clientAttack(t, TARGET);
        } else {
            ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 0F, true);
        }
        for (int i = 0; i < 5; i++) {
            tick(true);
        }
        if (!releaseAndAttack) {
            ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            tick(true);
        }
    }

    @Test
    void heldBlocksThroughHitsAreConfirmed() {
        heldBlockHit(true);
        heldBlockHit(true);
        heldBlockHit(true);
        assertEquals(3, checks.failures(), raised.toString());
        assertTrue(raised.get(2).confirmed);
    }

    /** A line that stalls all the time stalls through a hit in a block too: as many silences that were none, no flag. */
    @Test
    void heldBlocksAmongAsManyOtherSilencesProveNothing() {
        for (int i = 0; i < 12; i++) {
            heldBlockHit(false);
            heldBlockHit(true);
        }
        assertEquals(12, checks.episodes());
        assertEquals(0, checks.failures(), raised.toString());
    }

    @Test
    void oneLagSpikeDoesNotExcuseTheHeldBlocksAfterIt() {
        heldBlockHit(false);
        for (int i = 0; i < 6; i++) {
            heldBlockHit(true);
        }
        assertTrue(raised.stream().anyMatch(v -> v.confirmed), raised.toString());
    }

    /** The opponent hits when it likes: a held block without a hit is no episode, and excuses none. */
    @Test
    void heldBlocksThatNobodyHitsDoNotExcuseTheOthers() {
        for (int i = 0; i < 4; i++) {
            heldBlock(true, false);
            heldBlock(true, false);
            heldBlock(true, true);
        }
        assertEquals(4, checks.episodes());
        assertEquals(4, checks.failures(), raised.toString());
        assertTrue(raised.get(3).confirmed);
    }

    @Test
    void lagSpikeWithoutReleaseAndAttackPasses() {
        for (int i = 0; i < 5; i++) {
            heldBlockHit(false);
        }
        assertEquals(0, checks.failures(), raised.toString());
    }

    @Test
    void vanillaBlockHittingPasses() {
        for (int i = 0; i < 50; i++) {
            ctx.clientSwing(t);
            ctx.clientAttack(t, TARGET);
            block();
            tick(true);
            hit();
            tick(true);
            ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            tick(true);
        }
        assertEquals(0, checks.failures(), raised.toString());
    }
}
