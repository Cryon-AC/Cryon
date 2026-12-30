package com.rajozost.anticheat.spigot;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerBedLeaveEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerRespawnEvent;

/** The players WallB may not count as cover, marked before the client hears of the change ({@link PlayerObstacles}). */
final class ObstacleListener implements Listener {

    private final PlayerObstacles obstacles;

    ObstacleListener(PlayerObstacles obstacles) {
        this.obstacles = obstacles;
    }

    private void mark(Player player) {
        obstacles.mark(player, System.nanoTime());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDeath(PlayerDeathEvent event) {
        mark(event.getEntity());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onRespawn(PlayerRespawnEvent event) {
        mark(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        mark(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBedEnter(PlayerBedEnterEvent event) {
        mark(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBedLeave(PlayerBedLeaveEvent event) {
        mark(event.getPlayer());
    }
}
