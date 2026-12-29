package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** A swimmer whose server says now and then that it does not sprint or stands: its next tick begins so. */
class WordStartsTest {

    private static final int TICKS = 400;
    private static final int[] RELEASES = {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_5, Protocols.V1_21_11};

    /** A deep pool on stone, for a client of {@code protocol}. */
    private static BlockStates pool(int protocol) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return y < 0 ? 1 << 4 : y < 60 ? 9 << 4 : 0;
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
    }

    /** Ticks judged and failed, and those judged right after a word; {@code told}: whether the predictor knows of it. */
    private static int[] run(int protocol, long seed, boolean told) {
        BlockStates w = pool(protocol);
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 8.5D;
        client.y = 30.0D;
        client.z = 8.5D;
        client.moveSpeed = 0.1F;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        t.exact = true;
        t.itemUse = 2;
        ModernSelf said = new ModernSelf();
        boolean sprint = true;
        int judged = 0;
        int failed = 0;
        int words = 0;
        for (int i = 0; i < TICKS; i++) {
            boolean word = i > 20 && r.nextInt(8) == 0;
            t.word = 0;
            if (word) {
                said.onFlags(0, i);
                said.onPose(ConnectionEvents.POSE_STANDING, i);
                client.body &= ~(Body.SWIMS | Body.POSE);
            }
            long before = said.word.tick(i);
            t.word = told ? before : 0;
            client.yaw += (float) (r.nextGaussian() * 10.0D);
            client.pitch = 10.0F * (float) Math.sin(i * 0.1D);
            client.airSprinting = !word && sprint;
            sprint = r.nextInt(20) != 0;
            client.sprinting = sprint;
            client.moveSpeed = sprint ? (float) (0.1D * 1.3D) : 0.1F;
            client.tick(w, 1, 0, false, false);
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = client.yaw;
            t.pitch = client.pitch;
            t.onGround = client.onGround;
            t.sprinting = sprint;
            predictor.tick(w, t);
            if (i > 20 && predictor.judged()) {
                judged++;
                words += word ? 1 : 0;
                failed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
        return new int[] {judged, failed, words};
    }

    @Test
    void aToldSwimmerIsExplained() {
        for (int protocol : RELEASES) {
            int unaware = 0;
            for (long seed = 1; seed <= 4; seed++) {
                int[] o = run(protocol, seed, true);
                String name = protocol + " seed " + seed;
                assertEquals(0, o[1], name + ": failed");
                assertTrue(o[0] > TICKS * 0.8D, name + ": judged " + o[0]);
                assertTrue(o[2] > 20, name + ": words judged " + o[2]);
                unaware += run(protocol, seed, false)[1];
            }
            assertTrue(unaware > 0, protocol + ": the words changed nothing");
        }
    }
}
