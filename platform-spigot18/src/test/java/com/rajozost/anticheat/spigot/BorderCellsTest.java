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

    private World world() {
        WorldBorder border = (WorldBorder) Proxy.newProxyInstance(WorldBorder.class.getClassLoader(),
                new Class<?>[] {WorldBorder.class}, (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getSize":
                            return size;
                        case "getCenter":
                            return new Location(null, 0.0D, 0.0D, 0.0D);
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[] {World.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getWorldBorder")) {
                        return border;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
