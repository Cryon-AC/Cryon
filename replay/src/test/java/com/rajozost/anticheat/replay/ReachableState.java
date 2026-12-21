package com.rajozost.anticheat.replay;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * The size of everything the anticheat holds for one connection, for {@link PacketFuzzTest}'s memory bound: a walk over
 * the object graph from a {@code PlayerContext} (its listeners reach every check), counting one unit per object, per
 * array slot and per collection entry. Only the anticheat's own classes ({@code com.rajozost.anticheat}, without this
 * replay harness, whose lambdas also hang on the context) are walked by reflection; JDK collections and maps count their
 * entries through their public API and are walked into, every other JDK object counts one. Arrays count their length,
 * so a ring buffer allocated once has a fixed size; a list or map that keeps growing shows.
 */
final class ReachableState {

    private static final String OWN = "com.rajozost.anticheat.";
    private static final String HARNESS = "com.rajozost.anticheat.replay.";
    private static final Map<Class<?>, Field[]> FIELDS = new HashMap<>();

    /** Units per top-level class (the biggest holders), filled by {@link #measure}. */
    final Map<String, Long> byOwner = new HashMap<>();
    long total;

    private ReachableState() {
    }

    static ReachableState measure(Object root) {
        ReachableState s = new ReachableState();
        s.walk(root);
        return s;
    }

    private void walk(Object root) {
        IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<>();
        ArrayDeque<Object[]> stack = new ArrayDeque<>();
        stack.push(new Object[]{root, "root"});
        while (!stack.isEmpty()) {
            Object[] top = stack.pop();
            Object o = top[0];
            String owner = (String) top[1];
            if (o == null || seen.put(o, Boolean.TRUE) != null) {
                continue;
            }
            Class<?> c = o.getClass();
            String name = c.getName();
            long units = 1;
            if (c.isArray()) {
                int n = Array.getLength(o);
                units += n;
                if (!c.getComponentType().isPrimitive()) {
                    for (int i = 0; i < n; i++) {
                        Object e = Array.get(o, i);
                        if (e != null) {
                            stack.push(new Object[]{e, owner});
                        }
                    }
                }
            } else if (o instanceof Collection) {
                Collection<?> col = (Collection<?>) o;
                units += col.size();
                for (Object e : snapshot(col)) {
                    if (e != null) {
                        stack.push(new Object[]{e, owner});
                    }
                }
            } else if (o instanceof Map) {
                Map<?, ?> map = (Map<?, ?>) o;
                units += map.size();
                for (Map.Entry<?, ?> e : snapshotEntries(map)) {
                    if (e.getKey() != null) {
                        stack.push(new Object[]{e.getKey(), owner});
                    }
                    if (e.getValue() != null) {
                        stack.push(new Object[]{e.getValue(), owner});
                    }
                }
            } else if (name.startsWith(OWN) && !name.startsWith(HARNESS)) {
                String next = owner.equals("root") || owner.equals("PlayerContext") || owner.equals("ContextListeners")
                        ? simple(name) : owner;
                for (Field f : fields(c)) {
                    try {
                        Object v = f.get(o);
                        if (v != null) {
                            stack.push(new Object[]{v, next});
                        }
                    } catch (IllegalAccessException e) {
                        throw new IllegalStateException(f.toString(), e);
                    }
                }
            }
            total += units;
            byOwner.merge(owner, units, Long::sum);
        }
    }

    private static String simple(String className) {
        String s = className.substring(className.lastIndexOf('.') + 1);
        int dollar = s.indexOf('$');
        return dollar > 0 ? s.substring(0, dollar) : s;
    }

    private static List<Object> snapshot(Collection<?> c) {
        return new ArrayList<>(c);
    }

    private static List<Map.Entry<?, ?>> snapshotEntries(Map<?, ?> m) {
        return new ArrayList<>(m.entrySet());
    }

    private static Field[] fields(Class<?> c) {
        Field[] cached = FIELDS.get(c);
        if (cached != null) {
            return cached;
        }
        List<Field> out = new ArrayList<>();
        for (Class<?> k = c; k != null && k.getName().startsWith(OWN); k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                    continue;
                }
                f.setAccessible(true);
                out.add(f);
            }
        }
        cached = out.toArray(new Field[0]);
        FIELDS.put(c, cached);
        return cached;
    }

    /** The {@code n} largest holders, for a failure message. */
    String top(int n) {
        List<Map.Entry<String, Long>> e = new ArrayList<>(byOwner.entrySet());
        e.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(n, e.size()); i++) {
            b.append(i == 0 ? "" : ", ").append(e.get(i).getKey()).append(' ').append(e.get(i).getValue());
        }
        return b.toString();
    }
}
