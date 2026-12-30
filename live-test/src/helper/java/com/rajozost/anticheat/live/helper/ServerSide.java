package com.rajozost.anticheat.live.helper;

import org.bukkit.Bukkit;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** The server's own classes by Mojang's names, as Cryon on it finds them: before 1.20.5 it has Spigot's. */
final class ServerSide {

    private final ClassLoader cryon = Bukkit.getPluginManager().getPlugin("Cryon").getClass().getClassLoader();
    private final Class<?> names = type("com.rajozost.anticheat.spigot.engine.modern.ServerNames");

    /** {@code name}: one of Cryon's, or of the server. */
    Class<?> type(String name) throws ReflectiveOperationException {
        return name.startsWith("com.rajozost.") ? Class.forName(name, true, cryon)
                : (Class<?>) ask("type", new Class<?>[] {String.class}, name);
    }

    Object constant(String owner, String name) throws ReflectiveOperationException {
        return ask("constant", new Class<?>[] {String.class, String.class}, owner, name);
    }

    Method method(String owner, String name, Class<?>... parameters) throws ReflectiveOperationException {
        Method m = (Method) ask("method", new Class<?>[] {String.class, String.class, Class[].class}, owner, name,
                parameters);
        m.setAccessible(true);
        return m;
    }

    Field field(String owner, String name) throws ReflectiveOperationException {
        return (Field) ask("publicField", new Class<?>[] {String.class, String.class}, owner, name);
    }

    ServerSide() throws ReflectiveOperationException {
    }

    private Object ask(String method, Class<?>[] types, Object... what) throws ReflectiveOperationException {
        Method m = names.getDeclaredMethod(method, types);
        m.setAccessible(true);
        return m.invoke(null, what);
    }
}
