package com.rajozost.anticheat.spigot;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * The teleport of a setback ({@link WallService}). Another plugin may cancel it (nothing went out: not counted, no
 * safe position recorded) or redirect it in {@code PlayerTeleportEvent} (the player stands where that plugin put it,
 * which is then the position to record). Main thread.
 */
final class SetbackTeleport {

    private SetbackTeleport() {
    }

    /**
     * Teleports {@code player} to {@code to}; true if the server did, with where the player now stands written into
     * {@code landed}. False (and {@code landed} untouched) if a listener cancelled it.
     */
    static boolean send(Player player, Location to, Location landed) {
        if (!player.teleport(to, PlayerTeleportEvent.TeleportCause.UNKNOWN)) {
            return false;
        }
        player.getLocation(landed);
        return true;
    }
}
