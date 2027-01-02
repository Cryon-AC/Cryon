package org.geysermc.api;

import java.util.UUID;

/** What {@code BedrockPlayers} uses of Geyser's API, under its names. */
public interface GeyserApiBase {
    boolean isBedrockPlayer(UUID uuid);
}
