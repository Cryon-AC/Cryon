package com.rajozost.anticheat.live.helper;

import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.plugin.java.JavaPlugin;

/** {@code livehurts <player>}: from then on {@code LIVEHURT <player> <cause> <damage> fallen <blocks> at <y>}. */
final class LiveHurts implements CommandExecutor, Listener {

    private final JavaPlugin plugin;
    private String player;

    LiveHurts(JavaPlugin plugin) {
        this.plugin = plugin;
        plugin.getCommand("livehurts").setExecutor(this);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        player = args.length == 0 ? null : args[0];
        return true;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void hurt(EntityDamageEvent event) {
        if (player != null && player.equals(event.getEntity().getName())) {
            plugin.getLogger().info(String.format(Locale.ROOT, "LIVEHURT %s %s %.2f fallen %.2f at %.2f", player,
                    event.getCause(), event.getFinalDamage(), (double) event.getEntity().getFallDistance(),
                    event.getEntity().getLocation().getY()));
        }
    }
}
