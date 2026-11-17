package com.rajozost.anticheat.spigot;

import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerFishEvent;

/**
 * Remembers each player's own fishing hook for AutoFishA, so {@link OutboundBridge} can tell the bite splash at that
 * hook from other sounds. 1.8.8 has no bite event: the bite is only the {@code random.splash} sound the hook plays.
 */
final class FishHooks implements Listener {

    private final SessionRegistry sessions;

    FishHooks(SessionRegistry sessions) {
        this.sessions = sessions;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onFish(PlayerFishEvent event) {
        Player player = event.getPlayer();
        Session session = sessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        // FISHING is the cast (the hook now exists); every other state reels the hook in or loses it.
        session.setFishHook(event.getState() == PlayerFishEvent.State.FISHING && !event.isCancelled()
                ? event.getHook() : null);
    }
}
