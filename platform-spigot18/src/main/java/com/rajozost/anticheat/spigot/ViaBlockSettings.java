package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.movement.ModernBlocks;

import java.lang.reflect.Method;

/**
 * What this server's ViaVersion does to the blocks of 1.13+ clients and to who pushes a 1.9+ one, as {@code
 * ModernBlocks} flags, from the configuration the running ViaVersion has loaded ({@code Via.getConfig()}, read by
 * reflection). Anything that cannot be read from it (no ViaVersion, an API without one of the settings, any error) knows
 * nothing: 0, so the shapes that depend on it stay uncertain, and a move among others is not judged.
 */
final class ViaBlockSettings {

    static final String VIA = "com.viaversion.viaversion.api.Via";
    static final String CONFIG = "com.viaversion.viaversion.api.configuration.ViaVersionConfig";

    private ViaBlockSettings() {
    }

    /** The flags from the running ViaVersion whose classes {@code loader} sees; 0 if not readable. */
    static int read(ClassLoader loader) {
        try {
            Class<?> via = Class.forName(VIA, true, loader);
            Object config = via.getMethod("getConfig").invoke(null);
            Class<?> type = Class.forName(CONFIG, false, loader);
            return of(config, type) | pushes(config, type);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return 0;
        }
    }

    /**
     * The flags from {@code config}, an instance of {@code type} ({@code ViaVersionConfig}): its
     * {@code isServersideBlockConnections}, {@code getBlockConnectionMethod}, {@code isVineClimbFix} and, where the
     * version has it, {@code isReduceBlockStorageMemory}. 0 if one of the first three is missing or fails.
     */
    static int of(Object config, Class<?> type) {
        if (config == null || type == null || !type.isInstance(config)) {
            return 0;
        }
        try {
            Object joins = type.getMethod("isServersideBlockConnections").invoke(config);
            Object method = type.getMethod("getBlockConnectionMethod").invoke(config);
            Object vineFix = type.getMethod("isVineClimbFix").invoke(config);
            if (!(joins instanceof Boolean) || !(method instanceof String) || !(vineFix instanceof Boolean)) {
                return 0;
            }
            boolean reduce = false;
            Method r = optional(type, "isReduceBlockStorageMemory");
            if (r != null) {
                Object v = r.invoke(config);
                if (!(v instanceof Boolean)) {
                    return 0;
                }
                reduce = (Boolean) v;
            }
            return ModernBlocks.viaFlags((Boolean) joins, (String) method, reduce, (Boolean) vineFix);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return 0;
        }
    }

    /** {@link ModernBlocks#VIA_NO_PUSH} if both of its settings are on; 0 if one is not, or cannot be read. */
    static int pushes(Object config, Class<?> type) {
        try {
            return Boolean.TRUE.equals(type.getMethod("isPreventCollision").invoke(config))
                    && Boolean.TRUE.equals(type.getMethod("isAutoTeam").invoke(config)) ? ModernBlocks.VIA_NO_PUSH : 0;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
            return 0;
        }
    }

    private static Method optional(Class<?> type, String name) {
        try {
            return type.getMethod(name);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }
}
