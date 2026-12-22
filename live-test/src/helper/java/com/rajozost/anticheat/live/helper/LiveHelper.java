package com.rajozost.anticheat.live.helper;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The live test server's stand-in for the plugins of a real server: a spawn plugin (EssentialsSpawn's spawn-on-join
 * and respawn listener) and join handlers that work on the main thread. The teleport in PlayerJoinEvent writes an
 * S08; PlayerList writes the join S08 to the same place once the event (and this delay) is over.
 *
 * <p>{@code livepos} (console) prints every player's server-side position and the highest y the server held for it
 * since {@code livepos reset}, sampled every tick from the first reset on: the server's truth for {@code LiveLagTest},
 * whatever the client thinks. The other live tests never start the sampling.
 */
public final class LiveHelper extends JavaPlugin implements Listener {

    private Location spawn;
    private long joinDelayMs;
    /** Highest server-side y per player since the last {@code livepos reset}. Main thread. */
    private final Map<String, Double> maxY = new HashMap<>();
    private boolean tracking;
    private boolean reconfigureListener;

    @Override
    public void onEnable() {
        World world = getServer().getWorlds().get(0);
        spawn = new Location(world, Double.parseDouble(System.getProperty("live.spawn.x", "-200.5")),
                Double.parseDouble(System.getProperty("live.spawn.y", "4")),
                Double.parseDouble(System.getProperty("live.spawn.z", "-200.5")), 135.0F, 10.0F);
        joinDelayMs = Long.getLong("live.join.delay", 150L);
        getServer().getPluginManager().registerEvents(this, this);
    }

    /** From the first {@code livepos reset} on (only LiveLagTest asks): the highest y per player, every tick. */
    private void track() {
        if (tracking) {
            return;
        }
        tracking = true;
        getServer().getScheduler().runTaskTimer(this, () -> {
            for (Player p : getServer().getOnlinePlayers()) {
                double y = p.getLocation().getY();
                Double m = maxY.get(p.getName());
                if (m == null || y > m) {
                    maxY.put(p.getName(), y);
                }
            }
        }, 1L, 1L);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("livepipe")) {
            for (Player p : getServer().getOnlinePlayers()) {
                getLogger().info("LIVEPIPE " + p.getName() + " " + pipeline(p));
            }
            getLogger().info("LIVEPIPE end");
            return true;
        }
        if (command.getName().equalsIgnoreCase("livereconfigure")) {
            reconfigure();
            return true;
        }
        if (!command.getName().equalsIgnoreCase("livepos")) {
            return false;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("reset")) {
            maxY.clear();
            track();
            getLogger().info("LIVEPOS reset");
            return true;
        }
        for (Player p : getServer().getOnlinePlayers()) {
            Location l = p.getLocation();
            Double m = maxY.get(p.getName());
            getLogger().info(String.format(Locale.ROOT, "LIVEPOS %s %.4f %.4f %.4f %.4f", p.getName(), l.getX(),
                    l.getY(), l.getZ(), m == null ? l.getY() : m));
        }
        getLogger().info("LIVEPOS end");
        return true;
    }

    /**
     * Sends every player back to the configuration phase for two seconds (Paper 1.21.7+, by reflection: the helper
     * compiles against the 1.8.8 API).
     */
    private void reconfigure() {
        try {
            if (!reconfigureListener) {
                reconfigureListener = true;
                Class<? extends Event> type = Class.forName(
                        "io.papermc.paper.event.connection.configuration.PlayerConnectionReconfigureEvent")
                        .asSubclass(Event.class);
                java.lang.reflect.Method complete = Class.forName(
                        "io.papermc.paper.connection.PlayerConfigurationConnection").getMethod("completeReconfiguration");
                getServer().getPluginManager().registerEvent(type, this, EventPriority.MONITOR, (l, event) -> {
                    try {
                        Object connection = type.getMethod("getConnection").invoke(event);
                        getServer().getScheduler().runTaskLater(this, () -> {
                            try {
                                complete.invoke(connection);
                            } catch (ReflectiveOperationException e) {
                                getLogger().severe("LIVERECONFIGURE " + e);
                            }
                        }, 40L);
                    } catch (ReflectiveOperationException e) {
                        getLogger().severe("LIVERECONFIGURE " + e);
                    }
                }, this);
            }
            java.lang.reflect.Method reenter = Class.forName("io.papermc.paper.connection.PlayerGameConnection")
                    .getMethod("reenterConfiguration");
            for (Player p : getServer().getOnlinePlayers()) {
                reenter.invoke(Player.class.getMethod("getConnection").invoke(p));
            }
            getLogger().info("LIVERECONFIGURE sent");
        } catch (ReflectiveOperationException e) {
            getLogger().severe("LIVERECONFIGURE " + e);
        }
    }

    /**
     * The handler names of the player's netty pipeline, head to tail (comma-separated), read by reflection
     * (CraftPlayer → EntityPlayer.playerConnection → NetworkManager's Channel): the helper compiles against the API.
     */
    private static String pipeline(Player p) {
        try {
            Object handle = p.getClass().getMethod("getHandle").invoke(p);
            Object connection = handle.getClass().getField("playerConnection").get(handle);
            Object network = connection.getClass().getField("networkManager").get(connection);
            for (java.lang.reflect.Field f : network.getClass().getDeclaredFields()) {
                if (f.getType().getName().equals("io.netty.channel.Channel")) {
                    f.setAccessible(true);
                    Object channel = f.get(network);
                    // Through the public interfaces: the implementations are package-private.
                    ClassLoader netty = f.getType().getClassLoader();
                    Object pipe = f.getType().getMethod("pipeline").invoke(channel);
                    Object names = Class.forName("io.netty.channel.ChannelPipeline", false, netty)
                            .getMethod("names").invoke(pipe);
                    return String.join(",", (java.util.List<String>) names);
                }
            }
            return "?";
        } catch (ReflectiveOperationException e) {
            return "error " + e;
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void spawnOnJoin(PlayerJoinEvent event) {
        event.getPlayer().teleport(spawn);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void slowJoin(PlayerJoinEvent event) {
        try {
            Thread.sleep(joinDelayMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @EventHandler
    public void respawnAtSpawn(PlayerRespawnEvent event) {
        event.setRespawnLocation(spawn);
    }
}
