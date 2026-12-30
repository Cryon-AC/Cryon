package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** An effect that changes how a player falls comes and goes, in a tick that the server is not sure of. */
class ChangingTraitsTest {

    private static final int TICKS = 400;

    private int judged;
    private int failed;

    private void fall(long seed, boolean cheats) {
        Random r = new Random(seed);
        BlockStates air = new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return y < 0 ? 1 << 4 : 0;
            }

            @Override
            public int protocol() {
                return Protocols.V1_21_11;
            }
        };
        PlayerPhysics client = new PlayerPhysics();
        client.x = 8.5D;
        client.y = 4000.0D;
        client.z = 8.5D;
        client.moveSpeed = 0.1F;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = Protocols.V1_21_11;
        t.exact = true;
        t.itemUse = 2;
        judged = 0;
        failed = 0;
        OwnTraits had = new OwnTraits();
        OwnTraits has = had;
        for (int i = 0; i < TICKS; i++) {
            had = has;
            boolean comes = i > 10 && r.nextInt(12) == 0;
            if (comes) {
                has = new OwnTraits();
                has.levitation = r.nextInt(3) == 0 ? 1 + r.nextInt(3) : 0;
                has.slowFalling = r.nextInt(3) == 0;
            }
            // It came right before this tick or after it.
            client.own = comes && r.nextBoolean() ? had : has;
            if (comes) {
                t.own = new OwnTraits();
                t.own.levitation = had.levitation;
                t.own.slowFalling = had.slowFalling;
                t.own.changing = true;
            } else {
                t.own = has;
            }
            t.noJudge = comes;
            if (cheats && i % 20 == 0) {
                client.motionY = 0.0D;
            }
            client.tick(air, 1, 0, false, false);
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.onGround = client.onGround;
            predictor.tick(air, t);
            if (i > 5 && predictor.judged()) {
                judged++;
                failed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
    }

    @Test
    void anHonestFallIsJudgedAndExplained() {
        for (long seed = 1; seed <= 8; seed++) {
            fall(seed, false);
            assertEquals(0, failed, "seed " + seed);
            assertTrue(judged > TICKS * 0.6D, "seed " + seed + ": judged " + judged);
        }
    }

    @Test
    void aFallThatStopsIsNot() {
        fall(1L, true);
        assertTrue(failed > 5, "failed " + failed);
    }
}
