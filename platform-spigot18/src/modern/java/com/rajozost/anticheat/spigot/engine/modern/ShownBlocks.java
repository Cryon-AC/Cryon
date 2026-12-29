package com.rajozost.anticheat.spigot.engine.modern;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Which block ViaVersion and ViaBackwards show a client that is older than the server, out of the mapping data they
 * rewrite its packets with. The answer is one of the server's own blocks: what the older release has, this one has too,
 * and its client moves on it as this server's does ({@link ServerBlockReader#release} names those a release changed). By
 * reflection, once per release at startup.
 */
final class ShownBlocks {

    private static final String API = "com.viaversion.viaversion.api.";

    private final Object protocols;
    private final Method byNumber;
    private final Method path;
    private final Method load;
    private final Method protocol;
    private final Method data;
    private final Method states;
    private final MethodHandle map;

    private ShownBlocks(ClassLoader via) throws ReflectiveOperationException {
        Class<?> release = Class.forName(API + "protocol.version.ProtocolVersion", true, via);
        Class<?> manager = Class.forName(API + "protocol.ProtocolManager", true, via);
        Object platform = Class.forName(API + "Via", true, via).getMethod("getManager").invoke(null);
        protocols = Class.forName(API + "ViaManager", true, via).getMethod("getProtocolManager").invoke(platform);
        byNumber = release.getMethod("getProtocol", int.class);
        path = manager.getMethod("getProtocolPath", release, release);
        load = manager.getMethod("completeMappingDataLoading", Class.class);
        protocol = Class.forName(API + "protocol.ProtocolPathEntry", true, via).getMethod("protocol");
        data = Class.forName(API + "protocol.Protocol", true, via).getMethod("getMappingData");
        states = Class.forName(API + "data.MappingData", true, via).getMethod("getBlockStateMappings");
        map = MethodHandles.publicLookup().unreflect(Class.forName(API + "data.Mappings", true, via)
                .getMethod("getNewId", int.class)).asType(MethodType.methodType(int.class, Object.class, int.class));
    }

    /**
     * Per block state id of the server the one of its own that a {@code client} is shown there, -1 where neither is
     * known; null if no ViaVersion here takes that client onto this server, or it cannot be asked.
     */
    static int[] of(int client, int server, int size) {
        Plugin via = Bukkit.getPluginManager().getPlugin("ViaVersion");
        try {
            return via == null ? null : new ShownBlocks(via.getClass().getClassLoader()).read(client, server, size);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Bukkit.getLogger().warning("[Cryon] Cannot ask ViaVersion what clients of protocol " + client
                    + " are shown: no block checks for them (" + e + ").");
            return null;
        }
    }

    private int[] read(int client, int server, int size) throws ReflectiveOperationException {
        Object old = byNumber.invoke(null, client);
        Object own = byNumber.invoke(null, server);
        List<?> down = (List<?>) path.invoke(protocols, old, own);
        List<?> up = (List<?>) path.invoke(protocols, own, old);
        if (down == null || up == null) {
            return null;
        }
        Object[] there = steps(down);
        Object[] back = steps(up);
        int[] shown = new int[size];
        Arrays.setAll(shown, id -> through(back, through(there, id)));
        return shown;
    }

    /** The mappings on the way from the server's end of a path to the client's. */
    private Object[] steps(List<?> path) throws ReflectiveOperationException {
        List<Object> steps = new ArrayList<>();
        for (int i = path.size() - 1; i >= 0; i--) {
            Object step = protocol.invoke(path.get(i));
            load.invoke(protocols, step.getClass());
            Object mapping = data.invoke(step);
            Object blocks = mapping == null ? null : states.invoke(mapping);
            if (blocks != null) {
                steps.add(blocks);
            }
        }
        return steps.toArray();
    }

    private int through(Object[] steps, int id) {
        try {
            for (int i = 0; i < steps.length && id >= 0; i++) {
                id = (int) map.invokeExact(steps[i], id);
            }
            return id;
        } catch (Throwable e) {
            throw ServerBlocks.failed(e);
        }
    }
}
