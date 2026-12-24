package com.rajozost.anticheat.live.oracle;

import com.google.common.collect.ImmutableList;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.rajozost.anticheat.live.oracle.VehicleRide.Mount;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.LpVec3;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ItemSteerable;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.animal.equine.Horse;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.monster.Strider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.boat.AbstractBoat;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** What of 26.4.1 has another name or shape in other releases. */
final class Vanilla {

    static final String NAME = "26.4.1";
    static final int PROTOCOL = 779;
    /** A steering client takes a teleport over three ticks, and a new ride does not end a glide. */
    static final boolean GLIDES = true;

    private Vanilla() {
    }

    private static final class Rider extends Player {
        Rider(VehicleLevel level) {
            super(level, new GameProfile(new UUID(0L, 1L), "rider"));
        }

        @Override
        public GameType gameMode() {
            return GameType.SURVIVAL;
        }

        @Override
        public boolean isLocalPlayer() {
            return true;
        }

        /** Items get their components from a server's data pack: this rider holds the stick without one. */
        @Override
        public boolean isHolding(Item item) {
            return item == Items.CARROT_ON_A_STICK || item == Items.WARPED_FUNGUS_ON_A_STICK;
        }
    }

    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // Tags come from the data pack a server sends; without these water is no water to an entity.
        bind(BuiltInRegistries.FLUID, "fluid", List.of(FluidTags.WATER, FluidTags.LAVA, FluidTags.SWIMMABLE,
                FluidTags.ENTITY_FLOATABLE));
        bind(BuiltInRegistries.ENTITY_TYPE, "entity_type", List.of(EntityTypeTags.CAN_FLOAT_WHILE_RIDDEN));
        bind(BuiltInRegistries.BLOCK, "block", List.of(BlockTags.SUPPRESSES_BOUNCE, BlockTags.STRIDER_WARM_BLOCKS));
    }

    /** The tags as the data pack inside Mojang's jar has them. */
    private static <T> void bind(Registry<T> registry, String folder, List<TagKey<T>> tags) {
        Map<TagKey<T>, List<Holder<T>>> bound = new HashMap<>();
        for (TagKey<T> tag : tags) {
            Set<Holder<T>> holders = new LinkedHashSet<>();
            read(registry, folder, tag.location().getPath(), holders);
            bound.put(tag, List.copyOf(holders));
        }
        registry.prepareTagReload(new TagLoader.LoadResult<>(registry.key(), bound)).apply();
    }

    private static <T> void read(Registry<T> registry, String folder, String tag, Set<Holder<T>> into) {
        String file = "/data/minecraft/tags/" + folder + "/" + tag + ".json";
        try (InputStream in = Entity.class.getResourceAsStream(file)) {
            for (JsonElement value : JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                    .getAsJsonObject().getAsJsonArray("values")) {
                String id = value.getAsString();
                if (id.startsWith("#")) {
                    read(registry, folder, Identifier.parse(id.substring(1)).getPath(), into);
                } else {
                    into.add(registry.get(Identifier.parse(id)).orElseThrow());
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException(file, e);
        }
    }

    static Player rider(VehicleLevel level) {
        return new Rider(level);
    }

    /** With a saddle on, and silent: a saddle's components and a block's sounds come from a server's data pack. */
    static Entity vehicle(Mount mount, VehicleLevel level, Player rider) {
        return switch (mount) {
            case BOAT -> new Boat(EntityTypes.OAK_BOAT, level, () -> Items.OAK_BOAT);
            case HORSE -> new Horse(EntityTypes.HORSE, level) {
                @Override
                public boolean isSaddled() {
                    return true;
                }

                @Override
                protected void playStepSound(BlockPos pos, BlockState state) {
                }
            };
            case PIG -> new Pig(EntityTypes.PIG, level) {
                @Override
                public boolean isSaddled() {
                    return true;
                }

                @Override
                public void playAmbientSound() {
                }

                @Override
                protected void playStepSound(BlockPos pos, BlockState state) {
                }
            };
            case STRIDER -> new Strider(EntityTypes.STRIDER, level) {
                @Override
                public boolean isSaddled() {
                    return true;
                }

                @Override
                protected void playStepSound(BlockPos pos, BlockState state) {
                }
            };
        };
    }

    /** Seats the rider. */
    static void board(Entity vehicle, Player rider) {
        try {
            field("passengers").set(vehicle, ImmutableList.of(rider));
            field("vehicle").set(rider, vehicle);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        if (vehicle.getControllingPassenger() != rider || !vehicle.isLocalInstanceAuthoritative()) {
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
        vehicle.commonTick();
    }

    static void row(Entity boat, boolean left, boolean right, boolean up, boolean down) {
        ((AbstractBoat) boat).setInput(left, right, up, down);
    }

    static void jump(Entity horse, int power) {
        ((AbstractHorse) horse).onPlayerJump(power);
    }

    static void boost(Entity mount) {
        ((ItemSteerable) mount).boost();
    }

    /** {@code ClientPacketListener.handleMoveVehicle}. */
    static void place(Entity vehicle, double x, double y, double z) {
        if (vehicle.isInterpolating()) {
            vehicle.getInterpolation().cancel();
        }
        vehicle.absSnapTo(x, y, z, vehicle.getYRot(), vehicle.getXRot());
    }

    /** The server's last word on where the vehicle was before the ride, or a teleport. */
    static void glide(Entity vehicle, Vec3 to) {
        vehicle.moveOrInterpolateTo(to, vehicle.getYRot(), vehicle.getXRot());
    }

    /** A motion as {@code ClientboundSetEntityMotionPacket} delivers it. */
    static Vec3 sent(Vec3 v) {
        ByteBuf wire = Unpooled.buffer();
        LpVec3.write(wire, v);
        return LpVec3.read(wire);
    }
}
