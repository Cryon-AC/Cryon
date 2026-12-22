package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Random;

/**
 * A 1.9+ client of one release, moved by that release's code ({@link PlayerPhysics} through {@link ModernBlocks}) over
 * blocks the version branches model, with random keys, jumps, sprint, sneak, item use, hits and knockback, and idle
 * spells without turning. It sends what {@code LocalPlayer.sendPosition} sends: a position only past the release's
 * threshold or every 20 ticks, nothing at all in an idle tick unless its translator ends every tick. Every packet is
 * handed to a {@link Sink} as PredictionChecks would fill {@link MovementPredictor.Tick} (the timing bound on skipped
 * ticks is at least the ticks skipped, now and then one more). A {@link Cheat} changes what the client does.
 * Deterministic for a seed. Used by {@code ModernMovementTest} and the JMH {@code ModernMovementBench}.
 */
public final class ModernClientSimulation {

    /** {@code MINI_JUMP}: a hop of 0.2 instead of a jump, hitting as it falls (MiniJump criticals). */
    public enum Cheat { NONE, KB_IGNORE, KB_SCALE, SPEED_TINY, AIR_ACCEL, MINI_JUMP }

    /** Receives each packet; {@code t} is reused for the next one. */
    public interface Sink {
        void packet(int tick, MovementPredictor.Tick t, ModernBlocks world);
    }

    public static final class Counts {
        public long ticks;
        public long packets;
        public long idle;
        public long knockbacks;
    }

    private ModernClientSimulation() {
    }

    /** A walled arena of blocks the 1.9+ branches model. */
    public static final class Arena implements PredictionWorld {
        static final int SIZE = 24;
        final int[] cells = new int[SIZE * SIZE * 8];

        public Arena(long seed) {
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

    public static Counts run(int protocol, long seed, int ticks, Cheat cheat, boolean tickEnd, Sink sink) {
        Random r = new Random(seed * 1_000_003L + protocol);
        ModernBlocks w = new ModernBlocks().of(new Arena(seed), protocol);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 12.0;
        client.y = 1.0;
        client.z = 12.0;
        client.onGround = true;
        client.fallDistance = 0.0F;
        client.trig = (int) Math.floorMod(seed, 3L);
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
        int hopTick = 0;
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
        Counts out = new Counts();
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
            if (cheat == Cheat.MINI_JUMP) {
                // One hop every 16 ticks; its fourth packet goes down, the attack comes in the next tick.
                hopTick = client.onGround && i % 16 == 0 ? 1 : hopTick == 0 ? 0 : hopTick + 1;
                attacks = hopTick == 5 ? 1 : 0;
                jump = false;
            }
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
            if (hopTick == 1) {
                client.motionY = 0.2D;
            }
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
            sink.packet(i, t, w);
        }
        return out;
    }

    /** A copy of every field {@link #run} sets. */
    public static MovementPredictor.Tick copy(MovementPredictor.Tick t) {
        MovementPredictor.Tick c = new MovementPredictor.Tick();
        c.protocol = t.protocol;
        c.unknown = t.unknown;
        c.reset = t.reset;
        c.noJudge = t.noJudge;
        c.velocity = t.velocity;
        c.velocityAdds = t.velocityAdds;
        c.velX = t.velX;
        c.velY = t.velY;
        c.velZ = t.velZ;
        c.exact = t.exact;
        c.x = t.x;
        c.y = t.y;
        c.z = t.z;
        c.yaw = t.yaw;
        c.onGround = t.onGround;
        c.sprinting = t.sprinting;
        c.sneaking = t.sneaking;
        c.itemUse = t.itemUse;
        c.attacks = t.attacks;
        c.ghosts = t.ghosts;
        return c;
    }
}
