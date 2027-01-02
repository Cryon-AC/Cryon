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
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The live test server's stand-in for the plugins of a real server: a spawn plugin (EssentialsSpawn's spawn-on-join
 * and respawn listener) and join handlers that work on the main thread. The teleport in PlayerJoinEvent writes an
 * S08; PlayerList writes the join S08 to the same place once the event (and this delay) is over.
 *
 * <p>{@code livepos} (console) prints every player's server-side position and the highest y and x the server held for it
 * since {@code livepos reset}, sampled every tick from the first reset on: the server's truth for {@code LiveLagTest},
 * whatever the client thinks, and per player the knockback it took: hits (an attack that knocked it back, or a push of
 * {@code livekb}), the horizontal path it moved (teleports included) and how far each hit lifted it (the highest y in
 * the {@link #RISE_TICKS} ticks after the hit, or until the next one, above the y at the hit). The other live tests
 * never start the sampling.
 *
 * <p>{@code livekb start <gaps> <flip> <x> <y> <z> <player...>} (console) sends the same velocity to each named player
 * ({@code Player.setVelocity}: the entity tracker writes the {@code S12}) from the next tick on, then after each gap of
 * the comma-separated list in turn (ticks), the horizontal direction turned around after every {@code flip} pushes
 * (0 never); {@code livekb stop} ends it. Two players are hit the same way, whatever a hitter would do.
 */
public final class LiveHelper extends JavaPlugin implements Listener {

    private Location spawn;
    private long joinDelayMs;
    /** Highest server-side y per player since the last {@code livepos reset}. Main thread. */
    private final Map<String, Double> maxY = new HashMap<>();
    private final Map<String, Double> maxX = new HashMap<>();
    private boolean tracking;
    private boolean reconfigureListener;
    /** Knockback per player since the last {@code livepos reset}. Main thread. */
    private final Map<String, Took> took = new HashMap<>();
    /** Ticks after a hit its rise is measured over (a knockback arc of 0.4 is down after about 11). */
    static final int RISE_TICKS = 20;
    private final List<String> kbPlayers = new ArrayList<>();
    private Vector kbVelocity;
    private int[] kbGaps;
    private int kbFlip;
    private int kbWait;
    private int kbPushes;
    private LiveBlocks blocks;
    private LiveApi api;
    private LiveTicks ticks;

    /** The knockback one player took. */
    static final class Took {
        int hits;
        double path;
        boolean placed;
        double lastX;
        double lastZ;
        double hitY;
        double top;
        int left;
        int rises;
        double riseSum;
        double riseMax;

        void hit(double y) {
            close();
            hits++;
            hitY = y;
            top = y;
            left = RISE_TICKS;
        }

        void sample(double x, double y, double z) {
            if (placed) {
                path += Math.hypot(x - lastX, z - lastZ);
            }
            placed = true;
            lastX = x;
            lastZ = z;
            if (left > 0) {
                top = Math.max(top, y);
                if (--left == 0) {
                    close();
                }
            }
        }

        void close() {
            if (hits > rises) {
                double rise = top - hitY;
                rises++;
                riseSum += rise;
                riseMax = Math.max(riseMax, rise);
            }
            left = 0;
        }
    }

    private Took took(Player p) {
        Took t = took.get(p.getName());
        if (t == null) {
            t = new Took();
            took.put(p.getName(), t);
        }
        return t;
    }

    @Override
    public void onEnable() {
        new LiveRods(this);
        new LiveHurts(this);
        new LiveLag(this);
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
            boolean push = kbGaps != null && --kbWait <= 0;
            if (push) {
                kbWait = kbGaps[kbPushes % kbGaps.length];
                if (kbFlip > 0 && kbPushes > 0 && kbPushes % kbFlip == 0) {
                    kbVelocity.setX(-kbVelocity.getX());
                    kbVelocity.setZ(-kbVelocity.getZ());
                }
                kbPushes++;
            }
            for (Player p : getServer().getOnlinePlayers()) {
                Location l = p.getLocation();
                double y = l.getY();
                Double m = maxY.get(p.getName());
                if (m == null || y > m) {
                    maxY.put(p.getName(), y);
                }
                maxX.merge(p.getName(), l.getX(), Math::max);
                Took t = took(p);
                t.sample(l.getX(), y, l.getZ());
                if (push && kbPlayers.contains(p.getName())) {
                    p.setVelocity(kbVelocity);
                    t.hit(y);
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
        if (command.getName().equalsIgnoreCase("liveapi")) {
            if (api == null) {
                api = new LiveApi(this);
            }
            api.command(args);
            return true;
        }
        if (command.getName().equalsIgnoreCase("liveticks")) {
            ticks(args);
            return true;
        }
        if (command.getName().equalsIgnoreCase("livereconfigure")) {
            reconfigure();
            return true;
        }
        if (command.getName().equalsIgnoreCase("livestates") || command.getName().equalsIgnoreCase("liveblocks")) {
            blocks(command.getName().equalsIgnoreCase("livestates"), args);
            return true;
        }
        if (command.getName().equalsIgnoreCase("livekb")) {
            if (args.length >= 7 && args[0].equalsIgnoreCase("start")) {
                String[] gaps = args[1].split(",");
                kbGaps = new int[gaps.length];
                for (int i = 0; i < gaps.length; i++) {
                    kbGaps[i] = Math.max(1, Integer.parseInt(gaps[i]));
                }
                kbFlip = Integer.parseInt(args[2]);
                kbVelocity = new Vector(Double.parseDouble(args[3]), Double.parseDouble(args[4]),
                        Double.parseDouble(args[5]));
                kbPlayers.clear();
                kbPlayers.addAll(Arrays.asList(args).subList(6, args.length));
                kbWait = 0;
                kbPushes = 0;
                track();
                getLogger().info("LIVEKB start " + kbPlayers);
                return true;
            }
            kbGaps = null;
            kbPlayers.clear();
            getLogger().info("LIVEKB stop");
            return true;
        }
        if (!command.getName().equalsIgnoreCase("livepos")) {
            return false;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("reset")) {
            maxY.clear();
            maxX.clear();
            took.clear();
            track();
            getLogger().info("LIVEPOS reset");
            return true;
        }
        for (Player p : getServer().getOnlinePlayers()) {
            Location l = p.getLocation();
            Double m = maxY.get(p.getName());
            Took t = took(p);
            t.close();
            getLogger().info(String.format(Locale.ROOT, "LIVEPOS %s %.4f %.4f %.4f %.4f %d %.4f %.4f %.4f %.4f",
                    p.getName(), l.getX(), l.getY(), l.getZ(), m == null ? l.getY() : m, t.hits, t.path,
                    t.rises == 0 ? 0.0D : t.riseSum / t.rises, t.riseMax,
                    maxX.getOrDefault(p.getName(), l.getX())));
        }
        getLogger().info("LIVEPOS end");
        return true;
    }

    /** {@code liveticks reset}, {@code liveticks}. */
    private void ticks(String[] args) {
        try {
            if (ticks == null) {
                ticks = new LiveTicks(this);
            }
            if (args.length > 0) {
                ticks.reset();
            }
            getLogger().info(ticks.line());
        } catch (ReflectiveOperationException e) {
            getLogger().severe("LIVETICKS " + e);
        }
    }

    /** {@code livestates <file>}, {@code liveblocks start <arguments of LiveBlocks>}, {@code liveblocks stop}. */
    private void blocks(boolean states, String[] args) {
        try {
            if (states) {
                LiveBlocks.states(args[0]);
                getLogger().info("LIVESTATES written");
            } else if (args[0].equals("start")) {
                blocks = new LiveBlocks(this, args);
                getLogger().info("LIVEBLOCKS started");
            } else {
                getLogger().info("LIVEBLOCKS stopped: " + blocks.stop());
            }
        } catch (ReflectiveOperationException | java.io.IOException e) {
            getLogger().severe("LIVEBLOCKS " + e);
        }
    }

    /**
     * Sends every player back to the configuration phase for two seconds (Paper 1.21.7+, by reflection: the helper
     * compiles against the 1.8.8 API), each as soon as it has answered every keepalive.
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
            for (Player p : getServer().getOnlinePlayers()) {
                if (keepAlivePending(p)) {
                    getServer().getScheduler().runTaskLater(this, this::reconfigure, 1L);
                    return;
                }
            }
            java.lang.reflect.Method reenter = Class.forName("io.papermc.paper.connection.PlayerGameConnection")
                    .getMethod("reenterConfiguration");
            for (Player p : getServer().getOnlinePlayers()) {
                reconfigure(p, reenter);
            }
            getLogger().info("LIVERECONFIGURE sent");
        } catch (ReflectiveOperationException e) {
            getLogger().severe("LIVERECONFIGURE " + e);
        }
    }

    /** Whether the player owes the server the answer to a keep-alive (Paper's {@code KeepAlive.pendingKeepAlives}). */
    private static boolean keepAlivePending(Player p) throws ReflectiveOperationException {
        Object handle = p.getClass().getMethod("getHandle").invoke(p);
        Object listener = handle.getClass().getField("connection").get(handle);
        java.lang.reflect.Field field = Class.forName("net.minecraft.server.network.ServerCommonPacketListenerImpl")
                .getDeclaredField("keepAlive");
        field.setAccessible(true);
        Object keepAlive = field.get(listener);
        Object pending = keepAlive.getClass().getField("pendingKeepAlives").get(keepAlive);
        return pending.getClass().getMethod("peek").invoke(pending) != null;
    }

    /**
     * Paper drops every play packet but the acknowledgement once it has sent the start of the configuration, an answer
     * to a keepalive too, but still waits for that answer afterwards: the next one is then "out-of-order" and the
     * player, bot or not, is kicked.
     */
    private void reconfigure(Player p, java.lang.reflect.Method reenter) throws ReflectiveOperationException {
        Object handle = p.getClass().getMethod("getHandle").invoke(p);
        Object listener = handle.getClass().getField("connection").get(handle);
        java.lang.reflect.Field field = listener.getClass().getSuperclass().getDeclaredField("keepAlive");
        field.setAccessible(true);
        Object keepAlive = field.get(listener);
        if (((Collection<?>) keepAlive.getClass().getField("pendingKeepAlives").get(keepAlive)).isEmpty()) {
            reenter.invoke(Player.class.getMethod("getConnection").invoke(p));
            return;
        }
        getServer().getScheduler().runTaskLater(this, () -> {
            try {
                reconfigure(p, reenter);
            } catch (ReflectiveOperationException e) {
                getLogger().severe("LIVERECONFIGURE " + e);
            }
        }, 1L);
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

    /**
     * An attack that knocks the player back: a player's hit outside the damage cooldown (within it only the surplus of
     * a harder hit is dealt, without knockback). Fired before the cooldown is set.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void knockback(EntityDamageByEntityEvent event) {
        if (!tracking || !(event.getEntity() instanceof Player) || !(event.getDamager() instanceof Player)) {
            return;
        }
        Player p = (Player) event.getEntity();
        if (p.getNoDamageTicks() <= p.getMaximumNoDamageTicks() / 2) {
            took(p).hit(p.getLocation().getY());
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

    /** {@code LIVEDEATH <player> <cause> at <x> <y> <z>}: why a bot lost its items and effects. */
    @EventHandler
    public void death(PlayerDeathEvent event) {
        Location at = event.getEntity().getLocation();
        EntityDamageEvent last = event.getEntity().getLastDamageCause();
        getLogger().info(String.format(Locale.ROOT, "LIVEDEATH %s %s at %.2f %.2f %.2f", event.getEntity().getName(),
                last == null ? "?" : last.getCause(), at.getX(), at.getY(), at.getZ()));
    }

    @EventHandler
    public void respawnAtSpawn(PlayerRespawnEvent event) {
        event.setRespawnLocation(spawn);
    }
}
