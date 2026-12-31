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
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A slow swimmer far from a modern server, which answers its sprint and its swim some ticks later. The client begins to
 * swim for the one tick after such a word, also where that tick is too short to be sent, and the next word may already be
 * there in the tick after it.
 */
class SwimWordLagTest {

    private static final int TICKS = 3000;
    private static final int SELF = 1;
    /** Release and seed of swimmers that were flagged, and one each of those that leave out less. */
    private static final int[][] SWIMMERS = {
            {Protocols.V1_17_1, 14}, {Protocols.V1_17_1, 32}, {Protocols.V1_17_1, 82}, {Protocols.V1_17_1, 87},
            {Protocols.V1_17_1, 95}, {Protocols.V1_17_1, 117}, {Protocols.V1_18_2, 1}, {Protocols.V1_21_11, 1}};

    private final List<String> failures = new ArrayList<>();
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A) {
            failures.add(v.detail);
        }
    });
    private final PlayerContext ctx = new PlayerContext(new UUID(0, 1), "t");
    /** What the server wrote: the tick it arrives, and a transaction, or its word on the flags or the pose. */
    private final ArrayDeque<int[]> down = new ArrayDeque<>();
    private int last;
    private int hidden;

    /** Water between walls two blocks apart. */
    private static PredictionWorld pool(int protocol) {
        return new PredictionWorld() {
            @Override
            public int state(int x, int y, int z) {
                return y < 0 || Math.floorMod(x, 3) == 0 && Math.floorMod(z, 4) != 0 ? 1 << 4 : y < 40 ? 9 << 4 : 0;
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

    private void swim(int protocol, long seed) {
        PredictionWorld pool = pool(protocol);
        ctx.serverVersion(0L, protocol);
        ctx.clientVersion(0L, protocol);
        ctx.addListeners(checks);
        if (Protocols.sendsTickEnd(protocol)) {
            ctx.clientTickEnd(0L);
        }
        ctx.serverSelfFlags(0L, -1);
        ctx.serverJoinGame(0L, SELF);
        Random r = new Random(seed);
        PlayerPhysics p = new PlayerPhysics();
        p.x = 1.5D;
        p.y = 20.0D;
        p.z = 1.5D;
        double omitted = Protocols.movementThreshold(protocol);
        boolean[] sprinted = new boolean[TICKS + 1];
        boolean sprint = false;
        boolean served = false;
        int flags = 0;
        int id = 0;
        int keys = 1;
        double x = p.x;
        double y = p.y;
        double z = p.z;
        boolean ground = false;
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
                flags = now;
            }
            p.airSprinting = sprint;
            p.turnedSprint = false;
            for (; !down.isEmpty() && down.peek()[0] <= i; down.remove()) {
                int[] w = down.peek();
                if (w[1] != 0) {
                    ctx.clientTransaction(nanos, 0, (short) -(w[1] % 30_000 + 1), true);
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
            sprint = keys == 1 && (sprint ? r.nextInt(20) != 0 : r.nextInt(3) == 0);
            p.sprinting = sprint;
            p.moveSpeed = sprint ? (float) (0.1D * 1.3D) : 0.1F;
            boolean turns = r.nextInt(12) == 0;
            p.yaw += turns ? (float) (r.nextGaussian() * 60.0D) : 0.0F;
            p.pitch = turns ? (float) (r.nextGaussian() * 25.0D) : p.pitch;
            p.tick(pool, keys, 0, false, false);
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

    /** Ticks judged, failed and left out. */
    private static int[] run(int protocol, long seed) {
        SwimWordLagTest t = new SwimWordLagTest();
        t.swim(protocol, seed);
        return new int[] {(int) t.checks.judged(), t.failures.size(), t.hidden};
    }

    @Test
    void theWordsComeOneTickAfterAnother() {
        for (int[] swimmer : SWIMMERS) {
            int[] o = run(swimmer[0], swimmer[1]);
            String name = swimmer[0] + " seed " + swimmer[1];
            assertEquals(0, o[1], name + ": failed of " + o[0]);
            assertTrue(o[0] > TICKS * 0.6D, name + ": judged " + o[0]);
            assertTrue(Protocols.sendsTickEnd(swimmer[0]) || o[2] > 40, name + ": left out " + o[2]);
        }
    }
}
