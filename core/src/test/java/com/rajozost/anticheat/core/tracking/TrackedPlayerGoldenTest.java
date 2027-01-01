package com.rajozost.anticheat.core.tracking;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the entity model bit for bit: random spawns, moves, near and far teleports, lag, frozen downlinks (degraded
 * tracking), coarse ticks and destroys are fed to several entities sharing one {@link Generation}, and
 * every value a check can read (branches, radii, flags, fresh views) is folded into one fingerprint. A pure
 * performance change must keep it; a deliberate change of the model writes the new value here.
 */
class TrackedPlayerGoldenTest {

    /**
     * Fingerprint of the model as of 2026-12-21: 2026-12-20's (fresh views that coarsen instead of giving up, review)
     * where a teleport near only some of the positions a merged branch stands for splits it instead of losing tracking,
     * a branch whose every position stays at such a teleport keeps its radius, and a full generation is compacted
     * (merge groups, then branches with the same update count) before tracking is lost. Degraded ticks in these
     * scenarios: 111317 before, 3684 after. Then merged balls became the smallest ball holding both (the centre moves)
     * instead of growing around the first member.
     * 2027-01-01: lost tracking starts over as soon as the client has processed what was lost, and is {@code degraded}
     * until its balls are small (3044 such ticks). Until a scenario loses tracking, every value is as before.
     */
    private static final long EXPECTED = 0xbe6a21c191b43805L;

    private static final double[] FRESH = new double[4 * 64];

    @Test
    void modelIsUnchanged() {
        long fingerprint = 17L;
        long degradedTicks = 0;
        int maxBranches = 0;
        for (int scenario = 0; scenario < 600; scenario++) {
            Random r = new Random(scenario * 7919L + 13L);
            int entities = 1 + r.nextInt(4);
            TrackedPlayer[] players = new TrackedPlayer[entities];
            Generation shared = new Generation();
            boolean useShared = r.nextBoolean();
            long seq = r.nextInt(5);
            int[] fx = new int[entities];
            int[] fy = new int[entities];
            int[] fz = new int[entities];
            for (int e = 0; e < entities; e++) {
                int mob = r.nextInt(4) == 0 ? 50 + r.nextInt(5) : -1;
                // Sometimes near the origin, so signs change and magnitudes are small.
                int base = r.nextInt(3) == 0 ? 0 : r.nextInt(2_000_000) - 1_000_000;
                fx[e] = base + r.nextInt(64) - 32;
                fy[e] = 64 * 32 + r.nextInt(64);
                fz[e] = base + r.nextInt(64) - 32;
                players[e] = new TrackedPlayer(e, mob, fx[e], fy[e], fz[e], seq);
            }
            int ticks = 50 + r.nextInt(400);
            double latency = r.nextDouble() * 6;
            double jitter = r.nextDouble() * (r.nextBoolean() ? 0.5 : 3);
            int pattern = r.nextInt(5);
            long acked = 0;
            double[] arrive = new double[ticks * 4 + 20];
            int nextArrival = (int) seq + 1;
            int freezeUntil = -1;
            for (int t = 0; t < ticks; t++) {
                int transactions = pattern == 4 ? 1 + r.nextInt(3) : 1;
                for (int q = 0; q < transactions; q++) {
                    seq++;
                    arrive[(int) seq] = t + latency + r.nextDouble() * jitter + (t < freezeUntil ? freezeUntil - t : 0);
                    for (int e = 0; e < entities; e++) {
                        int moves = r.nextInt(10) == 0 ? r.nextInt(4) : (pattern == 1 && r.nextBoolean() ? 0 : 1);
                        for (int m = 0; m < moves; m++) {
                            if (r.nextInt(30) == 0) {
                                boolean near = r.nextBoolean();
                                fx[e] += near ? r.nextInt(3) - 1 : r.nextInt(400) - 200;
                                fy[e] += near ? r.nextInt(3) - 1 : r.nextInt(40) - 20;
                                fz[e] += near ? r.nextInt(3) - 1 : r.nextInt(400) - 200;
                                players[e].onTeleport(fx[e], fy[e], fz[e], seq);
                            } else {
                                int speed = pattern == 2 ? 30 : 9;
                                int dx = r.nextInt(2 * speed + 1) - speed;
                                int dy = r.nextInt(5) == 0 ? r.nextInt(9) - 4 : 0;
                                int dz = r.nextInt(2 * speed + 1) - speed;
                                if (r.nextInt(8) == 0) {
                                    dx = 0;
                                    dy = 0;
                                    dz = 0;
                                }
                                fx[e] += dx;
                                fy[e] += dy;
                                fz[e] += dz;
                                players[e].onRelativeMove(dx, dy, dz, seq);
                            }
                        }
                    }
                }
                if (pattern == 3 && r.nextInt(60) == 0) {
                    freezeUntil = t + 5 + r.nextInt(300);
                }
                double now = t + 0.5 + (r.nextDouble() - 0.5) * 0.2;
                while (nextArrival <= seq && arrive[nextArrival] <= now) {
                    acked = Math.max(acked, nextArrival);
                    nextArrival++;
                }
                if (r.nextInt(50) == 0 && nextArrival <= seq) {
                    acked = nextArrival++;
                }
                int clientTicks = r.nextInt(12) == 0 ? 0 : (r.nextInt(12) == 0 ? 2 : 1);
                for (int c = 0; c < clientTicks; c++) {
                    for (int e = 0; e < entities; e++) {
                        boolean coarse = r.nextInt(6) == 0;
                        if (useShared) {
                            players[e].tick(acked, coarse, shared, false);
                        } else {
                            players[e].tick(acked, coarse);
                        }
                        fingerprint = fold(fingerprint, players[e], r, seq);
                        degradedTicks += players[e].degraded() ? 1 : 0;
                        maxBranches = Math.max(maxBranches, players[e].branchCount());
                    }
                }
                if (r.nextInt(200) == 0) {
                    int e = r.nextInt(entities);
                    players[e].onDestroy(seq);
                    fingerprint = fingerprint * 31L + (players[e].removableAt(acked) ? 1 : 0);
                }
            }
        }
        // The scenarios reach every corner: the branch limit and lost tracking.
        assertEquals(TrackedPlayer.MAX_BRANCHES, maxBranches);
        assertTrue(degradedTicks > 0);
        assertEquals(EXPECTED, fingerprint, String.format("fingerprint %016x", fingerprint));
    }

    private static long fold(long f, TrackedPlayer p, Random r, long sent) {
        f = f * 31L + p.branchCount();
        for (int i = 0; i < p.branchCount(); i++) {
            f = f * 31L + Double.doubleToRawLongBits(p.branchX(i));
            f = f * 31L + Double.doubleToRawLongBits(p.branchY(i));
            f = f * 31L + Double.doubleToRawLongBits(p.branchZ(i));
            f = f * 31L + Double.doubleToRawLongBits(p.branchRadius(i));
        }
        f = f * 31L + (p.degraded() ? 1 : 0) + (p.lowResolution() ? 2 : 0);
        f = f * 31L + Double.doubleToRawLongBits(p.maxRadius());
        f = f * 31L + p.pendingUpdates();
        long freshSeq = sent - r.nextInt(6);
        long oldSeq = freshSeq - r.nextInt(8);
        boolean withBranches = r.nextBoolean();
        int n = p.freshView(freshSeq, oldSeq, withBranches, FRESH, 3 + r.nextInt(60));
        f = f * 31L + n;
        for (int i = 0; i < 4 * n; i++) {
            f = f * 31L + Double.doubleToRawLongBits(FRESH[i]);
        }
        return f;
    }
}
