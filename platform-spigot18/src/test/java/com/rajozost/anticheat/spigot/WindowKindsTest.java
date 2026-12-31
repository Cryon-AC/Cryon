package com.rajozost.anticheat.spigot;

import org.bukkit.inventory.Inventory;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which inventories a plugin made, by CraftBukkit's class. */
class WindowKindsTest {

    private abstract static class CraftInventoryCustom implements Inventory {
    }

    private abstract static class OfAFork extends CraftInventoryCustom {
    }

    @Test
    void createdInventoriesAreMenus() {
        assertTrue(WindowKinds.pluginMade(CraftInventoryCustom.class));
        assertTrue(WindowKinds.pluginMade(OfAFork.class));
        Inventory other = (Inventory) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Inventory.class},
                (p, m, a) -> null);
        assertFalse(WindowKinds.pluginMade(other.getClass()));
    }
}
