package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Review 2026-12-21: a target's reconstruction must not lose its branches to a legit client however its downlink
 * jitters. The server brackets every entity burst with transactions (one at the tick's start, one after the burst), and a
 * 1.8.9 client answers them at the start of the frame that handles them, so each update can only have been applied in
 * the few ticks between its two answers. At the cap, a branch merges into the nearest one with the same target and step
 * (a larger radius), so only far more distinct targets than a client's lag can make lose the reconstruction.
 */
class LegitLagBranchesTest {

    private static final int TARGET = 7;
    private static final long MS = 1_000_000L;

    @Test
    void aMovingTargetNeverDegradesForAJitteringClient() {
        for (long seed = 1; seed <= 8; seed++) {
            run(seed);
        }
    }

    private static void run(long seed) {
        Random random = new Random(seed);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.serverJoinGame(0, 1);
        ctx.serverPlayerPosLook(0, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(1, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        // Downlink: what the client handles at a frame, in wire order; uplink delay fixed (it only shifts the reads).
        // Each packet is {arrival ms, transaction id}.
        List<long[]> downlink = new ArrayList<>();
        short nextId = -1;
        ctx.serverSpawnPlayer(2 * MS, TARGET, (int) (3.5 * 32), 64 * 32, 16);
        long lastArrival = 0;
        long frameMs = 7 + random.nextInt(20);
        long nextFrame = 10;
        long nextTick = 50 + random.nextInt(50);
        int maxBranches = 0;
        for (int s = 1; s <= 1200; s++) {
            long now = s * 50L;
            // The client's frames and ticks up to this server tick.
            while (nextFrame < now) {
                for (int i = 0; i < downlink.size(); i++) {
                    long[] p = downlink.get(i);
                    if (p[0] <= nextFrame) {
                        ctx.clientTransaction(nextFrame * MS, 0, (short) p[1], true);
                        downlink.remove(i--);
                    }
                }
                while (nextTick <= nextFrame) {
                    ctx.clientFlying(nextFrame * MS, true, 0.5, 64, 0.5, true, -90F, 0F, true);
                    nextTick += 50;
                    TrackedPlayer target = ctx.entities().get(TARGET);
                    assertFalse(target.degraded(), "seed " + seed + " server tick " + s);
                    maxBranches = Math.max(maxBranches, target.branchCount());
                }
                nextFrame += frameMs;
                if (random.nextInt(40) == 0) {
                    frameMs = 7 + random.nextInt(40);
                }
            }
            // One server tick: transaction, the target's move (running, turning at random), transaction.
            long delay = 20 + random.nextInt(random.nextInt(10) == 0 ? 400 : 120);
            long arrival = Math.max(lastArrival, now + delay);
            lastArrival = arrival;
            short a = nextId--;
            ctx.serverTransaction(now * MS, 0, a, false);
            downlink.add(new long[]{arrival, a});
            ctx.serverEntityRelativeMove(now * MS, TARGET, random.nextInt(19) - 9, random.nextInt(3) - 1,
                    random.nextInt(19) - 9, true);
            short b = nextId--;
            ctx.serverTransaction(now * MS, 0, b, false);
            // A burst split over segments: the second answer comes frames later.
            if (random.nextInt(3) == 0) {
                arrival += random.nextInt(60);
                lastArrival = arrival;
            }
            downlink.add(new long[]{arrival, b});
        }
        // Not vacuous: the split bursts leave the model unsure which tick applied an update.
        assertTrue(maxBranches > 1, "seed " + seed + ": " + maxBranches + " branches");
    }
}
