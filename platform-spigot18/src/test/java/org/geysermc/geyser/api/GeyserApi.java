package org.geysermc.geyser.api;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.geysermc.api.GeyserApiBase;

/** What {@code BedrockPlayers} uses of Geyser's API, under its names. */
public interface GeyserApi extends GeyserApiBase {
    Set<UUID> PLAYERS = new HashSet<>();

    static GeyserApi api() {
        if (PLAYERS.isEmpty()) {
            throw new RuntimeException("Api has not been registered yet!");
        }
        return PLAYERS::contains;
    }
}
