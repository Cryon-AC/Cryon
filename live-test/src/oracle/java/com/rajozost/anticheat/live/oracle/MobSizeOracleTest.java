package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import net.minecraft.server.AxisAlignedBB;
import net.minecraft.server.DataWatcher;
import net.minecraft.server.DispenserRegistry;
import net.minecraft.server.Entity;
import net.minecraft.server.EntityEnderCrystal;
import net.minecraft.server.EntityInsentient;
import net.minecraft.server.EntityPigZombie;
import net.minecraft.server.EntityTypes;
import net.minecraft.server.GenericAttributes;
import net.minecraft.server.NBTTagCompound;
import net.minecraft.server.World;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link MobSizes} against Mojang's own 1.8.8 mobs: each kind ({@link MobVariant}) is made as a server makes it, then
 * spawned in a client's world as {@code handleSpawnMob} does (the type, the position, the metadata) and ticked.
 */
class MobSizeOracleTest {

    private static final double X = 8.5D;
    private static final double Y = 70.0D;
    private static final double Z = -8.5D;

    @BeforeAll
    static void bootstrap() {
        DispenserRegistry.c();
    }

    @Test
    void everyMobHasVanillasBox() {
        VanillaWorld world = new VanillaWorld();
        MobBoxes boxes = new MobBoxes(Protocols.V1_8);
        for (MobVariant kind : MobVariant.all()) {
            Entity server = create(kind.type, world);
            if (!(server instanceof EntityInsentient)) {
                continue;
            }
            NBTTagCompound tag = new NBTTagCompound();
            server.e(tag);
            tag.setString("OwnerUUID", "");
            if (kind.tag != null) {
                tag.setInt(kind.tag, kind.value);
            }
            server.f(tag);

            Entity client = create(kind.type, world);
            client.setLocation(X, Y, Z, 0.0F, 0.0F);
            for (DataWatcher.WatchableObject o : server.getDataWatcher().c()) {
                client.getDataWatcher().watch(o.a(), o.b());
            }
            for (int tick = 0; tick < 3; tick++) {
                add(boxes, kind, false, client);
                client.t_();
            }
            add(boxes, kind, false, client);
            // What each step of an update's interpolation does (onLivingUpdate).
            client.setPosition(X, Y, Z);
            add(boxes, kind, true, client);
        }
        // Slimes have their size from the metadata (slimesHaveVanillasBox). Giant, slime, ghast, magma cube, dragon, wither, bat, guardian, squid.
        boxes.check("53 55 56 62 63 64 65 68 94");
    }

    /**
     * Slimes and magma cubes of every pair of sizes: spawned with one, moved or not, given the other, then moved. The
     * tracked box holds the client's at every step and is exactly it once an update came after the last size.
     */
    @Test
    void slimesHaveVanillasBox() {
        VanillaWorld world = new VanillaWorld();
        for (int type : new int[]{55, 62}) {
            for (int first = 1; first <= 10; first++) {
                for (int second = 1; second <= 10; second++) {
                    for (int movedBetween = 0; movedBetween < 2; movedBetween++) {
                        Entity client = create(type, world);
                        client.setLocation(X, Y, Z, 0.0F, 0.0F);
                        TrackedPlayer core = new TrackedPlayer(1, type, 272, 2240, -272, 0L);
                        long seq = 1L;
                        size(client, first);
                        core.spawnSlime(first);
                        step(client, core, seq++, false);
                        if (movedBetween == 1) {
                            move(client, core, seq);
                            step(client, core, ++seq, true);
                        }
                        size(client, second);
                        core.onSlimeSize(second, seq);
                        holds(client, core);
                        step(client, core, ++seq, false);
                        move(client, core, seq);
                        step(client, core, ++seq, true);
                    }
                }
            }
        }
    }

    private static void size(Entity client, int size) {
        client.getDataWatcher().watch(16, (byte) size);
        client.i(16); // The client is told of every entry, changed or not (updateWatchedObjectsFromList).
    }

    private static void move(Entity client, TrackedPlayer core, long seq) {
        core.onRelativeMove(0, 0, 0, seq);
        client.setPosition(X, Y, Z);
    }

    /** A tick with a motion of its own, which must not move the client's slime. */
    private static void step(Entity client, TrackedPlayer core, long acked, boolean exact) {
        client.motX = 0.3D;
        client.motY = 0.42D;
        client.t_();
        core.tick(acked);
        assertEquals(X, client.locX);
        assertEquals(Y, client.locY);
        holds(client, core);
        if (exact) {
            AxisAlignedBB b = client.getBoundingBox();
            assertEquals(b.d - X, core.halfWidth(), 1.0e-9D);
            assertEquals(b.e - Y, core.height(), 1.0e-9D);
        }
    }

    private static void holds(Entity client, TrackedPlayer core) {
        AxisAlignedBB b = client.getBoundingBox();
        double reach = Math.max(Math.max(X - b.a, b.d - X), Math.max(Z - b.c, b.f - Z));
        assertTrue(reach <= core.halfWidth() + 1.0e-9D, reach + " > " + core.halfWidth());
        assertTrue(b.e - Y <= core.height() + 1.0e-9D, (b.e - Y) + " > " + core.height());
    }

    @Test
    void endCrystalHasVanillasBox() {
        Entity crystal = new EntityEnderCrystal(new VanillaWorld());
        assertEquals(crystal.width / 2.0F, MobSizes.halfWidth(MobSizes.ENDER_CRYSTAL));
        assertEquals(crystal.length, MobSizes.height(MobSizes.ENDER_CRYSTAL));
    }

    private static void add(MobBoxes boxes, MobVariant kind, boolean moved, Entity e) {
        AxisAlignedBB b = e.getBoundingBox();
        boxes.add(kind, moved, b.a - X, b.b, b.c - Z, b.d - X, b.e, b.f - Z);
    }

    private static Entity create(int type, World world) {
        return type == 57 ? new PigZombie(world) : EntityTypes.a(type, world);
    }

    /** The renamed jar's own {@code initAttributes} names a field that is not there; the size is not in it. */
    private static final class PigZombie extends EntityPigZombie {
        PigZombie(World world) {
            super(world);
        }

        @Override
        protected void initAttributes() {
            getAttributeMap().b(GenericAttributes.maxHealth);
            getAttributeMap().b(GenericAttributes.c);
            getAttributeMap().b(GenericAttributes.MOVEMENT_SPEED);
            getAttributeMap().b(GenericAttributes.FOLLOW_RANGE);
            getAttributeMap().b(GenericAttributes.ATTACK_DAMAGE);
        }
    }
}
