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
    public enum Cheat {
        NONE, KB_IGNORE, KB_SCALE, SPEED_TINY, AIR_ACCEL, FAST_CLIMB, SOUL_SAND_SPEED, THIN_PHASE, MINI_JUMP, SHAPE_PHASE
    }

    /** {@link Arena} feature: ladders, vines, snow layers, soul sand. */
    public static final int SURFACES = 1;
    /** {@link Arena} feature: fences, walls, panes and iron bars, joined and alone. */
    public static final int JOINS = 2;
    /** {@link Arena} feature: a stair field, chests, doors, trapdoors (one open over a ladder) and farmland. */
    public static final int SHAPES = 4;
    /** Client feature: sprint hits followed by an S-tap without turning; the hit's tick may move too little to send. */
    public static final int HIT_TAPS = 8;

    /** Receives each packet; {@code t} is reused for the next one. */
    public interface Sink {
        void packet(int tick, MovementPredictor.Tick t, ModernBlocks world, PlayerPhysics client);
    }

    public static final class Counts {
        public long ticks;
        public long packets;
        public long idle;
        public long knockbacks;
    }

    private ModernClientSimulation() {
    }

    /**
     * A walled arena of blocks the 1.9+ branches model. With {@code surfaces} also ladders and vines on the walls
     * ({@link #LADDERS}, {@link #VINES}), a free vine column ({@link #FREE_VINE}), snow layers and soul sand.
     */
    public static final class Arena implements PredictionWorld {
        static final int SIZE = 24;
        final int[] cells = new int[SIZE * SIZE * 8];

        /** z of the ladder columns on the wall x = 0 (in the cells x = 1, y 1 to 6). */
        public static final int[] LADDERS = {4, 5, 6, 17, 18};
        /** z of the vine columns on the wall x = 23 (in the cells x = 22, y 1 to 6). */
        public static final int[] VINES = {8, 9, 15};
        /** x, z of a vine column standing free (y 1 to 5). */
        public static final int[] FREE_VINE = {16, 4};

        /** x, z of the fences, walls and panes a {@link #JOINS} run walks into now and then. */
        public static final int[][] THIN = {{3, 2}, {5, 2}, {7, 6}, {3, 5}, {5, 20}, {3, 20}, {8, 18}, {20, 4},
            {18, 7}, {17, 12}, {20, 12}, {6, 12}};
        /** x, z of the stairs, chests, doors, trapdoors and farmland a {@link #SHAPES} run walks into now and then. */
        public static final int[][] SHAPED = {{3, 15}, {5, 15}, {6, 14}, {4, 16}, {15, 21}, {17, 21}, {18, 21},
            {20, 21}, {22, 20}, {14, 21}, {9, 21}, {11, 21}, {13, 21}, {10, 18}, {12, 19}, {14, 18}, {4, 21}, {6, 22}};

        public Arena(long seed) {
            this(seed, 0);
        }

        public Arena(long seed, boolean surfaces) {
            this(seed, surfaces ? SURFACES : 0);
        }

        public Arena(long seed, int features) {
            boolean surfaces = (features & SURFACES) != 0;
            boolean joins = (features & JOINS) != 0;
            boolean shapes = (features & SHAPES) != 0;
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
                    } else if (surfaces && p < 0.16) {
                        set(x, 1, z, 78 << 4 | r.nextInt(8));
                    } else if (surfaces && p < 0.19) {
                        set(x, 0, z, 88 << 4);
                    } else if (joins && p < 0.23) {
                        int[] thin = {85 << 4, 113 << 4, 188 << 4, 139 << 4, 139 << 4 | 1, 101 << 4, 102 << 4,
                            160 << 4 | r.nextInt(16)};
                        int piece = thin[r.nextInt(thin.length)];
                        set(x, 1, z, piece);
                        if (r.nextInt(3) == 0) {
                            set(x, 2, z, piece);
                        }
                    }
                }
            }
            if (surfaces) {
                // A soul sand field and a snow field (random layers), cleared above.
                for (int x = 3; x <= 7; x++) {
                    for (int z = 9; z <= 13; z++) {
                        set(x, 0, z, 88 << 4);
                        for (int y = 1; y < 8; y++) {
                            set(x, y, z, 0);
                        }
                    }
                }
                for (int x = 15; x <= 19; x++) {
                    for (int z = 15; z <= 19; z++) {
                        set(x, 1, z, 78 << 4 | r.nextInt(8));
                        for (int y = 2; y < 8; y++) {
                            set(x, y, z, 0);
                        }
                    }
                }
                for (int y = 1; y <= 6; y++) {
                    for (int z : LADDERS) {
                        set(1, y, z, 65 << 4 | 5);
                    }
                    for (int z : VINES) {
                        set(SIZE - 2, y, z, 106 << 4 | 2);
                    }
                    if (y <= 5) {
                        set(FREE_VINE[0], y, FREE_VINE[1], 106 << 4 | 1);
                    }
                }
            }
            if (joins) {
                // A fence pen, a wall with a corner (stone above one straight piece, a torch above another), a pane
                // line meeting iron bars, and a fence, a pane and a wall alone; cleared above.
                for (int x = 3; x <= 7; x++) {
                    for (int z = 2; z <= 6; z++) {
                        clear(x, z);
                        if (x == 3 || x == 7 || z == 2 || z == 6) {
                            set(x, 1, z, 85 << 4);
                        }
                    }
                }
                for (int x = 2; x <= 8; x++) {
                    clear(x, 20);
                    set(x, 1, 20, 139 << 4);
                }
                for (int z = 17; z < 20; z++) {
                    clear(8, z);
                    set(8, 1, z, 139 << 4 | 1);
                }
                set(5, 2, 20, 1 << 4);
                set(3, 2, 20, 50 << 4 | 5);
                for (int z = 2; z <= 7; z++) {
                    clear(20, z);
                    set(20, 1, z, 102 << 4);
                }
                for (int x = 16; x < 20; x++) {
                    clear(x, 7);
                    set(x, 1, 7, 101 << 4);
                }
                clear(17, 12);
                set(17, 1, 12, 113 << 4);
                clear(20, 12);
                set(20, 1, 12, 160 << 4 | 3);
                clear(6, 12);
                set(6, 1, 12, 139 << 4);
            }
            if (shapes) {
                shapes(new Random(seed * 7L + 3L));
            }
        }

        /**
         * A field of stairs of every facing and half (outer and inner corners among them), a row of chests (alone; two
         * facing across their join; two trapped ones facing along it, which a 1.13+ client does not join as 1.12 does;
         * two joined north to south; an ender chest), doors (closed; open; halves of two different doors), a field of
         * trapdoors, an open trapdoor over a ladder, and farmland; cleared above.
         */
        private void shapes(Random r) {
            int[] stairs = {53, 67, 108, 134};
            for (int x = 2; x <= 7; x++) {
                for (int z = 14; z <= 16; z++) {
                    clear(x, z);
                    if (r.nextInt(4) != 0) {
                        set(x, 1, z, stairs[r.nextInt(stairs.length)] << 4 | r.nextInt(8));
                    }
                }
            }
            for (int x = 14; x <= 22; x++) {
                clear(x, 21);
            }
            clear(22, 20);
            set(14, 1, 21, 130 << 4 | 2);
            set(15, 1, 21, 54 << 4 | 2);
            set(17, 1, 21, 54 << 4 | 3);
            set(18, 1, 21, 54 << 4 | 3);
            set(20, 1, 21, 146 << 4 | 4);
            set(21, 1, 21, 146 << 4 | 4);
            set(22, 1, 20, 54 << 4 | 5);
            set(22, 1, 21, 54 << 4 | 5);
            for (int x = 9; x <= 13; x++) {
                clear(x, 21);
            }
            set(9, 1, 21, 64 << 4 | 1);
            set(9, 2, 21, 64 << 4 | 8);
            set(11, 1, 21, 193 << 4 | 4);
            set(11, 2, 21, 193 << 4 | 9);
            set(13, 1, 21, 64 << 4 | 6);
            set(13, 2, 21, 71 << 4 | 8);
            for (int x = 9; x <= 13; x++) {
                for (int z = 18; z <= 19; z++) {
                    clear(x, z);
                    if (r.nextInt(5) < 3) {
                        set(x, 1, z, (r.nextBoolean() ? 96 : 167) << 4 | r.nextInt(16));
                    }
                }
            }
            clear(14, 18);
            set(14, 1, 18, 65 << 4 | 4);
            set(14, 2, 18, 96 << 4 | 4 | 3);
            for (int x = 2; x <= 7; x++) {
                for (int z = 21; z <= 22; z++) {
                    clear(x, z);
                    set(x, 0, z, 60 << 4 | r.nextInt(8));
                }
            }
        }

        private void clear(int x, int z) {
            for (int y = 1; y < 8; y++) {
                set(x, y, z, 0);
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
        return run(protocol, seed, ticks, cheat, tickEnd, false, sink);
    }

    /**
     * {@code surfaces}: the arena with ladders, vines, snow and soul sand, and now and then a climb (walk to a ladder or
     * vine and press on, sometimes holding jump or sneak).
     */
    public static Counts run(int protocol, long seed, int ticks, Cheat cheat, boolean tickEnd, boolean surfaces,
                             Sink sink) {
        return run(protocol, seed, ticks, cheat, tickEnd, surfaces ? SURFACES : 0, 0, sink);
    }

    /**
     * {@code features}: the arena's {@link #SURFACES} (and now and then a climb: walk to a ladder or vine and press on,
     * sometimes holding jump or sneak) and {@link #JOINS} (and now and then a walk into a fence, wall or pane);
     * {@code via}: what is known of ViaVersion ({@link ModernBlocks#of(PredictionWorld, int, int)}).
     */
    public static Counts run(int protocol, long seed, int ticks, Cheat cheat, boolean tickEnd, int features, int via,
                             Sink sink) {
        boolean surfaces = (features & SURFACES) != 0;
        boolean joins = (features & JOINS) != 0;
        boolean shapes = (features & SHAPES) != 0;
        boolean hitTaps = (features & HIT_TAPS) != 0;
        int tapLeft = 0;
        int attacksSinceSent = 0;
        Random r = new Random(seed * 1_000_003L + protocol);
        Arena arena = new Arena(seed, features);
        ModernBlocks w = new ModernBlocks().of(arena, protocol, via);
        // THIN_PHASE: the client moves as if fences, walls and panes were air; SHAPE_PHASE: chests, doors, trapdoors.
        ModernBlocks clientWorld = cheat == Cheat.THIN_PHASE || cheat == Cheat.SHAPE_PHASE
                ? new ModernBlocks().of(new Thinless(arena, cheat == Cheat.SHAPE_PHASE), protocol, via) : w;
        Random climbs = new Random(seed * 31L + protocol);
        int climbLeft = 0;
        double targetX = 0;
        double targetZ = 0;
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
        // Sneak and sprint changes since the last packet (the client sends them in skipped ticks too).
        int sneakChanges = 0;
        int sprintChanges = 0;
        boolean lastTickSneak = false;
        boolean lastTickSprint = false;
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
            if (joins && climbLeft == 0 && climbs.nextInt(100) == 0) {
                // Walks into a fence, wall or pane and on (no climb: climbLeft counts the walk).
                climbLeft = 30 + climbs.nextInt(50);
                int[] at = Arena.THIN[climbs.nextInt(Arena.THIN.length)];
                targetX = at[0] + 0.2 + climbs.nextDouble() * 0.6;
                targetZ = at[1] + 0.2 + climbs.nextDouble() * 0.6;
            } else if (shapes && climbLeft == 0 && climbs.nextInt(90) == 0) {
                // Walks into a stair, chest, door, trapdoor or onto farmland and on.
                climbLeft = 30 + climbs.nextInt(50);
                int[] at = Arena.SHAPED[climbs.nextInt(Arena.SHAPED.length)];
                targetX = at[0] + 0.2 + climbs.nextDouble() * 0.6;
                targetZ = at[1] + 0.2 + climbs.nextDouble() * 0.6;
            } else if (surfaces && climbLeft == 0 && climbs.nextInt(120) == 0) {
                climbLeft = 40 + climbs.nextInt(60);
                int k = climbs.nextInt(Arena.LADDERS.length + Arena.VINES.length + 1);
                if (k < Arena.LADDERS.length) {
                    targetX = 1.0;
                    targetZ = Arena.LADDERS[k] + 0.5;
                } else if (k < Arena.LADDERS.length + Arena.VINES.length) {
                    targetX = Arena.SIZE - 1.0;
                    targetZ = Arena.VINES[k - Arena.LADDERS.length] + 0.5;
                } else {
                    targetX = Arena.FREE_VINE[0] + 0.5;
                    targetZ = Arena.FREE_VINE[1] + 0.5;
                }
            }
            if (climbLeft > 0) {
                // Walks at the ladder or vine and presses on; on it, sometimes jump (1.14+ climbs with it) or sneak.
                climbLeft--;
                idleLeft = 0;
                yaw = (float) Math.toDegrees(Math.atan2(-(targetX - client.x), targetZ - client.z));
                forward = climbs.nextInt(6) == 0 ? 0 : 1;
                strafe = 0;
                jump = climbs.nextInt(3) == 0;
                sneak = climbs.nextInt(8) == 0;
                item = false;
            }
            boolean wall = client.collidedHorizontally;
            boolean sprint = forward > 0 && !sneak && !item && r.nextInt(20) != 0 && !wall;
            int attacks = idleLeft == 0 && r.nextInt(25) == 0 ? 1 : 0;
            if (hitTaps && tapLeft == 0 && prevSprint && client.onGround && climbs.nextInt(6) == 0) {
                tapLeft = 4;
                attacks = 1;
            } else if (tapLeft > 0) {
                attacks = 0;
            }
            if (tapLeft > 0) {
                tapLeft--;
                idleLeft = 0;
                yaw = sentYaw;
                forward = -1;
                strafe = 0;
                jump = false;
                sprint = false;
            }
            attacksSinceSent += attacks;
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
            double bx = client.x;
            double by = client.y;
            double bz = client.z;
            boolean wasGround = client.onGround;
            if (hopTick == 1) {
                client.motionY = 0.2D;
            }
            client.tick(clientWorld, forward, strafe, jump, item);
            client.endPose(clientWorld);
            if (sneak != lastTickSneak) {
                sneakChanges++;
                lastTickSneak = sneak;
            }
            if (sprint != lastTickSprint) {
                sprintChanges++;
                lastTickSprint = sprint;
            }
            prevSneak = sneak;
            prevSprint = sprint;
            if (cheat == Cheat.SPEED_TINY && client.onGround) {
                client.x = bx + (client.x - bx) * 1.01;
                client.z = bz + (client.z - bz) * 1.01;
            }
            if (cheat == Cheat.FAST_CLIMB && client.onLadder && client.y > by) {
                client.y += 0.03;
            }
            if (cheat == Cheat.SOUL_SAND_SPEED && client.onGround && arena.state((int) Math.floor(client.x),
                    (int) Math.floor(client.y), (int) Math.floor(client.z)) >>> 4 == 88) {
                client.x = bx + (client.x - bx) * 1.5;
                client.z = bz + (client.z - bz) * 1.5;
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
            t.attacks = hitTaps ? attacksSinceSent : attacks;
            attacksSinceSent = 0;
            // The timing bound is at least the ticks skipped; now and then one more.
            t.ghosts = skipped == 0 ? (r.nextInt(10) == 0 ? 1 : 0) : skipped + r.nextInt(2);
            t.ghostSneakEither = sneakChanges >= 2;
            t.ghostSprintEither = sprintChanges >= 2;
            sneakChanges = 0;
            sprintChanges = 0;
            skipped = 0;
            sink.packet(i, t, w, client);
        }
        return out;
    }

    /**
     * The arena with every fence, wall, pane and iron bar taken out ({@link Cheat#THIN_PHASE}), or every chest, door
     * and trapdoor ({@link Cheat#SHAPE_PHASE}).
     */
    private static final class Thinless implements PredictionWorld {
        private final Arena arena;
        private final boolean shapes;

        Thinless(Arena arena, boolean shapes) {
            this.arena = arena;
            this.shapes = shapes;
        }

        @Override
        public int state(int x, int y, int z) {
            int s = arena.state(x, y, z);
            int id = s >>> 4;
            boolean out = shapes ? id == 54 || id == 146 || id == 130 || id == 64 || id == 71 || (id >= 193 && id <= 197)
                    || id == 96 || id == 167
                    : id == 85 || id == 113 || (id >= 188 && id <= 192) || id == 139 || id == 101 || id == 102
                    || id == 160;
            return out ? 0 : s;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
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
        c.ghostSneakEither = t.ghostSneakEither;
        c.ghostSprintEither = t.ghostSprintEither;
        return c;
    }
}
