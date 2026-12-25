package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.tracking.Hangings;
import net.minecraft.entity.EntityHanging;
import net.minecraft.entity.item.EntityItemFrame;
import net.minecraft.entity.item.EntityPainting;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.AxisAlignedBB;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Hangings#box} against Mojang's own 1.7.10 {@code EntityPainting} and {@code EntityItemFrame}: every picture and
 * the frame, facing every way, with the border {@code getMouseOver} grows the box by.
 */
class HangingOracle17Test {

    private static final int X = -37;
    private static final int Y = 70;
    private static final int Z = 1205;
    /** 1.7.10 adds up in floats; the check allows for one step of them, on top of what they were off. */
    private static final double TOLERANCE = 2.0D * Math.ulp((float) Z);

    @BeforeAll
    static void bootstrap() {
        Bootstrap.func_151354_b();
    }

    @Test
    void everyPaintingAndItemFrameHasVanillasBox() throws ReflectiveOperationException {
        // By reflection: the renamed jar has no inner-class attributes, so javac cannot name it.
        Object[] pictures = Class.forName("net.minecraft.entity.item.EntityPainting$EnumArt").getEnumConstants();
        VanillaWorld17 world = new VanillaWorld17();
        int compared = 0;
        for (int facing = 0; facing < 4; facing++) {
            for (Object art : pictures) {
                EntityPainting painting = new EntityPainting(world);
                NBTTagCompound tag = hung(facing);
                tag.setString("Motive", (String) art.getClass().getField("title").get(art));
                painting.readEntityFromNBT(tag);
                compare(painting, painting.getWidthPixels() / 16, painting.getHeightPixels() / 16, facing);
                compared++;
            }
            EntityItemFrame frame = new EntityItemFrame(world);
            frame.readEntityFromNBT(hung(facing));
            compare(frame, 0, 0, facing);
            compared++;
        }
        assertEquals(4 * 27, compared);
    }

    /** 1.7.10 counts from the block of the wall: ViaRewind sends that one. */
    private static NBTTagCompound hung(int facing) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setByte("Direction", (byte) facing);
        tag.setInteger("TileX", X + (facing == 1 ? 1 : facing == 3 ? -1 : 0));
        tag.setInteger("TileY", Y);
        tag.setInteger("TileZ", Z + (facing == 0 ? -1 : facing == 2 ? 1 : 0));
        return tag;
    }

    private static void compare(EntityHanging vanilla, int width, int height, int facing) {
        assertTrue(vanilla.canBeCollidedWith(), "the crosshair picks it");
        double border = vanilla.getCollisionBorderSize();
        AxisAlignedBB b = vanilla.boundingBox;
        double[] expected = {b.minX - border, b.minY - border, b.minZ - border, b.maxX + border, b.maxY + border,
                b.maxZ + border};
        Hangings hangings = new Hangings();
        hangings.setVersion(5, 47);
        hangings.onSpawn(1, width, height, X, Y, Z, facing, 0L, 0L);
        double[] box = new double[6];
        hangings.forEach(h -> hangings.box(h, 0.0D, box));
        for (int i = 0; i < 6; i++) {
            assertEquals(expected[i], box[i], TOLERANCE, width + "x" + height + " facing " + facing + ", side " + i);
        }
    }
}
