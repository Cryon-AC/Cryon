package org.geysermc.floodgate.api;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.geysermc.floodgate.api.player.FloodgatePlayer;

/** What {@code BedrockPlayers} uses of Floodgate's API, under its names. */
public interface FloodgateApi {
    Set<UUID> PLAYERS = new HashSet<>();

    static FloodgateApi getInstance() {
        return () -> {
            Collection<FloodgatePlayer> online = new ArrayList<>();
            PLAYERS.forEach(id -> online.add(() -> id));
            return online;
        };
    }

    Collection<FloodgatePlayer> getPlayers();
}
