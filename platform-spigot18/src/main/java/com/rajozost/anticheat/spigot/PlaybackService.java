package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.replay.clip.ClipReader;
import com.rajozost.anticheat.replay.clip.Figure;
import com.rajozost.anticheat.replay.clip.FightClip;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * {@code /cryon play}: a saved replay played again in the world for the one staff member who asked ({@link PlaybackStage}).
 * The file is read on a thread of its own; per tick the main thread only hands each stage to its connection. The staff
 * member is a spectator meanwhile: nothing it meets there can push it, be hit by it or see it. Main thread.
 */
final class PlaybackService implements Listener {

    private static final int AFTER_SECONDS = 5;
    private static final double VIEW_DISTANCE = 6.0D;
    private static final double VIEW_HEIGHT = 2.5D;

    private final Plugin plugin;
    private final SessionRegistry sessions;
    private final ReplayService replays;
    private final Background io;
    private final PlaybackHomes homes;
    private final Map<UUID, PlaybackStage> stages = new HashMap<>();
    /** Whose replay is being read. */
    private final Set<UUID> reading = new HashSet<>();
    /** Whom this class is moving right now: its own events are not the player leaving. */
    private UUID moving;

    PlaybackService(Plugin plugin, SessionRegistry sessions, ReplayService replays) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.replays = replays;
        this.io = new Background(plugin, "Cryon-playback", "Watching replays");
        this.homes = new PlaybackHomes(new File(plugin.getDataFolder(), "playback.properties"), io,
                plugin.getLogger()::warning);
    }

    void start(MainTick main) {
        main.add(Perf.Part.REPLAY, this::tick);
        Bukkit.getPluginManager().registerEvents(this, plugin);
    }

    void stop() {
        for (UUID id : new ArrayList<>(stages.keySet())) {
            Player player = Bukkit.getPlayer(id);
            if (player != null) {
                leave(player, false);
            }
        }
        io.close(() -> { }, 5);
    }

    private void tick() {
        if (!stages.isEmpty()) {
            for (PlaybackStage stage : stages.values()) {
                stage.tick();
            }
        }
    }

    /** What {@code player} watches now, or null. */
    PlaybackStage stage(Player player) {
        return stages.get(player.getUniqueId());
    }

    // ---- opening ----------------------------------------------------------------------------------------------------

    /** Reads replay {@code number} from {@code before} seconds before its flag, then shows it to {@code player}. */
    void open(Player player, int number, int before) {
        UUID id = player.getUniqueId();
        if (!reading.add(id)) {
            return;
        }
        io.run(() -> {
            FightClip clip = null;
            String error = null;
            File file = replays.replayFile(number);
            if (file == null) {
                error = "No replay #" + number + ". /cryon replays lists them.";
            } else {
                try (InputStream in = new java.io.BufferedInputStream(Files.newInputStream(file.toPath()))) {
                    clip = ClipReader.read(in, before, AFTER_SECONDS);
                } catch (IOException | RuntimeException e) {
                    error = "Replay #" + number + " cannot be read: " + e.getMessage();
                }
            }
            FightClip read = clip;
            String why = error;
            io.main(() -> {
                reading.remove(id);
                Player now = Bukkit.getPlayer(id);
                if (now != null) {
                    String problem = read == null ? why : show(now, read);
                    if (problem != null) {
                        PlaybackCommand.refuse(now, problem);
                    }
                }
            });
        });
    }

    /** Null, or why it cannot be shown. */
    private String show(Player player, FightClip clip) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null || session.user() == null) {
            return "Your connection is not ready yet. Try again.";
        }
        if (player.isDead()) {
            return "Respawn first.";
        }
        World world = clip.world == null ? player.getWorld() : Bukkit.getWorld(clip.world);
        if (world == null) {
            return "The fight was in the world " + clip.world + ", which is not loaded.";
        }
        List<PlaybackFigure> figures = figures(player, clip);
        if (figures == null) {
            return "This server's packets cannot be written.";
        }
        close(player.getUniqueId());
        homes.leave(player);
        if (!moveTo(player, view(clip, world))) {
            leave(player, false);
            return "Another plugin did not let you become a spectator there.";
        }
        PlaybackStage stage = new PlaybackStage(session, player.getEntityId(), clip, figures);
        stages.put(player.getUniqueId(), stage);
        session.setPlaybackStage(stage);
        if (clip.world == null) {
            player.sendMessage(ChatTheme.PREFIX + "The world was not saved with this replay. If this is the wrong one, go"
                    + " to the right world and open it again.");
        }
        return null;
    }

    private boolean moveTo(Player player, Location to) {
        moving = player.getUniqueId();
        try {
            player.leaveVehicle();
            player.setGameMode(GameMode.SPECTATOR);
            // Checked after both: some plugins set the game mode of a world on arrival.
            return player.getGameMode() == GameMode.SPECTATOR && player.teleport(to)
                    && player.getGameMode() == GameMode.SPECTATOR;
        } finally {
            moving = null;
        }
    }

    /** Beside the fight where it starts, looking at it, a little from above. */
    static Location view(FightClip clip, World world) {
        Figure flagged = clip.figures.get(0);
        double x = flagged.x(0);
        double y = flagged.y(0);
        double z = flagged.z(0);
        double yaw = Math.toRadians(flagged.yaw(0));
        // To the right of the flagged player's look, and halfway to the other.
        double sideX = -Math.cos(yaw);
        double sideZ = -Math.sin(yaw);
        double distance = VIEW_DISTANCE;
        if (clip.figures.size() > 1 && clip.figures.get(1).has(0, Figure.SHOWN)) {
            Figure other = clip.figures.get(1);
            double dx = other.x(0) - x;
            double dz = other.z(0) - z;
            double apart = Math.sqrt(dx * dx + dz * dz);
            if (apart > 0.5D && apart < 4 * VIEW_DISTANCE) {
                x += dx / 2.0D;
                z += dz / 2.0D;
                sideX = -dz / apart;
                sideZ = dx / apart;
                distance = Math.max(distance, apart);
            }
        }
        Location at = new Location(world, x + sideX * distance, y + VIEW_HEIGHT, z + sideZ * distance);
        at.setYaw((float) Math.toDegrees(Math.atan2(sideX, -sideZ)));
        at.setPitch((float) Math.toDegrees(Math.atan2(VIEW_HEIGHT, distance)));
        return at;
    }

    /** The flagged player in red under its own name, the others in blue. */
    private static List<PlaybackFigure> figures(Player viewer, FightClip clip) {
        List<PlaybackFigure> out = new ArrayList<>();
        for (Figure f : clip.figures) {
            boolean flagged = out.isEmpty();
            Player online = flagged ? Bukkit.getPlayerExact(clip.player) : null;
            String name = flagged ? clip.player : clip.figures.size() == 2 ? "Opponent" : "Opponent " + out.size();
            CopyIdentity identity = CopyIdentity.named(name, online == null ? new ArrayList<>() : CopyLooks.skin(online));
            if (identity == null) {
                return null;
            }
            List<Equipment> gear = CopyLooks.dyed(flagged ? Color.RED : Color.BLUE);
            out.add(new PlaybackFigure(identity, f, gear));
        }
        return Collections.unmodifiableList(out);
    }

    // ---- leaving -----------------------------------------------------------------------------------------------------

    /** Ends what {@code player} watches and puts it back; {@code stay}: it only gets its game mode back. */
    void leave(Player player, boolean stay) {
        close(player.getUniqueId());
        moving = player.getUniqueId();
        try {
            homes.back(player, stay);
        } finally {
            moving = null;
        }
    }

    /** Takes the figures away. */
    private void close(UUID id) {
        PlaybackStage stage = stages.remove(id);
        if (stage != null) {
            stage.end();
            stage.session.setPlaybackStage(null);
        }
    }

    private boolean watches(Player player) {
        return stages.containsKey(player.getUniqueId()) && !player.getUniqueId().equals(moving);
    }

    @EventHandler
    public void onSneak(PlayerToggleSneakEvent event) {
        PlaybackStage stage = event.isSneaking() ? stage(event.getPlayer()) : null;
        if (stage != null) {
            stage.ownEyes();
        }
    }

    /** Somebody gave it another game mode: the figures would push it now, so the replay ends and it goes back. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameMode(PlayerGameModeChangeEvent event) {
        if (watches(event.getPlayer()) && event.getNewGameMode() != GameMode.SPECTATOR) {
            UUID id = event.getPlayer().getUniqueId();
            close(id);
            // Not while the server is changing it.
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player player = Bukkit.getPlayer(id);
                if (player != null && !stages.containsKey(id)) {
                    leave(player, false);
                }
            });
        }
    }

    /** It went to another world: its client has forgotten the figures. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorld(PlayerChangedWorldEvent event) {
        if (watches(event.getPlayer())) {
            leave(event.getPlayer(), true);
        }
    }

    /** It is put back at its next join. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        close(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        if (!homes.away(id)) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player player = Bukkit.getPlayer(id);
            if (player == null || stages.containsKey(id)) {
                return;
            }
            if (player.getGameMode() == GameMode.SPECTATOR) {
                leave(player, false);
            } else {
                // The server gives everybody a game mode and a place at the join.
                homes.forget(id);
            }
        });
    }
}
