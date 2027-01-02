package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OwnBodyTest {

    private static final int STONE = 1;
    private static final int UP = 1;

    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "builder");

    private void stand(double x, double y, double z) {
        player.serverJoinGame(0, 7);
        player.clientFlying(100, true, x, y, z, true, 0.0F, 90.0F, true);
    }

    /** The bits for the clicked cell, the next one and the one behind it. */
    private int at(int item, int x, int y, int z, int face) {
        return OwnBody.at(player, item, x, y, z, face, 200);
    }

    @Test
    void noFullBlockGoesWhereItsPlayerStands() {
        stand(0.5D, 64.0D, 0.5D);
        assertEquals(2 | 4, at(STONE, 0, 63, 0, UP), "the feet and the head");
        assertEquals(4, at(STONE, 0, 62, 0, UP));
        assertEquals(2, at(STONE, 1, 64, 0, 4), "through to the other side");
        assertEquals(0, at(STONE, 1, 63, 0, UP), "beside it");
        assertEquals(1 | 2, at(STONE, 0, 64, 0, UP));
    }

    @Test
    void aJumpMakesRoom() {
        stand(0.5D, 64.96D, 0.5D);
        assertEquals(2 | 4, at(STONE, 0, 63, 0, UP));
        stand(0.5D, 64.98D, 0.5D);
        assertEquals(4, at(STONE, 0, 63, 0, UP), "up to 0.03 it does not tell");
    }

    @Test
    void oneOnTheEdgeMayHaveStoodBesideIt() {
        // Its box is 0.3 to each side: it reaches 0.06 or 0.02 into the next cell.
        stand(0.76D, 64.0D, 0.5D);
        assertEquals(2 | 4, at(STONE, 1, 63, 0, UP));
        stand(0.72D, 64.0D, 0.5D);
        assertEquals(0, at(STONE, 1, 63, 0, UP));
    }

    /** What may stand beside it in its own cell, or under its feet. */
    @Test
    void aSmallBlockFitsBesideItsPlayer() {
        for (int item : new int[] {85, 107, 190}) {
            assertTrue(OwnBody.blocks(item, 0.5D, 0.0D, 0.5D), "item " + item);
            assertFalse(OwnBody.blocks(item, 0.05D, 0.0D, 0.5D), "item " + item);
        }
        for (int item : new int[] {53, 102}) {
            assertTrue(OwnBody.blocks(item, 0.5D, 0.0D, 0.5D), "item " + item);
            assertFalse(OwnBody.blocks(item, 0.2D, 0.0D, 0.5D), "item " + item);
        }
        for (int item : new int[] {44, 126, 182}) {
            assertTrue(OwnBody.blocks(item, 0.0D, 0.0D, 0.5D), "item " + item);
            assertFalse(OwnBody.blocks(item, 0.0D, 0.48D, 0.5D), "one may lie under its feet, item " + item);
            assertFalse(OwnBody.blocks(item, 0.0D, -1.28D, 0.5D), "one may be over its head, item " + item);
        }
        stand(0.5D, 64.0D, 0.5D);
        assertEquals(2 | 4, at(380, 0, 63, 0, UP), "a cauldron, whose item is no block");
        for (int item : new int[] {50, 65, 78, 151, 171, 259, 324, 331, 354, -1, 4000}) {
            assertFalse(OwnBody.blocks(item, 0.5D, 0.0D, 0.5D), "low or without a box, or not known, item " + item);
        }
    }

    @Test
    void oneThatMayStandElsewhereIsInNoWay() {
        assertEquals(OwnBody.AWAY, at(STONE, 0, 63, 0, UP), "no position yet");
        stand(0.5D, 64.0D, 0.5D);
        player.serverAttachEntity(150, 7, 9);
        assertEquals(OwnBody.AWAY, at(STONE, 0, 63, 0, UP), "maybe in a boat");
    }

    @Test
    void aPistonMayHaveMovedIt() {
        stand(0.5D, 64.0D, 0.5D);
        player.serverPiston(150, 5, 64, 0);
        assertEquals(OwnBody.AWAY, at(STONE, 0, 63, 0, UP));
    }
}
