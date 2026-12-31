package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;

/**
 * Tells the checks which windows are a plugin's menu (an NPC's, a crate's, a kit selector) and which a block's or an
 * entity's: ChestStealer only judges the latter. The {@code S2D} looks the same for both.
 */
final class WindowKinds implements Listener {

    /** CraftBukkit's class of the inventories {@code Bukkit.createInventory} makes, in every version. */
    private static final String PLUGIN_MADE = "CraftInventoryCustom";

    private final CheckService checks;
    private final SessionRegistry sessions;

    WindowKinds(CheckService checks, SessionRegistry sessions) {
        this.checks = checks;
        this.sessions = sessions;
    }

    /** The server writes the window's {@code S2D} right after this event, so on the network thread it comes after this. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onOpen(InventoryOpenEvent event) {
        Session session = sessions.get(event.getPlayer().getUniqueId());
        if (session != null) {
            boolean menu = pluginMade(event.getInventory().getClass()) && !checks.settings().chestStealerInMenus();
            ChannelHelper.runInEventLoop(session.user().getChannel(),
                    () -> session.sink().serverWindowKind(System.nanoTime(), menu));
        }
    }

    static boolean pluginMade(Class<?> inventory) {
        for (Class<?> c = inventory; c != null; c = c.getSuperclass()) {
            if (PLUGIN_MADE.equals(c.getSimpleName())) {
                return true;
            }
        }
        return false;
    }
}
