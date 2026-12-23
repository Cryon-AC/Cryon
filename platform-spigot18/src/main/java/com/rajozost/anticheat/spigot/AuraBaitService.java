package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityAnimation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.AuraBaitChecks;
import com.rajozost.anticheat.core.check.killaura.GuardCloneChecks;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * KillAuraK's bait. When a player hits another player and KillAuraK is enabled, at most every
 * {@value #MIN_COOLDOWN_SECONDS}-{@value #MAX_COOLDOWN_SECONDS} s (random), a few ticks later this shows only that player
 * a fake player {@link AuraBaitChecks#BAIT_DISTANCE} blocks behind them: tab-list entry and spawn, and after
 * {@link AuraBaitChecks#BAIT_TICKS} ticks removal of both. The packets are written silently (no listener of this
 * plugin or others sees them). The server never knows the bait: {@link InboundBridge} drops every interaction with it.
 *
 * <p>An aura picks its target from the client's entity list, past an "AntiBot" that leaves out what no real player looks
 * like. So the bait is shown as one: an entity id from the server's own counter, a name players pick, the skin, ping,
 * armor and held item of the player being fought, a step on the ground and a swing. It has little health left, for auras
 * that go for the weakest. An AntiBot that waits for a player to have lived some seconds still leaves it out.
 *
 * <p>Staff can force a bait ({@code /ac probe <player> killaura}, {@link #force}): shown at once, also out of a fight
 * and with KillAuraK off; the result goes to the staff member.
 *
 * <p>Cost: one map entry per online player who fought; about a dozen small packets per bait.
 */
final class AuraBaitService implements Listener {

    static final int MIN_COOLDOWN_SECONDS = 15;
    static final int MAX_COOLDOWN_SECONDS = 30;
    /** The last hit must be this recent when the bait is shown. */
    private static final long FIGHT_NANOS = 3_000_000_000L;
    /** The bait appears this many blocks further back and takes one step up to its place, 0.2 a tick being a walk. */
    private static final double STEP = 0.2D;

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    /** Main thread only. */
    private final Map<UUID, Fight> fights = new ConcurrentHashMap<>();
    private static volatile Constructor<?> entryConstructor;
    private boolean warned;

    /** One player's last hit on another, and when its next bait may come. */
    private static final class Fight {
        long nextBait = Long.MIN_VALUE;
        long lastHit;
        UUID opponent;

        boolean over(long now) {
            return now - lastHit > FIGHT_NANOS;
        }
    }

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
        Fight fight = fights.computeIfAbsent(attacker.getUniqueId(), u -> new Fight());
        fight.lastHit = now;
        fight.opponent = event.getEntity().getUniqueId();
        if (fight.nextBait != Long.MIN_VALUE && now - fight.nextBait < 0) {
            return;
        }
        ThreadLocalRandom random = ThreadLocalRandom.current();
        fight.nextBait = now + random.nextLong(MIN_COOLDOWN_SECONDS * 1_000_000_000L, MAX_COOLDOWN_SECONDS * 1_000_000_000L);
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
        fights.remove(event.getPlayer().getUniqueId());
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
        Fight fight = fights.get(id);
        Session session = sessions.get(id);
        if (player == null || session == null || player.isDead() || player.isInsideVehicle() || player.isSleeping()
                || player.getGameMode() == org.bukkit.GameMode.SPECTATOR) {
            return false;
        }
        boolean fighting = fight != null && !fight.over(System.nanoTime());
        if (staff == null && (!fighting || !checks.config().get(CheckType.KILLAURA_K).enabled)) {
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
        // The look's horizontal direction is (-sin yaw, cos yaw): the bait goes the other way. In 1/32 block, as sent.
        int x = GuardCloneChecks.fixed(at.getX() + Math.sin(yawRad) * AuraBaitChecks.BAIT_DISTANCE);
        int y = GuardCloneChecks.fixed(at.getY());
        int z = GuardCloneChecks.fixed(at.getZ() - Math.cos(yawRad) * AuraBaitChecks.BAIT_DISTANCE);
        int fromX = GuardCloneChecks.fixed(at.getX() + Math.sin(yawRad) * (AuraBaitChecks.BAIT_DISTANCE + STEP));
        int fromZ = GuardCloneChecks.fixed(at.getZ() - Math.cos(yawRad) * (AuraBaitChecks.BAIT_DISTANCE + STEP));
        ThreadLocalRandom random = ThreadLocalRandom.current();
        // Reserved, so no entity ever has it. Without the counter: far above any the server hands out.
        int reserved = GuardCloneService.counterId();
        int entityId = reserved >= 0 ? reserved : random.nextInt(1 << 30, Integer.MAX_VALUE);
        // Out of a fight (a staff test): the player's own skin, in iron.
        Player opponent = fighting ? Bukkit.getPlayer(fight.opponent) : null;
        List<Equipment> gear = opponent == null ? GuardCloneService.ironGear()
                : GuardCloneService.gear(opponent, checks.shield().equipment());
        UUID uuid = UUID.randomUUID();
        UserProfile profile = new UserProfile(uuid, GuardCloneService.fakeName(),
                GuardCloneService.textures(opponent == null ? player : opponent));
        float yaw = at.getYaw() + (float) random.nextDouble(-30.0D, 30.0D);
        int ping = opponent == null ? -1 : GuardCloneService.ping(opponent);
        WrapperPlayServerPlayerInfo.PlayerData entry = entry(profile, ping > 0 ? ping : random.nextInt(20, 120));
        if (entry == null) {
            if (!warned) {
                warned = true;
                plugin.getLogger().warning("KillAuraK: cannot build a tab-list entry with this PacketEvents, no baits");
            }
            return false;
        }
        List<EntityData<?>> meta = new ArrayList<>(3);
        meta.add(new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0));
        meta.add(new EntityData<>(6, EntityDataTypes.FLOAT, (float) random.nextInt(2, 9)));
        meta.add(new EntityData<>(10, EntityDataTypes.BYTE, (byte) 0x7F));
        java.util.function.Consumer<String> report = staff == null ? null : r -> onMain(() -> staff.sendMessage(
                ChatTheme.PREFIX + "KillAura bait on " + targetName + ": "
                        + (r.startsWith("HIT") ? ChatColor.RED + r : r)));
        ChannelHelper.runInEventLoop(user.getChannel(), () -> {
            user.sendPacketSilently(new WrapperPlayServerPlayerInfo(WrapperPlayServerPlayerInfo.Action.ADD_PLAYER,
                    entry));
            user.sendPacketSilently(new WrapperPlayServerSpawnPlayer(entityId, uuid,
                    new Vector3d(fromX / 32.0D, y / 32.0D, fromZ / 32.0D), yaw, 0F, meta));
            for (Equipment e : gear) {
                if (!e.getItem().isEmpty()) {
                    user.sendPacketSilently(new WrapperPlayServerEntityEquipment(entityId,
                            Collections.singletonList(e)));
                }
            }
            user.sendPacketSilently(new WrapperPlayServerEntityHeadLook(entityId, yaw));
            user.sendPacketSilently(new WrapperPlayServerEntityRelativeMove(entityId, (x - fromX) / 32.0D, 0.0D,
                    (z - fromZ) / 32.0D, true));
            user.sendPacketSilently(new WrapperPlayServerEntityAnimation(entityId,
                    WrapperPlayServerEntityAnimation.EntityAnimationType.SWING_MAIN_ARM));
            bait.baitShown(session.context(), System.nanoTime(), entityId, x / 32.0D, y / 32.0D, z / 32.0D, report);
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
