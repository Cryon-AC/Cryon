package com.rajozost.anticheat.live.oracle;

import com.google.common.collect.ImmutableList;
import com.mojang.authlib.GameProfile;
import com.rajozost.anticheat.live.oracle.VehicleRide.Mount;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ItemSteerable;
import net.minecraft.world.entity.Saddleable;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;

/** What of 1.20.1 has another name or shape in other releases. */
final class Vanilla {

    static final String NAME = "1.20.1";
    static final int PROTOCOL = 763;
    /** A steering client drops a teleport, and a new ride ends a glide ({@code LivingEntity.aiStep}). */
    static final boolean GLIDES = false;

    private Vanilla() {
    }

    private static final class Rider extends Player {
        Rider(VehicleLevel level) {
            super(level, BlockPos.ZERO, 0.0F, new GameProfile(new UUID(0L, 1L), "rider"));
        }

        @Override
        public boolean isSpectator() {
            return false;
        }

        @Override
        public boolean isCreative() {
            return false;
        }

        @Override
        public boolean isLocalPlayer() {
            return true;
        }
    }

    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // Tags come from the data pack a server sends; without these water is no water to an entity.
        BuiltInRegistries.FLUID.bindTags(Map.of(
                FluidTags.WATER, List.of(holder(Fluids.WATER), holder(Fluids.FLOWING_WATER)),
                FluidTags.LAVA, List.of(holder(Fluids.LAVA), holder(Fluids.FLOWING_LAVA))));
    }

    private static Holder<Fluid> holder(Fluid fluid) {
        return BuiltInRegistries.FLUID.wrapAsHolder(fluid);
    }

    static Player rider(VehicleLevel level) {
        return new Rider(level);
    }

    static Entity vehicle(Mount mount, VehicleLevel level, Player rider) {
        return switch (mount) {
            case BOAT -> new Boat(level, 0.0D, 0.0D, 0.0D);
            case HORSE -> EntityType.HORSE.create(level);
            case PIG -> EntityType.PIG.create(level);
            case STRIDER -> EntityType.STRIDER.create(level);
        };
    }

    /** Saddles the vehicle, seats the rider and gives them the stick that steers it. */
    static void board(Entity vehicle, Player rider) {
        try {
            if (vehicle instanceof AbstractHorse) {
                Method flag = AbstractHorse.class.getDeclaredMethod("setFlag", int.class, boolean.class);
                flag.setAccessible(true);
                flag.invoke(vehicle, 4, true);
            } else if (vehicle instanceof Saddleable mount) {
                mount.equipSaddle(null);
                rider.getInventory().setItem(0, new ItemStack(vehicle.getType() == EntityType.PIG
                        ? Items.CARROT_ON_A_STICK : Items.WARPED_FUNGUS_ON_A_STICK));
            }
            field("passengers").set(vehicle, ImmutableList.of(rider));
            field("vehicle").set(rider, vehicle);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        if (vehicle.getControllingPassenger() != rider || !vehicle.isControlledByLocalInstance()) {
            throw new IllegalStateException(vehicle + " is not steered");
        }
    }

    private static Field field(String name) throws NoSuchFieldException {
        Field f = Entity.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    /** What {@code ClientLevel.tickNonPassenger} does before the vehicle's tick. */
    static void beforeTick(Entity vehicle) {
        vehicle.setOldPosAndRot();
        vehicle.tickCount++;
    }

    static void row(Entity boat, boolean left, boolean right, boolean up, boolean down) {
        ((Boat) boat).setInput(left, right, up, down);
    }

    static void jump(Entity horse, int power) {
        ((AbstractHorse) horse).onPlayerJump(power);
    }

    static void boost(Entity mount) {
        ((ItemSteerable) mount).boost();
    }

    /** {@code ClientPacketListener.handleMoveVehicle}. */
    static void place(Entity vehicle, double x, double y, double z) {
        vehicle.absMoveTo(x, y, z, vehicle.getYRot(), vehicle.getXRot());
    }

    /** The server's last word on where the vehicle was before the ride. */
    static void glide(Entity vehicle, Vec3 to) {
        vehicle.lerpTo(to.x, to.y, to.z, vehicle.getYRot(), vehicle.getXRot(), 3, true);
    }

    /** A motion as {@code ClientboundSetEntityMotionPacket} delivers it. */
    static Vec3 sent(Vec3 v) {
        return new Vec3((int) (v.x * 8000.0D) / 8000.0D, (int) (v.y * 8000.0D) / 8000.0D,
                (int) (v.z * 8000.0D) / 8000.0D);
    }
}
