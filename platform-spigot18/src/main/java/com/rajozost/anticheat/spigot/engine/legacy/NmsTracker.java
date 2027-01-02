package com.rajozost.anticheat.spigot.engine.legacy;

import com.rajozost.anticheat.spigot.engine.OpaqueIds;
import com.rajozost.anticheat.spigot.engine.PlayerTracker;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.Set;

/** 1.8.8's {@code EntityTracker}: one {@code EntityTrackerEntry} per player, with the players it is sent to. */
final class NmsTracker implements PlayerTracker {

    private final MethodHandle worldHandle;
    private final MethodHandle playerHandle;
    private final MethodHandle tracker;
    private final MethodHandle entries;
    private final MethodHandle entry;
    private final MethodHandle range;
    private final MethodHandle viewers;
    private final MethodHandle x;
    private final MethodHandle y;
    private final MethodHandle z;
    private final MethodHandle clear;
    private final MethodHandle update;
    private final MethodHandle hook;
    private final MethodHandle id;

    /** @param craftServer the class of {@code Bukkit.getServer()} */
    NmsTracker(Class<?> craftServer) throws ReflectiveOperationException {
        String craft = craftServer.getPackage().getName();
        ClassLoader loader = craftServer.getClassLoader();
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        Method world = Class.forName(craft + ".CraftWorld", false, loader).getMethod("getHandle");
        Method player = Class.forName(craft + ".entity.CraftPlayer", false, loader).getMethod("getHandle");
        Class<?> trackers = world.getReturnType().getField("tracker").getType();
        Class<?> map = trackers.getField("trackedEntities").getType();
        Class<?> one = Class.forName(trackers.getName() + "Entry", false, loader);
        worldHandle = lookup.unreflect(world);
        playerHandle = lookup.unreflect(player);
        tracker = lookup.unreflectGetter(world.getReturnType().getField("tracker"));
        entries = lookup.unreflectGetter(trackers.getField("trackedEntities"));
        entry = lookup.unreflect(map.getMethod("get", int.class));
        range = lookup.unreflectGetter(one.getField("b"));
        viewers = lookup.unreflectGetter(one.getField("trackedPlayers"));
        x = lookup.unreflectGetter(one.getField("xLoc"));
        y = lookup.unreflectGetter(one.getField("yLoc"));
        z = lookup.unreflectGetter(one.getField("zLoc"));
        clear = lookup.unreflect(one.getMethod("clear", player.getReturnType()));
        Class<?> hooks = player.getReturnType().getField("hookedFish").getType();
        hook = lookup.unreflectGetter(player.getReturnType().getField("hookedFish"));
        id = lookup.unreflect(hooks.getMethod("getId"));
        update = lookup.unreflect(one.getMethod("updatePlayer", player.getReturnType()));
    }

    @Override
    public int range(Player target) {
        try {
            Object e = entry(target, target.getEntityId());
            return e == null ? 0 : (int) range.invoke(e);
        } catch (Throwable t) {
            throw failed(t);
        }
    }

    @Override
    public boolean respawn(Player target, Player viewer, Last last) {
        try {
            Object e = entry(target, target.getEntityId());
            Object to = playerHandle.invoke(viewer);
            if (e == null || !((Set<?>) viewers.invoke(e)).contains(to)) {
                return false;
            }
            last.at((int) x.invoke(e), (int) y.invoke(e), (int) z.invoke(e));
            clear.invoke(e, to);
            update.invoke(e, to);
            Object fish = hook.invoke(playerHandle.invoke(target));
            Object line = fish == null ? null : entry(target, (int) id.invoke(fish));
            // Not clear: for anything but a player it sends the destroy a tick later, after the new spawn.
            if (line != null && ((Set<?>) viewers.invoke(line)).remove(to)) {
                update.invoke(line, to);
            }
            return true;
        } catch (Throwable t) {
            throw failed(t);
        }
    }

    @Override
    public double walk(Player player) {
        double speed = player.getWalkSpeed() / 0.2D;
        for (PotionEffect e : player.getActivePotionEffects()) {
            if (e.getType().equals(PotionEffectType.SPEED)) {
                speed *= 1.0D + 0.2D * (e.getAmplifier() + 1);
            }
        }
        return speed;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean opaque(World world, int x, int y, int z, boolean old) {
        return y >= 0 && y <= 255 && world.isChunkLoaded(x >> 4, z >> 4)
                && OpaqueIds.holds(world.getBlockTypeIdAt(x, y, z));
    }

    @Override
    public boolean fishing(Player player) {
        try {
            return hook.invoke(playerHandle.invoke(player)) != null;
        } catch (Throwable t) {
            throw failed(t);
        }
    }

    /** Of the entity {@code id} in the player's world. */
    private Object entry(Player target, int id) throws Throwable {
        World world = target.getWorld();
        return entry.invoke(entries.invoke(tracker.invoke(worldHandle.invoke(world))), id);
    }

    private static RuntimeException failed(Throwable t) {
        if (t instanceof Error) {
            throw (Error) t;
        }
        return t instanceof RuntimeException ? (RuntimeException) t : new IllegalStateException(t);
    }
}
