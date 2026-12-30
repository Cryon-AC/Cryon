package com.rajozost.anticheat.spigot;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Who has {@link CheckService#BYPASS_PERMISSION}, also just after they left: Bukkit knows permissions only of players
 * online, and a verdict or a ban wave can come after that. Main thread.
 */
final class BypassMemory {

    private static final int MAX = 1000;

    /** Players who left with it, the last ones. */
    private final Map<UUID, Boolean> left = new LinkedHashMap<UUID, Boolean>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, Boolean> eldest) {
            return size() > MAX;
        }
    };

    boolean has(UUID id) {
        Player online = Bukkit.getPlayer(id);
        return online != null ? online.hasPermission(CheckService.BYPASS_PERMISSION) : left.containsKey(id);
    }

    /** {@code player} leaves; returns whether they have it. */
    boolean left(Player player) {
        boolean has = player.hasPermission(CheckService.BYPASS_PERMISSION);
        if (has) {
            left.put(player.getUniqueId(), true);
        } else {
            left.remove(player.getUniqueId());
        }
        return has;
    }
}
