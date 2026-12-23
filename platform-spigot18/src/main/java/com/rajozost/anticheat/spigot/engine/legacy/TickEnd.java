package com.rajozost.anticheat.spigot.engine.legacy;

import org.bukkit.Bukkit;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Proxy;
import java.lang.reflect.Type;
import java.util.List;

/**
 * Runs a task at the end of the 1.8.8 server's tick: as the last of the things the server itself ticks ({@code
 * MinecraftServer.p}), behind the worlds, whose block changes have then been handed to the connections. Bukkit has no
 * such place: its scheduler runs before the worlds. Main thread.
 */
final class TickEnd {

    private TickEnd() {
    }

    /** Runs {@code task} every tick from now on. Returns what ends it. */
    static Runnable add(Runnable task) throws ReflectiveOperationException {
        Object server = Bukkit.getServer().getClass().getMethod("getServer").invoke(Bukkit.getServer());
        List<Object> ticked = ticked(server);
        Class<?> type = elementType(server);
        Object[] own = new Object[1];
        own[0] = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return ofObject(self, method, args);
            }
            task.run();
            return null;
        });
        ticked.add(own[0]);
        return () -> ticked.removeIf(t -> t == own[0]);
    }

    private static Object ofObject(Object self, Method method, Object[] args) {
        switch (method.getName()) {
            case "equals":
                return self == args[0];
            case "hashCode":
                return System.identityHashCode(self);
            default:
                return "Cryon's end of the tick";
        }
    }

    @SuppressWarnings("unchecked")
    private static List<Object> ticked(Object server) throws ReflectiveOperationException {
        Field field = field(server);
        field.setAccessible(true);
        return (List<Object>) field.get(server);
    }

    private static Class<?> elementType(Object server) throws NoSuchFieldException {
        return (Class<?>) ((ParameterizedType) field(server).getGenericType()).getActualTypeArguments()[0];
    }

    private static Field field(Object server) throws NoSuchFieldException {
        for (Class<?> c = server.getClass(); c != null; c = c.getSuperclass()) {
            if (c.getSimpleName().equals("MinecraftServer")) {
                Field field = c.getDeclaredField("p");
                Type type = field.getGenericType();
                if (field.getType() == List.class && type instanceof ParameterizedType
                        && ((ParameterizedType) type).getActualTypeArguments()[0] instanceof Class
                        && ((Class<?>) ((ParameterizedType) type).getActualTypeArguments()[0]).getSimpleName()
                                .equals("IUpdatePlayerListBox")) {
                    return field;
                }
            }
        }
        throw new NoSuchFieldException("p");
    }
}
