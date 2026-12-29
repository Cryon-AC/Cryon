package com.rajozost.anticheat.spigot.engine.modern;

import org.bukkit.entity.Player;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/** What a modern server's own classes tell of its entities: how large each type is, and whether a player may glide. */
final class ServerEntities {

    private static final String ITEM = "net.minecraft.world.item.Item";
    static final String STACK = "net.minecraft.world.item.ItemStack";
    static final String SLOT = "net.minecraft.world.entity.EquipmentSlot";

    static final MethodHandle GET_WORN = ServerBlocks.find("net.minecraft.world.entity.LivingEntity",
            "getItemBySlot", STACK, ServerBlockReader.type(SLOT))
            .asType(MethodType.methodType(Object.class, Object.class, Object.class));
    static final MethodHandle GET_ITEM = ServerBlocks.find(STACK, "getItem", ITEM)
            .asType(MethodType.methodType(Object.class, Object.class));

    private static final Object[] SLOTS = ServerBlockReader.type(SLOT).getEnumConstants();
    private static final Object CHEST = ServerBlockReader.constant(SLOT, "CHEST");
    private static final Object ELYTRA = ServerBlockReader.constant("net.minecraft.world.item.Items", "ELYTRA");
    /** {@code LivingEntity.canGlideUsing}; null before 1.21.2. */
    private static final MethodHandle CAN_GLIDE = canGlide();

    private ServerEntities() {
    }

    /**
     * {@code LivingEntity.canGlide}: an elytra, from 1.21.2 on whatever has the component. Main thread, or a drain lane;
     * it allocates nothing.
     */
    static boolean glider(Player player) {
        try {
            Object p = ServerBlocks.player(player);
            if (CAN_GLIDE == null) {
                Object worn = (Object) GET_WORN.invokeExact(p, CHEST);
                return (Object) GET_ITEM.invokeExact(worn) == ELYTRA;
            }
            for (Object slot : SLOTS) {
                Object worn = (Object) GET_WORN.invokeExact(p, slot);
                if ((boolean) CAN_GLIDE.invokeExact(worn, slot)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }

    private static MethodHandle canGlide() {
        try {
            return MethodHandles.lookup().unreflect(ServerBlockReader.type("net.minecraft.world.entity.LivingEntity")
                    .getMethod("canGlideUsing", ServerBlockReader.type(STACK), ServerBlockReader.type(SLOT)))
                    .asType(MethodType.methodType(boolean.class, Object.class, Object.class));
        } catch (NoSuchMethodException e) {
            return null;
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** At startup, {@code EntityType.getDimensions}: width and height by name ({@code minecraft:pig}). */
    static Map<String, double[]> sizes() throws ReflectiveOperationException {
        Object registry = Class.forName("net.minecraft.core.registries.BuiltInRegistries").getField("ENTITY_TYPE").get(null);
        Class<?> kind = Class.forName("net.minecraft.world.entity.EntityType");
        // Not the registry's own: Paper takes that class's name for Spigot's of another one up to 1.21.11.
        Method name = kind.getMethod("getKey", kind);
        Method size = kind.getMethod("getDimensions");
        Class<?> dimensions = Class.forName("net.minecraft.world.entity.EntityDimensions");
        Method width = dimensions.getMethod("width");
        Method height = dimensions.getMethod("height");
        Map<String, double[]> sizes = new HashMap<>();
        for (Object type : (Iterable<?>) registry) {
            Object box = size.invoke(type);
            sizes.put(name.invoke(null, type).toString(),
                    new double[]{(Float) width.invoke(box), (Float) height.invoke(box)});
        }
        return sizes;
    }
}
