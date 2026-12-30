package com.rajozost.anticheat.live.client;

import sun.misc.Unsafe;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/** Reaches into a loaded client by the names of Mojang's source, private or not. */
final class Reach {

    private static final Unsafe UNSAFE = unsafe();
    private static final Map<Class<?>, Object> ZERO = Map.of(boolean.class, false, int.class, 0, long.class, 0L,
            float.class, 0.0F, double.class, 1.0D, Optional.class, Optional.empty());

    private final ClassLoader loader;
    private final Map<Class<?>, Map<String, Method>> methods = new HashMap<>();
    private final Map<Method, Map<Class<?>, Method>> overloads = new HashMap<>();

    Reach(ClassLoader loader) {
        this.loader = loader;
    }

    private static Unsafe unsafe() {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** A class under {@code net.minecraft}. */
    Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName("net.minecraft." + name, true, loader);
    }

    /** The first of the names this release has: some classes moved between releases. */
    Class<?> anyType(String... names) throws ClassNotFoundException {
        for (String name : names) {
            if (has(name)) {
                return type(name);
            }
        }
        throw new ClassNotFoundException(String.join(", ", names));
    }

    boolean has(String name) {
        try {
            return type(name) != null;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    /** An object of the class with nothing in it: no constructor ran. */
    Object hollow(Class<?> type) throws InstantiationException {
        return UNSAFE.allocateInstance(type);
    }

    static Field field(Class<?> type, String name) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (f.getName().equals(name)) {
                    f.setAccessible(true);
                    return f;
                }
            }
        }
        return null;
    }

    /** A boolean field, also a final one. */
    static void flag(Object o, String name, boolean value) {
        UNSAFE.putBoolean(o, UNSAFE.objectFieldOffset(field(o.getClass(), name)), value);
    }

    Object constant(String type, String name) throws ReflectiveOperationException {
        return field(type(type), name).get(null);
    }

    /** The first of the two that this release has. */
    Object constant(String type, String name, String older) throws ReflectiveOperationException {
        return constant(type, field(type(type), name) != null ? name : older);
    }

    static Object get(Object o, String name) throws ReflectiveOperationException {
        return field(o.getClass(), name).get(o);
    }

    /** Also a final field. */
    static void set(Object o, String name, Object value) {
        UNSAFE.putObject(o, UNSAFE.objectFieldOffset(field(o.getClass(), name)), value);
    }

    /** The method with this many arguments, null if there is none. */
    Method method(Class<?> type, String name, int arguments) {
        return methods.computeIfAbsent(type, t -> new HashMap<>()).computeIfAbsent(name + arguments, k -> {
            for (Class<?> c = type; c != null; c = c.getSuperclass()) {
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getName().equals(name) && m.getParameterCount() == arguments && !m.isBridge()) {
                        m.setAccessible(true);
                        return m;
                    }
                }
            }
            for (Method m : type.getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == arguments) {
                    m.setAccessible(true);
                    return m;
                }
            }
            return null;
        });
    }

    Object call(Object o, String name, Object... arguments) throws ReflectiveOperationException {
        Method m = method(o.getClass(), name, arguments.length);
        return invoke(m == null || takes(m, arguments) ? m : overload(o.getClass(), m, arguments), o, name, arguments);
    }

    private static boolean takes(Method m, Object... arguments) {
        Class<?>[] types = m.getParameterTypes();
        for (int i = 0; i < types.length; i++) {
            if (arguments[i] != null && !types[i].isPrimitive() && !types[i].isInstance(arguments[i])) {
                return false;
            }
        }
        return true;
    }

    /** The one of that name which takes the arguments, where {@link #method} found another. */
    private Method overload(Class<?> type, Method not, Object... arguments) {
        return overloads.computeIfAbsent(not, n -> new HashMap<>()).computeIfAbsent(arguments[0].getClass(), k -> {
            for (Class<?> c = type; c != null; c = c.getSuperclass()) {
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getName().equals(not.getName()) && m.getParameterCount() == arguments.length
                            && takes(m, arguments)) {
                        m.setAccessible(true);
                        return m;
                    }
                }
            }
            return not;
        });
    }

    Object callStatic(Class<?> type, String name, Object... arguments) throws ReflectiveOperationException {
        return invoke(method(type, name, arguments.length), null, name, arguments);
    }

    private static Object invoke(Method m, Object o, String name, Object... arguments)
            throws ReflectiveOperationException {
        if (m == null) {
            throw new NoSuchMethodException(name + " with " + arguments.length + " arguments of " + o);
        }
        try {
            return m.invoke(o, arguments);
        } catch (InvocationTargetException e) {
            throw new IllegalStateException(m.toString(), e.getCause());
        }
    }

    /** A record with these components ({@code name, value, ...}), the others 0, 1.0, false, empty or null. */
    static Object record(Class<?> type, Object... components) throws ReflectiveOperationException {
        RecordComponent[] all = type.getRecordComponents();
        if (all == null) {
            return plain(type, components);
        }
        Class<?>[] types = new Class<?>[all.length];
        Object[] values = new Object[all.length];
        for (int i = 0; i < all.length; i++) {
            types[i] = all[i].getType();
            values[i] = ZERO.get(types[i]);
            for (int k = 0; k < components.length; k += 2) {
                if (components[k].equals(all[i].getName())) {
                    values[i] = components[k + 1];
                }
            }
        }
        Constructor<?> constructor = type.getDeclaredConstructor(types);
        constructor.setAccessible(true);
        return constructor.newInstance(values);
    }

    /** The same of a class that became a record in a later release: those of these fields it has. */
    private static Object plain(Class<?> type, Object... components) throws ReflectiveOperationException {
        Object made = UNSAFE.allocateInstance(type);
        for (int k = 0; k < components.length; k += 2) {
            Field f = field(type, (String) components[k]);
            if (f != null) {
                f.setAccessible(true);
                f.set(made, components[k + 1]);
            }
        }
        return made;
    }

    /** The fields and what is in them, for a failure's message. */
    static String text(Object o) throws IllegalAccessException {
        StringBuilder text = new StringBuilder(o.getClass().getSimpleName());
        for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
                if (!Modifier.isStatic(f.getModifiers())) {
                    f.setAccessible(true);
                    text.append(' ').append(f.getName()).append('=').append(f.get(o));
                }
            }
        }
        return text.toString();
    }
}
