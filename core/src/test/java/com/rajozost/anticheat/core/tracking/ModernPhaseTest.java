package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.sim.ModernMover;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase on a modern server: a 1.21.11 client walks, falls, digs and builds among blocks that the server changes as well,
 * with its own collision code and over a real network's delays, and the checks see only its packets and what
 * {@link ClientBlocks} makes of the server's.
 */
class ModernPhaseTest {

    private static final int SELF = 1;
    private static final CheckType[] TYPES = {CheckType.PHASE_A, CheckType.PHASE_B, CheckType.PHASE_C,
        CheckType.PHASE_D};

    @Test
    void whatTheClientsOwnMovementDoesNeverFails() {
        long judged = 0;
        long back = 0;
        for (int seed = 0; seed < 300; seed++) {
            Walk w = new Walk(seed, Cheat.NONE);
            w.run(1200);
            assertEquals(new ArrayList<>(), w.flags, "seed " + seed);
            judged += w.checks.judged();
            back += w.back;
        }
        assertTrue(judged > 100_000, "judged " + judged);
        assertTrue(back > 100, "went back " + back);
    }

    @Test
    void aStepThroughWhatStopsThePlayerFails() {
        for (Cheat cheat : new Cheat[] {Cheat.THROUGH_WALLS, Cheat.THROUGH_FLOORS}) {
            int cheated = 0;
            int caught = 0;
            for (int seed = 0; seed < 300; seed++) {
                Walk w = new Walk(seed, cheat);
                w.run(400);
                cheated += w.cheated;
                caught += w.cheated > 0 && !w.flags.isEmpty() ? 1 : 0;
            }
            assertTrue(cheated > 200 && caught > 0.85 * cheated, cheat + ": " + caught + " of " + cheated);
        }
    }

    enum Cheat {
        NONE,
        /** Walks on once as if the block ahead were not there. */
        THROUGH_WALLS,
        /** Falls on once, by one to three blocks. */
        THROUGH_FLOORS
    }

    /** The player among the blocks. */
    static class Walk extends BlocksPlay {
        final List<String> flags = new ArrayList<>();
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "walk");
        final PhaseChecks checks = new PhaseChecks(CheckConfig::defaults, v -> flags.add(now + " " + v.check + " "
                + v.detail));
        final ClientWorld lane = new ClientWorld(TABLE, this).of(blocks, Protocols.V1_21_11);
        final ModernMover mover = new ModernMover(this::clientBoxes);
        final Cheat cheat;
        /** Tick -> what its flying packet says. */
        final Map<Long, double[]> packets = new HashMap<>();
        /** Cell -> where the player stood when the client began to keep the server's state of it. */
        final Map<Integer, double[]> stood = new HashMap<>();
        double sentX = Double.NaN;
        double sentY;
        double sentZ;
        int reminder;
        int teleports;
        /** The first teleport did. */
        boolean arrived;
        int back;
        int cheated;

        Walk(int seed, Cheat cheat) {
            super(seed);
            this.cheat = cheat;
            ctx.serverVersion(0, Protocols.V1_21_11);
            ctx.clientVersion(0, Protocols.V1_21_11);
            ctx.serverJoinGame(0, SELF);
            ctx.serverGameMode(0, ConnectionEvents.GAME_MODE_SURVIVAL);
            ctx.addTickListener(checks);
            blocks.chunk(X >> 4, 0, 0);
            blocks.chunk(X + W >> 4, 0, 0);
            if (seed % 5 == 3) {
                scale(random.nextBoolean() ? 0.5F : 1.4F, random.nextBoolean() ? 1.0F : 0.6F);
            }
            teleport();
        }

        // The blocks.

        @Override
        int first(int i) {
            return y(i) == Y || random.nextInt(6) == 0 ? some() : 0;
        }

        @Override
        int pick() {
            return random.nextInt(3) > 0 ? 0 : some();
        }

        private int some() {
            int r = random.nextInt(8);
            return r < 2 ? FENCE : r == 2 ? SLAB : r == 3 ? VINE + 1 + random.nextInt(3) : STONE + random.nextInt(3);
        }

        /** Stone below and on every side, nothing above. */
        @Override
        int around(int x, int y, int z) {
            return y < Y || x < X || x >= X + W || z < z(0) || z >= z(0) + W ? STONE : 0;
        }

        /** The stone at z 0 and up. */
        @Override
        boolean besides(int chunkZ) {
            return chunkZ == 0;
        }

        // The server.

        @Override
        void serverTick() {
            // Without its chunk the client falls: ClientLevel.hasChunk is always true.
            if (chunksBack() || random.nextInt(300) == 0) {
                teleport();
            }
            if (random.nextInt(1000) == 0) {
                scale(random.nextInt(3) == 0 ? 0.5F + random.nextFloat() : 1.0F, random.nextInt(3) == 0 ? 1.0F : 0.6F);
            }
        }

        private void teleport() {
            double x = X + 0.5 + random.nextInt(W);
            double y = Y + H + random.nextInt(3);
            double z = z(0) + 0.5 + random.nextInt(W);
            int id = ++teleports;
            toClient(() -> ctx.serverTeleport(nanos(), id, x, y, z, 0, 0, 0, 0F, 0F, 0), () -> {
                mover.place(x, y, z);
                arrived = true;
                toServer(() -> {
                    ctx.clientTeleportConfirm(nanos(), id);
                    ctx.clientFlying(nanos(), true, x, y, z, true, 0F, 0F, false);
                });
            });
        }

        private void scale(float scale, float step) {
            toClient(() -> {
                ctx.serverEntityAttribute(nanos(), SELF, ConnectionEvents.ATTRIBUTE_SCALE, scale);
                ctx.serverEntityAttribute(nanos(), SELF, ConnectionEvents.ATTRIBUTE_STEP_HEIGHT, step);
            }, () -> {
                mover.scale = scale;
                mover.stepHeight = step;
            });
        }

        private long nanos() {
            return now * 1000L;
        }

        @Override
        void transactionWritten(long sequence) {
            ctx.serverTransaction(nanos(), 0, id(sequence), false);
            assertEquals(sequence, ctx.latency().sentSequence());
        }

        @Override
        void transactionAnswered(long sequence, long nanos) {
            ctx.clientTransaction(nanos, 0, id(sequence), true);
            assertEquals(sequence, ctx.latency().ackedSequence());
        }

        private static short id(long sequence) {
            return (short) -(1 + sequence % 30000);
        }

        @Override
        void acted(long nanos) {
            blocks.stands(ctx.self().x(), ctx.self().y(), ctx.self().z());
        }

        @Override
        void ticked(long tick, long nanos) {
            double[] p = packets.remove(tick);
            if (p != null) {
                ctx.clientFlying(nanos, p[0] != 0, p[1], p[2], p[3], tick % 3 != 0, (float) p[4] + tick % 2, 0F,
                        p[5] != 0);
            }
        }

        @Override
        void judged() {
            checks.drain(lane, lane, false);
        }

        // The client.

        /** Often a block in the player's way. */
        @Override
        int aims() {
            int x = (int) Math.floor(mover.x + (random.nextInt(3) - 1) * 0.6D);
            int y = (int) Math.floor(mover.y - 0.5D + random.nextInt(3));
            int z = (int) Math.floor(mover.z + (random.nextInt(3) - 1) * 0.6D);
            return random.nextInt(4) == 0 || outside(x, y, z) ? super.aims() : index(x, y, z);
        }

        @Override
        boolean stops(int i, int state) {
            return state != 0 && mover.collides(x(i), y(i), z(i), TABLE.boxes(state));
        }

        @Override
        void keeps(int i) {
            stood.put(i, new double[] {mover.x, mover.y, mover.z});
        }

        /** {@code ClientLevel.syncBlockState}. */
        @Override
        void restored(int i) {
            double[] at = stood.get(i);
            if (mover.collides(x(i), y(i), z(i))) {
                back++;
                mover.x = at[0];
                mover.y = at[1];
                mover.z = at[2];
            }
        }

        @Override
        void moves(long tick) {
            if (!arrived) {
                return;
            }
            mover.wander(random);
            if (cheated == 0 && tick > 200) {
                if (cheat == Cheat.THROUGH_WALLS && mover.clip(0.3D + random.nextDouble())) {
                    cheated++;
                } else if (cheat == Cheat.THROUGH_FLOORS && mover.onGround) {
                    mover.y -= 1 + random.nextInt(3);
                    cheated++;
                }
            }
            double dx = mover.x - sentX;
            double dy = mover.y - sentY;
            double dz = mover.z - sentZ;
            boolean send = !(dx * dx + dy * dy + dz * dz <= 2.0E-4D * 2.0E-4D) || ++reminder >= 20;
            if (send) {
                sentX = mover.x;
                sentY = mover.y;
                sentZ = mover.z;
                reminder = 0;
            }
            packets.put(tick, new double[] {send ? 1 : 0, sentX, sentY, sentZ, mover.yaw, mover.onGround ? 1 : 0});
        }
    }
}
