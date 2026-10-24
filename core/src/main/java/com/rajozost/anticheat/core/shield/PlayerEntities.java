package com.rajozost.anticheat.core.shield;

import com.rajozost.anticheat.core.util.IntObjectMap;

/**
 * Entity ids one viewer's client knows as players (spawned with {@code S0C SpawnPlayer}), so the shield only touches
 * packets about players, never mobs. Owned by the viewer's connection thread.
 */
public final class PlayerEntities {

    private final IntObjectMap<Boolean> ids = new IntObjectMap<>(64);

    public void spawned(int entityId) {
        ids.put(entityId, Boolean.TRUE);
    }

    public void destroyed(int entityId) {
        ids.remove(entityId);
    }

    /** Respawn and join: the client starts a new world and forgets every entity. */
    public void clear() {
        ids.clear();
    }

    /** True for another player's entity: spawned as a player and not the viewer itself ({@code selfEntityId}). */
    public boolean isOtherPlayer(int entityId, int selfEntityId) {
        return entityId != selfEntityId && ids.get(entityId) != null;
    }
}
