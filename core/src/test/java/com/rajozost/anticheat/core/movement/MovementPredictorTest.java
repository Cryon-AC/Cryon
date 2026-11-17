package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A simulated 1.8.9 client (PlayerPhysics with random keys, look, sprint, sneak, item use, hits, velocity and Fast
 * Math) sends its positions as the client does, omitting moves under 0.03; the predictor must explain every judged
 * tick, and must see speed, fly and step cheats.
 */
class MovementPredictorTest {

    /** A walled arena with random obstacles: slabs, stairs, fences, cobweb, ice, soul sand, water, snow. */
    static final class Arena implements BlockStates {
        static final int SIZE = 24;
        final int[] cells = new int[SIZE * SIZE * 8];

        Arena(long seed) {
            Random r = new Random(seed);
            for (int x = 0; x < SIZE; x++) {
                for (int z = 0; z < SIZE; z++) {
                    boolean wall = x == 0 || z == 0 || x == SIZE - 1 || z == SIZE - 1;
                    set(x, 0, z, 1 << 4);
                    if (wall) {
                        for (int y = 1; y < 8; y++) {
                            set(x, y, z, 1 << 4);
                        }
                        continue;
                    }
                    if (x >= 10 && x <= 13 && z >= 10 && z <= 13) {
                        continue; // a clear spot to start on
                    }
                    double p = r.nextDouble();
                    if (p < 0.04) {
                        set(x, 1, z, 1 << 4);
                        if (r.nextBoolean()) {
                            set(x, 2, z, 1 << 4);
                        }
                    } else if (p < 0.08) {
                        set(x, 1, z, 44 << 4 | (r.nextInt(4) == 0 ? 8 : 0));
                    } else if (p < 0.10) {
                        set(x, 1, z, 53 << 4 | r.nextInt(8));
                    } else if (p < 0.11) {
                        set(x, 1, z, 85 << 4);
                    } else if (p < 0.115) {
                        set(x, 1, z, 30 << 4);
                    } else if (p < 0.13) {
                        set(x, 0, z, 79 << 4);
                    } else if (p < 0.14) {
                        set(x, 0, z, 88 << 4);
                    } else if (p < 0.15) {
                        set(x, 0, z, 9 << 4);
                    } else if (p < 0.16) {
                        set(x, 1, z, 78 << 4 | r.nextInt(3));
                    } else if (p < 0.17) {
                        set(x, 3, z, 1 << 4); // a low ceiling
                    }
                }
            }
        }

        void set(int x, int y, int z, int s) {
            cells[(y * SIZE + z) * SIZE + x] = s;
        }

        @Override
        public int state(int x, int y, int z) {
            if (x < 0 || z < 0 || x >= SIZE || z >= SIZE || y < 0) {
                return 1 << 4;
            }
            if (y >= 8) {
                return 0;
            }
            return cells[(y * SIZE + z) * SIZE + x];
        }
    }

    static long DEBUG = 40;

    enum Cheat { NONE, SPEED, FLY, STEP, STRAFE }

    static final class Outcome {
        long judged;
        long strict;
        long sims;
        double maxStrict;
        long failed;
        double maxLegit;
    }

    static Outcome run(long seed, int ticks, Cheat cheat) {
        Random r = new Random(seed);
        Arena w = new Arena(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.fastMath = seed % 3 == 0;
        client.x = 12.0;
        client.y = 1.0;
        client.z = 12.0;
        client.onGround = true;
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        double sentX = Double.NaN;
        double sentY = 0;
        double sentZ = 0;
        int sinceSent = 0;
        int forward = 0;
        int strafe = 0;
        boolean jump = false;
        boolean item = false;
        boolean prevItem = false;
        float yaw = 0;
        boolean sneak = false;
        boolean prevSneakSent = false;
        double vx = 0;
        double vy = 0;
        double vz = 0;
        int velocityState = 0; // 0 none, 1 sent (maybe), 2 applied
        int velocityDelay = 0;
        Outcome out = new Outcome();
        for (int i = 0; i < ticks; i++) {
            if (r.nextInt(8) == 0) {
                forward = r.nextInt(3) - 1;
                strafe = r.nextInt(3) - 1;
            }
            if (r.nextInt(10) == 0) {
                jump = r.nextInt(3) == 0;
            }
            if (r.nextInt(30) == 0) {
                sneak = !sneak;
            }
            if (r.nextInt(25) == 0) {
                item = !item;
            }
            yaw += (float) (r.nextGaussian() * 15.0);
            boolean sprint = forward > 0 && !sneak && !item && r.nextInt(20) != 0;
            int attacks = r.nextInt(25) == 0 ? 1 : 0;
            t.unknown = false;
            t.reset = false;
            t.noJudge = false;
            t.velocity = 0;
            t.velocityAdds = false;
            // Knockback: sent, then applied by the client one to three ticks later.
            if (velocityState == 0 && r.nextInt(60) == 0) {
                velocityState = 1;
                vx = r.nextGaussian() * 0.4;
                vy = 0.36;
                vz = r.nextGaussian() * 0.4;
                velocityDelay = 1 + r.nextInt(3);
            }
            boolean applyNow = false;
            if (velocityState == 1) {
                velocityDelay--;
                if (velocityDelay <= 0) {
                    applyNow = true;
                    velocityState = 0;
                }
                // The server cannot tell the exact tick: either before this tick or forced once acked past it.
                t.velocity = velocityDelay < 0 ? 2 : 1;
                t.velX = vx;
                t.velY = vy;
                t.velZ = vz;
            }
            if (applyNow) {
                client.motionX = vx;
                client.motionY = vy;
                client.motionZ = vz;
                t.velocity = 1;
            }
            if (attacks > 0 && client.sprinting) {
                client.motionX *= 0.6;
                client.motionZ *= 0.6;
            }
            client.yaw = yaw;
            client.sprinting = sprint;
            client.sneaking = sneak;
            client.moveSpeed = sprint ? (float) (0.1D * 1.3D) : 0.1F;
            client.jumpTicks = 0;
            double bx = client.x;
            double bz = client.z;
            client.tick(w, forward, strafe, jump, item);
            if (client.uncertain) {
                t.noJudge = true;
            }
            switch (cheat) {
                case SPEED:
                    if (client.onGround) {
                        client.x = bx + (client.x - bx) * 1.15;
                        client.z = bz + (client.z - bz) * 1.15;
                    }
                    break;
                case FLY:
                    if (!client.onGround && client.motionY < 0) {
                        client.motionY = 0.0;
                    }
                    break;
                case STEP:
                    if (client.collidedHorizontally && client.onGround && w.state(PlayerPhysics.floor(client.x),
                            PlayerPhysics.floor(client.y) + 2, PlayerPhysics.floor(client.z)) == 0) {
                        client.y += 1.0;
                    }
                    break;
                case STRAFE:
                    if (!client.onGround) {
                        double h = Math.hypot(client.motionX, client.motionZ);
                        double a = Math.toRadians(yaw + 90 + r.nextInt(4) * 90);
                        client.motionX = Math.cos(a) * h;
                        client.motionZ = Math.sin(a) * h;
                    }
                    break;
                default:
                    break;
            }
            // EntityPlayerSP.onUpdateWalkingPlayer: position only after a move over 0.03 or every 20 ticks.
            sinceSent++;
            double dx = client.x - sentX;
            double dy = client.y - sentY;
            double dz = client.z - sentZ;
            boolean exact = Double.isNaN(sentX) || dx * dx + dy * dy + dz * dz > 9.0E-4D || sinceSent >= 20;
            if (exact) {
                sentX = client.x;
                sentY = client.y;
                sentZ = client.z;
                sinceSent = 0;
            }
            t.exact = exact;
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = yaw;
            t.onGround = client.onGround;
            t.sprinting = sprint;
            t.sneaking = sneak;
            t.itemUse = item != prevItem ? 2 : item ? 1 : 0;
            prevItem = item;
            t.attacks = attacks;
            predictor.tick(w, t);
            if (predictor.judged()) {
                out.judged++;
                if (predictor.offset() > predictor.tolerance()) {
                    out.failed++;
                    if (cheat == Cheat.NONE) {
                        System.out.println("FAIL seed " + seed + " tick " + i + " off " + predictor.offset() + " tol "
                                + predictor.tolerance() + " pred " + predictor.predictedX() + "," + predictor.predictedY()
                                + "," + predictor.predictedZ() + " real " + client.x + "," + client.y + "," + client.z
                                + " keys " + forward + "/" + strafe + " j " + jump + " item " + item + " sneak " + sneak
                                + " sprint " + sprint + " vel " + t.velocity + " apply " + applyNow + " att " + attacks
                                + " ground " + client.onGround + " chose " + predictor.forward() + "/" + predictor.strafe()
                                + " j " + predictor.jumped() + " web " + client.inWeb + " water " + client.inWater);
                    }
                } else {
                    out.maxLegit = Math.max(out.maxLegit, predictor.offset());
                }
                if (predictor.strict()) {
                    out.strict++;
                    if (predictor.offset() <= predictor.tolerance()) {
                        out.maxStrict = Math.max(out.maxStrict, predictor.offset());
                    }
                }
            }
            prevSneakSent = sneak;
            out.sims = predictor.simulations();
            if (DEBUG == seed && i >= 258 && i <= 268) {
                PlayerPhysics st = predictor.state();
                System.out.println("DBG " + i + " exact " + exact + " c.m " + client.motionX + "," + client.motionY + ","
                        + client.motionZ + " p.m " + st.motionX + "," + st.motionY + "," + st.motionZ + " c.g "
                        + client.onGround + " p.g " + st.onGround + " judged " + predictor.judged() + " tol "
                        + predictor.tolerance() + " keys " + forward + "/" + strafe + " chose " + predictor.forward()
                        + "/" + predictor.strafe() + " j " + jump + "/" + predictor.jumped() + " y " + client.y + " pos "
                        + client.x + "," + client.z + " cu " + client.uncertain + " " + client.inWater + st.inWater);
            }
        }
        return out;
    }

    @Test
    void legitClientIsAlwaysExplained() {
        long judged = 0;
        long strict = 0;
        long sims = 0;
        double max = 0;
        double maxStrict = 0;
        for (long seed = 1; seed <= 40; seed++) {
            Outcome o = run(seed, 3000, Cheat.NONE);
            assertEquals(0, o.failed, "seed " + seed);
            judged += o.judged;
            strict += o.strict;
            sims += o.sims;
            max = Math.max(max, o.maxLegit);
            maxStrict = Math.max(maxStrict, o.maxStrict);
        }
        System.out.println("legit judged " + judged + " strict " + strict + " max offset " + max + " max strict "
                + maxStrict + " simulations/tick " + sims / (40.0 * 3000));
        assertTrue(judged > 40 * 3000 / 3, "judged " + judged);
    }

    @Test
    void cheatsAreSeen() {
        for (Cheat c : new Cheat[] {Cheat.SPEED, Cheat.FLY, Cheat.STEP, Cheat.STRAFE}) {
            long failed = 0;
            long judged = 0;
            for (long seed = 1; seed <= 10; seed++) {
                Outcome o = run(seed, 3000, c);
                failed += o.failed;
                judged += o.judged;
            }
            System.out.println(c + " failed " + failed + " of " + judged);
            assertTrue(failed > 20, c + " failed " + failed);
        }
    }
}
