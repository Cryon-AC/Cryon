package com.rajozost.anticheat.spigot;

import org.bukkit.Bukkit;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.UUID;

/**
 * ViaVersion's switch for the packet limit of one connection ({@code PacketTracker}). Method handles, since ViaVersion
 * is optional.
 */
final class ViaLimiter {

    private final MethodHandle isOn;
    private final MethodHandle set;

    /** {@code tracker} is a {@code PacketTracker}. */
    ViaLimiter(Object tracker) throws ReflectiveOperationException {
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();
        Class<?> type = tracker.getClass();
        isOn = lookup.findVirtual(type, "isPacketLimiterEnabled", MethodType.methodType(boolean.class)).bindTo(tracker);
        set = lookup.findVirtual(type, "setPacketLimiterEnabled", MethodType.methodType(void.class, boolean.class))
                .bindTo(tracker);
    }

    /** The limiter of the player {@code id}, or null where ViaVersion does not know it or has no such switch. */
    static ViaLimiter of(UUID id) {
        try {
            Class<?> via = Class.forName("com.viaversion.viaversion.api.Via", true, viaLoader());
            Object api = via.getMethod("getAPI").invoke(null);
            Class<?> apiType = Class.forName("com.viaversion.viaversion.api.ViaAPI", false, via.getClassLoader());
            Object connection = apiType.getMethod("getConnection", UUID.class).invoke(api, id);
            if (connection == null) {
                return null;
            }
            Class<?> type = Class.forName("com.viaversion.viaversion.api.connection.UserConnection", false,
                    via.getClassLoader());
            return new ViaLimiter(type.getMethod("getPacketTracker").invoke(connection));
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unreadable) {
            return null; // an older ViaVersion without a switch: its limit stays as it is
        }
    }

    private static ClassLoader viaLoader() {
        return Bukkit.getPluginManager().getPlugin("ViaVersion").getClass().getClassLoader();
    }

    boolean on() {
        try {
            return (boolean) isOn.invokeExact();
        } catch (Throwable broken) {
            return false;
        }
    }

    /** Returns whether it is switched. */
    boolean set(boolean on) {
        try {
            set.invokeExact(on);
            return true;
        } catch (Throwable broken) {
            return false;
        }
    }
}
