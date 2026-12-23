package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a single tick of the prediction may cost, and that what it saves costs no verdict. */
class WorstTickTest {

    private static final int[] PROTOCOLS = {5, Protocols.V1_8, 340, 767};
    /** Slabs, stone, ice, stairs, fences, cobwebs, ladders, water, soul sand and slime between open cells. */
    private static final int[] ROUGH = {0, 0, 44, 1, 79, 0, 53, 85, 0, 30, 0, 65, 0, 9, 88, 0, 165, 0};
    /** With a block the server does not know. */
    private static final int[] UNSURE = {0, 0, 44, 1, 79, 0, 53, 85, 0, 30, 0, 65, 0, 9, 88, 0, 165, 0, -1};

    private int reads;

    /**
     * A client beside steps, walls and ice that leaves positions out and then moves farther than it can, with 0, 1 and
     * 8 knockbacks it may have taken: the worst tick, not the mean (several such players share one server tick).
     */
    @Test
    void theWorstTickStaysUnderTheCap() {
        int[] ids = {0, 0, 44, 1, 79, 0, 53, 85, 0, 30};
        for (int protocol : PROTOCOLS) {
            BlockStates rough = world(protocol, ids, 1, true);
            for (int pending : new int[]{0, 1, 1 + MovementPredictor.MAX_VELOCITY_ALTS}) {
                int worst = 0;
                for (int seed = 0; seed < 4; seed++) {
                    worst = Math.max(worst, worst(rough, protocol, pending, seed));
                }
                // The input that reaches the cap is played to its end, and the chosen one is followed after it.
                assertTrue(worst <= 1.15D * MovementPredictor.MAX_READS,
                        worst + " block reads in one tick, protocol " + protocol + ", " + pending + " knockbacks");
            }
        }
    }

    private int worst(BlockStates world, int protocol, int pending, int seed) {
        Random r = new Random(seed);
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        t.protocol = protocol;
        double x = 11.5 + 0.2 * r.nextGaussian();
        double z = 12.5 + 0.2 * r.nextGaussian();
        int worst = 0;
        for (int i = 0; i < 500; i++) {
            t.exact = i % 3 == 0;
            if (t.exact) {
                x += (r.nextBoolean() ? 1 : -1) * (0.15 + 0.2 * r.nextDouble());
                z += (r.nextBoolean() ? 1 : -1) * (0.15 + 0.2 * r.nextDouble());
                t.x = x;
                t.y = 1.0;
                t.z = z;
            }
            t.itemUse = 2;
            t.speedEither = true;
            t.onGround = true;
            knockbacks(t, r, pending);
            reads = 0;
            predictor.tick(world, t);
            worst = Math.max(worst, reads);
        }
        return worst;
    }

    /**
     * What a client can add by itself, eight hits a tick (each may have slowed it) and an item it may be using, with up
     * to two knockbacks it may have taken: a speed cheat is judged as often as without a cap.
     */
    @Test
    void aCheatDoesNotHideBehindTheCap() {
        for (int protocol : PROTOCOLS) {
            BlockStates world = world(protocol, new int[]{44, 0, 0, 0, 0, 0, 0, 53, 0, 0, 0}, 1, true);
            for (int pending = 0; pending <= 2; pending++) {
                int free = speedMisses(world, protocol, pending, Integer.MAX_VALUE);
                int caught = speedMisses(world, protocol, pending, MovementPredictor.MAX_READS);
                assertTrue(caught >= 0.9D * free && caught >= 30, caught + " misses with the cap, " + free
                        + " without, protocol " + protocol + ", " + pending + " knockbacks");
            }
        }
    }

    private static int speedMisses(BlockStates world, int protocol, int pending, int cap) {
        Random r = new Random(7);
        MovementPredictor predictor = new MovementPredictor();
        predictor.readCap = cap;
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        t.protocol = protocol;
        t.exact = true;
        t.onGround = true;
        t.y = 1.0;
        int misses = 0;
        for (int i = 0; i < 400; i++) {
            t.x += 0.55;
            t.z += 0.1 * r.nextGaussian();
            t.attacks = 8;
            t.itemUse = 2;
            knockbacks(t, r, pending);
            predictor.tick(world, t);
            misses += predictor.judged() && predictor.offset() > predictor.tolerance() ? 1 : 0;
        }
        return misses;
    }

    private static void knockbacks(MovementPredictor.Tick t, Random r, int pending) {
        t.velocity = pending == 0 ? 0 : 1;
        t.velAlts = Math.max(0, pending - 1);
        t.velX = 0.3 * r.nextGaussian();
        t.velY = 0.36;
        t.velZ = 0.3 * r.nextGaussian();
        for (int a = 0; a < t.velAlts; a++) {
            t.altX[a] = 0.3 * r.nextGaussian();
            t.altY[a] = 0.36;
            t.altZ[a] = 0.3 * r.nextGaussian();
        }
    }

    /**
     * Inputs that cannot end near the client are cut before their move. A predictor that plays every one to its end
     * must say the same about every tick: of a client that walks, jumps, sneaks, eats, is knocked back and leaves its
     * small moves out among all kinds of blocks, and now and then cheats.
     */
    @Test
    void cutInputsChangeNoVerdict() {
        int judged = 0;
        int missed = 0;
        for (int protocol : PROTOCOLS) {
            for (int seed = 0; seed < 40; seed++) {
                Random r = new Random(31L * protocol + seed);
                BlockStates world = world(protocol, seed % 2 == 0 ? UNSURE : ROUGH, 1 + r.nextInt(5), seed % 4 == 0);
                MovementPredictor cuts = new MovementPredictor();
                MovementPredictor plays = new MovementPredictor();
                plays.cutsMoves = false;
                cuts.readCap = Integer.MAX_VALUE;
                plays.readCap = Integer.MAX_VALUE;
                Client c = new Client(protocol, r);
                for (int i = 0; i < 250; i++) {
                    c.next(world);
                    cuts.tick(world, c.t);
                    plays.tick(world, c.t);
                    String at = "protocol " + protocol + " seed " + seed + " tick " + i;
                    assertEquals(verdict(plays), verdict(cuts), at);
                    judged += plays.judged() ? 1 : 0;
                    missed += plays.judged() && plays.offset() > plays.tolerance() ? 1 : 0;
                }
            }
        }
        assertTrue(judged > 20_000 && missed > 300, judged + " judged, " + missed + " missed");
    }

    private static String verdict(MovementPredictor p) {
        PlayerPhysics s = p.state();
        return "judged " + p.judged() + " offset " + p.offset() + " tolerance " + p.tolerance() + " ties "
                + p.velocityTies() + " used " + p.usedVelocity() + p.usedCandidate() + " kept " + p.keptStarts()
                + " wall " + p.wallSprint() + p.wallFree() + " sneak " + p.sneakSprint() + " stop " + p.forwardStop()
                + " ground " + (p.groundOffset() < 1.0E-9D ? 0.0D : Math.min(p.groundOffset(), 0.05D)) + " share " + p.knockbackFound() + " at " + s.x + " " + s.y + " "
                + s.z + " motion " + s.motionX + " " + s.motionY + " " + s.motionZ + " " + s.onGround;
    }

    private BlockStates world(int protocol, int[] ids, int sparse, boolean dense) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                reads++;
                if (y <= 0) {
                    return 1 << 4;
                }
                int h = Math.floorMod(x * 7 + z * 3 + (y - 1) * 5, ids.length * (dense ? 1 : 1 + sparse));
                return y <= 1 + (dense ? 0 : 2) && h < ids.length ? ids[h] < 0 ? UNKNOWN : ids[h] << 4 : 0;
            }

            @Override
            public boolean legacy() {
                return protocol < Protocols.V1_8;
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
    }

    /** A client of its own physics, what the server knows of each tick of it in {@link #t}. */
    private static final class Client {
        final MovementPredictor.Tick t = new MovementPredictor.Tick();
        private final PlayerPhysics p = new PlayerPhysics();
        private final Random r;
        private double sentX = Double.NaN;
        private double sentY;
        private double sentZ;
        private int silent;
        private int forward;
        private int strafe;
        private boolean jump;
        private boolean item;
        private int pending;

        Client(int protocol, Random r) {
            this.r = r;
            t.protocol = protocol;
            p.x = 0.5 + r.nextInt(16);
            p.y = 3.0;
            p.z = 0.5 + r.nextInt(16);
        }

        void next(BlockStates w) {
            if (r.nextInt(8) == 0) {
                forward = r.nextInt(3) - 1;
                strafe = r.nextInt(3) - 1;
                t.sneaking = r.nextInt(5) == 0;
                item = r.nextInt(6) == 0;
                jump = r.nextInt(3) == 0;
                if (r.nextInt(4) == 0) {
                    forward = 0;
                    strafe = 0;
                    jump = false;
                }
            }
            t.yaw += (float) (10.0D * r.nextGaussian());
            t.sprinting = forward == 1 && !t.sneaking && !item && r.nextInt(10) != 0;
            t.itemUse = r.nextInt(5) == 0 ? 2 : item ? 1 : 0;
            t.speedEither = r.nextInt(12) == 0;
            t.attacks = r.nextInt(15) == 0 ? 1 : 0;
            t.ghosts = t.protocol > Protocols.V1_8 && r.nextInt(6) == 0 ? 1 + r.nextInt(3) : 0;
            if (pending == 0 && r.nextInt(20) == 0) {
                pending = 1 + r.nextInt(r.nextInt(3) == 0 ? 1 + MovementPredictor.MAX_VELOCITY_ALTS : 2);
            }
            knockbacks(t, r, pending);
            boolean taken = pending > 0 && r.nextInt(3) == 0;
            if (taken) {
                p.motionX = t.velX;
                p.motionY = t.velY;
                p.motionZ = t.velZ;
            }
            p.yaw = t.yaw;
            p.airSprinting = p.sprinting;
            p.crouched = p.sneaking;
            p.sprinting = t.sprinting;
            p.sneaking = t.sneaking;
            p.moveSpeed = t.sprinting ? t.sprintSpeed : t.walkSpeed;
            if (t.attacks > 0) {
                p.motionX *= 0.6D;
                p.motionZ *= 0.6D;
            }
            p.tick(w, forward, strafe, jump, item);
            if (r.nextInt(25) == 0) {
                // A cheat's move, or a push the server does not know of.
                p.x += 0.2D * r.nextGaussian();
                p.y += r.nextBoolean() ? 0.0D : 0.2D * r.nextDouble();
                p.z += 0.2D * r.nextGaussian();
            }
            t.onGround = p.onGround;
            double dx = p.x - sentX;
            double dy = p.y - sentY;
            double dz = p.z - sentZ;
            t.exact = !(dx * dx + dy * dy + dz * dz <= 9.0E-4D) || ++silent >= 20;
            if (t.exact) {
                silent = 0;
                sentX = p.x;
                sentY = p.y;
                sentZ = p.z;
                t.x = sentX;
                t.y = sentY;
                t.z = sentZ;
            }
            if (taken) {
                pending = 0;
            }
        }
    }
}
