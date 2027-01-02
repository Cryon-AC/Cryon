package org.geysermc.floodgate.api.player;

import java.util.UUID;

/** What {@code BedrockPlayers} uses of Floodgate's API, under its names. */
public interface FloodgatePlayer {
    UUID getCorrectUniqueId();
}
