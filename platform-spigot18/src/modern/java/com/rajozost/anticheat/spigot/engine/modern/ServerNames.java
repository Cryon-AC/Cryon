package com.rajozost.anticheat.spigot.engine.modern;

import org.bukkit.Bukkit;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * The server's own classes, methods and fields by the names Mojang gives them. Paper before 1.20.5 runs on Spigot's
 * names and carries the {@link #TABLE} from the one to the other in its jar; what Paper added itself has one name.
 */
final class ServerNames {

    private static final String TABLE = "META-INF/mappings/reobf.tiny";
    private static final String CRAFT = "org.bukkit.craftbukkit.";
    private static final String LEVEL = "net.minecraft.server.level.ServerLevel";
    /** Spigot's name for it. */
    private static final String SPIGOT_LEVEL = "net.minecraft.server.level.WorldServer";

    /** Null on a server with Mojang's names, and once {@link #forget} was called, until it is asked for again. */
    private static Table table;

    private ServerNames() {
    }

    static Class<?> type(String name) {
        Class<?> c = known(name);
        if (c == null) {
            throw new IllegalStateException("this server has no " + name);
        }
        return c;
    }

    /** Null if this server has none. */
    static Class<?> known(String name) {
        switch (name) {
            case "int":
                return int.class;
            case "float":
                return float.class;
            case "boolean":
                return boolean.class;
            default:
                break;
        }
        if (name.startsWith("[L")) {
            Class<?> of = known(name.substring(2, name.length() - 1));
            return of == null ? null : of.arrayType();
        }
        Table names = table();
        Class<?> c = load(names == null ? name : names.classes.getOrDefault(name, name));
        return c != null || !name.startsWith(CRAFT) ? c
                : load(Bukkit.getServer().getClass().getPackage().getName() + '.' + name.substring(CRAFT.length()));
    }

    static Method method(String owner, String name, Class<?>... parameters) {
        try {
            return method(type(owner), name, parameters);
        } catch (NoSuchMethodException e) {
            throw missing(owner, name, e);
        }
    }

    /** A public one, declared there or inherited. */
    static Method method(Class<?> owner, String name, Class<?>... parameters) throws NoSuchMethodException {
        return owner.getMethod(here(owner, name + signature(parameters), name), parameters);
    }

    /** What a public constant of the server's holds. */
    static Object constant(String owner, String name) {
        try {
            return publicField(owner, name).get(null);
        } catch (ReflectiveOperationException e) {
            throw missing(owner, name, e);
        }
    }

    static Field publicField(String owner, String name) {
        try {
            Class<?> c = type(owner);
            return c.getField(here(c, name, name));
        } catch (ReflectiveOperationException e) {
            throw missing(owner, name, e);
        }
    }

    static MethodHandle find(String owner, String name, String returns, Class<?>... parameters) {
        try {
            Method m = method(type(owner), name, parameters);
            // Covariant overrides leave bridges behind: take the method that returns what is meant.
            for (Method other : type(owner).getMethods()) {
                if (other.getName().equals(m.getName()) && other.getReturnType() == type(returns)
                        && Arrays.equals(other.getParameterTypes(), parameters)) {
                    m = other;
                }
            }
            return MethodHandles.lookup().unreflect(m);
        } catch (ReflectiveOperationException e) {
            throw missing(owner, name, e);
        }
    }

    /** A public constructor. */
    static MethodHandle maker(String owner, Class<?>... parameters) {
        try {
            return MethodHandles.lookup().unreflectConstructor(type(owner).getConstructor(parameters));
        } catch (ReflectiveOperationException e) {
            throw missing(owner, "new", e);
        }
    }

    /** One that is not public, declared there. */
    static MethodHandle hidden(String owner, String name, Class<?>... parameters) {
        try {
            Class<?> c = type(owner);
            Method m = c.getDeclaredMethod(here(c, name + signature(parameters), name), parameters);
            m.setAccessible(true);
            return MethodHandles.lookup().unreflect(m);
        } catch (ReflectiveOperationException e) {
            throw missing(owner, name, e);
        }
    }

    /** Reads a field declared there. */
    static MethodHandle field(String owner, String name) {
        return field(type(owner), name);
    }

    static MethodHandle field(Class<?> c, String name) {
        try {
            Field f = c.getDeclaredField(here(c, name, name));
            f.setAccessible(true);
            return MethodHandles.lookup().unreflectGetter(f);
        } catch (ReflectiveOperationException e) {
            throw missing(c.getName(), name, e);
        }
    }

    /** Whether {@code owner} declares a field of that name. */
    static boolean hasField(String owner, String name) {
        Class<?> c = known(owner);
        if (c == null) {
            return false;
        }
        String here = here(c, name, name);
        return Arrays.stream(c.getDeclaredFields()).anyMatch(f -> f.getName().equals(here));
    }

    /** Once everything is looked up: the table takes ten megabytes. */
    static void forget() {
        table = null;
    }

    private static IllegalStateException missing(String owner, String name, ReflectiveOperationException e) {
        return new IllegalStateException("this server has no " + owner + "." + name, e);
    }

    /** What the server calls a member that {@code c} declares or inherits; {@code otherwise} if the table has none. */
    private static String here(Class<?> c, String member, String otherwise) {
        Table names = table();
        String here = names == null ? null : names.member(c, member);
        return here == null ? otherwise : here;
    }

    /** The parameters as the table writes them: {@code (Lnet/minecraft/core/BlockPos;I)}. */
    private static String signature(Class<?>... parameters) {
        Table names = table();
        StringBuilder s = new StringBuilder("(");
        for (Class<?> c : parameters) {
            String own = names == null ? null : names.mojang.get(c.getName());
            s.append(own == null ? c.descriptorString() : 'L' + own.replace('.', '/') + ';');
        }
        return s.append(')').toString();
    }

    private static Table table() {
        if (table == null && load(LEVEL) == null && load(SPIGOT_LEVEL) != null) {
            table = new Table();
        }
        return table;
    }

    private static Class<?> load(String name) {
        try {
            return Class.forName(name);
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    /** The lines are {@code c <Mojang's class> <here>} and below it {@code m <signature> <name> <here>}, {@code f} alike. */
    private static final class Table {

        final Map<String, String> classes = new HashMap<>();
        final Map<String, String> mojang = new HashMap<>();
        /** By {@code <Mojang's class>.<field>} or {@code <Mojang's class>.<method>(<parameters>)}. */
        private final Map<String, String> members = new HashMap<>();

        Table() {
            try (InputStream in = Bukkit.class.getClassLoader().getResourceAsStream(TABLE)) {
                if (in == null) {
                    throw new IllegalStateException("only Paper tells what this server calls its classes");
                }
                BufferedReader lines = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
                String owner = null;
                for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                    String[] parts = line.split("\t");
                    if (parts[0].equals("c")) {
                        owner = parts[1].replace('/', '.');
                        String here = parts[2].replace('/', '.');
                        classes.put(owner, here);
                        mojang.put(here, owner);
                    } else if (parts.length == 5) {
                        String parameters = parts[1].equals("m") ? parts[2].substring(0, parts[2].indexOf(')') + 1) : "";
                        members.put(owner + '.' + parts[3] + parameters, parts[4]);
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("cannot read what this server calls its classes", e);
            }
        }

        String member(Class<?> c, String member) {
            if (c == null) {
                return null;
            }
            String here = members.get(mojang.getOrDefault(c.getName(), c.getName()) + '.' + member);
            if (here == null) {
                here = member(c.getSuperclass(), member);
            }
            for (Class<?> i : c.getInterfaces()) {
                here = here == null ? member(i, member) : here;
            }
            return here;
        }
    }
}
