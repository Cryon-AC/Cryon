package com.rajozost.anticheat.core.tracking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.movement.PhysicsPlayer;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Blocks around a player change in two packets at a time, and its next tick may have come after none, one or both of
 * them: it is judged by the blocks as they are with any of these, and so is the pose they leave it in.
 */
class TwoChangesTest {

    private static final BlockTable TABLE;
    private static final int STONE = BlockTable.FIRST;
    private static final int CARPET = STONE + 1;
    private static final int SLAB = STONE + 2;
    private static final int[] KINDS = {STONE, CARPET, SLAB, STONE + 3, STONE, CARPET};
    private static final int WIDTH = 7;
    private static final int HEIGHT = 4;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        double[] cube = {0, 0, 0, 1, 1, 1};
        double[] carpet = {0, 0, 0, 1, 0.0625, 1};
        double[] slab = {0, 0, 0, 1, 0.5, 1};
        b.add(cube, cube, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.STURDY * 15);
        b.add(carpet, carpet, 0.6F, 1.0F, 1.0F, 0, 0);
        b.add(slab, slab, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION);
        b.add(cube, cube, 0.98F, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.STURDY * 15);
        TABLE = b.build();
    }

    /** What is there, for the server and for the client. */
    private static final class Blocks implements ClientBlocks.World, BlockStates {
        final int[] cells = new int[WIDTH * WIDTH * HEIGHT];
        final int protocol;

        Blocks(int protocol) {
            this.protocol = protocol;
        }

        @Override
        public int state(int x, int y, int z) {
            return y < 0 || x < 0 || z < 0 || x >= WIDTH || z >= WIDTH ? STONE
                    : y >= HEIGHT ? 0 : cells[index(x, y, z)];
        }

        static int index(int x, int y, int z) {
            return (x * WIDTH + z) * HEIGHT + y;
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
            return state(x, y, z);
        }

        @Override
        public int handled() {
            return -1;
        }

        @Override
        public BlockTable table() {
            return TABLE;
        }

        @Override
        public int protocol() {
            return protocol;
        }
    }

    private static final int[] RELEASES = {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_5, Protocols.V1_21_11,
        Protocols.V26_4};
    private static final int TICKS = 80;

    private final int[] after = new int[WIDTH * WIDTH * HEIGHT];
    private long judged;
    private long missed;
    private long spoofed;
    private long unsure;

    /** The server's blocks, some of them at the player's own place gone. */
    private void build(Blocks server, PlayerPhysics p, Random random) {
        for (int i = 0; i < after.length; i++) {
            server.cells[i] = random.nextInt(7) == 0 ? KINDS[random.nextInt(KINDS.length)] : 0;
        }
        for (int x = (int) (p.x - 0.3D); x <= (int) (p.x + 0.3D); x++) {
            for (int z = (int) (p.z - 0.3D); z <= (int) (p.z + 0.3D); z++) {
                server.cells[Blocks.index(x, 0, z)] = 0;
                server.cells[Blocks.index(x, 1, z)] = 0;
            }
        }
    }

    /** Two packets behind the transaction {@code answered}: the client has none of them yet, the first or both. */
    private void change(ClientBlocks blocks, Blocks server, Blocks shown, int answered, Random random) {
        int[] packet = new int[after.length];
        for (int c = 0; c < after.length; c++) {
            after[c] = random.nextInt(5) > 0 ? server.cells[c]
                    : random.nextInt(5) < 2 ? KINDS[random.nextInt(KINDS.length)] : 0;
            packet[c] = random.nextInt(2);
        }
        int arrived = random.nextInt(3);
        for (int n = 0; n < 2; n++) {
            boolean more = false;
            for (int c = 0; c < after.length; c++) {
                if (packet[c] == n && server.cells[c] != after[c]) {
                    blocks.sent(c / HEIGHT / WIDTH, c % HEIGHT, c / HEIGHT % WIDTH, after[c], answered, more);
                    more = true;
                    server.cells[c] = after[c];
                    shown.cells[c] = n < arrived ? after[c] : shown.cells[c];
                }
            }
        }
    }

    private void walk(int protocol, Random random) {
        Blocks server = new Blocks(protocol);
        Blocks shown = new Blocks(protocol);
        PhysicsPlayer player = new PhysicsPlayer();
        PlayerPhysics p = player.body;
        p.protocol = protocol;
        player.placed(1.0D + 5.0D * random.nextDouble(), 0.0D, 1.0D + 5.0D * random.nextDouble(), 0.0D, 0.0D, 0.0D);
        p.onGround = true;
        build(server, p, random);
        ClientBlocks blocks = new ClientBlocks(TABLE);
        blocks.newWorld();
        blocks.chunk(0, 0, 0);
        ClientWorld seen = new ClientWorld(TABLE, server).of(blocks, protocol);
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        int keys = PhysicsPlayer.FORWARD;
        int unsent = 0;
        for (int i = 0; i < TICKS; i++) {
            System.arraycopy(server.cells, 0, shown.cells, 0, after.length);
            if (i > 5 && random.nextInt(6) == 0) {
                change(blocks, server, shown, 1 + i, random);
            }
            keys = random.nextInt(6) > 0 ? keys
                    : random.nextInt(128) & ~(random.nextInt(3) > 0 ? PhysicsPlayer.BACKWARD : 0);
            t.yaw = random.nextInt(4) == 0 ? random.nextFloat() * 360.0F : t.yaw;
            player.tick(shown, keys, t.yaw, 0.0F);
            if (player.unsure()) {
                // The block it stood on is gone, and what the client then does is not all modelled.
                unsure++;
                return;
            }
            double dx = p.x - t.x;
            double dy = p.y - t.y;
            double dz = p.z - t.z;
            t.exact = i == 0 || dx * dx + dy * dy + dz * dz > Protocols.movementThresholdSquared(protocol)
                    || ++unsent >= 20;
            if (t.exact) {
                unsent = 0;
                t.x = p.x;
                t.y = p.y;
                t.z = p.z;
            }
            t.sneaking = p.sneaking;
            t.sprinting = player.sprinting();
            t.onGround = p.onGround;
            blocks.settle(server, 1 + i, true, Long.MAX_VALUE);
            seen.at(1 + i, i);
            for (int c = 0; c < after.length; c++) {
                seen.state(c / HEIGHT / WIDTH, c % HEIGHT, c / HEIGHT % WIDTH);
            }
            predictor.tick(seen, t);
            judge(predictor, t);
        }
    }

    private void judge(MovementPredictor predictor, ClientTick t) {
        if (predictor.judged()) {
            judged++;
            missed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            spoofed += PredictionChecks.groundSpoof(predictor, t, 0.0D) == PredictionChecks.GROUND_OK ? 0 : 1;
        }
    }

    @Test
    void aClientWithOneOfThemIsNoCheater() {
        for (int seed = 0; seed < 3_000; seed++) {
            walk(RELEASES[seed % RELEASES.length], new Random(seed * 7919L));
        }
        assertEquals("0 missed, 0 on another ground", missed + " missed, " + spoofed + " on another ground");
        assertTrue(judged > 100_000L && unsure < 750L, "judged " + judged + ", unsure " + unsure);
    }
}
