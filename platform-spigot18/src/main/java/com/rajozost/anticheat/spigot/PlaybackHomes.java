package com.rajozost.anticheat.spigot;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Where the staff who watch a replay were before, and how. Also in a file, so one who loses the connection, or whose
 * server stops, is put back at the next join instead of staying a spectator in the middle of nowhere. Main thread.
 */
final class PlaybackHomes {

    private static final class Home {
        final String world;
        final double x;
        final double y;
        final double z;
        final float yaw;
        final float pitch;
        final GameMode mode;
        final boolean mayFly;
        final boolean flies;

        Home(String world, double x, double y, double z, float yaw, float pitch, GameMode mode, boolean mayFly,
             boolean flies) {
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.mode = mode;
            this.mayFly = mayFly;
            this.flies = flies;
        }

        /** The world last: its name may hold anything. */
        String write() {
            return x + " " + y + " " + z + " " + yaw + " " + pitch + " " + mode + " " + mayFly + " " + flies + " " + world;
        }

        static Home read(String line) {
            String[] p = line.split(" ", 9);
            return new Home(p[8], Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]),
                    Float.parseFloat(p[3]), Float.parseFloat(p[4]), GameMode.valueOf(p[5]), Boolean.parseBoolean(p[6]),
                    Boolean.parseBoolean(p[7]));
        }
    }

    private final File file;
    private final Background io;
    private final Consumer<String> warn;
    private final Map<UUID, Home> homes = new HashMap<>();

    PlaybackHomes(File file, Background io, Consumer<String> warn) {
        this.file = file;
        this.io = io;
        this.warn = warn;
        load();
    }

    /** Keeps where {@code player} is now, unless it already is away from home. */
    void leave(Player player) {
        if (homes.containsKey(player.getUniqueId())) {
            return;
        }
        Location l = player.getLocation();
        homes.put(player.getUniqueId(), new Home(l.getWorld().getName(), l.getX(), l.getY(), l.getZ(), l.getYaw(),
                l.getPitch(), player.getGameMode(), player.getAllowFlight(), player.isFlying()));
        save();
    }

    boolean away(UUID player) {
        return homes.containsKey(player);
    }

    /** It is where it wants to be: nothing to go back to. */
    void forget(UUID player) {
        if (homes.remove(player) != null) {
            save();
        }
    }

    /** Back to its place and its game mode; only its game mode if {@code stay} or the world is gone. */
    void back(Player player, boolean stay) {
        Home h = homes.get(player.getUniqueId());
        if (h == null) {
            return;
        }
        World world = Bukkit.getWorld(h.world);
        if (!stay && world != null) {
            player.teleport(new Location(world, h.x, h.y, h.z, h.yaw, h.pitch));
        }
        // After the teleport: nobody sees it, and it falls nowhere, on the way.
        player.setGameMode(h.mode);
        player.setAllowFlight(h.mayFly);
        player.setFlying(h.mayFly && h.flies);
        forget(player.getUniqueId());
    }

    private void load() {
        if (!file.isFile()) {
            return;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(file.toPath())) {
            p.load(in);
            for (String id : p.stringPropertyNames()) {
                homes.put(UUID.fromString(id), Home.read(p.getProperty(id)));
            }
        } catch (IOException | RuntimeException e) {
            warn.accept("Cannot read " + file.getName() + ": " + e);
        }
    }

    private void save() {
        Properties p = new Properties();
        for (Map.Entry<UUID, Home> e : homes.entrySet()) {
            p.setProperty(e.getKey().toString(), e.getValue().write());
        }
        io.run(() -> write(p));
    }

    private void write(Properties p) {
        try {
            if (p.isEmpty()) {
                Files.deleteIfExists(file.toPath());
                return;
            }
            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp.toPath())) {
                p.store(out, "Where staff who watch a replay go back to");
            }
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            warn.accept("Cannot write " + file.getName() + ": " + e);
        }
    }
}
