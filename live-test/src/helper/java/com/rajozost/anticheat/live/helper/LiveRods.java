package com.rajozost.anticheat.live.helper;

import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * {@code liverod <angler> <player...>}: whatever the angler casts its rod at, the hook holds the next of the players
 * near it (modern servers). The server itself does the rest when the angler reels in; {@code liverod} ends it.
 */
final class LiveRods implements CommandExecutor, Listener {

    /** The server takes back a hook 32 blocks from its angler. */
    private static final double NEAR = 30.0D;

    private final JavaPlugin plugin;
    private String angler;
    private final List<String> players = new ArrayList<>();
    private int next;

    LiveRods(JavaPlugin plugin) {
        this.plugin = plugin;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getCommand("liverod").setExecutor(this);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        players.clear();
        angler = args.length > 1 ? args[0] : null;
        players.addAll(Arrays.asList(args).subList(Math.min(1, args.length), args.length));
        return true;
    }

    @EventHandler
    public void onFish(PlayerFishEvent event) {
        if (event.getState() != PlayerFishEvent.State.FISHING || !event.getPlayer().getName().equals(angler)) {
            return;
        }
        // Behind the packet of its spawn.
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> hold(event), 2L);
    }

    private void hold(PlayerFishEvent event) {
        for (int i = 0; i < players.size(); i++) {
            Player p = plugin.getServer().getPlayer(players.get(next++ % players.size()));
            if (p == null || p.getWorld() != event.getPlayer().getWorld()
                    || p.getLocation().distance(event.getPlayer().getLocation()) > NEAR) {
                continue;
            }
            try {
                Object hook = PlayerFishEvent.class.getMethod("getHook").invoke(event);
                Method hold = Class.forName("org.bukkit.entity.FishHook").getMethod("setHookedEntity", Entity.class);
                hold.invoke(hook, p);
            } catch (ReflectiveOperationException e) {
                plugin.getLogger().severe("LIVEROD " + e);
            }
            return;
        }
    }
}
