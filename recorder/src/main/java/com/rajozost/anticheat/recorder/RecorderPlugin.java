package com.rajozost.anticheat.recorder;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.replay.RecordingStore;
import io.netty.channel.Channel;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Records fights, and nothing else (docs/RECORDER.md): it judges nobody and never kicks, bans, moves or messages a player.
 * The main thread only works when a player joins or leaves or staff use {@code /recorder}.
 */
public final class RecorderPlugin extends JavaPlugin implements Listener {

    private static final int MIN_MB = 50;
    private static final int MAX_DAYS = 90;

    /** Who is recorded now. Main thread. */
    private final Map<UUID, Connection> connections = new HashMap<>();
    private final ConcurrentHashMap<Integer, Connection> byEntity = new ConcurrentHashMap<>();
    private ExecutorService disk;
    private RecordingStore store;
    private Players players;
    private Via via;
    private boolean behindProxy;
    private boolean on;

    @Override
    public void onEnable() {
        if (!Bukkit.getBukkitVersion().startsWith("1.8")) {
            getLogger().severe("CryonRecorder runs on 1.8.8 servers only; this is " + Bukkit.getBukkitVersion()
                    + ". Nothing is recorded.");
            setEnabled(false);
            return;
        }
        saveDefaultConfig();
        disk = Executors.newSingleThreadExecutor(work -> {
            Thread t = new Thread(work, "Cryon-recorder");
            t.setDaemon(true);
            return t;
        });
        try {
            players = new Players(getDataFolder(), work -> disk.execute(() -> {
                try {
                    work.run();
                } catch (RuntimeException e) {
                    getLogger().warning("Cannot save the players: " + e);
                }
            }));
        } catch (IOException e) {
            getLogger().severe(e + ". Nothing is recorded.");
            setEnabled(false);
            return;
        }
        int days = days();
        store = new RecordingStore(new File(getDataFolder(), "recordings"), getLogger()::warning);
        store.limits((long) Math.max(MIN_MB, getConfig().getInt("max-disk-mb", 2048)) << 20, TimeUnit.DAYS.toMillis(days));
        // Files are deleted as they grow too old also while nothing is recorded.
        Bukkit.getScheduler().runTaskTimer(this, this::tidy, 20L, 20L * 3600L);
        behindProxy = YamlConfiguration.loadConfiguration(new File("spigot.yml")).getBoolean("settings.bungeecord", false);
        Plugin viaVersion = getServer().getPluginManager().getPlugin("ViaVersion");
        if (viaVersion != null) {
            try {
                via = new Via(viaVersion);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                getLogger().severe("Cannot ask this ViaVersion which release a client is (" + e + "). Nothing is recorded.");
                setEnabled(false);
                return;
            }
        }
        getCommand("recorder").setExecutor(new RecorderCommand(this));
        getServer().getPluginManager().registerEvents(this, this);
        on = getConfig().getBoolean("enabled", false);
        getLogger().info(on ? "Recording fights. /recorder off stops it."
                : "Recording is off. /recorder on starts it.");
    }

    @Override
    public void onDisable() {
        if (disk == null) {
            return;
        }
        stopAll();
        if (store != null) {
            store.close(5);
        }
        if (players != null) {
            players.finish();
        }
        disk.shutdown();
        try {
            disk.awaitTermination(5L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private int days() {
        return Math.max(1, Math.min(MAX_DAYS, getConfig().getInt("max-age-days", 30)));
    }

    private void tidy() {
        store.tidy();
        players.tidy(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(days() + 1L));
    }

    // ---- /recorder -------------------------------------------------------------------------------------------------

    boolean on() {
        return on;
    }

    /** Off ends every recording at once; on counts from each player's next join. */
    void turn(boolean value) {
        on = value;
        getConfig().set("enabled", value);
        saveConfig();
        if (!value) {
            stopAll();
        }
    }

    Players players() {
        return players;
    }

    RecordingStore store() {
        return store;
    }

    int followed() {
        return connections.size();
    }

    int maxMb() {
        return Math.max(MIN_MB, getConfig().getInt("max-disk-mb", 2048));
    }

    /** Stops recording the player, deletes every recording of them and their line in the list; never records them again. */
    boolean forget(UUID player) {
        Connection c = connections.remove(player);
        Players.Entry e = players.forget(player);
        if (c != null) {
            // The running file ends first, so it is deleted too.
            stop(c, () -> store.delete(c.name));
        } else if (e != null) {
            store.delete(e.name());
        }
        return e != null;
    }

    // ---- players ---------------------------------------------------------------------------------------------------

    /** Before every other plugin's: what they send the player in the join is recorded too. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        if (!on) {
            return;
        }
        Player p = event.getPlayer();
        Players.Entry entry = players.join(p.getUniqueId(), p.getName(), System.currentTimeMillis());
        if (entry == null) {
            return;
        }
        Channel channel;
        try {
            channel = Taps.channel(p);
        } catch (ReflectiveOperationException | ClassCastException e) {
            getLogger().warning("Cannot record " + entry.name() + ": " + e);
            return;
        }
        int protocol = via == null ? -1 : via.protocol(p.getUniqueId());
        Connection c = new Connection(channel, p.getEntityId(), entry, new ClientVersion(protocol, behindProxy), store,
                byEntity, getLogger());
        Runnable join = joinOf(c, p);
        connections.put(p.getUniqueId(), c);
        channel.eventLoop().execute(() -> {
            if (Taps.install(c)) {
                c.begin(join);
            }
        });
    }

    /** What the server wrote before the join event; the rest of the join comes after it. */
    @SuppressWarnings("deprecation") // the game mode's number
    private Runnable joinOf(Connection c, Player p) {
        int id = p.getEntityId();
        int mode = p.getGameMode().getValue();
        int slot = p.getInventory().getHeldItemSlot();
        int abilities = (p.isFlying() ? 2 : 0) | (p.getAllowFlight() ? 4 : 0);
        float flySpeed = p.getFlySpeed() / 2.0F;
        float walkSpeed = p.getWalkSpeed() / 2.0F;
        return () -> {
            long now = System.nanoTime();
            int protocol = c.version.protocol();
            if (protocol != Protocols.V1_8) {
                c.sink.clientVersion(now, protocol);
                if (via != null) {
                    via.describe(c.sink, protocol, now);
                }
            }
            c.sink.serverSelfFlags(now, -1);
            c.sink.serverJoinGame(now, id);
            c.sink.serverGameMode(now, mode);
            c.sink.serverHeldItemChange(now, slot);
            c.sink.serverAbilities(now, abilities, flySpeed, walkSpeed);
            ServerPackets.newWorld(c.sink, now);
        };
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Connection c = connections.remove(event.getPlayer().getUniqueId());
        if (c != null) {
            stop(c, () -> { });
        }
    }

    private static void stop(Connection c, Runnable then) {
        c.channel.eventLoop().execute(() -> {
            try {
                Taps.remove(c);
            } finally {
                c.end();
                then.run();
            }
        });
    }

    private void stopAll() {
        List<Connection> all = new ArrayList<>(connections.values());
        connections.clear();
        CountDownLatch ended = new CountDownLatch(all.size());
        for (Connection c : all) {
            stop(c, ended::countDown);
        }
        try {
            ended.await(2L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
