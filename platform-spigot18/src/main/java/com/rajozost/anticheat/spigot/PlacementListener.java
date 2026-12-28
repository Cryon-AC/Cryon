package com.rajozost.anticheat.spigot;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerBedLeaveEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * Where the server puts a player (teleport, respawn, join, world change), told to its {@link Session}, and the players
 * WallB may not count as cover, marked before the client hears of the change ({@link PlayerObstacles}). Main thread.
 */
final class PlacementListener implements Listener {

    private final SessionRegistry sessions;
    private final PlayerObstacles obstacles;

    PlacementListener(SessionRegistry sessions, PlayerObstacles obstacles) {
        this.sessions = sessions;
        this.obstacles = obstacles;
    }

    /**
     * The server moved the player. {@code placedAt}, if not null, is a place the server itself chose (join, respawn, a
     * teleport with a cause, see {@link SetbackRules#placesSafely}): it becomes the safe position, so a cheat that
     * fails from its first tick there is still set back (the usual update needs a second on the ground without a
     * movement failure).
     */
    private void teleported(Player player, boolean newWorld, Location placedAt) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        long now = System.nanoTime();
        if (newWorld) {
            session.markServerNewWorld(now);
        } else {
            session.markServerTeleport(now);
        }
        if (placedAt != null && placedAt.getWorld() != null) {
            session.setback.setSafe(placedAt.getWorld(), placedAt.getX(), placedAt.getY(), placedAt.getZ());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Location to = event.getTo();
        teleported(event.getPlayer(), to != null && to.getWorld() != event.getFrom().getWorld(),
                SetbackRules.placesSafely(event.getCause(), event.getFrom(), to) ? to : null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        teleported(event.getPlayer(), true, event.getRespawnLocation());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        teleported(event.getPlayer(), true, null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        // The session exists by now: PacketEvents creates it from its own PlayerJoinEvent listener (NORMAL).
        Player player = event.getPlayer();
        teleported(player, true, player.getLocation());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDeath(PlayerDeathEvent event) {
        obstacles.mark(event.getEntity(), System.nanoTime());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onRespawnObstacle(PlayerRespawnEvent event) {
        obstacles.mark(event.getPlayer(), System.nanoTime());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        obstacles.mark(event.getPlayer(), System.nanoTime());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBedEnter(PlayerBedEnterEvent event) {
        obstacles.mark(event.getPlayer(), System.nanoTime());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBedLeave(PlayerBedLeaveEvent event) {
        obstacles.mark(event.getPlayer(), System.nanoTime());
    }
}
