package com.rajozost.anticheat.live.oracle;

import net.minecraft.server.Entity;
import net.minecraft.server.EntityBoat;

import java.lang.reflect.Field;

/**
 * A boat as the client has it: vanilla's own tick on an {@code isClientSide} world, and what the client's packet
 * handlers do to it (the server jar does not have those: {@code setPositionAndRotation2}, {@code setVelocity},
 * {@code NetHandlerPlayClient.handleEntityMovement} and {@code handleEntityTeleport}).
 */
final class ClientVehicle {

    private static final Field STEPS = field("c");
    private static final Field TO_X = field("d");
    private static final Field TO_Y = field("e");
    private static final Field TO_Z = field("f");

    final EntityBoat boat;
    private double velocityX;
    private double velocityY;
    private double velocityZ;

    ClientVehicle(VanillaWorld world, int x, int y, int z) {
        boat = new EntityBoat(world, x / 32.0D, y / 32.0D, z / 32.0D);
    }

    private static Field field(String name) {
        try {
            Field f = EntityBoat.class.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    void move(int x, int y, int z, boolean onGround) {
        head(x / 32.0D, y / 32.0D, z / 32.0D);
        boat.onGround = onGround;
    }

    void teleport(int fx, int fy, int fz, boolean onGround) {
        double x = fx / 32.0D;
        double y = fy / 32.0D;
        double z = fz / 32.0D;
        if (Math.abs(boat.locX - x) < 0.03125D && Math.abs(boat.locY - y) < 0.015625D
                && Math.abs(boat.locZ - z) < 0.03125D) {
            head(boat.locX, boat.locY, boat.locZ);
        } else {
            head(x, y, z);
        }
        boat.onGround = onGround;
    }

    private void head(double x, double y, double z) {
        try {
            STEPS.setInt(boat, 8);
            TO_X.setDouble(boat, x);
            TO_Y.setDouble(boat, y);
            TO_Z.setDouble(boat, z);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        boat.motX = velocityX;
        boat.motY = velocityY;
        boat.motZ = velocityZ;
    }

    void velocity(int x, int y, int z) {
        velocityX = boat.motX = x / 8000.0D;
        velocityY = boat.motY = y / 8000.0D;
        velocityZ = boat.motZ = z / 8000.0D;
    }

    static boolean touches(Entity a, Entity b) {
        return a.getBoundingBox().grow(1.0E-6D, 1.0E-6D, 1.0E-6D).b(b.getBoundingBox());
    }
}
