package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * A client up to 1.18.1 that sets off slowly after a teleport says nothing of its first ticks, in which it opens its
 * wings, a rocket carries it on or the server says that it glides or does not.
 */
class IdleGlideTest {

    private static final int PROTOCOL = Protocols.V1_17_1;
    private static final int ROUNDS = 2000;
    private static final int TICKS = 12;
    private static final double FAR = 100_000.0D;
    private static final BlockStates AIR = new BlockStates() {
        @Override
        public int state(int x, int y, int z) {
            return y < 0 ? 1 << 4 : 0;
        }

        @Override
        public int protocol() {
            return PROTOCOL;
        }
    };

    private final Random r = new Random(5L);
    private final PlayerPhysics client = new PlayerPhysics();
    private final MovementPredictor predictor = new MovementPredictor();
    private final ClientTick t = new ClientTick();
    private final ModernSelf said = new ModernSelf();
    private int unseen;
    private int now;
    private int judged;
    private int hidden;
    private int failed;

    /** {@code words}: the server says that it glides, and that it does not. */
    private void play(boolean words) {
        client.protocol = PROTOCOL;
        client.moveSpeed = 0.1F;
        client.own = new OwnTraits();
        client.own.slowFalling = true;
        t.protocol = PROTOCOL;
        t.exact = true;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        t.own = client.own;
        t.pitch = 80.0F;
        client.pitch = 80.0F;
        for (int round = 0; round < ROUNDS; round++) {
            client.place(0.5D, FAR, 0.5D);
            client.motionX = 0.0D;
            client.motionY = 0.0D;
            client.motionZ = 0.0D;
            t.reset = true;
            t.resetX = client.x;
            t.resetY = client.y;
            t.resetZ = client.z;
            t.resetSentX = client.x;
            t.resetSentY = client.y;
            t.resetSentZ = client.z;
            t.x = Double.NaN;
            unseen = 0;
            boolean glides = words && r.nextBoolean();
            says(glides);
            int opens = words ? -1 : r.nextInt(4);
            int turns = words ? 1 + r.nextInt(3) : -1;
            int keys = r.nextInt(9);
            for (int i = 0; i < TICKS; i++) {
                if (i == turns) {
                    says(!glides);
                }
                tick(keys, i == opens);
            }
        }
    }

    private void says(boolean glides) {
        said.onFlags(glides ? ConnectionEvents.FLAG_GLIDING : 0, now);
        client.body = client.body & ~Body.GLIDES | (glides ? Body.GLIDES : 0);
    }

    private void tick(int keys, boolean opens) {
        now++;
        client.startsGlide = opens;
        client.tick(AIR, InputRun.FORWARD[keys], InputRun.STRAFE[keys], opens, false);
        client.endPose(AIR);
        t.startsGlide |= opens;
        double dx = client.x - t.x;
        double dy = client.y - t.y;
        double dz = client.z - t.z;
        if (dx * dx + dy * dy + dz * dz <= Protocols.movementThresholdSquared(PROTOCOL)) {
            unseen++;
            hidden++;
            client.rockets(t.sureRockets);
            return;
        }
        t.ghosts = unseen;
        unseen = 0;
        t.x = client.x;
        t.y = client.y;
        t.z = client.z;
        t.onGround = client.onGround;
        t.word = said.word.tick(now);
        predictor.tick(AIR, t);
        t.reset = false;
        t.startsGlide = false;
        client.rockets(t.sureRockets);
        if (predictor.judged()) {
            judged++;
            failed += predictor.offset() > predictor.tolerance() ? 1 : 0;
        }
    }

    private void check() {
        assertTrue(judged > ROUNDS * TICKS / 2, "judged " + judged);
        assertTrue(hidden > ROUNDS / 5, "hidden " + hidden);
        assertEquals(0, failed, "of " + judged);
    }

    @Test
    void theServersWordOnTheGlideMayComeAfterATickUnseen() {
        play(true);
        check();
    }

    @Test
    void theWingsMayOpenInATickUnseen() {
        play(false);
        check();
    }

    @Test
    void aRocketCarriesOnWhoOpensTheWingsInATickUnseen() {
        t.sureRockets = 1;
        t.rockets = 1;
        play(false);
        check();
    }
}
