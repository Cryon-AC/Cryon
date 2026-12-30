package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;

import java.util.Random;

import org.junit.jupiter.api.Test;

/** A swimmer that hardly moves in some ticks, which a client up to 1.18.1 says nothing of, whatever keys it held. */
class IdleWaterTest {

    private static final int PROTOCOL = Protocols.V1_17_1;
    private static final int TICKS = 600;
    private static final int SEEDS = 300;
    private static final BlockStates WATER = new BlockStates() {
        @Override
        public int state(int x, int y, int z) {
            return y == 0 ? 1 << 4 : y < 40 ? 9 << 4 : 0;
        }

        @Override
        public int protocol() {
            return PROTOCOL;
        }
    };

    private int judged;
    private int hidden;
    private int failed;

    private void play(int seed) {
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.place(0.5D, 20.0D, 0.5D);
        client.protocol = PROTOCOL;
        client.moveSpeed = 0.1F;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = PROTOCOL;
        t.exact = true;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        t.x = Double.NaN;
        int keys = 0;
        int held = 0;
        int unseen = 0;
        for (int i = 0; i < TICKS; i++) {
            // No hand holds a key for less than two ticks.
            if (++held >= 2 && r.nextInt(4) == 0) {
                keys = r.nextInt(18);
                held = 0;
            }
            client.tick(WATER, InputRun.FORWARD[keys % 9], InputRun.STRAFE[keys % 9], keys >= 9, false);
            client.endPose(WATER);
            double dx = client.x - t.x;
            double dy = client.y - t.y;
            double dz = client.z - t.z;
            if (unseen < 19 && dx * dx + dy * dy + dz * dz <= Protocols.movementThresholdSquared(PROTOCOL)) {
                unseen++;
                hidden++;
                continue;
            }
            t.ghosts = unseen;
            unseen = 0;
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.onGround = client.onGround;
            predictor.tick(WATER, t);
            if (predictor.judged()) {
                judged++;
                failed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
    }

    @Test
    void whoLetsGoOfTheJumpKeyUnseenIsFollowed() {
        for (int seed = 0; seed < SEEDS; seed++) {
            play(seed);
        }
        assertTrue(judged > SEEDS * TICKS / 2, "judged " + judged);
        assertTrue(hidden > SEEDS * TICKS / 40, "hidden " + hidden);
        assertEquals(0, failed, "of " + judged);
    }
}
