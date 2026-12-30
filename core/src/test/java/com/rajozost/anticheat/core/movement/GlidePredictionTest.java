package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** A player that glides, burns rockets, throws itself with a trident and runs into others while it spins. */
class GlidePredictionTest {

    private static final int TICKS = 300;
    private static final int[] RELEASES = {Protocols.V1_21, Protocols.V1_21_4, Protocols.V1_21_5, Protocols.V1_21_11};
    private static final int RIPTIDE = 2;

    /** What the player does that the server's facts do not cover. */
    private enum Cheat { NONE, LEVEL, FAST, BOOST, THROW }

    /** The predictor against a client that flies through the air by the game's own rules. */
    private static final class Flight {
        private final PlayerPhysics client = new PlayerPhysics();
        private final MovementPredictor predictor = new MovementPredictor();
        private final ClientTick t = new ClientTick();
        private final Random r;
        private final BlockStates air;
        private final Cheat cheat;
        private int rockets;
        private boolean sprints;
        private boolean elytra = true;
        private boolean unseen;
        private int judged;
        private int failed;

        Flight(int protocol, long seed, Cheat cheat) {
            this.cheat = cheat;
            r = new Random(seed);
            air = new BlockStates() {
                @Override
                public int state(int x, int y, int z) {
                    return y < 0 ? 1 << 4 : 0;
                }

                @Override
                public int protocol() {
                    return protocol;
                }
            };
            client.x = 8.5D;
            client.y = 4000.0D;
            client.z = 8.5D;
            client.moveSpeed = 0.1F;
            t.protocol = protocol;
            t.exact = true;
            t.itemUse = 2;
        }

        Flight run() {
            for (int i = 0; i < TICKS; i++) {
                tick(i);
            }
            return this;
        }

        private void tick(int i) {
            t.startsGlide = i == 10 && elytra;
            client.startsGlide = t.startsGlide;
            t.riptide = 0;
            client.yaw += (float) (r.nextGaussian() * 10.0D);
            client.pitch = 40.0F * (float) Math.sin(i * 0.1D);
            boolean throwsItself = i > 20 && r.nextInt(30) == 0;
            t.rain = cheat != Cheat.THROW;
            if (throwsItself) {
                t.riptide = RIPTIDE;
                client.riptide(air, SpecialMotion.riptideStrength(t.protocol, RIPTIDE));
            }
            t.otherRiptide = t.riptide;
            cheats(i);
            t.noJudge = unseen && i > 20 && (throwsItself || r.nextInt(6) == 0);
            if (t.noJudge) {
                // Hard enough with a throw to end where none would have led.
                double push = throwsItself ? 1.5D : 0.2D;
                client.motionX += r.nextGaussian() * push;
                client.motionY += r.nextGaussian() * push;
                client.motionZ += r.nextGaussian() * push;
            }
            client.airSprinting = sprints;
            sprints ^= r.nextInt(20) == 0;
            client.sprinting = sprints;
            client.tick(air, 1, 0, false, false);
            rebound();
            rockets();
            sent();
            predictor.tick(air, t);
            if (i > 20 && predictor.judged()) {
                judged++;
                failed += predictor.offset() > predictor.tolerance() || predictor.broken() != null ? 1 : 0;
            }
        }

        private void cheats(int i) {
            if (i <= 20) {
                return;
            }
            if (cheat == Cheat.LEVEL) {
                client.motionY = Math.max(client.motionY, 0.0D);
            } else if (cheat == Cheat.FAST) {
                client.motionX *= 1.001D;
                client.motionZ *= 1.001D;
            } else if (cheat == Cheat.BOOST && i % 20 == 0) {
                client.rockets(rockets + 1);
            }
        }

        /** The server knows of each rocket, but not whether the client has it yet. */
        private void rockets() {
            boolean comes = rockets < 3 && r.nextInt(20) == 0;
            boolean there = comes && r.nextBoolean();
            if (!comes && rockets > 0 && r.nextInt(20) == 0) {
                rockets--;
            }
            t.sureRockets = rockets;
            t.rockets = rockets + (comes ? 1 : 0);
            client.rockets(there ? t.rockets : t.sureRockets);
            rockets = t.rockets;
        }

        /** Somebody is near now and then, whom it may have hit or not, as a sprinter with a charged weapon or not. */
        private void rebound() {
            t.passed = client.spin > 0 && r.nextInt(15) == 0;
            t.stopJudged = false;
            if (t.passed && r.nextBoolean()) {
                if (sprints && r.nextBoolean()) {
                    client.motionX *= 0.6D;
                    client.motionZ *= 0.6D;
                    sprints = false;
                    t.stopJudged = true; // it tells the server, with the forward key still down
                }
                client.motionX *= -0.2D;
                client.motionY *= -0.2D;
                client.motionZ *= -0.2D;
                client.spin = 0;
            } else if (client.spin > 0) {
                client.spin--;
            }
        }

        private void sent() {
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = client.yaw;
            t.pitch = client.pitch;
            t.onGround = client.onGround;
            t.sprinting = sprints;
            t.nextStop = true;
        }
    }

    @Test
    void aFlightByTheRulesIsExplained() {
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 6; seed++) {
                Flight flight = new Flight(protocol, seed, Cheat.NONE).run();
                String name = protocol + " seed " + seed;
                assertEquals(0, flight.failed, name + ": failed");
                assertTrue(flight.judged > TICKS * 0.7D, name + ": judged " + flight.judged);
            }
        }
    }

    @Test
    void aThrowIntoSomebodyEndsASprint() {
        for (long seed = 1; seed <= 12; seed++) {
            thrown(seed, false, 0.7D);
        }
    }

    /** What pushed it is not known, so its motion is learned again, also while it is thrown into somebody. */
    @Test
    void aThrowIsFollowedWhileItsMotionIsLearned() {
        for (long seed = 1; seed <= 12; seed++) {
            thrown(seed, true, 0.3D);
        }
    }

    /** One that is thrown and never glides. */
    private static void thrown(long seed, boolean unseen, double judged) {
        Flight flight = new Flight(Protocols.V1_21_11, seed, Cheat.NONE);
        flight.elytra = false;
        flight.unseen = unseen;
        flight.run();
        assertEquals(0, flight.failed, "seed " + seed + ": failed");
        assertTrue(flight.judged > TICKS * judged, "seed " + seed + ": judged " + flight.judged);
    }

    @Test
    void anyOtherIsNot() {
        for (int protocol : RELEASES) {
            for (Cheat cheat : Cheat.values()) {
                if (cheat != Cheat.NONE) {
                    int failed = new Flight(protocol, 1L, cheat).run().failed;
                    assertTrue(failed > 0, protocol + " " + cheat + ": not seen");
                }
            }
        }
    }
}
