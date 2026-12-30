package com.rajozost.anticheat.spigot;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerFishEvent;

/**
 * Remembers each player's own fishing hook for AutoFishA, so {@link HookSignals} can tell the bite splash at that
 * hook from other sounds. 1.8.8 has no bite event: the bite is only the {@code random.splash} sound the hook plays.
 */
final class FishHooks implements Listener {

    private final SessionRegistry sessions;

    FishHooks(SessionRegistry sessions) {
        this.sessions = sessions;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onFish(PlayerFishEvent event) {
        Session session = sessions.get(event.getPlayer().getUniqueId());
        if (session != null) {
            session.setFishHook(sessions.engine().hookOut(event));
        }
    }
}
