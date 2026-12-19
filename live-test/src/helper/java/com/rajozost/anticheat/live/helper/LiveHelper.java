package com.rajozost.anticheat.live.helper;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * The live test server's stand-in for the plugins of a real server: a spawn plugin (EssentialsSpawn's spawn-on-join
 * and respawn listener) and join handlers that work on the main thread. The teleport in PlayerJoinEvent writes an
 * S08; PlayerList writes the join S08 to the same place once the event (and this delay) is over.
 */
public final class LiveHelper extends JavaPlugin implements Listener {

    private Location spawn;
    private long joinDelayMs;

    @Override
    public void onEnable() {
        World world = getServer().getWorlds().get(0);
        spawn = new Location(world, Double.parseDouble(System.getProperty("live.spawn.x", "-200.5")),
                Double.parseDouble(System.getProperty("live.spawn.y", "4")),
                Double.parseDouble(System.getProperty("live.spawn.z", "-200.5")), 135.0F, 10.0F);
        joinDelayMs = Long.getLong("live.join.delay", 150L);
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void spawnOnJoin(PlayerJoinEvent event) {
        event.getPlayer().teleport(spawn);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void slowJoin(PlayerJoinEvent event) {
        try {
            Thread.sleep(joinDelayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @EventHandler
    public void respawnAtSpawn(PlayerRespawnEvent event) {
        event.setRespawnLocation(spawn);
    }
}
