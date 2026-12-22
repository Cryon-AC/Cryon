package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.junit.jupiter.api.Test;

/** The world border counts as walls while it stands still, also when it has never moved. */
class BorderCellsTest {

    private static final long SECOND = 1_000_000_000L;

    private double size = 20.0D;
    private double centerX;
    private double centerZ;

    @Test
    void aBorderThatNeverMovedIsAWall() {
        World world = world();
        BorderCells cells = new BorderCells();
        assertTrue(cells.walled(world, 0.5D, 0.5D, 5L * SECOND), "never resized");
        assertFalse(cells.walled(world, 10.5D, 0.5D, 5L * SECOND), "the player is outside");
        size = 30.0D;
        assertFalse(cells.walled(world, 0.5D, 0.5D, 6L * SECOND), "resized: the client's border may still move");
        assertFalse(cells.walled(world, 0.5D, 0.5D, 8L * SECOND));
        assertTrue(cells.walled(world, 0.5D, 0.5D, 10L * SECOND), "still again");
        assertTrue(cells.inside(world, 14, 0, 10L * SECOND));
        assertFalse(cells.inside(world, 15, 0, 10L * SECOND));
    }

    /** {@code WorldBorder.setCenter} moves the walls without a resize (ChatGPT's review of #254). */
    @Test
    void aBorderWhoseCentreMovesTakesItsWallsAlong() {
        World world = world();
        BorderCells cells = new BorderCells();
        assertTrue(cells.walled(world, 0.5D, 0.5D, 5L * SECOND));
        centerX = 100.0D;
        assertFalse(cells.inside(world, 0, 0, 6L * SECOND), "outside the moved border");
        assertTrue(cells.inside(world, 100, 0, 6L * SECOND), "inside the moved border");
        assertFalse(cells.walled(world, 100.5D, 0.5D, 6L * SECOND), "moved: the client may still have the old walls");
        assertTrue(cells.walled(world, 100.5D, 0.5D, 9L * SECOND), "still again");
        assertFalse(cells.walled(world, 0.5D, 0.5D, 9L * SECOND));
        centerZ = 100.0D;
        assertFalse(cells.inside(world, 100, 0, 10L * SECOND));
        assertFalse(cells.walled(world, 100.5D, 100.5D, 10L * SECOND));
        assertTrue(cells.walled(world, 100.5D, 100.5D, 13L * SECOND));
    }

    /** A lane judges players of several worlds in one tick: a change is seen in the world that had it, only there. */
    @Test
    void aChangeIsSeenWithPlayersInTwoWorlds() {
        World arena = world();
        World lobby = new BorderCellsTest().world();
        BorderCells cells = new BorderCells();
        for (long t = 5L * SECOND; t < 6L * SECOND; t += SECOND / 20L) {
            assertTrue(cells.walled(arena, 0.5D, 0.5D, t));
            assertTrue(cells.walled(lobby, 0.5D, 0.5D, t));
        }
        size = 30.0D;
        assertFalse(cells.walled(arena, 0.5D, 0.5D, 6L * SECOND), "resized");
        assertTrue(cells.walled(lobby, 0.5D, 0.5D, 6L * SECOND), "another world's border stands still");
        assertFalse(cells.walled(arena, 0.5D, 0.5D, 8L * SECOND));
        assertTrue(cells.walled(arena, 0.5D, 0.5D, 9L * SECOND));
    }

    private World world() {
        WorldBorder border = (WorldBorder) Proxy.newProxyInstance(WorldBorder.class.getClassLoader(),
                new Class<?>[] {WorldBorder.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getSize":
                            return size;
                        case "getCenter":
                            return new Location(null, centerX, 0.0D, centerZ);
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[] {World.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getWorldBorder":
                            return border;
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }
}
