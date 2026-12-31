package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A slow swimmer far from a modern server, which answers its sprint and its swim some ticks later. The client begins to
 * swim for the one tick after such a word, also where that tick is too short to be sent, and the next word may already be
 * there in the tick after it. And a walker on land, whose own sprint speed the server's takes the place of.
 */
class SwimWordLagTest {

    private static final int TICKS = 3000;
    private static final int SELF = 1;
    /** Release and seed of swimmers that were flagged, and one each of those that leave out less. */
    private static final int[][] SWIMMERS = {
            {Protocols.V1_17_1, 14}, {Protocols.V1_17_1, 32}, {Protocols.V1_17_1, 82}, {Protocols.V1_17_1, 87},
            {Protocols.V1_17_1, 95}, {Protocols.V1_17_1, 117}, {Protocols.V1_18_2, 1}, {Protocols.V1_21_11, 1}};
    /**
     * The same of walkers: the server's sprint speed came after a stop in a tick left out (31, 40), or the item went up
     * or down between two of those.
     */
    private static final int[][] WALKERS = {
            {Protocols.V1_17_1, -31}, {Protocols.V1_17_1, -40}, {Protocols.V1_17_1, -8}, {Protocols.V1_17_1, -10},
            {Protocols.V1_17_1, -16}, {Protocols.V1_18_2, -1}, {Protocols.V1_21_11, -1}};

    private final List<String> failures = new ArrayList<>();
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A) {
            failures.add(v.detail);
        }
    });
    private final PlayerContext ctx = new PlayerContext(new UUID(0, 1), "t");
    /**
     * What the server wrote: the tick it arrives, and a transaction, or its word on the flags, the pose (-1) or the
     * sprint's speed (-2).
     */
    private final ArrayDeque<int[]> down = new ArrayDeque<>();
    private int last;
    private int hidden;

    /** {@code depth} blocks of water between walls two blocks apart; 0: an open floor. */
    private static PredictionWorld pool(int protocol, int depth) {
        return new PredictionWorld() {
            @Override
            public int state(int x, int y, int z) {
                boolean wall = depth > 0 && Math.floorMod(x, 3) == 0 && Math.floorMod(z, 4) != 0;
                return y < 0 || wall ? 1 << 4 : y < depth ? 9 << 4 : 0;
            }

            @Override
            public void at(long ackedSequence) {
            }

            @Override
            public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
                return true;
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
    }

    private void writes(int arrives, int transaction, int flags, int pose) {
        last = Math.max(last, arrives);
        down.add(new int[] {last, transaction, flags, pose});
    }

    private void play(int protocol, long seed, int depth) {
        PredictionWorld pool = pool(protocol, depth);
        ctx.serverVersion(0L, protocol);
        ctx.clientVersion(0L, protocol);
        ctx.addListeners(checks);
        if (Protocols.sendsTickEnd(protocol)) {
            ctx.clientTickEnd(0L);
        }
        ctx.serverSelfFlags(0L, -1);
        ctx.serverJoinGame(0L, SELF);
        Random r = new Random(seed);
        Random split = new Random(-seed);
        PlayerPhysics p = new PlayerPhysics();
        p.x = 1.5D;
        p.y = depth / 2;
        p.z = 1.5D;
        double omitted = Protocols.movementThreshold(protocol);
        boolean[] sprinted = new boolean[TICKS + 1];
        boolean sprint = false;
        boolean fast = false;
        boolean served = false;
        int flags = 0;
        int id = 0;
        int keys = 1;
        double x = p.x;
        double y = p.y;
        double z = p.z;
        boolean ground = false;
        boolean uses = false;
        int left = 0;
        int up = 1 + r.nextInt(3);
        long nanos = 1_000_000_000L;
        for (int i = 0; i < TICKS; i++) {
            nanos += 50_000_000L;
            checks.drain(pool);
            // The server's tick: it follows the client's sprint a trip later, and tells what changed.
            boolean told = i >= up && sprinted[i - up];
            served = told && (served ? p.inWater : (p.body & Body.EYES_WET) != 0);
            int now = (told ? 8 : 0) | (served ? 16 : 0);
            int late = i + 1 + r.nextInt(4);
            ctx.serverTransaction(nanos, 0, (short) -(++id % 30_000 + 1), false);
            writes(late, id, 0, 0);
            if (now != flags) {
                ctx.serverSelfFlags(nanos, now);
                writes(late, 0, now, 0);
                if (((now ^ flags) & 16) != 0) {
                    int pose = served ? ConnectionEvents.POSE_SWIMMING : ConnectionEvents.POSE_STANDING;
                    ctx.serverEntityPose(nanos, SELF, pose);
                    writes(late, 0, -1, served ? Body.SWIMMING : Body.STANDING);
                }
                if (((now ^ flags) & 8) != 0) {
                    int n = told ? 1 : 0;
                    ctx.serverMovementSpeed(nanos, ClientSpeed.DEFAULT_BASE,
                            Arrays.copyOf(new long[] {ClientSpeed.SPRINT.getMostSignificantBits()}, n),
                            Arrays.copyOf(new long[] {ClientSpeed.SPRINT.getLeastSignificantBits()}, n),
                            Arrays.copyOf(new double[] {0.3F}, n), Arrays.copyOf(new int[] {2}, n));
                    // Now and then the client's tick begins between the two packets.
                    writes(late + (depth == 0 && split.nextInt(4) == 0 ? 1 : 0), 0, -2, n);
                }
                flags = now;
            }
            p.airSprinting = sprint;
            p.turnedSprint = false;
            for (; !down.isEmpty() && down.peek()[0] <= i; down.remove()) {
                int[] w = down.peek();
                if (w[1] != 0) {
                    ctx.clientTransaction(nanos, 0, (short) -(w[1] % 30_000 + 1), true);
                } else if (w[2] == -2) {
                    fast = w[3] == 1;
                } else if (w[2] < 0) {
                    p.body = p.body & ~Body.POSE | w[3];
                } else {
                    p.body = p.body & ~Body.SWIMS | ((w[2] & 16) != 0 ? Body.SWIMS : 0);
                    p.airSprinting = (w[2] & 8) != 0;
                    p.turnedSprint = p.airSprinting != sprint;
                }
            }
            keys = r.nextInt(8) == 0 ? r.nextInt(3) == 0 ? r.nextInt(2) - 1 : 1 : keys;
            boolean before = sprint;
            sprint = keys == 1 && (sprint ? depth == 0 || r.nextInt(20) != 0 : r.nextInt(3) == 0);
            p.sprinting = sprint;
            // setSprinting: its own modifier, in the place of the server's.
            fast = sprint != p.airSprinting ? sprint : fast;
            p.moveSpeed = fast ? (float) (ClientSpeed.DEFAULT_BASE * (1.0D + (double) 0.3F)) : 0.1F;
            boolean turns = r.nextInt(12) == 0;
            uses = depth == 0 && r.nextInt(10) == 0 != uses;
            p.yaw += turns ? (float) (r.nextGaussian() * 60.0D) : 0.0F;
            p.pitch = turns ? (float) (r.nextGaussian() * 25.0D) : p.pitch;
            p.tick(pool, keys, 0, false, uses);
            p.poses.endPose(pool);
            nanos += 1_000L;
            if (sprint != before) {
                ctx.clientEntityAction(nanos, sprint ? ConnectionEvents.ACTION_START_SPRINTING
                        : ConnectionEvents.ACTION_STOP_SPRINTING);
            }
            sprinted[i] = sprint;
            double dx = p.x - x;
            double dy = p.y - y;
            double dz = p.z - z;
            boolean moves = i == 0 || ++left >= 20 || dx * dx + dy * dy + dz * dz > omitted * omitted;
            if (moves) {
                x = p.x;
                y = p.y;
                z = p.z;
                left = 0;
            }
            if (moves || turns || p.onGround != ground || Protocols.sendsTickEnd(protocol)) {
                ground = p.onGround;
                ctx.clientFlying(nanos, moves, p.x, p.y, p.z, turns, p.yaw, p.pitch, p.onGround);
            } else {
                hidden++;
            }
            if (Protocols.sendsTickEnd(protocol)) {
                ctx.clientTickDone(nanos + 1L);
            }
        }
    }

    /** Ticks judged, failed and left out by a swimmer, or by a walker who uses an item now and then (seeds below 0). */
    private static int[] run(int protocol, long seed) {
        SwimWordLagTest t = new SwimWordLagTest();
        t.play(protocol, Math.abs(seed), seed < 0 ? 0 : 40);
        return new int[] {(int) t.checks.judged(), t.failures.size(), t.hidden};
    }

    @Test
    void theWordsComeOneTickAfterAnother() {
        judge(SWIMMERS);
    }

    @Test
    void aWalkerTurnsAroundWithAnItemInUseInTicksItLeavesOut() {
        judge(WALKERS);
    }

    private static void judge(int[][] players) {
        for (int[] player : players) {
            int[] o = run(player[0], player[1]);
            String name = player[0] + " seed " + player[1];
            assertEquals(0, o[1], name + ": failed of " + o[0]);
            assertTrue(o[0] > TICKS * 0.6D, name + ": judged " + o[0]);
            assertTrue(Protocols.sendsTickEnd(player[0]) || o[2] > 40, name + ": left out " + o[2]);
        }
    }
}
