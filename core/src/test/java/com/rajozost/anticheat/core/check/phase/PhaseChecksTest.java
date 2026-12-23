package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PhaseA/PhaseB against a simulated 1.8.9 client: {@code Entity.moveEntity} with its y, x, z clipping and the step
 * (both lift variants), in random worlds of full cubes (floors, walls, pillars, low ceilings, one-block steps and
 * overhangs), with sprint jumps, knockback, falls, position omission (M2), teleports into walls (ender pearls) and
 * blocks placed onto the player. Legitimate clients must never fail; phasing clients must be confirmed.
 */
class PhaseChecksTest {

    private static final long TICK = 50_000_000L;
    private static final int SELF = 7;
    private static final double W = PlayerBox.HALF_WIDTH;
    private static final double H = PlayerBox.HEIGHT;

    /** A world of full cubes, which PhaseChecks sees, and bottom slabs, which it does not (they only collide). */
    static final class World implements BlockView {
        final Set<Long> solid = new HashSet<>();
        final Set<Long> slabs = new HashSet<>();

        void slab(int x, int y, int z) {
            slabs.add(key(x, y, z));
        }

        boolean hasSlab(int x, int y, int z) {
            return slabs.contains(key(x, y, z));
        }

        void set(int x, int y, int z) {
            solid.add(key(x, y, z));
        }

        void clear(int x, int y, int z) {
            solid.remove(key(x, y, z));
        }

        boolean has(int x, int y, int z) {
            return solid.contains(key(x, y, z));
        }

        @Override
        public boolean solid(int x, int y, int z, long ackedSequence) {
            return has(x, y, z);
        }

        static long key(int x, int y, int z) {
            return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
        }
    }

    /** {minX, minY, minZ, maxX, maxY, maxZ}. */
    static double[] box(double x, double y, double z) {
        return new double[]{x - W, y, z - W, x + W, y + H, z + W};
    }

    static double[] offset(double[] b, double dx, double dy, double dz) {
        return new double[]{b[0] + dx, b[1] + dy, b[2] + dz, b[3] + dx, b[4] + dy, b[5] + dz};
    }

    /** The blocks' boxes touching {@code b} expanded by the motion ({@code World.getCollidingBoundingBoxes}). */
    static List<double[]> collisions(World w, double[] b, double dx, double dy, double dz) {
        double minX = b[0] + Math.min(0, dx);
        double minY = b[1] + Math.min(0, dy);
        double minZ = b[2] + Math.min(0, dz);
        double maxX = b[3] + Math.max(0, dx);
        double maxY = b[4] + Math.max(0, dy);
        double maxZ = b[5] + Math.max(0, dz);
        List<double[]> list = new ArrayList<>();
        for (int x = (int) Math.floor(minX); x < Math.floor(maxX + 1); x++) {
            for (int y = (int) Math.floor(minY) - 1; y < Math.floor(maxY + 1); y++) {
                for (int z = (int) Math.floor(minZ); z < Math.floor(maxZ + 1); z++) {
                    if (w.has(x, y, z)) {
                        list.add(new double[]{x, y, z, x + 1, y + 1, z + 1});
                    } else if (w.hasSlab(x, y, z)) {
                        list.add(new double[]{x, y, z, x + 1, y + 0.5D, z + 1});
                    }
                }
            }
        }
        return list;
    }

    // AxisAlignedBB.calculate?Offset(other = entity box, offset), "this" = block box c.
    static double yOff(double[] c, double[] e, double d) {
        if (e[3] > c[0] && e[0] < c[3] && e[5] > c[2] && e[2] < c[5]) {
            if (d > 0 && e[4] <= c[1]) {
                d = Math.min(d, c[1] - e[4]);
            } else if (d < 0 && e[1] >= c[4]) {
                d = Math.max(d, c[4] - e[1]);
            }
        }
        return d;
    }

    static double xOff(double[] c, double[] e, double d) {
        if (e[4] > c[1] && e[1] < c[4] && e[5] > c[2] && e[2] < c[5]) {
            if (d > 0 && e[3] <= c[0]) {
                d = Math.min(d, c[0] - e[3]);
            } else if (d < 0 && e[0] >= c[3]) {
                d = Math.max(d, c[3] - e[0]);
            }
        }
        return d;
    }

    static double zOff(double[] c, double[] e, double d) {
        if (e[3] > c[0] && e[0] < c[3] && e[4] > c[1] && e[1] < c[4]) {
            if (d > 0 && e[5] <= c[2]) {
                d = Math.min(d, c[2] - e[5]);
            } else if (d < 0 && e[2] >= c[5]) {
                d = Math.max(d, c[5] - e[2]);
            }
        }
        return d;
    }

    /** The simulated client: 1.8.9 moveEntity and a rough motion model (only the collisions need to be exact). */
    static final class Client {
        final World w;
        double x;
        double y;
        double z;
        double mx;
        double my;
        double mz;
        boolean onGround;

        Client(World w, double x, double y, double z) {
            this.w = w;
            this.x = x;
            this.y = y;
            this.z = z;
        }

        void move(double dx, double dy, double dz) {
            double[] start = box(x, y, z);
            double ox = dx;
            double oy = dy;
            double oz = dz;
            List<double[]> list = collisions(w, start, dx, dy, dz);
            double[] b = start;
            for (double[] c : list) {
                dy = yOff(c, b, dy);
            }
            b = offset(b, 0, dy, 0);
            boolean stepOk = onGround || (oy != dy && oy < 0);
            for (double[] c : list) {
                dx = xOff(c, b, dx);
            }
            b = offset(b, dx, 0, 0);
            for (double[] c : list) {
                dz = zOff(c, b, dz);
            }
            b = offset(b, 0, 0, dz);
            if (stepOk && (ox != dx || oz != dz)) {
                double sx = dx;
                double sy = dy;
                double sz = dz;
                double[] saved = b;
                double step = PlayerBox.STEP_HEIGHT;
                List<double[]> l2 = collisions(w, start, ox, step, oz);
                double[] b4 = start;
                double[] b5 = new double[]{start[0] + Math.min(0, ox), start[1], start[2] + Math.min(0, oz),
                        start[3] + Math.max(0, ox), start[4], start[5] + Math.max(0, oz)};
                double d9 = step;
                for (double[] c : l2) {
                    d9 = yOff(c, b5, d9);
                }
                b4 = offset(b4, 0, d9, 0);
                double d15 = ox;
                for (double[] c : l2) {
                    d15 = xOff(c, b4, d15);
                }
                b4 = offset(b4, d15, 0, 0);
                double d16 = oz;
                for (double[] c : l2) {
                    d16 = zOff(c, b4, d16);
                }
                b4 = offset(b4, 0, 0, d16);
                double[] b14 = start;
                double d17 = step;
                for (double[] c : l2) {
                    d17 = yOff(c, b14, d17);
                }
                b14 = offset(b14, 0, d17, 0);
                double d18 = ox;
                for (double[] c : l2) {
                    d18 = xOff(c, b14, d18);
                }
                b14 = offset(b14, d18, 0, 0);
                double d19 = oz;
                for (double[] c : l2) {
                    d19 = zOff(c, b14, d19);
                }
                b14 = offset(b14, 0, 0, d19);
                if (d15 * d15 + d16 * d16 > d18 * d18 + d19 * d19) {
                    dx = d15;
                    dz = d16;
                    dy = -d9;
                    b = b4;
                } else {
                    dx = d18;
                    dz = d19;
                    dy = -d17;
                    b = b14;
                }
                for (double[] c : l2) {
                    dy = yOff(c, b, dy);
                }
                b = offset(b, 0, dy, 0);
                if (sx * sx + sz * sz >= dx * dx + dz * dz) {
                    dx = sx;
                    dy = sy;
                    dz = sz;
                    b = saved;
                }
            }
            x = (b[0] + b[3]) / 2.0D;
            y = b[1];
            z = (b[2] + b[5]) / 2.0D;
            boolean collidedV = oy != dy;
            onGround = collidedV && oy < 0;
            if (ox != dx) {
                mx = 0;
            }
            if (oy != dy) {
                my = 0;
            }
            if (oz != dz) {
                mz = 0;
            }
        }
    }

    static final class Sim {
        final World world = new World();
        final List<Violation> flags = new ArrayList<>();
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        final PhaseChecks checks = new PhaseChecks(CheckConfig::defaults, flags::add);
        long now = TICK;
        double sentX = Double.NaN;
        double sentY;
        double sentZ;
        int sinceSent;

        Sim() {
            ctx.addTickListener(checks);
            ctx.addTickListener((p, n) -> checks.drain(world, false));
            ctx.serverJoinGame(0L, SELF);
        }

        /** One client tick at the client's position, with the 1.8.9 rule for leaving the position out. */
        void tick(Client c) {
            now += TICK;
            double dx = c.x - sentX;
            double dy = c.y - sentY;
            double dz = c.z - sentZ;
            boolean send = Double.isNaN(sentX) || dx * dx + dy * dy + dz * dz > 9.0E-4D || ++sinceSent >= 20;
            if (send) {
                sentX = c.x;
                sentY = c.y;
                sentZ = c.z;
                sinceSent = 0;
            }
            ctx.clientFlying(now, send, c.x, c.y, c.z, true, 0.0F, 0.0F, c.onGround);
        }

        /** A server teleport (an ender pearl landing) and the client's answer. */
        void teleport(Client c, double x, double y, double z) {
            ctx.serverPlayerPosLook(now, x, y, z, 0.0F, 0.0F, 0);
            ctx.clientFlying(now + 1, true, x, y, z, true, 0.0F, 0.0F, false);
            c.x = x;
            c.y = y;
            c.z = z;
            c.mx = c.my = c.mz = 0;
            sentX = x;
            sentY = y;
            sentZ = z;
        }

        long failures(CheckType t) {
            return checks.failures(t);
        }
    }

    /** A random arena: floor at y 63, scattered walls, pillars, steps, ceilings and holes. */
    static void arena(World w, Random r) {
        for (int x = -12; x <= 12; x++) {
            for (int z = -12; z <= 12; z++) {
                if (r.nextInt(30) != 0 || Math.abs(x) + Math.abs(z) < 3) {
                    w.set(x, 63, z);
                }
                if (Math.abs(x) == 12 || Math.abs(z) == 12) {
                    for (int y = 64; y < 70; y++) {
                        w.set(x, y, z);
                    }
                }
                if (Math.abs(x) + Math.abs(z) < 3) {
                    continue;
                }
                int roll = r.nextInt(40);
                if (roll == 0) {
                    w.set(x, 64, z);
                } else if (roll == 1) {
                    w.set(x, 64, z);
                    w.set(x, 65, z);
                } else if (roll == 2) {
                    w.set(x, 66, z);
                } else if (roll == 3) {
                    w.set(x, 65, z);
                } else if (roll == 4) {
                    w.set(x, 67, z);
                } else if (roll < 12) {
                    // Slabs: half steps that make the client step up onto (and next to) full cubes.
                    w.slab(x, 64, z);
                } else if (roll == 12) {
                    w.slab(x, 65, z);
                    w.set(x, 64, z);
                }
            }
        }
        // A lower floor under the holes, so falls land.
        for (int x = -12; x <= 12; x++) {
            for (int z = -12; z <= 12; z++) {
                w.set(x, 58, z);
            }
        }
    }

    @Test
    void legitimateMovementNeverFails() {
        long judged = 0;
        for (int seed = 0; seed < 60; seed++) {
            Random r = new Random(seed);
            Sim sim = new Sim();
            arena(sim.world, r);
            Client c = new Client(sim.world, 0.5D, 64.0D, 0.5D);
            sim.tick(c);
            float yaw = 0;
            for (int t = 0; t < 3000; t++) {
                if (r.nextInt(20) == 0) {
                    yaw = r.nextFloat() * 360.0F;
                }
                // Steer back to the middle when near the outer wall.
                if (Math.abs(c.x) > 9 || Math.abs(c.z) > 9) {
                    yaw = (float) Math.toDegrees(Math.atan2(c.x, -c.z));
                }
                double speed = c.onGround ? 0.13D : 0.026D;
                double fx = -Math.sin(Math.toRadians(yaw)) * speed;
                double fz = Math.cos(Math.toRadians(yaw)) * speed;
                if (r.nextInt(4) == 0) {
                    fx = fz = 0;
                }
                c.mx += fx;
                c.mz += fz;
                if (c.onGround && r.nextInt(6) == 0) {
                    c.my = 0.42D;
                    c.mx += -Math.sin(Math.toRadians(yaw)) * 0.2D;
                    c.mz += Math.cos(Math.toRadians(yaw)) * 0.2D;
                }
                if (r.nextInt(80) == 0) {
                    // Knockback or an explosion.
                    c.mx = (r.nextDouble() - 0.5D) * (r.nextInt(5) == 0 ? 3.0D : 0.9D);
                    c.mz = (r.nextDouble() - 0.5D) * (r.nextInt(5) == 0 ? 3.0D : 0.9D);
                    c.my = r.nextDouble() * 0.6D;
                }
                if (r.nextInt(300) == 0) {
                    // Sand falls or a block is placed where the player stands, between two ticks.
                    sim.world.set((int) Math.floor(c.x), (int) Math.floor(c.y + 1.0D), (int) Math.floor(c.z));
                }
                c.move(c.mx, c.my, c.mz);
                double friction = c.onGround ? 0.546D : 0.91D;
                c.mx *= friction;
                c.mz *= friction;
                c.my = (c.my - 0.08D) * 0.98D;
                if (r.nextInt(400) == 0) {
                    // An ender pearl landing against a wall: the server puts the box partly inside it.
                    int bx = (int) Math.floor(c.x);
                    int bz = (int) Math.floor(c.z);
                    sim.world.set(bx + 1, 64, bz);
                    sim.world.set(bx + 1, 65, bz);
                    sim.teleport(c, bx + 0.85D, Math.floor(c.y), c.z);
                }
                sim.tick(c);
                if (c.y < 55.0D || Math.abs(c.x) > 11.0D || Math.abs(c.z) > 11.0D) {
                    // Pushed out of the arena (through a wall it was teleported into): the server brings it back.
                    sim.teleport(c, 0.5D, 64.0D, 0.5D);
                }
            }
            judged += sim.checks.judged();
            assertEquals(0, sim.failures(CheckType.PHASE_A), "PhaseA seed " + seed + ": " + sim.flags);
            assertEquals(0, sim.failures(CheckType.PHASE_B), "PhaseB seed " + seed + ": " + sim.flags);
        }
        assertTrue(judged > 100_000, "judged " + judged);
    }

    @Test
    void stepsAndSneakingAlongEdgesNeverFail() {
        Sim sim = new Sim();
        World w = sim.world;
        for (int x = -5; x <= 20; x++) {
            for (int z = -3; z <= 3; z++) {
                w.set(x, 63, z);
                w.set(x, 69, z);
            }
        }
        // A staircase of full blocks under a ceiling at 69, walked up with jumps (the last steps hit the ceiling).
        for (int i = 0; i < 5; i++) {
            for (int z = -3; z <= 3; z++) {
                for (int y = 64; y <= 64 + i; y++) {
                    w.set(4 + i, y, z);
                }
            }
        }
        Client c = new Client(w, 0.5D, 64.0D, 0.5D);
        sim.tick(c);
        for (int t = 0; t < 400; t++) {
            c.mx += c.x > 18.0D ? 0.0D : c.onGround ? 0.13D : 0.026D;
            if (c.onGround && c.mx > 0 && t % 7 == 0) {
                c.my = 0.42D;
            }
            c.move(c.mx, c.my, c.mz);
            c.mx *= c.onGround ? 0.546D : 0.91D;
            c.my = (c.my - 0.08D) * 0.98D;
            sim.tick(c);
        }
        assertTrue(c.y > 66.0D, "climbed to " + c.y);
        assertEquals(0, sim.flags.size(), sim.flags.toString());
    }

    /** A floor one block thick over air, the player standing on it. */
    private static Sim floor(Client[] out) {
        Sim sim = new Sim();
        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                sim.world.set(x, 63, z);
                sim.world.set(x, 50, z);
            }
        }
        Client c = new Client(sim.world, 0.5D, 64.0D, 0.5D);
        c.onGround = true;
        out[0] = c;
        sim.tick(c);
        sim.tick(c);
        return sim;
    }

    @Test
    void vclipThroughTheFloorFailsPhaseB() {
        Client[] c = new Client[1];
        Sim sim = floor(c);
        c[0].y = 61.0D;
        sim.tick(c[0]);
        assertEquals(0, sim.failures(CheckType.PHASE_A));
        assertEquals(1, sim.failures(CheckType.PHASE_B));
        assertEquals(1, sim.checks.violations(CheckType.PHASE_B));
    }

    @Test
    void vclipIntoTheFloorFailsPhaseA() {
        Client[] c = new Client[1];
        Sim sim = floor(c);
        c[0].y = 63.0D;
        sim.tick(c[0]);
        assertEquals(1, sim.checks.violations(CheckType.PHASE_A));
        // Every later tick inside fails as well (the reference stays outside), also standing still.
        sim.tick(c[0]);
        c[0].y = 62.5D;
        sim.tick(c[0]);
        assertEquals(2, sim.failures(CheckType.PHASE_A));
    }

    @Test
    void hclipThroughAWallFailsPhaseB() {
        Sim sim = new Sim();
        for (int x = -4; x <= 8; x++) {
            for (int z = -4; z <= 4; z++) {
                sim.world.set(x, 63, z);
            }
        }
        for (int z = -4; z <= 4; z++) {
            sim.world.set(2, 64, z);
            sim.world.set(2, 65, z);
        }
        Client c = new Client(sim.world, 1.69D, 64.0D, 0.5D);
        sim.tick(c);
        sim.tick(c);
        c.x = 3.4D;
        sim.tick(c);
        assertEquals(0, sim.failures(CheckType.PHASE_A));
        assertEquals(1, sim.checks.violations(CheckType.PHASE_B));
    }

    @Test
    void creepingIntoAWallFailsPhaseA() {
        Sim sim = new Sim();
        for (int x = -4; x <= 8; x++) {
            for (int z = -4; z <= 4; z++) {
                sim.world.set(x, 63, z);
            }
        }
        for (int z = -4; z <= 4; z++) {
            sim.world.set(2, 64, z);
            sim.world.set(2, 65, z);
        }
        // Against the wall: box max x = 2.0.
        Client c = new Client(sim.world, 2.0D - W, 64.0D, 0.5D);
        sim.tick(c);
        sim.tick(c);
        // Small steps, each left out while within 0.03 of the last sent position.
        for (int i = 0; i < 40; i++) {
            c.x += 0.02D;
            sim.tick(c);
        }
        assertTrue(sim.checks.violations(CheckType.PHASE_A) > 0, sim.flags.toString());
        assertTrue(sim.flags.get(0).confirmed);
    }

    @Test
    void walkingOutOfABlockPlacedOnThePlayerPasses() {
        Client[] c = new Client[1];
        Sim sim = floor(c);
        sim.world.set(0, 64, 0);
        for (int i = 0; i < 10; i++) {
            c[0].x += 0.1D;
            sim.tick(c[0]);
        }
        assertEquals(0, sim.flags.size(), sim.flags.toString());
    }

    @Test
    void theTickAfterASetbackIsJudged() {
        Client[] c = new Client[1];
        Sim sim = floor(c);
        sim.teleport(c[0], 0.5D, 64.0D, 0.5D);
        c[0].y = 61.0D;
        sim.tick(c[0]);
        assertEquals(1, sim.failures(CheckType.PHASE_B));
    }

    /**
     * The client measures the 0.03 of a left-out position from the last one it sent as a move, not from its answer to a
     * teleport: it may be back there, and fall past the edge that the teleport put it on
     * ({@code VanillaClientTest}, {@code speed-jump-boost | relative | 7409}).
     */
    @Test
    void aTeleportAndAPositionLeftOutBackWhereItWasBefore() {
        for (int leftOut = 0; leftOut <= 1; leftOut++) {
            World world = new World();
            world.set(-5, 64, 1);
            Drained d = new Drained(world);
            d.send(-5.3161D, 65.0D, 1.6497D);
            d.answer(-5.2055D, 65.0D, 1.5342D);
            if (leftOut == 1) {
                d.leaveOut();
            }
            d.send(-5.4523D, 64.9216D, 1.7814D);
            for (int i = 0; i < 3; i++) {
                d.drain();
            }
            assertEquals(1 - leftOut, d.checks.failures(CheckType.PHASE_B), d.details().toString());
        }
    }

    /** A left-out position after a setback is no way back to where a cheat got through a block. */
    @Test
    void aPositionLeftOutAfterASetbackIsNoWayThroughABlock() {
        World world = new World();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                world.set(x, 63, z);
            }
        }
        Drained d = new Drained(world);
        d.send(0.5D, 64.0D, 0.5D);
        d.send(0.5D, 61.0D, 0.5D);
        for (int i = 1; i <= 5; i++) {
            d.answer(0.5D, 64.0D, 0.5D);
            d.leaveOut();
            d.send(0.5D, 60.9D, 0.5D);
            for (int drains = 0; drains < 3; drains++) {
                d.drain();
            }
            assertEquals(i + 1, d.checks.failures(CheckType.PHASE_B), d.details().toString());
        }
    }

    /**
     * A claimed position outside the world (beyond the 30,000,000 border, beyond +-1,000,000 in y, or not finite) is
     * not judged and leaves the reference where it was. Before, block cells were taken as saturated ints and the main
     * thread looped forever (only reachable with CrasherD off, which drops such packets).
     */
    @Test
    void aPositionOutsideTheWorldIsNotJudgedAndNeverHangs() {
        double[] values = {3.0E9D, -3.0E9D, 1.0E300D, -1.0E300D, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
                Double.NaN, 2.1475E9D, 3.1E7D, -3.1E7D};
        for (int axis = 0; axis < 3; axis++) {
            for (double v : values) {
                final int a = axis;
                assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                    Client[] c = new Client[1];
                    Sim sim = floor(c);
                    if (a == 0) {
                        c[0].x = v;
                    } else if (a == 1) {
                        c[0].y = v;
                    } else {
                        c[0].z = v;
                    }
                    sim.tick(c[0]);
                    assertEquals(0, sim.flags.size(), "axis " + a + " at " + v + ": " + sim.flags);
                    // The reference stayed on the floor: a vclip through it right after is still caught.
                    c[0].x = 0.5D;
                    c[0].y = 61.0D;
                    c[0].z = 0.5D;
                    sim.tick(c[0]);
                    assertEquals(1, sim.failures(CheckType.PHASE_B), "axis " + a + " at " + v);
                }, "axis " + axis + " at " + v);
            }
        }
    }

    // ---- a failure counts on a later drain ---------------------------------------------------------------------

    /** The platform's order: one drain per server tick, the marks run on the network thread before the next. */
    private static final class Later implements PhaseChecks.Marks {
        long queued;
        long done;
        boolean stuck;

        @Override
        public long queue() {
            return ++queued;
        }

        @Override
        public long done() {
            return done;
        }

        void ran() {
            if (!stuck) {
                done = queued;
            }
        }
    }

    /** Positions as sent, drained by a rule-abiding platform: {@code blocks} may be ahead of the client. */
    private static final class Drained {
        final List<Violation> flags = new ArrayList<>();
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        final PhaseChecks checks = new PhaseChecks(CheckConfig::defaults, flags::add);
        final Later marks = new Later();
        final BlockView blocks;
        long now = TICK;

        Drained(BlockView blocks) {
            this.blocks = blocks;
            ctx.addTickListener(checks);
            ctx.serverJoinGame(0L, SELF);
        }

        void send(double x, double y, double z) {
            now += TICK;
            ctx.clientFlying(now, true, x, y, z, true, 0.0F, 0.0F, false);
        }

        /** A flying packet without a position. */
        void leaveOut() {
            now += TICK;
            ctx.clientFlying(now, false, 0.0D, 0.0D, 0.0D, true, 0.0F, 0.0F, false);
        }

        /** A server teleport and the client's answer. */
        void answer(double x, double y, double z) {
            ctx.serverPlayerPosLook(now, x, y, z, 0.0F, 0.0F, 0);
            ctx.clientFlying(now + 1, true, x, y, z, true, 0.0F, 0.0F, false);
        }

        void drain() {
            checks.drain(blocks, null, false, false, marks);
            marks.ran();
        }

        List<String> details() {
            List<String> out = new ArrayList<>();
            for (Violation v : flags) {
                out.add(v.check + " " + v.detail);
            }
            return out;
        }
    }

    /** The moves behind one that waits keep the size the client had: half a player gets closer to a wall. */
    @Test
    void aSmallPlayerStaysSmallWhileAMoveWaits() {
        World world = new World();
        boolean[] recorded = new boolean[1];
        world.set(1, 82, 0);
        Drained d = new Drained((x, y, z, acked) -> x == 2 || world.has(x, y, z) && !recorded[0]);
        d.ctx.serverVersion(0L, Protocols.V1_21_11);
        d.ctx.clientVersion(0L, Protocols.V1_21_11);
        d.ctx.serverEntityAttribute(0L, SELF, ConnectionEvents.ATTRIBUTE_SCALE, 0.5F);
        d.ctx.serverTransaction(0L, 0, (short) -1, false);
        d.ctx.clientTransaction(1L, 0, (short) -1, true);
        d.marks.stuck = true;
        for (double x : new double[] {0.3D, 0.6D, 0.9D, 1.2D, 1.5D, 1.8D}) {
            d.send(x, 82.0D, 0.5D);
            d.drain();
        }
        assertTrue(d.checks.waiting(), "the block the server has ahead of the client");
        recorded[0] = true;
        d.marks.stuck = false;
        d.drain();
        d.drain();
        d.drain();
        assertEquals(new ArrayList<>(), d.details());
        assertFalse(d.checks.waiting());
        assertEquals(4, d.checks.judged());
    }

    /**
     * {@code /fill} and {@code /tp} in one server tick (or a rescue platform): the world has the blocks a tick before
     * the server writes them. The player falls into them, and on through them once its client has them.
     */
    @Test
    void aBlockTheServerHasNotSentYetIsNoPhase() {
        for (int recordedAt = 1; recordedAt <= 2; recordedAt++) {
            World world = new World();
            boolean[] recorded = new boolean[1];
            // Once its packet is recorded, the block was not on the client for the moves that did not answer it.
            Drained d = new Drained((x, y, z, acked) -> world.has(x, y, z) && !recorded[0]);
            d.send(0.5D, 81.0D, 0.5D);
            d.drain();
            for (int x = -1; x <= 1; x++) {
                for (int z = -1; z <= 1; z++) {
                    world.set(x, 80, z);
                }
            }
            double y = 81.0D;
            double motion = 0.0D;
            for (int tick = 1; tick <= 30; tick++) {
                motion = (motion - 0.08D) * (double) 0.98F;
                y += motion;
                d.send(0.5D, y, 0.5D);
                d.drain();
                recorded[0] |= tick >= recordedAt;
                assertEquals(0, d.flags.size(), "tick " + tick + " " + d.details());
            }
            assertTrue(!d.checks.waiting());
            assertEquals(0, d.checks.failures(CheckType.PHASE_A) + d.checks.failures(CheckType.PHASE_B));
        }
    }

    /** The move that waited turned out clean: the next is judged from it, inside the block the client has by then. */
    @Test
    void theMoveThatWaitedIsTheReferenceOfTheNext() {
        World world = new World();
        world.set(0, 80, 0);
        BlockView[] now = {new World()};
        Drained d = new Drained((x, y, z, acked) -> now[0].solid(x, y, z, acked));
        d.send(0.5D, 81.0D, 0.5D);
        d.drain();
        BlockView empty = now[0];
        now[0] = world;
        d.send(0.5D, 80.9D, 0.5D);
        d.drain();
        assertTrue(d.checks.waiting());
        now[0] = empty;
        d.drain();
        assertTrue(!d.checks.waiting());
        // The client has the block now, and moves on inside it.
        now[0] = world;
        for (int i = 0; i < 5; i++) {
            d.send(0.5D, 80.8D - 0.1D * i, 0.5D);
            d.drain();
        }
        d.drain();
        d.drain();
        assertEquals(0, d.flags.size(), d.details().toString());
    }

    /** The same moves, judged at once and on later drains: the same flags, two drains later, none lost. */
    @Test
    void aPhaseFailsAsBeforeTwoDrainsLater() {
        int flagged = 0;
        for (int seed = 0; seed < 200; seed++) {
            Random r = new Random(seed);
            World world = new World();
            arena(world, r);
            Drained later = new Drained(world);
            Drained once = new Drained(world);
            double x = 0.5D;
            double y = 64.0D;
            double z = 0.5D;
            for (int tick = 0; tick < 120; tick++) {
                // NoClip, HClip and VClip at random, also standing still in a block.
                double far = r.nextInt(12) == 0 ? 3.0D : 0.3D;
                if (r.nextInt(5) != 0) {
                    x = Math.max(-11.0D, Math.min(11.0D, x + (r.nextDouble() - 0.5D) * far));
                    z = Math.max(-11.0D, Math.min(11.0D, z + (r.nextDouble() - 0.5D) * far));
                    y = Math.max(62.0D, Math.min(69.0D, y + (r.nextDouble() - 0.5D) * far));
                }
                later.send(x, y, z);
                once.send(x, y, z);
                once.checks.drain(world, false);
                if (r.nextInt(6) != 0) {
                    later.drain();
                }
            }
            for (int i = 0; i < 4; i++) {
                later.drain();
            }
            assertEquals(once.details(), later.details(), "seed " + seed);
            flagged += once.flags.size();
        }
        assertTrue(flagged > 1000, "only " + flagged);
    }

    @Test
    void aPhaseCountsTwoDrainsAfterItsFirstLook() {
        World world = new World();
        world.set(0, 80, 0);
        Drained d = new Drained(world);
        d.send(0.5D, 81.0D, 0.5D);
        d.drain();
        d.send(0.5D, 80.5D, 0.5D);
        d.drain();
        assertTrue(d.checks.waiting() && d.checks.hasQueued() && d.checks.owns(0.5D, 80.5D, 0.5D));
        d.drain();
        assertEquals(0, d.flags.size());
        d.drain();
        assertEquals(1, d.flags.size());
        assertTrue(!d.checks.waiting());
    }

    /** The network thread is behind: nothing counts, nothing is lost, and what waits stays bounded. */
    @Test
    void aStuckNetworkThreadLosesNothingAndStaysBounded() {
        World world = new World();
        world.set(0, 80, 0);
        Drained d = new Drained(world);
        d.marks.stuck = true;
        d.send(0.5D, 81.0D, 0.5D);
        d.drain();
        for (int i = 0; i < 200; i++) {
            d.send(0.5D, 80.5D + 0.001D * i, 0.5D);
            d.drain();
        }
        assertEquals(0, d.flags.size());
        d.marks.stuck = false;
        for (int i = 0; i < 20; i++) {
            d.drain();
        }
        assertEquals(200, d.checks.failures(CheckType.PHASE_A));
    }

    /** In bed or offline: what waits is dropped with the queue. */
    @Test
    void aFrozenDrainDropsWhatWaits() {
        World world = new World();
        world.set(0, 80, 0);
        Drained d = new Drained(world);
        d.send(0.5D, 81.0D, 0.5D);
        d.drain();
        d.send(0.5D, 80.5D, 0.5D);
        d.drain();
        d.checks.drain(world, null, true, false, d.marks);
        assertTrue(!d.checks.waiting() && !d.checks.hasQueued());
        d.drain();
        d.drain();
        assertEquals(0, d.flags.size());
    }

    /** Against a wall, claimed a hair into it (less than counts as inside), and from there on through it. */
    @Test
    void aHairIntoAWallIsNoWayIn() {
        for (double hair : new double[] {0.0D, 1.0E-12D, 1.0E-8D, 9.0E-8D}) {
            World world = new World();
            for (int y = 64; y < 66; y++) {
                world.set(0, y, 5);
            }
            Drained d = new Drained(world);
            for (double z = 5.0D - W + hair; z < 7.0D; z += 0.2D) {
                d.send(0.5D, 64.0D, z);
                d.drain();
            }
            d.drain();
            d.drain();
            assertTrue(d.checks.failures(CheckType.PHASE_A) > 0, "a hair of " + hair);
        }
    }

    /** The setback that answers a phase starts a rounding error inside the same wall: the phase before it still counts. */
    @Test
    void aSetbackIntoTheWallDoesNotForgiveThePhaseBeforeIt() {
        World world = new World();
        for (int y = 64; y < 66; y++) {
            world.set(0, y, 5);
        }
        Drained d = new Drained(world);
        double z = 5.0D - (double) 0.3F + 4.0E-15D;
        d.send(0.5D, 64.0D, z);
        d.drain();
        d.send(0.5D, 64.0D, 4.9D);
        d.drain();
        assertTrue(d.checks.waiting());
        d.ctx.serverPlayerPosLook(d.now, 0.5D, 64.0D, z, 0.0F, 0.0F, 0);
        d.send(0.5D, 64.0D, z);
        d.send(0.5D, 64.0D, 4.8D);
        for (int i = 0; i < 3; i++) {
            d.drain();
        }
        assertEquals(1, d.checks.failures(CheckType.PHASE_A), d.details().toString());
    }
}
