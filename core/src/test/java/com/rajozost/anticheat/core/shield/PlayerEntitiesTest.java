package com.rajozost.anticheat.core.shield;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerEntitiesTest {

    @Test
    void onlySpawnedPlayersOtherThanTheViewer() {
        PlayerEntities e = new PlayerEntities();
        int self = 5;
        e.spawned(7);
        assertTrue(e.isOtherPlayer(7, self));
        assertFalse(e.isOtherPlayer(8, self), "never spawned as a player (a mob)");
        e.spawned(self);
        assertFalse(e.isOtherPlayer(self, self), "the viewer itself is never shielded");
        e.destroyed(7);
        assertFalse(e.isOtherPlayer(7, self), "id may be reused by a mob after the destroy");
        e.spawned(9);
        e.clear();
        assertFalse(e.isOtherPlayer(9, self));
    }
}
