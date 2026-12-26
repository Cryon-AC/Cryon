package com.rajozost.anticheat.live.oracle;

import com.rajozost.anticheat.core.tracking.Hangings;
import net.minecraft.server.AxisAlignedBB;
import net.minecraft.server.DispenserRegistry;
import net.minecraft.server.EntityHanging;
import net.minecraft.server.EntityItemFrame;
import net.minecraft.server.EntityPainting;
import net.minecraft.server.EntityPainting.EnumArt;
import net.minecraft.server.NBTTagCompound;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link Hangings#box} against Mojang's own 1.8.8 {@code EntityPainting} and {@code EntityItemFrame}: every picture and
 * the frame, facing every way, with the border {@code getMouseOver} grows the box by.
 */
class HangingOracleTest {

    private static final int X = -37;
    private static final int Y = 70;
    private static final int Z = 1205;

    @BeforeAll
    static void bootstrap() {
        DispenserRegistry.c();
    }

    @Test
    void everyPaintingAndItemFrameHasVanillasBox() {
        VanillaWorld world = new VanillaWorld();
        int compared = 0;
        for (int facing = 0; facing < 4; facing++) {
            for (EnumArt art : EnumArt.values()) {
                EntityPainting painting = new EntityPainting(world);
                NBTTagCompound tag = hung(facing);
                tag.setString("Motive", art.B);
                painting.a(tag);
                compare(painting, art.C / 16, art.D / 16, facing);
                compared++;
            }
            EntityItemFrame frame = new EntityItemFrame(world);
            frame.a(hung(facing));
            compare(frame, 0, 0, facing);
            compared++;
        }
        assertEquals(4 * 27, compared);
    }

    private static NBTTagCompound hung(int facing) {
        NBTTagCompound tag = new NBTTagCompound();
        tag.setByte("Facing", (byte) facing);
        tag.setInt("TileX", X);
        tag.setInt("TileY", Y);
        tag.setInt("TileZ", Z);
        return tag;
    }

    private static void compare(EntityHanging vanilla, int width, int height, int facing) {
        assertTrue(vanilla.ad(), "the crosshair picks it");
        double border = vanilla.ao();
        AxisAlignedBB b = vanilla.getBoundingBox();
        double[] expected = {b.a - border, b.b - border, b.c - border, b.d + border, b.e + border, b.f + border};
        Hangings hangings = new Hangings();
        hangings.setVersion(47, 47);
        hangings.onSpawn(1, width, height, X, Y, Z, facing, 0L, 0L);
        double[] box = new double[6];
        hangings.forEach(h -> hangings.box(h, 0.0D, box));
        for (int i = 0; i < 6; i++) {
            assertEquals(expected[i], box[i], 1.0e-5D, width + "x" + height + " facing " + facing + ", side " + i);
        }
    }
}
