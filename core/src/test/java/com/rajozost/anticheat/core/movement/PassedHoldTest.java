package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A client among cobwebs that something pushes unseen: what its next move is held by is what it touched on its own way
 * there, from 1.21.2 also a web it only passed, and a teleport takes it along.
 */
class PassedHoldTest {

    private static final int TICKS = 3000;
    private static final int[] RELEASES = {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_5,
            Protocols.V1_21_11, Protocols.V26_4};

    /** Cobwebs here and there on stone. */
    private static BlockStates webs(int protocol, long seed) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                long at = x * 73_856_093L ^ y * 19_349_663L ^ z * 83_492_791L ^ seed;
                return y < 0 ? 1 << 4 : y < 3 && (at * 0x9E3779B97F4A7C15L >>> 60) < 3 ? 30 << 4 : 0;
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
    }

    /** Ticks judged and failed. */
    private static int[] run(int protocol, long seed) {
        BlockStates w = webs(protocol, seed);
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 8.5D;
        client.y = 4.0D;
        client.z = 8.5D;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        t.exact = true;
        int judged = 0;
        int failed = 0;
        for (int i = 0; i < TICKS; i++) {
            t.noJudge = i > 20 && r.nextInt(6) == 0;
            if (t.noJudge) {
                client.motionX += r.nextGaussian() * 0.2D;
                client.motionZ += r.nextGaussian() * 0.2D;
            }
            t.reset = i > 20 && r.nextInt(25) == 0;
            t.resetKeeps = 7;
            if (t.reset) {
                predictor.forget();
                client.place(client.x + r.nextGaussian(), 3.5D, client.z + r.nextGaussian());
                client.motionX = r.nextGaussian() * 0.3D;
                client.motionZ = r.nextGaussian() * 0.3D;
                t.resetX = client.x;
                t.resetY = client.y;
                t.resetZ = client.z;
            }
            client.yaw += (float) (r.nextGaussian() * 20.0D);
            boolean jump = r.nextInt(5) == 0;
            client.tick(w, 1, 0, jump, false);
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = client.yaw;
            t.onGround = client.onGround;
            predictor.tick(w, t);
            if (i > 20 && predictor.judged()) {
                judged++;
                failed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
        return new int[] {judged, failed};
    }

    @Test
    void whatItPassedHoldsItOn() {
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 4; seed++) {
                int[] o = run(protocol, seed);
                String name = protocol + " seed " + seed;
                assertEquals(0, o[1], name + ": failed of " + o[0]);
                assertTrue(o[0] > TICKS * 0.6D, name + ": judged " + o[0]);
            }
        }
    }
}
