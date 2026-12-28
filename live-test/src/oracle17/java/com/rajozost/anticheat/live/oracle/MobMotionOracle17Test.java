package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.geometry.Aabb;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.SharedMonsterAttributes;
import net.minecraft.entity.monster.EntitySlime;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.AxisAlignedBB;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A 1.7.10 client moves mobs by their own motion too ({@code OwnMotion}). Mojang's own mob on the client, told what
 * a tracker sends of another one that walks, hops, is knocked back and falls off blocks, 0-6 ticks late: the box is
 * one the core holds possible, but for a mob within a rounding of an edge that falls off it on the client alone, or
 * that steps up a block there (400 seeds, 11 of 476,000 ticks for slimes, 32 for zombies): the core does not know the
 * client's blocks.
 */
class MobMotionOracle17Test {

    private static final int ID = 7;
    private static final int TICKS = 1200;
    private static final int SEEDS = Integer.getInteger("oracle.seeds", 40);

    @BeforeAll
    static void bootstrap() {
        Bootstrap.func_151354_b();
    }

    private final Aabb box = new Aabb();
    /** Per tick: how far the client's box was outside the server's path, and the radius the core gives it. */
    private final List<Double> beyond = new ArrayList<>();
    private final List<Double> radii = new ArrayList<>();
    private int missed;

    @Test
    void clientsMobIsWhereTheCoreHoldsItPossible() throws ReflectiveOperationException {
        check(54);
    }

    /** As above with sizes of 1 to 8, some changed on the way: a slime that gets its size moves too. */
    @Test
    void clientsSlimeIsWhereTheCoreHoldsItPossible() throws ReflectiveOperationException {
        check(55);
    }

    /** As above with a cow that grows up and is made young again: it moves as it gets its size, as a slime. */
    @Test
    void clientsCowIsWhereTheCoreHoldsItPossibleAsItGrows() throws ReflectiveOperationException {
        check(92);
    }

    private void check(int type) throws ReflectiveOperationException {
        for (int seed = 0; seed < SEEDS; seed++) {
            run(seed, type);
        }
        System.out.println("type " + type + ", 1.7 mobs outside the server's path: " + spread(beyond));
        System.out.println("type " + type + ", 1.7 mobs, radius: " + spread(radii));
        assertTrue(missed <= beyond.size() / 10_000, missed + " of " + beyond.size() + " ticks outside");
        assertTrue(beyond.get(beyond.size() - 1) > 0.2D, "the client's own motion shows");
    }

    private void run(int seed, int type) throws ReflectiveOperationException {
        Random random = new Random(seed);
        VanillaWorld17 world = ridges();
        VanillaWorld17 clientWorld = ridges();
        world.isRemote = type != 55; // a slime there would take its size as a client does
        EntityLivingBase server = (EntityLivingBase) EntityList.createEntityByID(type, world);
        EntityLivingBase client = (EntityLivingBase) EntityList.createEntityByID(type, clientWorld);
        server.setPosition(0.5D, 63.0D, 0.5D);
        // The same packets to a 1.7 and a 1.8 client: the second is the server's path alone.
        PlayerContext core = new PlayerContext(UUID.randomUUID(), "t");
        PlayerContext path = new PlayerContext(UUID.randomUUID(), "p");
        core.clientVersion(0L, 5);
        path.clientVersion(0L, 47);
        Consumer<Consumer<PlayerContext>> both = c -> {
            c.accept(core);
            c.accept(path);
        };
        both.accept(c -> c.serverJoinGame(0L, 1));
        int[] start = {fixed(server.posX), fixed(server.posY), fixed(server.posZ)};
        int[] sent = start;
        both.accept(c -> c.serverSpawnMob(0L, ID, type, start[0], start[1], start[2]));
        client.setPosition(sent[0] / 32.0D, sent[1] / 32.0D, sent[2] / 32.0D);
        if (type == 55) {
            byte size = (byte) (1 << random.nextInt(4));
            spawnSlimes(server, client, size, random);
            both.accept(c -> c.serverSlimeSize(0L, ID, size));
        }
        if (type == 92 && random.nextBoolean()) {
            both.accept(c -> c.serverMobBaby(0L, ID, true));
            server.getDataWatcher().updateObject(12, -1);
            client.getDataWatcher().updateObject(12, -1);
        }
        double[] motion = new double[3];
        ArrayDeque<Runnable> line = new ArrayDeque<>();
        ArrayDeque<Integer> due = new ArrayDeque<>();
        int delay = 0;
        short transaction = 0;
        for (int t = 1; t <= TICKS; t++) {
            long now = t * 50_000_000L;
            if (random.nextInt(25) == 0) {
                double angle = random.nextDouble() * 2.0D * Math.PI;
                double speed = random.nextBoolean() ? 0.4D : 0.1D;
                server.motionX = Math.cos(angle) * speed;
                server.motionZ = Math.sin(angle) * speed;
                server.motionY = speed == 0.4D ? 0.4D : server.motionY;
            }
            if (Math.abs(server.posX) > 30.0D || Math.abs(server.posZ) > 30.0D) {
                server.setPosition(0.5D, 63.0D, 0.5D);
            }
            server.onUpdate();
            if (type == 92 && random.nextInt(100) == 0) {
                boolean baby = random.nextBoolean();
                server.getDataWatcher().updateObject(12, baby ? -1 : 0);
                both.accept(c -> c.serverMobBaby(now, ID, baby));
                line.add(() -> client.getDataWatcher().updateObject(12, baby ? -1 : 0));
            }
            if (type == 55 && random.nextInt(200) == 0) {
                byte size = (byte) (1 + random.nextInt(8));
                resize(server, 0.51000005F * size);
                both.accept(c -> c.serverSlimeSize(now, ID, size));
                line.add(() -> client.getDataWatcher().updateObject(16, size));
            }
            if (t % 3 == 0) {
                double off = Math.max(Math.abs(server.motionX - motion[0]),
                        Math.max(Math.abs(server.motionY - motion[1]), Math.abs(server.motionZ - motion[2])));
                if (off > 0.02D) {
                    motion = new double[]{server.motionX, server.motionY, server.motionZ};
                    int[] v = {(int) (motion[0] * 8000.0D), (int) (motion[1] * 8000.0D), (int) (motion[2] * 8000.0D)};
                    both.accept(c -> c.serverEntityVelocity(now, ID, v[0], v[1], v[2]));
                    line.add(() -> {
                        client.motionX = v[0] / 8000.0D;
                        client.motionY = v[1] / 8000.0D;
                        client.motionZ = v[2] / 8000.0D;
                    });
                }
                int[] at = {fixed(server.posX), fixed(server.posY), fixed(server.posZ)};
                int dx = at[0] - sent[0];
                int dy = at[1] - sent[1];
                int dz = at[2] - sent[2];
                int[] to = at;
                boolean ground = server.onGround;
                boolean far = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz))) > 127;
                if (far) {
                    both.accept(c -> c.serverEntityTeleport(now, ID, to[0], to[1], to[2], ground));
                } else if (Math.abs(dx) >= 4 || Math.abs(dy) >= 4 || Math.abs(dz) >= 4 || t % 60 == 0) {
                    both.accept(c -> c.serverEntityRelativeMove(now, ID, dx, dy, dz, ground));
                } else {
                    at = null;
                }
                if (at != null) {
                    sent = at;
                    // S18 adds 1/64 (handleEntityTeleport).
                    double lift = far ? 1.0D / 64.0D : 0.0D;
                    line.add(() -> steps(client, to[0] / 32.0D, to[1] / 32.0D + lift, to[2] / 32.0D));
                }
            }
            short id = --transaction;
            both.accept(c -> c.serverTransaction(now, 0, id, false));
            line.add(() -> both.accept(c -> c.clientTransaction(now, 0, id, true)));
            while (due.size() < line.size()) {
                delay = Math.max(0, Math.min(6, delay + random.nextInt(3) - 1));
                due.add(t + delay);
            }
            while (!due.isEmpty() && due.peek() <= t) {
                due.remove();
                line.remove().run();
            }
            client.onUpdate();
            both.accept(c -> c.clientFlying(now, true, 0.5D, 70.0D, 0.5D, true, 0.0F, 0.0F, true));
            if (t > 10) {
                AxisAlignedBB b = client.boundingBox;
                double off = outside(core.mobs().get(ID), b);
                double radius = core.mobs().get(ID).maxRadius();
                if (off > 1.0E-6D) {
                    missed++;
                    System.out.println("seed " + seed + ", tick " + t + ": " + off + " outside, radius " + radius);
                }
                beyond.add(Math.max(0.0D, outside(path.mobs().get(ID), b)));
                radii.add(radius);
            }
        }
    }

    /** Sizes a server's slime and a client's, and seeds all that their constructors draw at random. */
    private static void spawnSlimes(EntityLivingBase server, EntityLivingBase client, byte size, Random random)
            throws ReflectiveOperationException {
        Field rand = Entity.class.getDeclaredField("rand");
        rand.setAccessible(true);
        rand.set(server, random); // its hops
        Field hop = EntitySlime.class.getDeclaredField("slimeJumpDelay");
        hop.setAccessible(true);
        hop.setInt(server, 10);
        server.rotationYaw = 360.0F * random.nextFloat();
        resize(server, 0.51000005F * size);
        server.setPosition(server.posX, server.posY, server.posZ);
        resize(client, 0.6F * (1 << random.nextInt(3))); // its constructor's, but the same each run
        client.setPosition(client.posX, client.posY, client.posZ);
        client.getDataWatcher().updateObject(16, size);
        server.getDataWatcher().updateObject(16, size);
        server.getEntityAttribute(SharedMonsterAttributes.maxHealth).setBaseValue(1000.0D); // its falls hurt
        server.setHealth(1000.0F);
    }

    /** A slime's box: 0.51 a step on a 1.8.8 server, 0.6 on a 1.7 client. */
    private static void resize(EntityLivingBase slime, float width) throws ReflectiveOperationException {
        Method set = Entity.class.getDeclaredMethod("setSize", float.class, float.class);
        set.setAccessible(true);
        set.invoke(slime, width, width);
    }

    /** Flat ground with ridges two blocks high. */
    private static VanillaWorld17 ridges() {
        VanillaWorld17 world = new VanillaWorld17();
        for (int x = -40; x <= 40; x++) {
            for (int z = -40; z <= 40; z++) {
                world.set(x, 60, z, 1, 0);
                if (Math.floorMod(x, 9) < 3) {
                    world.set(x, 61, z, 1, 0);
                    world.set(x, 62, z, 1, 0);
                }
            }
        }
        return world;
    }

    /** How far {@code shown} reaches outside the box of the nearest position {@code mob} may be at. */
    private double outside(TrackedPlayer mob, AxisAlignedBB shown) {
        assertTrue(!mob.degraded(), "followed");
        double least = Double.POSITIVE_INFINITY;
        for (int b = 0; b < mob.branchCount(); b++) {
            mob.branchBox(b, box).expand(mob.branchRadius(b));
            least = Math.min(least, Math.max(Math.max(box.minX - shown.minX, shown.maxX - box.maxX),
                    Math.max(Math.max(box.minY - shown.minY, shown.maxY - box.maxY),
                            Math.max(box.minZ - shown.minZ, shown.maxZ - box.maxZ))));
        }
        return least;
    }

    private static String spread(List<Double> values) {
        Collections.sort(values);
        int n = values.size();
        return String.format(Locale.ROOT, "median %.3f, 90%% %.3f, 99%% %.3f, most %.3f", values.get(n / 2),
                values.get(n * 9 / 10), values.get(n * 99 / 100), values.get(n - 1));
    }

    private static int fixed(double d) {
        return (int) Math.floor(d * 32.0D);
    }

    /** {@code setPositionAndRotation2}, which the server's jar lacks. */
    private static void steps(EntityLivingBase e, double x, double y, double z) throws IllegalStateException {
        try {
            set(e, "newPosX", x);
            set(e, "newPosY", y);
            set(e, "newPosZ", z);
            Field left = EntityLivingBase.class.getDeclaredField("newPosRotationIncrements");
            left.setAccessible(true);
            left.setInt(e, 3);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static void set(EntityLivingBase e, String field, double value) throws ReflectiveOperationException {
        Field f = EntityLivingBase.class.getDeclaredField(field);
        f.setAccessible(true);
        f.setDouble(e, value);
    }
}
