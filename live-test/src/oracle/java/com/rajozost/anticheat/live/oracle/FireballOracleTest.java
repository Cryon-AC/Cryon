package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.tracking.Fireball;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.geometry.Aabb;
import net.minecraft.server.AxisAlignedBB;
import net.minecraft.server.DispenserRegistry;
import net.minecraft.server.EntityFireball;
import net.minecraft.server.EntityLargeFireball;
import net.minecraft.server.EntitySmallFireball;
import net.minecraft.server.EntityWitherSkull;
import net.minecraft.server.MovingObjectPosition;
import net.minecraft.server.World;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Fireballs} (AntiFireball) against Mojang's own {@code EntityFireball} in a client world: the same spawn,
 * positions and velocities, compared after every tick, and the facts AntiFireballA/B stand on (box, pick border, which
 * fireballs can be picked).
 */
class FireballOracleTest {

    private static final int ID = 7;
    private static final double TOLERANCE = 1.0E-9;

    /** The constructor {@code NetHandlerPlayClient.handleSpawnObject} uses; the impact does nothing on a client. */
    private static final class ClientFireball extends EntityFireball {
        ClientFireball(World world, double x, double y, double z, double ax, double ay, double az) {
            super(world, x, y, z, ax, ay, az);
        }

        @Override
        protected void a(MovingObjectPosition hit) {
        }
    }

    @BeforeAll
    static void bootstrap() {
        DispenserRegistry.c();
    }

    @Test
    void movesLikeVanilla() {
        World world = new VanillaWorld();
        Random random = new Random(42);
        double worst = 0.0D;
        for (int run = 0; run < 200; run++) {
            Fireballs model = new Fireballs();
            int fx = random.nextInt(6_400) - 3_200;
            int fy = 3_200 + random.nextInt(1_600);
            int fz = random.nextInt(6_400) - 3_200;
            int ax = random.nextInt(1_601) - 800;
            int ay = random.nextInt(1_601) - 800;
            int az = 1 + random.nextInt(800);
            long seq = 1;
            model.onSpawn(ID, Fireballs.LARGE, fx / 32.0D, fy / 32.0D, fz / 32.0D, ax / 8000.0D, ay / 8000.0D,
                    az / 8000.0D, seq++, 0.0D);
            EntityFireball vanilla = new ClientFireball(world, fx / 32.0D, fy / 32.0D, fz / 32.0D, ax / 8000.0D,
                    ay / 8000.0D, az / 8000.0D);
            for (int tick = 0; tick < 80; tick++) {
                if (tick % 10 == 9) {
                    int tx = (int) Math.floor(vanilla.locX * 32.0D) + random.nextInt(65) - 32;
                    int ty = (int) Math.floor(vanilla.locY * 32.0D) + random.nextInt(65) - 32;
                    int tz = (int) Math.floor(vanilla.locZ * 32.0D) + random.nextInt(65) - 32;
                    model.onTeleport(ID, tx / 32.0D, ty / 32.0D, tz / 32.0D, true, seq++);
                    if (!(Math.abs(vanilla.locX - tx / 32.0D) < 0.03125D
                            && Math.abs(vanilla.locY - ty / 32.0D) < 0.015625D
                            && Math.abs(vanilla.locZ - tz / 32.0D) < 0.03125D)) {
                        vanilla.setPosition(tx / 32.0D, ty / 32.0D, tz / 32.0D);
                    }
                }
                if (tick % 23 == 22) {
                    int vx = random.nextInt(16_001) - 8_000;
                    int vy = random.nextInt(16_001) - 8_000;
                    int vz = random.nextInt(16_001) - 8_000;
                    model.onVelocity(ID, vx / 8000.0D, vy / 8000.0D, vz / 8000.0D, seq++);
                    vanilla.motX = vx / 8000.0D;
                    vanilla.motY = vy / 8000.0D;
                    vanilla.motZ = vz / 8000.0D;
                }
                model.beforePick(seq, 0, 0.0D);
                Fireball f = model.get(ID);
                assertNotNull(f);
                assertEquals(1, f.branchCount(), "every packet certainly applied");
                worst = Math.max(worst, difference(f, vanilla, tick < 9));
                model.advance();
                vanilla.t_();
            }
        }
        assertTrue(worst < TOLERANCE, "largest box difference " + worst);
        System.out.println("fireball oracle: 200 flights x 80 ticks, largest box difference " + worst);
    }

    /** The top is compared until the first teleport: from then on the model leaves room for a lift out of blocks. */
    private static double difference(Fireball f, EntityFireball vanilla, boolean top) {
        Aabb box = f.branchBox(0, new Aabb());
        AxisAlignedBB v = vanilla.getBoundingBox();
        double d = Math.max(Math.abs(box.minX - v.a), Math.max(Math.abs(box.minY - v.b), Math.abs(box.minZ - v.c)));
        d = Math.max(d, Math.max(Math.abs(box.maxX - v.d), Math.abs(box.maxZ - v.f)));
        return top ? Math.max(d, Math.abs(box.maxY - v.e)) : d;
    }

    @Test
    void onlyLargeFireballsCanBePicked() {
        World world = new VanillaWorld();
        assertTrue(new EntityLargeFireball(world).ad());
        assertFalse(new EntitySmallFireball(world).ad());
        assertFalse(new EntityWitherSkull(world).ad());
        assertEquals(Fireballs.PICK_BORDER, new EntityLargeFireball(world).ao());
    }
}
