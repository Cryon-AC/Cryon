package org.geysermc.floodgate.api;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** What {@code BedrockPlayers} uses of Floodgate's API, under its names. */
public interface FloodgateApi {
    Set<UUID> PLAYERS = new HashSet<>();

    static FloodgateApi getInstance() {
        return PLAYERS::contains;
    }

    boolean isFloodgatePlayer(UUID uuid);
}
