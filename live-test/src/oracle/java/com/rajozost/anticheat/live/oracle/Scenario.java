package com.rajozost.anticheat.live.oracle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * One oracle scenario: a block layout, where the player starts, its effects and how its keys are pressed. Layouts and
 * keys are drawn from a seed, so every run of a scenario is the same and a failure can be replayed alone
 * ({@code -Doracle.only=<name>}).
 */
final class Scenario {

    /** Writes one block into both worlds. */
    interface Blocks {
        void put(int x, int y, int z, int id, int data);
    }

    interface Layout {
        void build(Blocks b, Random r);
    }

    final String name;
    final Layout layout;
    final double startX;
    final double startY;
    final double startZ;
    /** Keys: how likely each is held in a segment, and how far from the middle the player may wander. */
    double jump = 0.3;
    double sneak = 0.12;
    double sprint = 0.5;
    double use = 0.08;
    double back = 0.15;
    double strafe = 0.35;
    double radius = 6.0;
    /** Most ticks one set of keys is held (1: new keys every tick). */
    int hold = 10;
    /** Fly ({@code capabilities.isFlying}) the whole time. */
    boolean flying;
    /** Potion amplifiers (-1: none) and Depth Strider boots (0: none). */
    int speed = -1;
    int slowness = -1;
    int jumpBoost = -1;
    int depthStrider;
    /** A still world border ({@code WorldBorder}: centre and size; 0: none, the 1.8 default far away). */
    double borderX;
    double borderZ;
    double borderSize;

    Scenario(String name, double startX, double startY, double startZ, Layout layout) {
        this.name = name;
        this.layout = layout;
        this.startX = startX;
        this.startY = startY;
        this.startZ = startZ;
    }

    /** Chests and anvils stand there: the client looks at one now and then. */
    boolean shared;

    Scenario keys(double jump, double sneak, double sprint, double use) {
        this.jump = jump;
        this.sneak = sneak;
        this.sprint = sprint;
        this.use = use;
        return this;
    }

    Scenario radius(double radius) {
        this.radius = radius;
        return this;
    }

    Scenario hold(int hold) {
        this.hold = hold;
        return this;
    }

    Scenario flying() {
        flying = true;
        return this;
    }

    Scenario effects(int speed, int slowness, int jumpBoost) {
        this.speed = speed;
        this.slowness = slowness;
        this.jumpBoost = jumpBoost;
        return this;
    }

    Scenario strider(int level) {
        depthStrider = level;
        return this;
    }

    Scenario border(double x, double z, double size) {
        borderX = x;
        borderZ = z;
        borderSize = size;
        return this;
    }

    /** The keys of one tick. */
    static final class Input {
        int forward;
        int strafe;
        boolean jump;
        boolean sneak;
        boolean sprint;
        boolean using;
        float yaw;

        @Override
        public String toString() {
            return "fwd " + forward + " str " + strafe + (jump ? " jump" : "") + (sneak ? " sneak" : "")
                    + (sprint ? " sprint" : "") + (using ? " use" : "") + " yaw " + yaw;
        }
    }

    /**
     * Keys held for 1-10 ticks at a time, the yaw drifting a little every tick and turning on a new segment; outside
     * {@link #radius} the player walks back towards the middle. Sprint only as the client allows it (forward, not
     * sneaking, no item in use).
     */
    final class Keys {
        private final Random r;
        private final Input in = new Input();
        private int left;

        Keys(Random r) {
            this.r = r;
            in.yaw = r.nextFloat() * 360.0F - 180.0F;
        }

        Input next(double x, double z) {
            if (left-- <= 0) {
                left = 1 + r.nextInt(hold);
                double dx = startX - x;
                double dz = startZ - z;
                boolean home = dx * dx + dz * dz > radius * radius;
                if (home) {
                    in.yaw = (float) Math.toDegrees(Math.atan2(-dx, dz)) + (r.nextFloat() - 0.5F) * 20.0F;
                    in.forward = 1;
                } else {
                    in.yaw += (r.nextFloat() - 0.5F) * 90.0F;
                    double f = r.nextDouble();
                    in.forward = f < back ? -1 : f < back + 0.2 ? 0 : 1;
                }
                double s = r.nextDouble();
                in.strafe = s < strafe / 2 ? -1 : s < strafe ? 1 : 0;
                in.jump = r.nextDouble() < jump;
                in.sneak = r.nextDouble() < sneak;
                in.using = r.nextDouble() < use;
                in.sprint = in.forward == 1 && !in.sneak && !in.using && r.nextDouble() < sprint;
            }
            in.yaw += (r.nextFloat() - 0.5F) * 4.0F;
            return in;
        }
    }

    // ---- layouts ----------------------------------------------------------------------------------------------------

    /** A square floor of {@code id:data} at {@code y}, {@code size} blocks from the middle each way. */
    static Layout floor(int id, int data, int y, int size) {
        return (b, r) -> {
            for (int x = -size; x <= size; x++) {
                for (int z = -size; z <= size; z++) {
                    b.put(x, y, z, id, data);
                }
            }
        };
    }

    static Layout both(Layout a, Layout c) {
        return (b, r) -> {
            a.build(b, r);
            c.build(b, r);
        };
    }

    /** Blocks scattered on the floor's top layer ({@code y}), each cell with probability {@code p}. */
    static Layout scatter(int y, int size, double p, int[][] palette) {
        return (b, r) -> {
            for (int x = -size; x <= size; x++) {
                for (int z = -size; z <= size; z++) {
                    if ((x != 0 || z != 0) && r.nextDouble() < p) {
                        int[] e = palette[r.nextInt(palette.length)];
                        int h = e.length > 3 ? 1 + r.nextInt(e[3]) : 1;
                        int data = e[1] + (e[2] > 0 ? r.nextInt(e[2]) : 0);
                        for (int k = 0; k < h; k++) {
                            b.put(x, y + k, z, e[0], data);
                        }
                    }
                }
            }
        };
    }

    /** A door: lower half at {@code y} (facing 0-3, open bit 4), upper half (8, hinge bit 1) above. */
    static void door(Blocks b, int x, int y, int z, int id, int lower, int upper) {
        b.put(x, y, z, id, lower);
        b.put(x, y + 1, z, id, 8 | upper);
    }

    // ---- the scenarios ----------------------------------------------------------------------------------------------

    /** {id, first data, data range (0: only the first), max height (optional)}. */
    static final int[][] SOLIDS = {{1, 0, 0, 3}, {20, 0, 0, 2}, {79, 0, 0}, {174, 0, 0}, {165, 0, 0}, {88, 0, 0},
            {80, 0, 0}};
    static final int[][] SHAPES = {
            {53, 0, 8}, {67, 0, 8}, {108, 0, 8}, {114, 0, 8}, {44, 0, 16}, {126, 0, 16}, {78, 0, 8}, {171, 0, 16},
            {60, 0, 8}, {116, 0, 0}, {120, 0, 8}, {118, 0, 4}, {154, 0, 6}, {151, 0, 0}, {26, 0, 16}, {92, 0, 7},
            {93, 0, 16}, {111, 0, 4}, {117, 0, 8}, {81, 0, 0}, {85, 0, 0, 2}, {113, 0, 0, 2}, {139, 0, 2, 2},
            {102, 0, 0, 2}, {101, 0, 0, 2}, {160, 0, 16, 2}, {107, 0, 8}, {96, 0, 16}, {167, 0, 16}, {130, 2, 4},
            {122, 0, 0}, {140, 0, 0}, {127, 0, 12}, {33, 0, 6}, {29, 8, 6}, {149, 0, 16}, {88, 0, 0}, {30, 0, 0},
            {65, 2, 4, 3}, {106, 1, 15, 3},
    };
    static final int[][] FLUIDS = {{9, 0, 8}, {8, 1, 7}, {11, 0, 8}, {10, 1, 7}};

    /** Blocks a player gets stuck in or on, chests and anvils (whose shape is the last one's looked at) among them. */
    static final int[][] STICKY = {{145, 0, 4, 2}, {145, 0, 4}, {54, 2, 4, 2}, {146, 2, 4}, {130, 2, 4}, {78, 0, 8, 2},
            {44, 0, 16, 2}, {53, 0, 8, 2}, {85, 0, 0, 2}, {139, 0, 2}, {102, 0, 0, 2}, {107, 0, 8}, {96, 0, 16},
            {118, 0, 4}, {154, 0, 6}, {117, 0, 8}, {26, 0, 16}, {88, 0, 0}, {30, 0, 0}, {65, 2, 4, 2}, {171, 0, 0},
            {60, 0, 8}, {1, 0, 0, 2}};

    /**
     * For {@link StuckTest} alone: {@link PlayerPhysics} by itself does not know which chest the client looked at.
     */
    static List<Scenario> sticky() {
        List<Scenario> s = new ArrayList<>();
        Layout blocks = both(floor(1, 0, 63, 12), scatter(64, 12, 0.6, STICKY));
        s.add(new Scenario("sticky", 0.5, 67, 0.5, blocks).keys(0.35, 0.2, 0.5, 0.05));
        s.add(new Scenario("sticky-sneak", 0.5, 67, 0.5, blocks).keys(0.2, 0.7, 0.2, 0.05));
        s.add(new Scenario("anvils-chests", 0.5, 67, 0.5, both(floor(1, 0, 63, 12), scatter(64, 12, 0.5,
                new int[][] {{145, 0, 4, 2}, {54, 2, 4}, {146, 2, 4}, {44, 0, 0}, {78, 0, 8}, {1, 0, 0}})))
                .keys(0.3, 0.2, 0.5, 0.05));
        s.forEach(x -> x.shared = true);
        return s;
    }

    static List<Scenario> all() {
        List<Scenario> s = new ArrayList<>();
        s.add(new Scenario("stone", 0.5, 64, 0.5, floor(1, 0, 63, 12)));
        s.add(new Scenario("ice", 0.5, 64, 0.5, floor(79, 0, 63, 12)));
        s.add(new Scenario("packed-ice", 0.5, 64, 0.5, floor(174, 0, 63, 12)));
        s.add(new Scenario("slime", 0.5, 70, 0.5, floor(165, 0, 63, 12)).keys(0.4, 0.3, 0.5, 0.05));
        s.add(new Scenario("soul-sand", 0.5, 64, 0.5, floor(88, 0, 63, 12)));
        s.add(new Scenario("ice-soul-sand-slime", 0.5, 64, 0.5, both(floor(79, 0, 63, 12),
                scatter(63, 12, 0.5, new int[][]{{88, 0, 0}, {165, 0, 0}, {1, 0, 0}, {174, 0, 0}}))));
        s.add(new Scenario("web", 0.5, 64, 0.5, both(floor(1, 0, 63, 12),
                scatter(64, 12, 0.35, new int[][]{{30, 0, 0, 2}}))));
        s.add(new Scenario("steps", 0.5, 66, 0.5, both(floor(1, 0, 63, 12), scatter(64, 12, 0.45, SOLIDS))));
        s.add(new Scenario("shapes", 0.5, 66, 0.5, both(floor(1, 0, 63, 12), scatter(64, 12, 0.5, SHAPES)))
                .keys(0.35, 0.2, 0.5, 0.05));
        s.add(new Scenario("shapes-sneak", 0.5, 66, 0.5, both(floor(1, 0, 63, 12), scatter(64, 12, 0.5, SHAPES)))
                .keys(0.25, 0.7, 0.2, 0.05));
        s.add(new Scenario("stairs-slabs", 0.5, 66, 0.5, both(floor(1, 0, 63, 12),
                scatter(64, 12, 0.6, new int[][]{{53, 0, 8, 2}, {44, 0, 16, 2}, {67, 0, 8}, {43, 0, 0}}))));
        s.add(new Scenario("fences-panes-walls", 0.5, 65, 0.5, both(floor(1, 0, 63, 12),
                scatter(64, 12, 0.45, new int[][]{{85, 0, 0, 2}, {113, 0, 0}, {139, 0, 2}, {102, 0, 0}, {101, 0, 0},
                        {160, 0, 16}, {107, 0, 8}, {188, 0, 0}, {183, 0, 8}}))));
        s.add(new Scenario("doors-trapdoors", 0.5, 65, 0.5, both(floor(1, 0, 63, 12), (b, r) -> {
            // No trapdoor in place of half a door: a click on it would count as one on the door below.
            Set<Integer> doors = new HashSet<>();
            for (int i = 0; i < 70; i++) {
                int x = r.nextInt(25) - 12;
                int z = r.nextInt(25) - 12;
                if (x == 0 && z == 0) {
                    continue;
                }
                if (r.nextBoolean()) {
                    door(b, x, 64, z, r.nextBoolean() ? 64 : 71, r.nextInt(8), r.nextInt(4));
                    doors.add(x * 32 + z);
                } else {
                    int y = 64 + r.nextInt(2);
                    int id = r.nextBoolean() ? 96 : 167;
                    int data = r.nextInt(16);
                    if (!doors.contains(x * 32 + z)) {
                        b.put(x, y, z, id, data);
                    }
                }
            }
        })));
        s.add(new Scenario("ladders", 0.5, 64, 0.5, both(floor(1, 0, 63, 12), (b, r) -> {
            // Walls with ladders (facing 2-5) and vines (any sides) on them, up to 6 high.
            for (int i = 0; i < 30; i++) {
                int x = r.nextInt(25) - 12;
                int z = r.nextInt(25) - 12;
                if (Math.abs(x) <= 1 && Math.abs(z) <= 1) {
                    continue;
                }
                int h = 2 + r.nextInt(5);
                boolean vine = r.nextInt(3) == 0;
                int data = vine ? 1 + r.nextInt(15) : 2 + r.nextInt(4);
                for (int k = 0; k < h; k++) {
                    b.put(x, 64 + k, z, vine ? 106 : 65, data);
                }
            }
        })).keys(0.5, 0.25, 0.3, 0.0).radius(5));
        s.add(new Scenario("water", 0.5, 64, 0.5, both(floor(1, 0, 60, 12), (b, r) -> {
            for (int x = -12; x <= 12; x++) {
                for (int z = -12; z <= 12; z++) {
                    int depth = r.nextInt(4);
                    for (int k = 0; k < depth; k++) {
                        b.put(x, 61 + k, z, 9, 0);
                    }
                    if (depth < 3 && r.nextInt(3) == 0) {
                        b.put(x, 61 + depth, z, 1, 0);
                    }
                }
            }
        })).keys(0.6, 0.1, 0.4, 0.05));
        s.add(new Scenario("flowing-water", 0.5, 63, 0.5, both(floor(1, 0, 61, 12),
                scatter(62, 12, 0.9, new int[][]{{9, 0, 8}, {8, 1, 7}})))
                .keys(0.5, 0.1, 0.4, 0.05));
        s.add(new Scenario("lava", 0.5, 64, 0.5, both(floor(1, 0, 60, 12), (b, r) -> {
            for (int x = -12; x <= 12; x++) {
                for (int z = -12; z <= 12; z++) {
                    int depth = r.nextInt(4);
                    for (int k = 0; k < depth; k++) {
                        b.put(x, 61 + k, z, r.nextInt(4) == 0 ? 10 : 11, r.nextInt(4) == 0 ? 1 + r.nextInt(7) : 0);
                    }
                }
            }
        })).keys(0.6, 0.1, 0.3, 0.05));
        s.add(new Scenario("depth-strider", 0.5, 64, 0.5, both(floor(1, 0, 60, 12),
                scatter(61, 12, 1.0, new int[][]{{9, 0, 0, 3}, {8, 1, 7}}))).strider(3).keys(0.5, 0.1, 0.5, 0.05));
        s.add(new Scenario("depth-strider-1", 0.5, 64, 0.5, both(floor(1, 0, 60, 12),
                scatter(61, 12, 1.0, new int[][]{{9, 0, 0, 3}}))).strider(1).keys(0.5, 0.1, 0.5, 0.05));
        s.add(new Scenario("mixed", 0.5, 67, 0.5, both(floor(1, 0, 62, 12), (b, r) -> {
            int[][][] palettes = {SOLIDS, SHAPES, FLUIDS};
            for (int x = -12; x <= 12; x++) {
                for (int z = -12; z <= 12; z++) {
                    if ((x != 0 || z != 0) && r.nextDouble() < 0.55) {
                        int[][] pal = palettes[r.nextInt(palettes.length)];
                        int[] e = pal[r.nextInt(pal.length)];
                        int h = e.length > 3 ? 1 + r.nextInt(e[3]) : 1;
                        int data = e[1] + (e[2] > 0 ? r.nextInt(e[2]) : 0);
                        int y0 = 63 + r.nextInt(2);
                        for (int k = 0; k < h; k++) {
                            b.put(x, y0 + k, z, e[0], data);
                        }
                    }
                }
            }
        })).keys(0.4, 0.2, 0.5, 0.05));
        s.add(new Scenario("speed-jump-boost", 0.5, 66, 0.5, both(floor(1, 0, 63, 12), scatter(64, 12, 0.4, SOLIDS)))
                .effects(1, -1, 1));
        s.add(new Scenario("slowness", 0.5, 64, 0.5, both(floor(79, 0, 63, 12), scatter(64, 12, 0.3, SOLIDS)))
                .effects(-1, 1, -1));
        s.add(new Scenario("speed-ice", 0.5, 64, 0.5, floor(174, 0, 63, 12)).effects(2, -1, 3));
        s.add(new Scenario("flying", 0.5, 70, 0.5, both(floor(1, 0, 63, 12), scatter(64, 12, 0.3, SOLIDS)))
                .flying().keys(0.35, 0.3, 0.5, 0.0));
        s.add(new Scenario("flying-fluids", 0.5, 61, 0.5, both(floor(1, 0, 58, 12), (b, r) -> {
            // Flight through still and flowing water and lava (a flying player is not pushed by the flow,
            // EntityPlayer.isPushedByWater), with cobwebs, ladders, vines and soul sand on the way.
            for (int x = -12; x <= 12; x++) {
                for (int z = -12; z <= 12; z++) {
                    double f = r.nextDouble();
                    int depth = 1 + r.nextInt(5);
                    for (int k = 0; k < depth; k++) {
                        if (f < 0.55) {
                            b.put(x, 59 + k, z, r.nextInt(3) == 0 ? 9 : 8, r.nextInt(3) == 0 ? 0 : 1 + r.nextInt(7));
                        } else if (f < 0.7) {
                            b.put(x, 59 + k, z, r.nextInt(3) == 0 ? 11 : 10, r.nextInt(3) == 0 ? 0 : 1 + r.nextInt(7));
                        }
                    }
                    if (f >= 0.7 && f < 0.75) {
                        b.put(x, 59 + r.nextInt(4), z, 30, 0);
                    } else if (f >= 0.75 && f < 0.8) {
                        b.put(x, 59 + r.nextInt(4), z, 65, 2 + r.nextInt(4));
                    } else if (f >= 0.8 && f < 0.83) {
                        b.put(x, 59 + r.nextInt(4), z, 106, 1 + r.nextInt(15));
                    } else if (f >= 0.83 && f < 0.88) {
                        b.put(x, 59, z, 88, 0);
                    }
                }
            }
        })).flying().keys(0.35, 0.35, 0.5, 0.0));
        // The border's wall (stone to the collision query only, with World.isInsideBorder's one block of hysteresis):
        // shapes and fluids along it read their real neighbours.
        s.add(new Scenario("world-border", 0.5, 66, 0.5, both(floor(1, 0, 63, 12), scatter(64, 12, 0.3, SHAPES)))
                .border(0.0, 0.0, 9.0).keys(0.3, 0.15, 0.5, 0.05));
        s.add(new Scenario("world-border-outside", 8.5, 66, 0.5, both(floor(1, 0, 63, 15),
                scatter(64, 15, 0.15, SOLIDS))).border(0.0, 0.0, 9.0).radius(7.0).keys(0.3, 0.1, 0.5, 0.05));
        s.add(new Scenario("world-border-fluids", 0.5, 64, 0.5, both(floor(1, 0, 61, 12), (b, r) -> {
            for (int x = -7; x <= 7; x++) {
                for (int z = -7; z <= 7; z++) {
                    double f = r.nextDouble();
                    if (Math.abs(x) >= 3 && f < 0.5) {
                        int[] e = FLUIDS[r.nextInt(2)];
                        b.put(x, 62, z, e[0], e[1] + r.nextInt(e[2]));
                    } else if (f < 0.6) {
                        b.put(x, 62, z, 85, 0);
                    } else if (f < 0.65) {
                        b.put(x, 62, z, 65, 2 + r.nextInt(4));
                    }
                }
            }
        })).border(0.5, 0.5, 8.0).keys(0.4, 0.1, 0.5, 0.0));
        s.add(new Scenario("fall-on-slime-sneak", 0.5, 75, 0.5, both(floor(165, 0, 63, 12),
                scatter(64, 12, 0.2, new int[][]{{165, 0, 0, 2}, {1, 0, 0}}))).keys(0.5, 0.5, 0.3, 0.0));
        s.add(new Scenario("ladder-shaft", 0.5, 64, 0.5, (b, r) -> {
            // A 1x1 shaft 12 high: stone around, a ladder (facing the shaft) or vines on one or more walls.
            b.put(0, 63, 0, 1, 0);
            int[][] walls = {{0, -1, 3}, {0, 1, 2}, {-1, 0, 5}, {1, 0, 4}};
            int vineSides = 1 + r.nextInt(15);
            boolean vine = r.nextBoolean();
            int ladderWall = r.nextInt(4);
            for (int k = 0; k < 12; k++) {
                for (int[] w : walls) {
                    b.put(w[0], 64 + k, w[1], 1, 0);
                }
                if (k < 10) {
                    b.put(0, 64 + k, 0, vine ? 106 : 65, vine ? vineSides : walls[ladderWall][2]);
                }
            }
        }).keys(0.5, 0.3, 0.2, 0.05).radius(0.2));
        s.add(new Scenario("ladder-above-floor", 0.5, 64, 0.5, (b, r) -> {
            // A 2x1 shaft whose ladder (or vine) starts a block above the floor: the player jumps, ends the jump's
            // tick in the ladder's cell pushed against a wall and climbs from the next tick (a live PredictionA LowHop
            // before #91, in a corner beside a ladder).
            b.put(0, 63, 0, 1, 0);
            b.put(1, 63, 0, 1, 0);
            boolean vine = r.nextBoolean();
            int side = r.nextInt(3);
            for (int k = 0; k < 12; k++) {
                for (int x = -1; x <= 2; x++) {
                    for (int z = -1; z <= 1; z++) {
                        if (z != 0 || x == -1 || x == 2) {
                            b.put(x, 64 + k, z, 1, 0);
                        }
                    }
                }
                if (k >= 1 && k < 10) {
                    // West wall (facing east), or the north or south wall of the west cell.
                    int data = side == 0 ? 5 : side == 1 ? 3 : 2;
                    b.put(0, 64 + k, 0, vine ? 106 : 65, vine ? (side == 0 ? 2 : side == 1 ? 4 : 1) : data);
                }
            }
        }).keys(0.6, 0.2, 0.2, 0.0).radius(0.5));
        s.add(new Scenario("room", 0.5, 64, 0.5, (b, r) -> {
            // A 3x3 room: the player is against a wall most of the time (a server setback there rebuilds the box
            // from the position, an ulp inside the wall about two times in five).
            for (int x = -2; x <= 2; x++) {
                for (int z = -2; z <= 2; z++) {
                    b.put(x, 63, z, 1, 0);
                    if (x == -2 || x == 2 || z == -2 || z == 2) {
                        for (int k = 0; k < 3; k++) {
                            b.put(x, 64 + k, z, 1, 0);
                        }
                    }
                }
            }
        }).keys(0.3, 0.15, 0.5, 0.05).radius(1.5));
        s.add(new Scenario("terrain",0.5, 67, 0.5, terrain()).keys(0.3, 0.1, 0.5, 0.05));
        s.add(new Scenario("terrain-sneak", 0.5, 67, 0.5, terrain()).keys(0.2, 0.7, 0.3, 0.05));
        s.add(new Scenario("pillars-sneak", 0.5, 67, 0.5, both(floor(1, 0, 60, 12), (b, r) -> {
            b.put(0, 64, 0, 1, 0);
            for (int x = -12; x <= 12; x++) {
                for (int z = -12; z <= 12; z++) {
                    if (r.nextDouble() < 0.6) {
                        int h = 1 + r.nextInt(3);
                        for (int k = 0; k < h; k++) {
                            b.put(x, 61 + k + (4 - h), z, k == h - 1 && r.nextInt(4) == 0 ? 44 : 1, 0);
                        }
                    }
                }
            }
        })).keys(0.15, 0.85, 0.1, 0.05).radius(4));
        // A floor with holes a block deep, sneaking almost always and new keys every tick (an item now and then): held
        // at an edge often, by keys the last tick did not have.
        s.add(new Scenario("holes-sneak-flicker", 0.5, 64, 0.5, both(floor(1, 0, 62, 12), (b, r) -> {
            for (int x = -12; x <= 12; x++) {
                for (int z = -12; z <= 12; z++) {
                    if ((x == 0 && z == 0) || r.nextDouble() < 0.55) {
                        b.put(x, 63, z, 1, 0);
                    }
                }
            }
        })).keys(0.08, 0.95, 0.1, 0.3).radius(5).hold(1));
        return Collections.unmodifiableList(s);
    }

    /**
     * Hills of stone with slab and stair tops: neighbouring cells differ by half a block or a block, so the player
     * steps, jumps and stands at edges all the time.
     */
    static Layout terrain() {
        return (b, r) -> {
            int size = 12;
            int[][] h = new int[2 * size + 1][2 * size + 1];
            for (int x = -size; x <= size; x++) {
                for (int z = -size; z <= size; z++) {
                    int base = x == -size ? 4 : h[x + size - 1][z + size];
                    int left = z == -size ? base : h[x + size][z + size - 1];
                    int v = (base + left) / 2 + r.nextInt(3) - 1;
                    h[x + size][z + size] = Math.max(0, Math.min(8, v));
                }
            }
            for (int x = -size; x <= size; x++) {
                for (int z = -size; z <= size; z++) {
                    int half = h[x + size][z + size];
                    int full = half / 2;
                    for (int k = 0; k <= full; k++) {
                        b.put(x, 62 + k, z, 1, 0);
                    }
                    if ((half & 1) == 1) {
                        int kind = r.nextInt(3);
                        b.put(x, 63 + full, z, kind == 0 ? 44 : kind == 1 ? 53 : 67, kind == 0 ? 0 : r.nextInt(8));
                    }
                }
            }
        };
    }
}
