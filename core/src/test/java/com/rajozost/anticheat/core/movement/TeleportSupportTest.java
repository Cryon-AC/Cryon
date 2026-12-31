package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A server puts a running player back to where it was a moment ago, or up a little, and leaves it its motion. For the
 * client it still stands on the block that held it ({@code Entity.mainSupportingBlockPos}, 1.20+): the step after it, a
 * jump too, is as slippery as the block in that column.
 */
class TeleportSupportTest {

    private static final int[] RELEASES = {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_5, Protocols.V1_21_11,
        Protocols.V26_4};
    /** Under half a block: the block beneath the player's feet is one of the floor's. */
    private static final double LIFT = 0.45D;
    private static final int ALL_AXES = 7;
    private static final BlockTable TABLE;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        double[] cube = {0, 0, 0, 1, 1, 1};
        for (float friction : new float[] {0.6F, 0.8F, 0.98F, 0.989F}) {
            b.add(cube, cube, friction, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.STURDY * 15);
        }
        TABLE = b.build();
    }

    private int judged;
    private int lifted;
    private int jumped;
    private int missed;

    /** A floor of cells of two by two blocks, each as slippery as one of the four. */
    private static final class Floor implements BlockStates {
        private final int protocol;
        /** By {@code x, y, z}: what it is now instead. */
        private final Map<List<Integer>, Integer> changed = new HashMap<>();

        Floor(int protocol) {
            this.protocol = protocol;
        }

        @Override
        public int state(int x, int y, int z) {
            Integer now = changed.isEmpty() ? null : changed.get(Arrays.asList(x, y, z));
            return now != null ? now : y < 0 ? BlockTable.FIRST + ((x >> 1) + 3 * (z >> 1) & 3) : 0;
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

    private void run(int protocol, Random random) {
        BlockStates w = new Floor(protocol);
        PhysicsPlayer player = new PhysicsPlayer();
        PlayerPhysics p = player.body;
        p.protocol = protocol;
        player.placed(random.nextDouble() * 8.0D, 0.0D, random.nextDouble() * 8.0D, 0.0D, 0.0D, 0.0D);
        p.onGround = true;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        t.exact = true;
        int keys = PhysicsPlayer.FORWARD | PhysicsPlayer.SPRINT;
        for (int i = 0; i < 120; i++) {
            keys = random.nextInt(8) == 0 ? keys ^ PhysicsPlayer.JUMP : keys;
            t.yaw += (float) random.nextGaussian() * 9.0F;
            t.reset = i > 10 && random.nextInt(10) == 0;
            boolean held = p.onGround;
            if (t.reset) {
                t.resetKeeps = ALL_AXES;
                t.resetSentX = p.x;
                t.resetSentY = p.y;
                t.resetSentZ = p.z;
                player.placed(p.x + random.nextDouble() * 2.0D - 1.0D, p.y + random.nextDouble() * LIFT,
                        p.z + random.nextDouble() * 2.0D - 1.0D, p.motionX, p.motionY, p.motionZ);
                t.resetX = p.x;
                t.resetY = p.y;
                t.resetZ = p.z;
            }
            player.tick(w, keys, t.yaw, 0.0F);
            t.x = p.x;
            t.y = p.y;
            t.z = p.z;
            t.sprinting = player.sprinting();
            t.onGround = p.onGround;
            predictor.tick(w, t);
            if (predictor.judged()) {
                judged++;
                lifted += t.reset && held ? 1 : 0;
                jumped += t.reset && held && p.y > t.resetY ? 1 : 0;
                missed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
    }

    /** A block under the box is dug or becomes another: what held the player up is still its column, with what is there. */
    private void undermine(int protocol, Random random) {
        Floor w = new Floor(protocol);
        PhysicsPlayer player = new PhysicsPlayer();
        PlayerPhysics p = player.body;
        p.protocol = protocol;
        player.placed(random.nextDouble() * 8.0D, 0.0D, random.nextDouble() * 8.0D, 0.0D, 0.0D, 0.0D);
        p.onGround = true;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        t.exact = true;
        for (int i = 0; i < 120; i++) {
            t.yaw += (float) random.nextGaussian() * 9.0F;
            boolean change = i > 10 && p.onGround && random.nextInt(4) == 0;
            if (change) {
                w.changed.put(Arrays.asList(PlayerPhysics.floor(p.x + random.nextDouble() * 0.6D - 0.3D),
                        PlayerPhysics.floor(p.y - 0.5D), PlayerPhysics.floor(p.z + random.nextDouble() * 0.6D - 0.3D)),
                        random.nextBoolean() ? 0 : BlockTable.FIRST + random.nextInt(4));
            }
            player.tick(w, random.nextInt(8) == 0 ? 0 : PhysicsPlayer.FORWARD, t.yaw, 0.0F);
            t.x = p.x;
            t.y = p.y;
            t.z = p.z;
            t.sprinting = player.sprinting();
            t.onGround = p.onGround;
            predictor.tick(w, t);
            if (predictor.judged()) {
                judged++;
                lifted += change ? 1 : 0;
                missed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
    }

    @Test
    void aBlockThatGoesUnderItsFeetIsWhatItStoodOn() {
        for (int seed = 0; seed < 200; seed++) {
            undermine(RELEASES[seed % RELEASES.length], new Random(seed * 7919L));
        }
        assertEquals(0, missed, "of " + judged);
        assertTrue(judged > 15_000 && lifted > 1000, judged + " " + lifted);
    }

    @Test
    void whatHeldThePlayerUpDoesForOneMoreStep() {
        for (int seed = 0; seed < 200; seed++) {
            run(RELEASES[seed % RELEASES.length], new Random(seed * 7919L));
        }
        assertEquals(0, missed, "of " + judged);
        assertTrue(judged > 20_000 && lifted > 400 && jumped > 80, judged + " " + lifted + " " + jumped);
    }
}
