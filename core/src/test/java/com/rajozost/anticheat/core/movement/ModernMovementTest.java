package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PredictionA's version branches for 1.9+ clients ({@link PlayerPhysics} with {@link ModernBlocks}): a client of each
 * release, moved by that release's code over blocks the branches model (full cubes, slabs, stairs up to 1.12.2, ice,
 * carpet, low ceilings), sending packets as 1.9+ does (a position only past the threshold or every 20 ticks, nothing
 * at all in an idle tick unless its translator ends every tick), is always explained, and its knockback refused is
 * seen.
 */
class ModernMovementTest {

    static final int[] RELEASES = {Protocols.V1_9, 340, Protocols.V1_13, Protocols.V1_14, 578, 754,
        Protocols.V1_18_2, 765, Protocols.V1_20_5, Protocols.V1_21, 769, Protocols.V1_21_5, Protocols.V1_21_11};

    /** A walled arena of the blocks the 1.9+ branches model (and a few they do not: cobweb, water, fences). */
    static final class Arena implements PredictionWorld {
        static final int SIZE = 24;
        final int[] cells = new int[SIZE * SIZE * 8];

        Arena(long seed, boolean unmodelled) {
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
                        continue;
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
                    } else if (p < 0.12) {
                        set(x, 0, z, 79 << 4);
                    } else if (p < 0.13) {
                        set(x, 1, z, 171 << 4);
                    } else if (p < 0.14) {
                        set(x, 3, z, 1 << 4); // a low ceiling
                    } else if (unmodelled && p < 0.15) {
                        set(x, 1, z, 30 << 4);
                    } else if (unmodelled && p < 0.16) {
                        set(x, 0, z, 9 << 4);
                    } else if (unmodelled && p < 0.17) {
                        set(x, 1, z, 85 << 4);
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

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    enum Cheat { NONE, KB_IGNORE, KB_SCALE, SPEED_TINY, AIR_ACCEL }

    static final class Outcome {
        long ticks;
        long packets;
        long idle;
        long judged;
        long strict;
        long failed;
        long knockbacks;
        long knockbackFound;
        long ghostStarts;
        String firstFail;
    }

    static Outcome run(int protocol, long seed, int ticks, Cheat cheat, boolean tickEnd) {
        Random r = new Random(seed * 1_000_003L + protocol);
        Arena arena = new Arena(seed, false);
        ModernBlocks w = new ModernBlocks().of(arena, protocol);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 12.0;
        client.y = 1.0;
        client.z = 12.0;
        client.onGround = true;
        client.fallDistance = 0.0F;
        client.trig = (int) Math.floorMod(seed, 3L);
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        t.protocol = protocol;
        double threshold = Protocols.movementThreshold(protocol);
        boolean skips = Protocols.skipsTicks(protocol, tickEnd);
        double sentX = Double.NaN;
        double sentY = 0;
        double sentZ = 0;
        float sentYaw = Float.NaN;
        boolean sentGround = true;
        int sinceSent = 0;
        int skipped = 0;
        int forward = 0;
        int strafe = 0;
        boolean jump = false;
        boolean sneak = false;
        boolean prevSneak = false;
        boolean item = false;
        boolean prevSprint = false;
        float yaw = 0.0F;
        int idleLeft = 0;
        double vx = 0;
        double vy = 0;
        double vz = 0;
        int velocityState = 0;
        int velocityDelay = 0;
        boolean forceNext = false;
        Outcome out = new Outcome();
        long ghostBefore = 0;
        for (int i = 0; i < ticks; i++) {
            if (idleLeft > 0) {
                idleLeft--;
                forward = 0;
                strafe = 0;
                jump = false;
            } else {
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
                if (r.nextInt(60) == 0) {
                    // Stands still without turning: the ticks a 1.9+ client sends nothing.
                    idleLeft = 5 + r.nextInt(30);
                }
                yaw += (float) (r.nextGaussian() * 15.0);
            }
            boolean wall = client.collidedHorizontally;
            boolean sprint = forward > 0 && !sneak && !item && r.nextInt(20) != 0 && !wall;
            int attacks = idleLeft == 0 && r.nextInt(25) == 0 ? 1 : 0;
            t.unknown = false;
            t.reset = false;
            t.noJudge = false;
            t.velocity = 0;
            t.velocityAdds = false;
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
                t.velocity = velocityDelay < 0 ? 2 : 1;
                t.velX = vx;
                t.velY = vy;
                t.velZ = vz;
            }
            if (forceNext) {
                forceNext = false;
                t.velocity = 2;
                t.velX = vx;
                t.velY = vy;
                t.velZ = vz;
            }
            if (applyNow) {
                out.knockbacks++;
                if (cheat == Cheat.KB_IGNORE) {
                    forceNext = true;
                } else {
                    double h = cheat == Cheat.KB_SCALE ? 0.6 : 1.0;
                    client.motionX = vx * h;
                    client.motionY = vy;
                    client.motionZ = vz * h;
                }
                t.velocity = 1;
            }
            if (attacks > 0 && client.sprinting) {
                client.motionX *= 0.6;
                client.motionZ *= 0.6;
            }
            client.yaw = yaw;
            client.airSprinting = prevSprint;
            client.sprinting = sprint;
            client.crouched = prevSneak;
            client.sneaking = sneak;
            client.moveSpeed = sprint ? (float) (0.1D * 1.3D) : 0.1F;
            client.jumpTicks = 0;
            client.exactBox = false;
            double bx = client.x;
            double bz = client.z;
            boolean wasGround = client.onGround;
            client.tick(w, forward, strafe, jump, item);
            prevSneak = sneak;
            prevSprint = sprint;
            if (cheat == Cheat.SPEED_TINY && client.onGround) {
                client.x = bx + (client.x - bx) * 1.01;
                client.z = bz + (client.z - bz) * 1.01;
            }
            if (cheat == Cheat.AIR_ACCEL && !client.onGround && !wasGround && !sprint && forward != 0) {
                double a = Math.toRadians(yaw);
                client.x += -Math.sin(a) * 0.006 * forward;
                client.z += Math.cos(a) * 0.006 * forward;
            }
            out.ticks++;
            if (client.uncertain) {
                t.noJudge = true;
            }
            // LocalPlayer.sendPosition: a position past the threshold or every 20 ticks, a rotation if it turned, the
            // on-ground alone if it changed; nothing else (a skipping client sends no packet for the tick).
            sinceSent++;
            double dx = client.x - sentX;
            double dy = client.y - sentY;
            double dz = client.z - sentZ;
            boolean pos = Double.isNaN(sentX) || dx * dx + dy * dy + dz * dz > threshold * threshold
                    || sinceSent >= 20;
            boolean look = yaw != sentYaw;
            boolean ground = client.onGround != sentGround;
            if (skips && !pos && !look && !ground) {
                skipped++;
                out.idle++;
                continue;
            }
            if (pos) {
                sentX = client.x;
                sentY = client.y;
                sentZ = client.z;
                sinceSent = 0;
            }
            sentYaw = yaw;
            sentGround = client.onGround;
            out.packets++;
            t.exact = pos;
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = yaw;
            t.onGround = client.onGround;
            t.sprinting = sprint;
            t.sneaking = sneak;
            // PredictionChecks: an item may be in use the server does not see for 1.9+ (both are tried).
            t.itemUse = 2;
            t.attacks = attacks;
            // The timing bound is at least the ticks skipped; now and then one more.
            t.ghosts = skipped == 0 ? (r.nextInt(10) == 0 ? 1 : 0) : skipped + r.nextInt(2);
            skipped = 0;
            predictor.tick(w, t);
            if (predictor.ghostTicks() != ghostBefore) {
                ghostBefore = predictor.ghostTicks();
                out.ghostStarts++;
            }
            if (predictor.knockbackFound()) {
                out.knockbackFound++;
            }
            if (predictor.judged()) {
                out.judged++;
                if (predictor.strict()) {
                    out.strict++;
                }
                if (predictor.offset() > predictor.tolerance()) {
                    out.failed++;
                    if (out.firstFail == null) {
                        out.firstFail = "tick " + i + " " + predictor.missKind(t) + " off " + predictor.offset()
                                + " tolerance " + predictor.tolerance();
                    }
                }
            }
        }
        return out;
    }

    @Test
    void legitClientOfEveryReleaseIsExplained() {
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[] {false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                long judged = 0;
                long strict = 0;
                long idle = 0;
                long ticks = 0;
                long ghosts = 0;
                for (long seed = 1; seed <= 8; seed++) {
                    Outcome o = run(protocol, seed, 2500, Cheat.NONE, tickEnd);
                    assertEquals(0, o.failed, Protocols.name(protocol) + (tickEnd ? " tick end" : "") + " seed "
                            + seed + ": " + o.firstFail);
                    assertEquals(0, o.knockbackFound, Protocols.name(protocol) + " knockback share, seed " + seed);
                    judged += o.judged;
                    strict += o.strict;
                    idle += o.idle;
                    ticks += o.ticks;
                    ghosts += o.ghostStarts;
                }
                System.out.printf("1.9+ legit %-14s%s: ticks %d, idle %d, judged %d, strict %d, after idle %d%n",
                        Protocols.name(protocol), tickEnd ? " tick end" : "", ticks, idle, judged, strict, ghosts);
                assertTrue(strict > ticks / 4, Protocols.name(protocol) + " strict " + strict);
            }
        }
    }

    @Test
    void refusedKnockbackAndSpeedAreSeen() {
        for (int protocol : new int[] {340, Protocols.V1_14, Protocols.V1_18_2, Protocols.V1_21, Protocols.V1_21_5}) {
            for (Cheat c : new Cheat[] {Cheat.KB_IGNORE, Cheat.KB_SCALE, Cheat.SPEED_TINY, Cheat.AIR_ACCEL}) {
                long failed = 0;
                long found = 0;
                long knockbacks = 0;
                for (long seed = 1; seed <= 4; seed++) {
                    Outcome o = run(protocol, seed, 2500, c, false);
                    failed += o.failed;
                    found += o.knockbackFound;
                    knockbacks += o.knockbacks;
                }
                System.out.printf("1.9+ %-14s %-10s: PredictionA failed %d, VelocityD shares %d of %d knockbacks%n",
                        Protocols.name(protocol), c, failed, found, knockbacks);
                assertTrue(failed > 10, Protocols.name(protocol) + " " + c + " failed " + failed);
                if (c == Cheat.KB_SCALE) {
                    assertTrue(found > knockbacks / 8, Protocols.name(protocol) + " VelocityD shares " + found);
                }
            }
        }
    }

    @Test
    void blocksTheBranchesDoNotModelAreUnknown() {
        assertEquals(BlockStates.UNKNOWN, ModernBlocks.map(30 << 4, 340));
        assertEquals(BlockStates.UNKNOWN, ModernBlocks.map(9 << 4, Protocols.V1_14));
        assertEquals(BlockStates.UNKNOWN, ModernBlocks.map(85 << 4, Protocols.V1_14));
        assertEquals(BlockStates.UNKNOWN, ModernBlocks.map(53 << 4 | 2, Protocols.V1_13));
        assertEquals(53 << 4 | 2, ModernBlocks.map(53 << 4 | 2, 340));
        assertEquals(44 << 4 | 8, ModernBlocks.map(44 << 4 | 8, Protocols.V1_21_5));
        assertEquals(1 << 4, ModernBlocks.map(1 << 4, Protocols.V1_21_5));
        assertEquals(0, ModernBlocks.map(0, Protocols.V1_21_5));
        assertEquals(79 << 4, ModernBlocks.map(79 << 4, Protocols.V1_21_5));
    }

    @Test
    void releaseFacts() {
        // LivingEntity.getFrictionInfluencedSpeed on plain ground: 0.21600002F / 0.6F^3 (1.14+).
        assertEquals(0.21600002F / (0.6F * 0.6F * 0.6F), Protocols.groundAcceleration(Protocols.V1_14, 0.6F));
        float f4 = 0.6F * 0.91F;
        assertEquals(0.16277136F / (f4 * f4 * f4), Protocols.groundAcceleration(340, 0.6F));
        assertEquals(0.025999999F, Protocols.airSpeed(Protocols.V1_21, true, false));
        assertEquals(0.02F, Protocols.airSpeed(340, true, false));
        assertEquals(0.02F + 0.006F, Protocols.airSpeed(Protocols.V1_18_2, false, true));
        // A jump from a rising motion keeps it from 1.21.2 (LivingEntity.jumpFromGround: max(power, y)).
        Arena flat = new Arena(0, false);
        for (int protocol : new int[] {Protocols.V1_21, Protocols.V1_21_2}) {
            PlayerPhysics p = new PlayerPhysics();
            p.x = 12.0;
            p.y = 1.0;
            p.z = 12.0;
            p.onGround = true;
            p.motionY = 0.5;
            p.tick(new ModernBlocks().of(flat, protocol), 0, 0, true, false);
            double expected = protocol >= Protocols.V1_21_2 ? (0.5 - 0.08) * 0.9800000190734863D
                    : ((double) 0.42F - 0.08) * 0.9800000190734863D;
            assertEquals(expected, p.motionY, 1.0E-9, Protocols.name(protocol));
        }
    }
}
