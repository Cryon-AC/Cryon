package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.geometry.Aabb;
import net.minecraft.server.AxisAlignedBB;
import net.minecraft.server.DispenserRegistry;
import net.minecraft.server.EntityLiving;
import net.minecraft.server.EntityTypes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Mojang's own 1.8.8 animals and villagers on a client, as a server makes them babies, grown and babies again while they
 * move and stand, with the packets 0-4 ticks late: the box is always inside the core's, and exactly it once the client
 * has had an update after the last change.
 */
class MobGrowthOracleTest {

    private static final int[] TYPES = {90, 91, 92, 93, 95, 96, 98, 101, 120};
    private static final int ID = 7;
    private static final int SEEDS = 60;
    private static final int TICKS = 400;

    @BeforeAll
    static void bootstrap() {
        DispenserRegistry.c();
    }

    private final Aabb box = new Aabb();
    private int exact;
    private int cornered;

    @Test
    void theBoxOfAGrowingAnimalIsTheClients() throws ReflectiveOperationException {
        for (int type : TYPES) {
            for (int seed = 0; seed < SEEDS; seed++) {
                run(type, new Random(seed));
            }
        }
        assertTrue(exact > 40_000, "ticks with the exact box: " + exact);
        assertTrue(cornered > 1_000, "ticks with a box beside the animal: " + cornered);
    }

    private void run(int type, Random random) throws ReflectiveOperationException {
        EntityLiving client = (EntityLiving) EntityTypes.a(type, new VanillaWorld());
        PlayerContext core = new PlayerContext(UUID.randomUUID(), "t");
        core.clientVersion(0L, 47);
        core.serverJoinGame(0L, 1);
        int[] at = {272, 2240, -272};
        core.serverSpawnMob(0L, ID, type, at[0], at[1], at[2]);
        client.setLocation(at[0] / 32.0D, at[1] / 32.0D, at[2] / 32.0D, 0.0F, 0.0F);
        if (random.nextBoolean()) {
            age(client, true);
            core.serverMobBaby(0L, ID, true);
        }
        ArrayDeque<Runnable> line = new ArrayDeque<>();
        ArrayDeque<Integer> due = new ArrayDeque<>();
        int delay = 0;
        int quiet = 0;
        boolean placed = false;
        short transaction = 0;
        for (int t = 1; t <= TICKS; t++) {
            long now = t * 50_000_000L;
            quiet++;
            for (int packets = random.nextInt(40) < 3 ? 1 + random.nextInt(3) : 0; packets > 0; packets--) {
                quiet = 0;
                if (random.nextInt(3) == 0) {
                    boolean baby = random.nextBoolean();
                    core.serverMobBaby(now, ID, baby);
                    line.add(() -> age(client, baby));
                    placed = false;
                } else {
                    int dx = random.nextInt(9) - 4;
                    at[0] += dx;
                    double x = at[0] / 32.0D;
                    core.serverEntityRelativeMove(now, ID, dx, 0, 0, true);
                    line.add(() -> steps(client, x, at[1] / 32.0D, at[2] / 32.0D));
                    placed = true;
                }
            }
            short id = --transaction;
            core.serverTransaction(now, 0, id, false);
            line.add(() -> core.clientTransaction(now, 0, id, true));
            while (due.size() < line.size()) {
                delay = Math.max(0, Math.min(4, delay + random.nextInt(3) - 1));
                due.add(t + delay);
            }
            while (!due.isEmpty() && due.peek() <= t) {
                due.remove();
                line.remove().run();
            }
            client.t_();
            core.clientFlying(now, true, 0.5D, 70.0D, 0.5D, true, 0.0F, 0.0F, true);
            if (t > 6) {
                compare(client, core.mobs().get(ID), placed && quiet > 12);
            }
        }
    }

    private void compare(EntityLiving client, TrackedPlayer mob, boolean settled) {
        AxisAlignedBB shown = client.getBoundingBox();
        double least = Double.POSITIVE_INFINITY;
        for (int b = 0; b < mob.branchCount(); b++) {
            mob.branchBox(b, box).expand(mob.branchRadius(b));
            least = Math.min(least, Math.max(Math.max(box.minX - shown.a, shown.d - box.maxX),
                    Math.max(shown.e - box.maxY, Math.max(box.minZ - shown.c, shown.f - box.maxZ))));
        }
        assertTrue(least <= 1.0E-6D, "outside by " + least);
        assertTrue(client.length >= mob.certainHeight() - 1.0E-6D, "lower than the core's least");
        if (Math.abs((shown.a + shown.d) * 0.5D - client.locX) > 1.0E-6D) {
            cornered++;
        }
        if (settled) {
            exact++;
            assertEquals(client.width / 2.0F, mob.halfWidth(), 1.0E-7D);
            assertEquals(client.length, mob.height(), 1.0E-7D);
        }
    }

    private static void age(EntityLiving client, boolean baby) {
        client.getDataWatcher().watch(12, (byte) (baby ? -1 : 0));
    }

    /** {@code setPositionAndRotation2}, which the server's jar lacks. */
    private static void steps(EntityLiving e, double x, double y, double z) {
        try {
            set(e, "bd", x);
            set(e, "be", y);
            set(e, "bf", z);
            Field left = EntityLiving.class.getDeclaredField("bc");
            left.setAccessible(true);
            left.setInt(e, 3);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void set(EntityLiving e, String field, double value) throws ReflectiveOperationException {
        Field f = EntityLiving.class.getDeclaredField(field);
        f.setAccessible(true);
        f.setDouble(e, value);
    }
}
