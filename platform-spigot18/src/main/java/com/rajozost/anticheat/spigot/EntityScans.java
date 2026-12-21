package com.rajozost.anticheat.spigot;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import java.util.Collection;
import java.util.List;

/**
 * Bukkit entity scans for code that runs on the drain lanes ({@link WallService}, {@code ParallelDrain}). The world does
 * not change while the lanes run (the main thread waits and helps), so block reads are safe there, but an entity scan
 * is not safe from two threads at once: Spigot 1.8.8 keeps each chunk section's entities in {@code UnsafeList}, whose
 * iterators are pooled per list and handed out without synchronisation, so two lanes scanning the same chunk can share
 * one iterator and one of them runs past its end ({@code NoSuchElementException}, #144). The scan also creates an
 * entity's Bukkit wrapper the first time it is asked for. So the lanes take turns for the scan itself; the result is a
 * fresh list, read without the lock.
 */
final class EntityScans {

    private static final Object LOCK = new Object();

    private EntityScans() {
    }

    /** {@link Player#getNearbyEntities}, one lane at a time. */
    static List<Entity> near(Player player, double x, double y, double z) {
        synchronized (LOCK) {
            return player.getNearbyEntities(x, y, z);
        }
    }

    /** {@link World#getNearbyEntities}, one lane at a time. */
    static Collection<Entity> near(World world, Location centre, double x, double y, double z) {
        synchronized (LOCK) {
            return world.getNearbyEntities(centre, x, y, z);
        }
    }
}
