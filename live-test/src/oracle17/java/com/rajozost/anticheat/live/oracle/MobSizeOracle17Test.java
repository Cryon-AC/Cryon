package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.version.Protocols;
import net.minecraft.entity.DataWatcher;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLiving;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.AxisAlignedBB;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** As {@code MobSizeOracleTest}, against Mojang's own 1.7.10 mobs. */
class MobSizeOracle17Test {

    private static final double X = 8.5D;
    private static final double Y = 70.0D;
    private static final double Z = -8.5D;

    @BeforeAll
    static void bootstrap() {
        Bootstrap.func_151354_b();
    }

    @Test
    void everyMobHasVanillasBox() throws ReflectiveOperationException {
        // By reflection: the renamed jar has no inner-class attributes, so javac cannot name it.
        Class<?> watched = Class.forName(DataWatcher.class.getName() + "$WatchableObject");
        VanillaWorld17 world = new VanillaWorld17();
        MobBoxes boxes = new MobBoxes(Protocols.V1_7_6);
        for (MobVariant kind : MobVariant.all()) {
            Entity server = EntityList.createEntityByID(kind.type, world);
            if (!(server instanceof EntityLiving)) {
                continue;
            }
            NBTTagCompound tag = new NBTTagCompound();
            server.writeToNBT(tag);
            tag.setString("OwnerUUID", "");
            if (kind.tag != null) {
                tag.setInteger(kind.tag, kind.value);
            }
            server.readFromNBT(tag);

            Entity client = EntityList.createEntityByID(kind.type, world);
            client.setPositionAndRotation(X, Y, Z, 0.0F, 0.0F);
            for (Object o : server.getDataWatcher().getAllWatched()) {
                client.getDataWatcher().updateObject((Integer) watched.getMethod("getDataValueId").invoke(o),
                        watched.getMethod("getObject").invoke(o));
            }
            for (int tick = 0; tick < 3; tick++) {
                add(boxes, kind, false, client);
                client.onUpdate();
            }
            add(boxes, kind, false, client);
            // What each step of an update's interpolation does (onLivingUpdate).
            client.setPosition(X, Y, Z);
            add(boxes, kind, true, client);
        }
        // Giant, slime, ghast, magma cube, dragon, wither, bat, squid.
        boxes.check("53 55 56 62 63 64 65 94");
    }

    @Test
    void rabbitIsTheChickenViaRewindShows() {
        assertEquals(MobSizes.halfWidth(93, Protocols.V1_7_6), MobSizes.halfWidth(101, Protocols.V1_7_6));
        assertEquals(MobSizes.height(93, Protocols.V1_7_6), MobSizes.height(101, Protocols.V1_7_6));
    }

    private static void add(MobBoxes boxes, MobVariant kind, boolean moved, Entity e) {
        AxisAlignedBB b = e.boundingBox;
        boxes.add(kind, moved, b.minX - X, b.minY, b.minZ - Z, b.maxX - X, b.maxY, b.maxZ - Z);
    }
}
