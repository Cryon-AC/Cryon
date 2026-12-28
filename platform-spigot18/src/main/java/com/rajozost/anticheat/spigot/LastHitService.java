package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.LastHitChecks;
import com.rajozost.anticheat.core.perf.Perf;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.GameMode;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The last-hit trap (KillAuraL): follows the fights with guards, shows each tested player in one a copy of the guard
 * ({@link LastHitCopy}) that waits below the ground, and brings the copies up when the next hit may kill the guard. When
 * it is dead, staff gets one line per tested player. A chosen player gets its copy as soon as it is near a guard, before the
 * first hit: AntiBots ignore a player they have only just seen. Tested are the players staff chose ({@link LastHitPlayers}), or
 * everyone ({@code last-hit.players}); with nobody chosen it does nothing.
 *
 * <p>Main thread. A tick costs one pass over the fights and copies there are; none are kept outside a fight.
 */
final class LastHitService implements Listener {

    /** A tested player this close to a guard in a fight gets a copy before its own first hit. */
    private static final double NEAR = 8.0D;
    /** The copy goes away beyond this. */
    private static final double FAR = 14.0D;
    /** Ticks between two looks for tested players near a fight. */
    private static final int SEARCH_TICKS = 5;
    /** AntiBots let a player through once it has been there for two seconds or so; before, a clean result means nothing. */
    private static final int OLD_ENOUGH_TICKS = 50;
    /** Ticks behind the guard before a clean result means anything: a round trip and a click. */
    private static final int BEHIND_TICKS = 5;
    /** The last hits on the copy are judged with the client's next tick, a round trip after the guard died. */
    private static final long SUMMARY_TICKS = 20L;

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final LastHitPlayers players;
    private final Map<UUID, LastHitFight> fights = new HashMap<>();
    /** By the player that is shown it. */
    private final Map<UUID, Shown> copies = new HashMap<>();
    private FileConfiguration readFrom;
    private LastHitSettings settings;
    private BukkitTask task;
    private int ticks;

    private static final class Shown {
        final LastHitCopy copy;
        final LastHitFight fight;
        final int since;
        boolean up;
        int upTicks;

        Shown(LastHitCopy copy, LastHitFight fight, int since) {
            this.since = since;
            this.copy = copy;
            this.fight = fight;
        }
    }

    LastHitService(JavaPlugin plugin, SessionRegistry sessions, CheckService checks) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
        this.players = new LastHitPlayers(plugin, new File(plugin.getDataFolder(), "last-hit-players.txt"));
    }

    void start() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        task = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::tick), 1L, 1L);
    }

    void stop() {
        if (task != null) {
            task.cancel();
        }
        for (Shown s : copies.values()) {
            s.copy.run(s.copy::despawn);
        }
        copies.clear();
        players.close();
    }

    LastHitPlayers players() {
        return players;
    }

    LastHitSettings settings() {
        FileConfiguration config = plugin.getConfig();
        if (config != readFrom) {
            readFrom = config;
            settings = new LastHitSettings(config);
            for (String permission : settings.guardPermissions) {
                if (Bukkit.getPluginManager().getPermission(permission) == null) {
                    // One that no plugin registered is every op's.
                    Bukkit.getPluginManager().addPermission(new Permission(permission, "A guard of the last-hit trap",
                            PermissionDefault.FALSE));
                }
            }
        }
        return settings;
    }

    /** Whether KillAuraL is on, so that a chosen player is tested. */
    boolean checkOn() {
        return checks.rules().config().get(CheckType.KILLAURA_L).enabled;
    }

    private boolean inUse() {
        return (settings().everyone || !players.isEmpty()) && checkOn() && !checks.watch().on();
    }

    private boolean tested(Player player) {
        return (settings().everyone || players.contains(player.getUniqueId())) && !isGuard(player);
    }

    boolean isGuard(Player player) {
        for (String permission : settings().guardPermissions) {
            if (player.hasPermission(permission)) {
                return true;
            }
        }
        return false;
    }

    // ---- fights -----------------------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player) || !inUse()) {
            return;
        }
        Object source = event.getDamager() instanceof Projectile ? ((Projectile) event.getDamager()).getShooter()
                : event.getDamager();
        Player guard = (Player) event.getEntity();
        if (!(source instanceof Player) || source == guard || !isGuard(guard)) {
            return;
        }
        Player attacker = (Player) source;
        LastHitFight fight = fights.computeIfAbsent(guard.getUniqueId(),
                id -> new LastHitFight(id, guard.getName()));
        fight.hit(event.getFinalDamage(), System.nanoTime());
        if (tested(attacker)) {
            fight.of(attacker.getUniqueId(), attacker.getName()).attacked = true;
            show(attacker, guard, fight, true);
        }
        raise(fight, guard.getHealth() - event.getFinalDamage());
    }

    private void tick() {
        ticks++;
        if (ticks % SEARCH_TICKS == 0 && !settings().everyone && inUse()) {
            meet();
        }
        if (fights.isEmpty() && copies.isEmpty()) {
            return;
        }
        long now = System.nanoTime();
        for (Iterator<LastHitFight> it = fights.values().iterator(); it.hasNext(); ) {
            LastHitFight fight = it.next();
            Player guard = Bukkit.getPlayer(fight.guard);
            if (guard == null || guard.isDead() || fight.over(now) || !inUse()) {
                it.remove();
                end(fight);
                continue;
            }
            if (ticks % SEARCH_TICKS == 0) {
                search(fight, guard);
            }
            raise(fight, guard.getHealth());
        }
        copies.entrySet().removeIf(e -> finished(e.getKey(), e.getValue()));
    }

    /** Chosen players near a guard get its copy before a fight. */
    private void meet() {
        for (UUID id : players.all().keySet()) {
            Player player = Bukkit.getPlayer(id);
            if (player == null || player.isDead() || !tested(player)) {
                continue;
            }
            for (Player guard : player.getWorld().getPlayers()) {
                if (guard != player && near(player, guard, NEAR) && !guard.isDead() && isGuard(guard)) {
                    fights.computeIfAbsent(guard.getUniqueId(), k -> new LastHitFight(k, guard.getName()))
                            .met(System.nanoTime());
                }
            }
        }
    }

    /** Every tested player near the guard gets a copy. */
    private void search(LastHitFight fight, Player guard) {
        if (!settings().everyone) {
            for (UUID id : players.all().keySet()) {
                Player player = Bukkit.getPlayer(id);
                if (player != null && near(player, guard, NEAR) && tested(player)) {
                    show(player, guard, fight, false);
                }
            }
            return;
        }
        for (Player player : guard.getWorld().getPlayers()) {
            if (player != guard && near(player, guard, NEAR) && tested(player)) {
                show(player, guard, fight, false);
            }
        }
    }

    private static boolean near(Player player, Player guard, double blocks) {
        return player.getWorld() == guard.getWorld()
                && player.getLocation().distanceSquared(guard.getLocation()) <= blocks * blocks;
    }

    private void raise(LastHitFight fight, double health) {
        boolean weak = fight.weak(health, settings().lowHealth);
        for (Map.Entry<UUID, Shown> e : copies.entrySet()) {
            Shown s = e.getValue();
            if (s.fight != fight || health <= 0.0D) {
                continue;
            }
            if (weak && !s.copy.gone() && ++s.upTicks >= BEHIND_TICKS && ticks - s.since >= OLD_ENOUGH_TICKS) {
                fight.results.get(e.getKey()).tested = true;
            }
            if (s.up != weak) {
                s.up = weak;
                s.copy.run(() -> s.copy.move(weak));
            }
        }
    }

    private boolean finished(UUID player, Shown s) {
        Player viewer = Bukkit.getPlayer(player);
        Player guard = Bukkit.getPlayer(s.fight.guard);
        if (!s.copy.gone() && viewer != null && guard != null && !viewer.isDead() && !viewer.isInsideVehicle()
                && near(viewer, guard, FAR) && fights.get(s.fight.guard) == s.fight) {
            return false;
        }
        s.copy.run(s.copy::despawn);
        return true;
    }

    /** The fight is over with the guard alive or gone: a proven hit is worth a line, nothing else is. */
    private void end(LastHitFight fight) {
        for (LastHitFight.Result r : fight.results.values()) {
            if (r.proven > 0) {
                summary(fight, " got away", null);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        Player guard = event.getEntity();
        LastHitFight fight = fights.remove(guard.getUniqueId());
        if (fight == null || !fight.fought || !settings().staffMessages) {
            return;
        }
        Player killer = guard.getKiller();
        String by = killer == null ? null : killer.getName();
        Bukkit.getScheduler().runTaskLater(plugin, () -> summary(fight, " died", by), SUMMARY_TICKS);
    }

    private void summary(LastHitFight fight, String what, String killer) {
        if (fight.results.isEmpty() || !settings().staffMessages) {
            return;
        }
        checks.alerts().broadcast(ChatTheme.PREFIX + "Last hit: guard " + ChatColor.AQUA + fight.guardName + ChatColor.WHITE
                + what + (killer == null ? "" : ", killed by " + ChatColor.AQUA + killer));
        for (LastHitFight.Result r : fight.results.values()) {
            if (settings().everyone && !r.attacked && r.copyHits == 0) {
                continue;
            }
            checks.alerts().broadcast(ChatColor.DARK_AQUA + " \u2022 " + ChatColor.AQUA + r.name + ChatColor.WHITE + ": "
                    + LastHitFight.verdict(r));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        copies.remove(event.getPlayer().getUniqueId());
    }

    // ---- copies -----------------------------------------------------------------------------------------------------

    /** {@code attacked}: it just hit this guard, so a copy of another one gives way. */
    private void show(Player player, Player guard, LastHitFight fight, boolean attacked) {
        Shown now = copies.get(player.getUniqueId());
        if (now != null && (now.fight == fight || !attacked)) {
            return;
        }
        LastHitFight.Result result = fight.of(player.getUniqueId(), player.getName());
        Session session = sessions.get(player.getUniqueId());
        result.problem = problem(player, guard, session);
        if (result.problem != null) {
            return;
        }
        CopyIdentity identity = CopyIdentity.create(player, guard, CopyLooks.skin(guard), ping(guard));
        if (identity == null) {
            result.problem = "this PacketEvents cannot write the copy's packets";
            return;
        }
        if (now != null) {
            now.copy.run(now.copy::despawn);
        }
        LastHitCopy copy = new LastHitCopy(session, identity, guard.getEntityId(), guard.getLocation().getYaw(),
                guard.getLocation().getPitch(), (float) guard.getHealth(), false, () -> checks.settings().shieldInUse(),
                (verdict, flags) -> main(() -> result.hit(verdict.proven(), flags)));
        copies.put(player.getUniqueId(), new Shown(copy, fight, ticks));
        session.setLastHitCopy(copy);
        byte flags = flags(guard);
        List<Equipment> gear = CopyLooks.gear(guard, checks.settings().shieldInUse().equipment());
        copy.run(() -> copy.spawn(flags, gear));
    }

    private void main(Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    /** Main thread: {@code /cryon probe <player> lasthit}; null when it has started, else why not. */
    String probe(Player target, Session session, CommandSender staff) {
        if (checks.watch().on()) {
            return WatchCommand.NO_PROBES;
        }
        return LastHitDummy.start(plugin, session, target, () -> checks.settings().shieldInUse(), staff);
    }

    /** Why {@code player} cannot be shown a copy now, or null. */
    private String problem(Player player, Player guard, Session session) {
        if (session == null || session.user() == null || session.check(LastHitChecks.class) == null) {
            return "its client is not checked";
        }
        if (player.isDead() || player.isInsideVehicle() || player.getGameMode() == GameMode.SPECTATOR) {
            return "it was dead, riding or a spectator";
        }
        if (!player.canSee(guard)) {
            return "it cannot see the guard";
        }
        LastHitCopy last = session.lastHitCopy();
        if (last != null && !last.gone() && !copies.containsKey(player.getUniqueId())) {
            return "a /cryon probe was running on it";
        }
        return copies.size() >= settings().maxCopies ? "all copies were in use (last-hit.max-copies)" : null;
    }

    /** The entity flags the client shows the guard with. */
    private static byte flags(Player guard) {
        return (byte) ((guard.getFireTicks() > 0 ? 0x01 : 0) | (guard.isSneaking() ? 0x02 : 0)
                | (guard.isSprinting() ? 0x08 : 0) | (guard.isBlocking() ? 0x10 : 0));
    }

    /** What the tab list shows, or -1. */
    private int ping(Player player) {
        Session session = sessions.get(player.getUniqueId());
        return session == null ? -1 : (int) (session.context().latency().medianRttNanos() / 1_000_000L);
    }
}
