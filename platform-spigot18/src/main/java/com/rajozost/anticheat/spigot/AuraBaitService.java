package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.AuraBaitChecks;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Constructor;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * KillAuraK's bait. When a player hits another player and KillAuraK is enabled, at most every
 * {@value #MIN_COOLDOWN_SECONDS}-{@value #MAX_COOLDOWN_SECONDS} s (random), a few ticks later this shows only that player
 * a fake player {@link AuraBaitChecks#BAIT_DISTANCE} blocks behind them: tab-list entry and spawn, and after
 * {@link AuraBaitChecks#BAIT_TICKS} ticks removal of both. The packets are written silently (no listener of this
 * plugin or others sees them), with a random name, UUID and an entity id far above any the server hands out. The
 * server never knows the bait: {@link InboundBridge} drops every interaction with it.
 *
 * <p>Staff can force a bait ({@code /ac probe <player> killaura}, {@link #force}): shown at once, also out of a fight
 * and with KillAuraK off; the result goes to the staff member.
 *
 * <p>Cost: one map entry per online player who fought; four small packets per bait.
 */
final class AuraBaitService implements Listener {

    static final int MIN_COOLDOWN_SECONDS = 15;
    static final int MAX_COOLDOWN_SECONDS = 30;
    /** The last hit must be this recent when the bait is shown. */
    private static final long FIGHT_NANOS = 3_000_000_000L;
    private static final String NAME_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_";

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    /** Per player: {next bait allowed at, last hit on a player}. Main thread only. */
    private final Map<UUID, long[]> state = new ConcurrentHashMap<>();
    private static volatile Constructor<?> entryConstructor;
    private boolean warned;

    AuraBaitService(JavaPlugin plugin, SessionRegistry sessions, CheckService checks) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player) || !(event.getEntity() instanceof Player)
                || !checks.config().get(CheckType.KILLAURA_K).enabled) {
            return;
        }
        Player attacker = (Player) event.getDamager();
        long now = System.nanoTime();
        long[] s = state.computeIfAbsent(attacker.getUniqueId(), u -> new long[]{Long.MIN_VALUE, 0L});
        s[1] = now;
        if (s[0] != Long.MIN_VALUE && now - s[0] < 0) {
            return;
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        s[0] = now + random.nextLong(MIN_COOLDOWN_SECONDS * 1_000_000_000L, MAX_COOLDOWN_SECONDS * 1_000_000_000L);
        long delay = random.nextInt(2, 11);
        UUID id = attacker.getUniqueId();
        Bukkit.getScheduler().runTaskLater(plugin, () -> show(id, null), delay);
    }

    /**
     * A tab-list entry without a display name. Its constructors name Adventure's {@code Component}, which is not on
     * this plugin's compile path (PacketEvents brings it at runtime), so the 4-argument one is found by reflection.
     */
    static WrapperPlayServerPlayerInfo.PlayerData entry(UserProfile profile, int ping) {
        Constructor<?> c = entryConstructor;
        try {
            if (c == null) {
                for (Constructor<?> k : WrapperPlayServerPlayerInfo.PlayerData.class.getConstructors()) {
                    Class<?>[] p = k.getParameterTypes();
                    if (p.length == 4 && p[1] == UserProfile.class && p[2] == GameMode.class && p[3] == int.class) {
                        c = k;
                    }
                }
                if (c == null) {
                    return null;
                }
                entryConstructor = c;
            }
            return (WrapperPlayServerPlayerInfo.PlayerData) c.newInstance(null, profile, GameMode.SURVIVAL, ping);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        state.remove(event.getPlayer().getUniqueId());
    }

    /**
     * Main thread: {@code /ac probe <player> killaura}. Shows the bait now; returns null when it was shown (the result
     * follows), else why not.
     */
    String force(Player target, CommandSender staff) {
        Session session = sessions.get(target.getUniqueId());
        if (session == null || session.check(AuraBaitChecks.class) == null || session.user() == null) {
            return "this client is not checked, so it cannot be tested";
        }
        if (target.isDead() || target.isInsideVehicle() || target.isSleeping()
                || target.getGameMode() == org.bukkit.GameMode.SPECTATOR) {
            return "the player is dead, riding, sleeping or in spectator; try again";
        }
        return show(target.getUniqueId(), staff) ? null : "the bait could not be shown with this PacketEvents";
    }

    private void onMain(Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    /**
     * Main thread: show the bait if the player still fights and can be judged; a forced one ({@code staff} not null)
     * also out of a fight and with KillAuraK off. True when it was shown.
     */
    private boolean show(UUID id, CommandSender staff) {
        Player player = Bukkit.getPlayer(id);
        long[] s = state.get(id);
        Session session = sessions.get(id);
        if (player == null || session == null || player.isDead() || player.isInsideVehicle() || player.isSleeping()
                || player.getGameMode() == org.bukkit.GameMode.SPECTATOR) {
            return false;
        }
        if (staff == null && (s == null || System.nanoTime() - s[1] > FIGHT_NANOS
                || !checks.config().get(CheckType.KILLAURA_K).enabled)) {
            return false;
        }
        AuraBaitChecks bait = session.check(AuraBaitChecks.class);
        User user = session.user();
        if (bait == null || user == null) {
            return false;
        }
        String targetName = player.getName();
        Location at = player.getLocation();
        double yawRad = Math.toRadians(at.getYaw());
        // The look's horizontal direction is (-sin yaw, cos yaw): the bait goes the other way.
        double x = at.getX() + Math.sin(yawRad) * AuraBaitChecks.BAIT_DISTANCE;
        double y = at.getY();
        double z = at.getZ() - Math.cos(yawRad) * AuraBaitChecks.BAIT_DISTANCE;
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int entityId = random.nextInt(1 << 30, Integer.MAX_VALUE);
        UUID uuid = UUID.randomUUID();
        StringBuilder name = new StringBuilder();
        for (int i = random.nextInt(8, 13); i > 0; i--) {
            name.append(NAME_CHARS.charAt(random.nextInt(NAME_CHARS.length())));
        }
        UserProfile profile = new UserProfile(uuid, name.toString());
        float yaw = at.getYaw() + (float) random.nextDouble(-30.0D, 30.0D);
        WrapperPlayServerPlayerInfo.PlayerData entry = entry(profile, random.nextInt(20, 120));
        if (entry == null) {
            if (!warned) {
                warned = true;
                plugin.getLogger().warning("KillAuraK: cannot build a tab-list entry with this PacketEvents, no baits");
            }
            return false;
        }
        java.util.function.Consumer<String> report = staff == null ? null : r -> onMain(() -> staff.sendMessage(
                ChatTheme.PREFIX + "KillAura bait on " + targetName + ": "
                        + (r.startsWith("HIT") ? ChatColor.RED + r : r)));
        ChannelHelper.runInEventLoop(user.getChannel(), () -> {
            user.sendPacketSilently(new WrapperPlayServerPlayerInfo(WrapperPlayServerPlayerInfo.Action.ADD_PLAYER,
                    entry));
            user.sendPacketSilently(new WrapperPlayServerSpawnPlayer(entityId, uuid, new Vector3d(x, y, z), yaw, 0F,
                    Collections.<EntityData<?>>emptyList()));
            bait.baitShown(session.context(), System.nanoTime(), entityId, x, y, z, report);
        });
        Bukkit.getScheduler().runTaskLater(plugin, () -> ChannelHelper.runInEventLoop(user.getChannel(), () -> {
            user.sendPacketSilently(new WrapperPlayServerDestroyEntities(entityId));
            user.sendPacketSilently(new WrapperPlayServerPlayerInfo(WrapperPlayServerPlayerInfo.Action.REMOVE_PLAYER,
                    entry));
            bait.baitRemoved(System.nanoTime());
        }), AuraBaitChecks.BAIT_TICKS);
        if (staff != null) {
            // Hits arrive up to the ping after the removal: give them two seconds.
            Bukkit.getScheduler().runTaskLater(plugin, () -> ChannelHelper.runInEventLoop(user.getChannel(),
                    () -> bait.expireForced(entityId)), AuraBaitChecks.BAIT_TICKS + 40L);
        }
        return true;
    }
}
