package com.rajozost.anticheat.spigot.engine.modern;

import org.bukkit.entity.Player;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/** What a modern server's own classes tell of its entities: how large each type is, and what a player wears. */
final class ServerEntities {

    private static final String ITEM = "net.minecraft.world.item.Item";
    private static final String STACK = "net.minecraft.world.item.ItemStack";
    private static final String SLOT = "net.minecraft.world.entity.EquipmentSlot";

    private static final MethodHandle GET_WORN = ServerBlocks.find("net.minecraft.world.entity.LivingEntity",
            "getItemBySlot", STACK, ServerBlockReader.type(SLOT))
            .asType(MethodType.methodType(Object.class, Object.class, Object.class));
    private static final MethodHandle GET_ITEM = ServerBlocks.find(STACK, "getItem", ITEM)
            .asType(MethodType.methodType(Object.class, Object.class));
    private static final Object FEET = ServerBlockReader.constant(SLOT, "FEET");
    private static final Object LEATHER_BOOTS = ServerBlockReader.constant("net.minecraft.world.item.Items",
            "LEATHER_BOOTS");

    private ServerEntities() {
    }

    /** {@code PowderSnowBlock.canEntityWalkOnPowderSnow}. Main thread, or a drain lane; it allocates nothing. */
    static boolean leatherBoots(Player player) {
        try {
            Object worn = (Object) GET_WORN.invokeExact(ServerBlocks.player(player), FEET);
            return (Object) GET_ITEM.invokeExact(worn) == LEATHER_BOOTS;
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }

    /** At startup, {@code EntityType.getDimensions}: width and height by name ({@code minecraft:pig}). */
    static Map<String, double[]> sizes() throws ReflectiveOperationException {
        Object registry = Class.forName("net.minecraft.core.registries.BuiltInRegistries").getField("ENTITY_TYPE").get(null);
        Method name = Class.forName("net.minecraft.core.Registry").getMethod("getKey", Object.class);
        Method size = Class.forName("net.minecraft.world.entity.EntityType").getMethod("getDimensions");
        Class<?> dimensions = Class.forName("net.minecraft.world.entity.EntityDimensions");
        Method width = dimensions.getMethod("width");
        Method height = dimensions.getMethod("height");
        Map<String, double[]> sizes = new HashMap<>();
        for (Object type : (Iterable<?>) registry) {
            Object box = size.invoke(type);
            sizes.put(name.invoke(registry, type).toString(),
                    new double[]{(Float) width.invoke(box), (Float) height.invoke(box)});
        }
        return sizes;
    }
}
