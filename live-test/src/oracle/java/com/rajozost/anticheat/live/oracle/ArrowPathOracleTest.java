package com.rajozost.anticheat.live.oracle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.common.base.Predicates;
import com.rajozost.anticheat.core.sight.PathCube;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import net.minecraft.server.AxisAlignedBB;
import net.minecraft.server.DispenserRegistry;
import net.minecraft.server.Entity;
import net.minecraft.server.EntityArrow;
import net.minecraft.server.EntityMagmaCube;
import net.minecraft.server.EntityZombie;
import net.minecraft.server.IWorldAccess;
import net.minecraft.server.MathHelper;
import net.minecraft.server.MovingObjectPosition;
import net.minecraft.server.Vec3D;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The arrow path blocker's magma cube ({@link PathCube}) in a client's world, by Mojang's own code: what it stops, and
 * that it is in the way of nothing a player does.
 */
class ArrowPathOracleTest {

    private static final double EYE = 1.62D;

    @BeforeAll
    static void bootstrap() {
        DispenserRegistry.c();
    }

    /** As the client makes it from the spawn packet: its data, then its place. */
    private static EntityMagmaCube cube(VanillaWorld world, double x, double y, double z) {
        EntityMagmaCube cube = new EntityMagmaCube(world);
        cube.getDataWatcher().watch(0, (byte) 0x20);
        cube.getDataWatcher().watch(16, (byte) PathCube.SIZE);
        cube.i(16); // onDataWatcherUpdate
        cube.setPosition(x, y, z);
        return cube;
    }

    /** It neither moves nor shows, whatever it stands in, also with a mob in it. */
    @Test
    void itStandsStillAndNothingOfItShows() {
        for (int block : new int[] {0, 1, 8, 10, 51}) {
            VanillaWorld world = new VanillaWorld();
            for (int i = 0; i < 9 * 9 * 9; i++) {
                world.set(i % 9 - 4, 60 + i / 81, i / 9 % 9 - 4, block, 0);
            }
            List<Object> particles = new ArrayList<>();
            world.addIWorldAccess((IWorldAccess) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] {IWorldAccess.class}, (proxy, method, args) -> {
                        if (args.length > 7 && args[0] instanceof Integer) {
                            particles.add(args[0]);
                        }
                        return null;
                    }));
            EntityMagmaCube cube = cube(world, 0.5D, 62D, 0.5D);
            EntityZombie zombie = new EntityZombie(world);
            zombie.setPosition(1D, 62D, 1D);
            world.vehicles.add(cube);
            world.vehicles.add(zombie);
            for (int tick = 0; tick < 300; tick++) {
                cube.t_();
                assertEquals(0.5D, cube.locX);
                assertEquals(62D, cube.locY);
                assertEquals(0.5D, cube.locZ);
                assertFalse(cube.isBurning(), "burns in " + block);
                assertTrue(cube.isInvisible());
            }
            assertTrue(cube.isAlive());
            assertTrue(particles.isEmpty(), "particles in " + block + ": " + particles);
            assertEquals(4.08D, cube.getBoundingBox().e - cube.getBoundingBox().b, 1E-5D);
            assertNull(cube.S(), "stops nobody");
            assertNull(cube.j(zombie), "stops nobody");
        }
    }

    /** What a path mod does: vanilla's flight and vanilla's search for an entity in it. */
    @Test
    void everyPathOfAFullDrawEndsAtIt() {
        Random random = new Random(7L);
        PathCube place = new PathCube();
        for (int run = 0; run < 3_000; run++) {
            VanillaWorld world = new VanillaWorld();
            double x = random.nextDouble() * 64D - 32D;
            double y = 60D + random.nextDouble() * 32D + EYE;
            double z = random.nextDouble() * 64D - 32D;
            double yaw = random.nextDouble() * 360D;
            double pitch = random.nextDouble() * 120D - 60D;
            place.place(x, y, z, yaw, pitch, PathCube.CLEAR + random.nextDouble() * 6D);
            EntityMagmaCube cube = cube(world, place.x(), place.y(), place.z());
            world.getChunkAt(MathHelper.floor(cube.locX) >> 4, MathHelper.floor(cube.locZ) >> 4).a(cube);
            // As far beside its middle as the cube lets the look go before it follows.
            double end = pathEnd(world, x, y, z, yaw + random.nextDouble() * 8D - 4D, pitch + random.nextDouble() * 8D - 4D);
            assertTrue(end < 18D, "run " + run + ": the path goes on past " + end);
        }
    }

    private static double pathEnd(VanillaWorld world, double x, double y, double z, double yaw, double pitch) {
        double flat = Math.cos(Math.toRadians(pitch));
        Vec3D at = new Vec3D(x, y - 0.1D, z);
        double mx = -Math.sin(Math.toRadians(yaw)) * flat * 3D;
        double my = -Math.sin(Math.toRadians(pitch)) * 3D;
        double mz = Math.cos(Math.toRadians(yaw)) * flat * 3D;
        for (int tick = 0; tick < 40; tick++) {
            Vec3D to = at.add(mx, my, mz);
            AxisAlignedBB arrow = new AxisAlignedBB(at.a - 0.25D, at.b, at.c - 0.25D, at.a + 0.25D, at.b + 0.5D, at.c + 0.25D);
            for (Entity e : world.a((Entity) null, arrow.a(mx, my, mz).grow(1D, 1D, 1D), Predicates.<Entity>alwaysTrue())) {
                MovingObjectPosition hit = e.ad() ? e.getBoundingBox().grow(0.3D, 0.3D, 0.3D).a(at, to) : null;
                if (hit != null) {
                    return hit.pos.distanceSquared(new Vec3D(x, y, z)) <= 0D ? 0D
                            : Math.sqrt(hit.pos.distanceSquared(new Vec3D(x, y, z)));
                }
            }
            at = to;
            mx *= 0.99D;
            my = my * 0.99D - 0.05D;
            mz *= 0.99D;
        }
        return Double.MAX_VALUE;
    }

    /** Why it must be gone before an arrow comes: the client's own arrow turns back at it. */
    @Test
    void aClientsArrowBouncesOffIt() {
        for (boolean shown : new boolean[] {false, true}) {
            VanillaWorld world = new VanillaWorld();
            EntityArrow arrow = new EntityArrow(world, 0.5D, 64D, 0.5D);
            arrow.motZ = 3D;
            if (shown) {
                world.vehicles.add(cube(world, 0.5D, 62D, 10D));
            }
            for (int tick = 0; tick < 6; tick++) {
                arrow.t_();
            }
            assertEquals(shown, arrow.locZ < 10D, "arrow at " + arrow.locZ);
        }
    }

    /** A block built on a face the player can reach, and a click up to there, are never in its way. */
    @Test
    void everyBlockInReachCanBeBuilt() {
        Random random = new Random(11L);
        PathCube place = new PathCube();
        VanillaWorld world = new VanillaWorld();
        int close = 0;
        for (int run = 0; run < 200_000; run++) {
            double x = random.nextDouble();
            double y = 64D + random.nextDouble();
            double z = random.nextDouble();
            double yaw = random.nextDouble() * 360D;
            double pitch = random.nextDouble() * 180D - 90D;
            place.place(x, y, z, yaw, pitch, PathCube.CLEAR);
            EntityMagmaCube cube = cube(world, place.x(), place.y(), place.z());
            world.vehicles.clear();
            world.vehicles.add(cube);
            // A point 4.5 blocks away, near that look, and each block that has it.
            double clickYaw = Math.toRadians(yaw + random.nextGaussian() * 25D);
            double clickPitch = Math.toRadians(pitch + random.nextGaussian() * 25D);
            double px = x - Math.sin(clickYaw) * Math.cos(clickPitch) * 4.5D;
            double py = y - Math.sin(clickPitch) * 4.5D;
            double pz = z + Math.cos(clickYaw) * Math.cos(clickPitch) * 4.5D;
            int axis = random.nextInt(3);
            double bx = Math.floor(px) + (axis == 0 ? random.nextInt(3) - 1 : 0);
            double by = Math.floor(py) + (axis == 1 ? random.nextInt(3) - 1 : 0);
            double bz = Math.floor(pz) + (axis == 2 ? random.nextInt(3) - 1 : 0);
            AxisAlignedBB block = new AxisAlignedBB(bx, by, bz, bx + 1D, by + 1D, bz + 1D);
            if (!block.grow(1E-9D, 1E-9D, 1E-9D).a(new Vec3D(px, py, pz))) {
                // The point is not on this block: moved to the face between.
                double shift = axis == 0 ? near(px, bx) : axis == 1 ? near(py, by) : near(pz, bz);
                px = axis == 0 ? shift : px;
                py = axis == 1 ? shift : py;
                pz = axis == 2 ? shift : pz;
                if (Math.sqrt((px - x) * (px - x) + (py - y) * (py - y) + (pz - z) * (pz - z)) > 4.5D) {
                    continue;
                }
            }
            close++;
            assertTrue(world.a(block, (Entity) null), "run " + run + ": no block at " + bx + " " + by + " " + bz);
            assertNull(cube.getBoundingBox().grow(0.1D, 0.1D, 0.1D).a(new Vec3D(x, y, z), new Vec3D(px, py, pz)),
                    "under the crosshair");
        }
        assertTrue(close > 50_000, "blocks tried: " + close);
        // And the check does refuse a block in it.
        assertFalse(world.a(new AxisAlignedBB(place.x(), place.y() + 1D, place.z(), place.x() + 1D, place.y() + 2D,
                place.z() + 1D), (Entity) null));
    }

    private static double near(double v, double low) {
        return v < low ? low : low + 1D;
    }
}
