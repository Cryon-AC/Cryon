package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.perf.Perf;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.command.CommandSender;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Velocity probe ({@code velocity-probe.enabled}, default off): now and then a player standing in open air, out of
 * combat, gets a small upward velocity ({@code S12} through {@link Player#setVelocity}). It is an ordinary server
 * velocity, so PredictionA judges it exactly like a knockback (the transaction after it, the buffer):
 * a 1.8.9 client must rise by it in the tick it applies it. An anti-knockback that drops or scales every own S12
 * fails it outside fights, where nothing else (walls, combos, hits back) blurs the picture. The player sees a hop of
 * about 0.2 blocks.
 *
 * <p>Main thread, once a second, O(players). A player is probed at most once per {@code interval-seconds} (randomised
 * ±50 % so the timing cannot be learned) and only when: native 1.8 client, survival or adventure, on the ground, not
 * sneaking, flying, allowed to fly, riding or dead, no damage dealt or taken for {@value #CALM_MS} ms, no liquid,
 * ladder, vine or web at the feet, and air in the two blocks above the head at all four corners of the box.
 */
final class VelocityProbe implements Listener {

    static final long CALM_MS = 5_000L;
    private static final double HALF_WIDTH = 0.3D;

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final Map<UUID, Long> lastCombat = new ConcurrentHashMap<>();
    private final Map<UUID, Long> nextProbe = new ConcurrentHashMap<>();
    private final AtomicLong sent = new AtomicLong();
    private BukkitTask task;

    VelocityProbe(JavaPlugin plugin, SessionRegistry sessions, CheckService checks) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
    }

    void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        task = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::tick), 20L, 20L);
    }

    void stop() {
        if (task != null) {
            task.cancel();
        }
    }

    /** Probes sent since start. */
    long sent() {
        return sent.get();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        long now = System.currentTimeMillis();
        if (event.getEntity() instanceof Player) {
            lastCombat.put(event.getEntity().getUniqueId(), now);
        }
        if (event instanceof EntityDamageByEntityEvent
                && ((EntityDamageByEntityEvent) event).getDamager() instanceof Player) {
            lastCombat.put(((EntityDamageByEntityEvent) event).getDamager().getUniqueId(), now);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastCombat.remove(event.getPlayer().getUniqueId());
        nextProbe.remove(event.getPlayer().getUniqueId());
    }

    private void tick() {
        if (!checks.settings().velocityProbe() || !checks.rules().config().get(CheckType.PREDICTION_A).enabled) {
            return;
        }
        long now = System.currentTimeMillis();
        long interval = Math.max(10L, checks.settings().velocityProbeIntervalSeconds()) * 1000L;
        double vertical = checks.settings().velocityProbeVertical();
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID id = player.getUniqueId();
            Long next = nextProbe.get(id);
            if (next == null) {
                nextProbe.put(id, now + randomised(interval));
                continue;
            }
            if (now < next || !probeable(player, now)) {
                continue;
            }
            nextProbe.put(id, now + randomised(interval));
            player.setVelocity(new Vector(0.0D, vertical, 0.0D));
            sent.incrementAndGet();
        }
    }

    /**
     * Main thread: {@code /ac probe <player> velocity}. One probe now, also with {@code velocity-probe.enabled} off
     * (PredictionA must be on: it judges it). Returns null when sent (the result follows in 2 s), else why not.
     */
    String force(Player player, CommandSender staff) {
        if (!checks.rules().config().get(CheckType.PREDICTION_A).enabled) {
            return "PredictionA is disabled, so the probe cannot be judged";
        }
        Session session = sessions.get(player.getUniqueId());
        PredictionChecks prediction = session == null ? null : session.check(PredictionChecks.class);
        if (prediction == null) {
            return "only native 1.8 clients can be tested";
        }
        if (!probeable(player, System.currentTimeMillis())) {
            return "the player must stand on the ground in open air (no liquid, ladder or ceiling), not sneak/fly/ride and"
                    + " not have been in combat for the last " + CALM_MS / 1000 + " s; try again";
        }
        long failuresBefore = prediction.failures();
        long takenBefore = prediction.knockbacksTaken();
        double vertical = checks.settings().velocityProbeVertical();
        player.setVelocity(new Vector(0.0D, vertical, 0.0D));
        sent.incrementAndGet();
        String name = player.getName();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            long failed = prediction.failures() - failuresBefore;
            long taken = prediction.knockbacksTaken() - takenBefore;
            String result = failed > 0 ? ChatColor.RED + "FAILED: PredictionA (the client did not take the jump, anti-knockback)"
                    : taken > 0 ? "passed (the client took the jump)"
                    : "not judged (e.g. lag or a block in the way); try again";
            staff.sendMessage(ChatTheme.PREFIX + "Velocity probe on " + name + ": " + result);
        }, 40L);
        return null;
    }

    private static long randomised(long interval) {
        return interval / 2 + ThreadLocalRandom.current().nextLong(interval + 1);
    }

    private boolean probeable(Player player, long now) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null || !session.fullChecks() || player.hasPermission(Permissions.BYPASS)) {
            return false;
        }
        GameMode mode = player.getGameMode();
        if ((mode != GameMode.SURVIVAL && mode != GameMode.ADVENTURE) || player.isDead() || player.isFlying()
                || player.getAllowFlight() || player.isInsideVehicle() || player.isSneaking() || !player.isOnGround()) {
            return false;
        }
        Long combat = lastCombat.get(player.getUniqueId());
        if (combat != null && now - combat < CALM_MS) {
            return false;
        }
        Location at = player.getLocation();
        World world = at.getWorld();
        int feetY = at.getBlockY();
        Material feet = world.getBlockAt(at.getBlockX(), feetY, at.getBlockZ()).getType();
        if (feet == Material.WATER || feet == Material.STATIONARY_WATER || feet == Material.LAVA
                || feet == Material.STATIONARY_LAVA || feet == Material.LADDER || feet == Material.VINE
                || feet == Material.WEB) {
            return false;
        }
        for (int corner = 0; corner < 4; corner++) {
            int x = floor(at.getX() + ((corner & 1) == 0 ? -HALF_WIDTH : HALF_WIDTH));
            int z = floor(at.getZ() + ((corner & 2) == 0 ? -HALF_WIDTH : HALF_WIDTH));
            for (int y = feetY + 2; y <= feetY + 3; y++) {
                Block b = world.getBlockAt(x, y, z);
                if (b.getType() != Material.AIR) {
                    return false;
                }
            }
        }
        return true;
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
