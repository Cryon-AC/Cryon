package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/**
 * 1.9+: a key tapped with a sprint or a sneak that began and ended in ticks without a packet, then nothing held until
 * the position a client sends every 20 ticks. The sprint and the sneak have packets of their own.
 */
class IdleTapTest {

    private int protocol = Protocols.V1_14_4;
    private final BlockStates floor = new BlockStates() {
        @Override
        public int state(int x, int y, int z) {
            return y == 0 ? 1 << 4 : 0;
        }

        @Override
        public int protocol() {
            return protocol;
        }
    };

    private final PlayerPhysics client = new PlayerPhysics();
    private final MovementPredictor predictor = new MovementPredictor();
    private final ClientTick t = new ClientTick();
    private float speed = 0.1F;

    private void move(int forward, int strafe, boolean sprint, boolean sneak) {
        client.airSprinting = client.sprinting;
        client.crouched = client.sneaking;
        client.sprinting = sprint;
        client.sneaking = sneak;
        client.moveSpeed = sprint ? (float) (speed * 1.3D) : speed;
        client.tick(floor, forward, strafe, false, false);
        client.endPose(floor);
    }

    private void sent(int hidden) {
        t.protocol = protocol;
        t.exact = true;
        t.ghosts = hidden;
        t.x = client.x;
        t.y = client.y;
        t.z = client.z;
        t.onGround = client.onGround;
        t.walkSpeed = t.effectAlt ? 0.1F : speed;
        t.sprintSpeed = (float) (t.walkSpeed * 1.3D);
        t.altWalkSpeed = speed;
        t.altSprintSpeed = (float) (speed * 1.3D);
        predictor.tick(floor, t);
    }

    private boolean near() {
        double dx = client.x - t.x;
        double dz = client.z - t.z;
        return dx * dx + dz * dz < 9.0E-4D;
    }

    /**
     * Walks for {@code walked} ticks, holds other keys for {@code held} ticks, stands for {@code still} ticks. False if
     * a tick before the last one went so far that the client sent it.
     */
    private boolean tap(int walked, boolean sprint, boolean sneak, int keys, int held, int still) {
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.onGround = true;
        for (int i = 0; i < walked; i++) {
            move(-1, 1, false, false);
            sent(0);
        }
        assertTrue(predictor.strict());
        for (int i = 0; i < held + still; i++) {
            if (i > 0 && !near()) {
                return false;
            }
            move(i < held ? keys / 3 - 1 : 0, i < held ? keys % 3 - 1 : 0, i < held && sprint, i < held && sneak);
        }
        t.ghostSprintEither = sprint;
        t.ghostSneakEither = sneak;
        sent(held + still - 1);
        assertTrue(predictor.judged());
        assertEquals(0.0D, predictor.offset(), predictor.tolerance(), "walked " + walked + " keys " + keys + " held "
                + held + " still " + still + (sprint ? " sprint" : "") + (sneak ? " sneak" : ""));
        return true;
    }

    /**
     * Walks, then holds other keys for {@code held} ticks, of which only the last is sent. The server's new speed comes
     * with the last one, or with the first and it is not known whether it came.
     */
    private boolean faster(int walked, int keys, int held, boolean first) {
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.onGround = true;
        for (int i = 0; i < walked; i++) {
            move(-1, 1, false, false);
            sent(0);
        }
        for (int i = 0; i < held; i++) {
            if (i > 0 && !near()) {
                return false;
            }
            speed = first || i == held - 1 ? 0.12F : speed;
            move(keys / 3 - 1, keys % 3 - 1, false, false);
        }
        t.effectAlt = first;
        sent(held - 1);
        assertTrue(predictor.judged());
        assertEquals(0.0D, predictor.offset(), predictor.tolerance(),
                "walked " + walked + " keys " + keys + " held " + held + (first ? " from the first" : ""));
        return true;
    }

    @Test
    void theSpeedChangesBetweenTwoPackets() {
        for (boolean first : new boolean[] {false, true}) {
            int hidden = 0;
            for (int walked = 4; walked < 16; walked++) {
                for (int keys = 0; keys < 9; keys++) {
                    for (int held = 2; held < 4; held++) {
                        hidden += new IdleTapTest().faster(walked, keys, held, first) ? 1 : 0;
                    }
                }
            }
            assertTrue(hidden > 5, "hidden " + hidden);
        }
    }

    private static int taps(int protocol, boolean sprint, boolean sneak) {
        int hidden = 0;
        for (int walked = 4; walked < 16; walked++) {
            for (int keys = sprint ? 6 : 0; keys < 9; keys++) {
                for (int held = 1; held < 4; held++) {
                    for (int still = 1; still < 19; still += 5) {
                        IdleTapTest run = new IdleTapTest();
                        run.protocol = protocol;
                        hidden += run.tap(walked, sprint, sneak, keys, held, still) ? 1 : 0;
                    }
                }
            }
        }
        return hidden;
    }

    @Test
    void aSprintTappedBetweenTwoPackets() {
        assertTrue(taps(Protocols.V1_14_4, true, false) > 20);
    }

    @Test
    void aSneakTappedBetweenTwoPackets() {
        // Up to 1.14.4 the key slows its own tick, too, which then brakes too little to go unseen.
        assertTrue(taps(Protocols.V1_15, false, true) > 20);
    }

    @Test
    void aKeyTappedBetweenTwoPackets() {
        assertTrue(taps(Protocols.V1_14_4, false, false) > 20);
    }
}
