package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A player that stands on a bed or slime bounces a little every tick, and a client that skips idle ticks does not tell
 * how many went by. A server that lifts it then and leaves it its motion lets it fall with any of them.
 */
class TeleportOnBedTest {

    private static final int[] RELEASES = {Protocols.V1_14, Protocols.V1_20, Protocols.V1_20_5, Protocols.V1_21};
    private static final int KEEP_ALL = 7;
    private static final BlockTable TABLE;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        double[] cube = {0, 0, 0, 1, 1, 1};
        int solid = BlockTable.MOTION | BlockTable.STURDY * 15;
        b.add(cube, cube, 0.6F, 1.0F, 1.0F, 0, solid | BlockTable.Builder.kind(BlockTable.BED));
        b.add(cube, cube, 0.8F, 1.0F, 1.0F, 0, solid | BlockTable.Builder.kind(BlockTable.SLIME));
        TABLE = b.build();
    }

    private int judged;
    private int missed;

    private static BlockStates floor(int protocol, int block) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return y < 0 ? BlockTable.FIRST + block : 0;
            }

            @Override
            public BlockTable table() {
                return TABLE;
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
    }

    private void lift(int protocol, int block, int hidden, Random random) {
        BlockStates w = floor(protocol, block);
        PhysicsPlayer player = new PhysicsPlayer();
        PlayerPhysics p = player.body;
        p.protocol = protocol;
        player.placed(0.5D, 0.0D, 0.5D, 0.0D, 0.0D, 0.0D);
        p.onGround = true;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        t.exact = true;
        for (int i = 0; i < 20; i++) {
            // It stops, and holds the shift key for a while, which keeps it from bouncing.
            step(w, player, predictor, t, i < 6 ? PhysicsPlayer.FORWARD : i < 14 ? PhysicsPlayer.SHIFT : 0);
        }
        for (int i = 0; i < hidden; i++) {
            player.tick(w, 0, t.yaw, 0.0F);
        }
        t.ghosts = hidden + 1;
        t.reset = true;
        t.resetKeeps = KEEP_ALL;
        t.resetSentX = p.x;
        t.resetSentY = p.y;
        t.resetSentZ = p.z;
        player.placed(p.x, p.y + 0.5D + random.nextDouble(), p.z, p.motionX, p.motionY, p.motionZ);
        t.resetX = p.x;
        t.resetY = p.y;
        t.resetZ = p.z;
        for (int i = 0; i < 30; i++) {
            step(w, player, predictor, t, 0);
            t.reset = false;
            t.ghosts = 0;
        }
    }

    private void step(BlockStates w, PhysicsPlayer player, MovementPredictor predictor, ClientTick t, int keys) {
        player.tick(w, keys, t.yaw, 0.0F);
        PlayerPhysics p = player.body;
        t.x = p.x;
        t.y = p.y;
        t.z = p.z;
        t.sneaking = (keys & PhysicsPlayer.SHIFT) != 0;
        t.onGround = p.onGround;
        predictor.tick(w, t);
        if (predictor.judged()) {
            judged++;
            missed += predictor.offset() > predictor.tolerance() ? 1 : 0;
        }
    }

    @Test
    void anyOfItsBouncesMayBeTheOneItKeeps() {
        for (int protocol : RELEASES) {
            for (int block = 0; block < 2; block++) {
                for (int hidden = 0; hidden < 19; hidden++) {
                    lift(protocol, block, hidden, new Random(31L * protocol + hidden));
                }
            }
        }
        assertEquals(0, missed, "of " + judged);
        assertTrue(judged > 5_000, "" + judged);
    }
}
