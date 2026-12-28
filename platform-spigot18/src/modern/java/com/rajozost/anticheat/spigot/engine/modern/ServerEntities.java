package com.rajozost.anticheat.spigot.engine.modern;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/** Asks a modern server, once at startup, how large each type of entity is ({@code EntityType.getDimensions}). */
final class ServerEntities {

    private ServerEntities() {
    }

    /** Width and height by name ({@code minecraft:pig}). */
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
