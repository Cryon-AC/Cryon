package com.rajozost.anticheat.spigot;

import org.bukkit.BanEntry;
import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.ServerCommandEvent;
import org.bukkit.plugin.Plugin;

/** What {@link BanService} hears from the server: who leaves, and whom staff pardon. */
final class BanListener implements Listener {

    private static final String[] PERMISSIONS = {"minecraft.command.pardon", "bukkit.command.unban.player"};

    private final Plugin plugin;
    private final BanService bans;

    BanListener(Plugin plugin, BanService bans) {
        this.plugin = plugin;
        this.bans = bans;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        bans.left(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        String name = pardoned(event.getMessage());
        if (name != null && allowed(event.getPlayer())) {
            afterwards(name);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onConsole(ServerCommandEvent event) {
        String name = pardoned(event.getCommand());
        if (name != null) {
            afterwards(name);
        }
    }

    /** The player that {@code /pardon} or {@code /unban} in {@code command} names, or null. */
    static String pardoned(String command) {
        String[] words = (command.startsWith("/") ? command.substring(1) : command).trim().split(" +");
        String label = words[0].substring(words[0].indexOf(':') + 1);
        return words.length > 1 && (label.equalsIgnoreCase("pardon") || label.equalsIgnoreCase("unban")) ? words[1]
                : null;
    }

    private static boolean allowed(CommandSender sender) {
        for (String permission : PERMISSIONS) {
            if (sender.hasPermission(permission)) {
                return true;
            }
        }
        return false;
    }

    /** The command runs after its event. A player it left on the ban list was not pardoned. */
    private void afterwards(String name) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (BanEntry entry : Bukkit.getBanList(BanList.Type.NAME).getBanEntries()) {
                if (name.equalsIgnoreCase(entry.getTarget())) {
                    return;
                }
            }
            bans.pardoned(name);
        });
    }
}
