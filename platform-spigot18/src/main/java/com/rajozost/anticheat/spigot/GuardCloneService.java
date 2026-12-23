package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.protocol.util.LegacyComponent;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityAnimation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfo;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnPlayer;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerTeams;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.GuardCloneChecks;
import com.rajozost.anticheat.core.shield.MetadataSpoof;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import com.rajozost.anticheat.core.perf.Perf;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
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
import org.bukkit.scoreboard.Team;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * KillAuraL's guard clone. When a player hits a guard (a player with one of {@code guard-clone.guard-permissions}),
 * this shows only that player a packet-only copy of the guard: same armor and held item, a little less health, placed
 * by {@link GuardCloneChecks} {@code depth} blocks behind the guard on the line from the player's eye, moved every
 * client tick. A vanilla client always picks the guard in front of it; an aura that filters friends and targets the
 * lowest-health guard in its FOV picks the clone. Hits on the clone never reach the server ({@link InboundBridge}).
 *
 * <p>The clone is built to pass client AntiBots: spawned when the fight starts (it ages while the guard still has
 * health), an entity id taken from the server's own counter, a tab-list entry with a real ping and a signed skin,
 * the guard's armor, ground flag, swings, hurt animations and metadata mirrored from the server's packets about the
 * guard. Identity in {@code guard-clone.identities} order: {@code borrow} (a guard far away, beyond tracking range:
 * its real tab entry, UUID and skin, no new tab line, no duplicate), {@code fake} (a realistic random name in the
 * tab list only for this player, with a real guard's signed skin) or {@code own} (the guard's own UUID: same name
 * tag, but two entities with one name). With {@code hide-nametag} the clone's name sits in a team only this player
 * knows, with the source guard's prefix and suffix and the name tag hidden.
 *
 * <p>At most {@code max-clones} at once; a newcomer with more confirmed combat flags takes the slot of the least
 * suspected clone, and one older than {@code rotate-seconds} without hits gives way to any waiting attacker.
 *
 * <p>Cost: main thread, one pass over at most {@code max-clones} clones every {@link #TICK_PERIOD} ticks; network
 * thread, one move packet per clone and client tick, plus one mirrored packet per server packet about the guard.
 */
final class GuardCloneService implements Listener {

    static final long TICK_PERIOD = 5L;
    private static final String NAME_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_";
    private static final String[] FIRST = {"Mads", "Noah", "Oliver", "Emil", "Lucas", "Victor", "Magnus", "Frederik",
            "William", "Oscar", "Alfred", "Malthe", "Elias", "Aksel", "Viggo", "Anton", "Johan", "Storm", "Lasse",
            "Mikkel", "Philip", "Jonas", "Sebastian", "Kasper", "Tobias", "Nikolaj", "Mathias", "Simon", "Felix",
            "Silas", "Benjamin", "Marcus", "Theo", "Albert", "August", "Carl", "Liam", "Adam", "Hugo", "Arthur"};
    private static final String[] WORDS = {"Pvp", "Dk", "Gamer", "YT", "HD", "Pro", "Kid", "Boy", "Mc", "Craft",
            "Legend", "King", "Ninja", "Wolf", "Fox", "Bear", "Shadow", "Storm", "Ice", "Fire"};

    enum Identity { BORROW, FAKE, OWN }

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    /** Main thread: the clone shown to each attacker. */
    private final Map<UUID, Clone> clones = new HashMap<>();
    /** Main thread: attackers that hit a guard recently but have no clone: {last hit nanos}, with the guard. */
    private final Map<UUID, Waiting> waiting = new HashMap<>();
    /** Main thread: per guard, what each attacker's ended clones saw since the guard's last death (staff summary). */
    private final Map<UUID, Map<UUID, Fight>> fights = new HashMap<>();
    private BukkitTask task;
    private static Field entityCount;
    private static boolean entityCountFailed;
    private static Constructor<?> teamInfoConstructor;
    private static Method fromBukkitItem;
    private static boolean fromBukkitItemFailed;
    private boolean warnedTeam;
    private static final long PERMS_REFRESH_NANOS = 5_000_000_000L;
    private List<String> perms;
    private long permsReadAt;
    private long shown;

    private static final class Waiting {
        UUID guard;
        long lastHit;
    }

    GuardCloneService(JavaPlugin plugin, SessionRegistry sessions, CheckService checks) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
    }

    void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::tick), TICK_PERIOD, TICK_PERIOD);
    }

    void stop() {
        if (task != null) {
            task.cancel();
        }
        for (Clone c : new ArrayList<>(clones.values())) {
            remove(c);
        }
    }

    // ---- settings ---------------------------------------------------------------------------------------------------

    private ConfigurationSection section() {
        ConfigurationSection s = plugin.getConfig().getConfigurationSection("guard-clone");
        return s != null ? s : plugin.getConfig().createSection("guard-clone");
    }

    /** Main thread: the guard permissions, re-read every 5 s (config reloads). */
    private List<String> guardPermissions() {
        long now = System.nanoTime();
        if (perms == null || now - permsReadAt >= PERMS_REFRESH_NANOS) {
            perms = readGuardPermissions();
            permsReadAt = now;
        }
        return perms;
    }

    private List<String> readGuardPermissions() {
        List<String> perms = section().getStringList("guard-permissions");
        if (perms.isEmpty()) {
            perms = Collections.singletonList(Permissions.LASTHIT);
        }
        for (String p : perms) {
            if (Bukkit.getPluginManager().getPermission(p) == null) {
                // Unregistered permissions default to op: every op would count as a guard.
                Bukkit.getPluginManager().addPermission(new Permission(p, "Guard for KillAuraL's clone",
                        PermissionDefault.FALSE));
            }
        }
        return perms;
    }

    boolean isGuard(Player p) {
        for (String perm : guardPermissions()) {
            if (p.hasPermission(perm)) {
                return true;
            }
        }
        return false;
    }

    private boolean enabled() {
        return checks.config().get(CheckType.KILLAURA_L).enabled;
    }

    // ---- fights -----------------------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player) || !(event.getEntity() instanceof Player) || !enabled()) {
            return;
        }
        Player attacker = (Player) event.getDamager();
        Player guard = (Player) event.getEntity();
        if (!isGuard(guard) || isGuard(attacker)) {
            return;
        }
        long now = System.nanoTime();
        Clone c = clones.get(attacker.getUniqueId());
        if (c != null) {
            if (c.guard.equals(guard.getUniqueId()) && !c.removed.get()) {
                c.lastHitOnGuard = now;
                refreshLow(guard.getUniqueId(), guard.getHealth() - event.getFinalDamage());
                return;
            }
            remove(c);
        }
        Waiting w = waiting.computeIfAbsent(attacker.getUniqueId(), u -> new Waiting());
        w.guard = guard.getUniqueId();
        w.lastHit = now;
        tryShow(attacker, guard, guard.getHealth() - event.getFinalDamage(), now);
        refreshLow(guard.getUniqueId(), guard.getHealth() - event.getFinalDamage());
    }

    private void tryShow(Player attacker, Player guard, double guardHealth, long now) {
        ConfigurationSection cfg = section();
        // low-health: the copy appears only once the guard is low (seen by few); early: from the first hit, so it has
        // existed for a while (antibots that skip young entities). The attacker keeps waiting until then.
        if (!"early".equalsIgnoreCase(cfg.getString("spawn-mode", "low-health")) && !isLow(guardHealth, cfg)) {
            return;
        }
        int max = Math.max(0, cfg.getInt("max-clones", 16));
        if (clones.size() >= max) {
            // Full: the slot goes to whoever is fighting now (most likely to take the last hit), not by rating (a
            // closet cheater toggles the aura only for the last hit). The copy whose attacker hit its guard longest
            // ago gives way, if that was over a second ago or it was never hit for rotate-seconds.
            long rotate = (long) (cfg.getDouble("rotate-seconds", 15.0D) * 1.0e9D);
            Clone victim = null;
            for (Clone c : clones.values()) {
                if (c.testGuardId >= 0) {
                    continue;
                }
                boolean stale = now - c.created >= rotate && c.checks.hits() == c.hitsAtSpawn;
                if ((stale || now - c.lastHitOnGuard > 1_000_000_000L)
                        && (victim == null || c.lastHitOnGuard < victim.lastHitOnGuard)) {
                    victim = c;
                }
            }
            if (victim == null) {
                return;
            }
            remove(victim);
        }
        show(attacker, guard, now);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        waiting.remove(id);
        fights.remove(id);
        for (Clone c : new ArrayList<>(clones.values())) {
            if (c.attacker.equals(id) || c.guard.equals(id) || id.equals(c.borrowed)) {
                remove(c);
            }
        }
    }

    /**
     * A guard died: one summary for staff with every attacker of the fight (its clones' hits and a verdict), so a
     * real test (a friend with an aura kills the guard) shows at once whether KillAuraL caught it.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        Player guard = event.getEntity();
        if (!isGuard(guard)) {
            return;
        }
        UUID id = guard.getUniqueId();
        for (Clone c : new ArrayList<>(clones.values())) {
            if (c.guard.equals(id) && c.testGuardId < 0) {
                remove(c);
            }
        }
        Map<UUID, Fight> fight = fights.remove(id);
        Map<UUID, Fight> all = fight == null ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(fight);
        for (Map.Entry<UUID, Waiting> e : waiting.entrySet()) {
            if (e.getValue().guard.equals(id)) {
                all.putIfAbsent(e.getKey(), new Fight());
            }
        }
        Player killer = guard.getKiller();
        if (killer != null && killer != guard) {
            all.putIfAbsent(killer.getUniqueId(), new Fight());
        }
        if (all.isEmpty() || !section().getBoolean("staff-messages", true)) {
            return;
        }
        checks.broadcast(ChatTheme.PREFIX + "KillAuraL: guard " + ChatColor.AQUA + guard.getName() + ChatColor.WHITE
                + " died" + (killer != null && killer != guard ? ", killed by " + ChatColor.AQUA + killer.getName() : ""));
        for (Map.Entry<UUID, Fight> e : all.entrySet()) {
            Player a = Bukkit.getPlayer(e.getKey());
            String name = a != null ? a.getName() : e.getKey().toString().substring(0, 8);
            checks.broadcast(ChatColor.GRAY + " \u2022 " + ChatColor.AQUA + name + ChatColor.WHITE + ": "
                    + verdict(e.getValue(), a));
        }
    }

    /** One attacker's line in the death summary. */
    private String verdict(Fight f, Player attacker) {
        if (f.clones == 0) {
            ConfigurationSection cfg = section();
            boolean early = "early".equalsIgnoreCase(cfg.getString("spawn-mode", "low-health"));
            String why = !enabled() ? "KillAuraL is disabled"
                    : attacker != null && isGuard(attacker) ? "the attacker is a guard"
                    : waitingFor(attacker) && !early && clones.size() < Math.max(0, cfg.getInt("max-clones", 16))
                    ? "the guard died in one hit from above low-health"
                    : waitingFor(attacker) ? "all clone slots were taken" : "the clone could not be placed";
            return verdictWord(ChatColor.YELLOW, "NOT TESTED") + "no clone was shown (" + why + ").";
        }
        String numbers = " Clone hit " + ChatColor.AQUA + f.hits + ChatColor.WHITE + "x, " + ChatColor.AQUA + f.proven
                + ChatColor.WHITE + " through the guard" + (f.switchTicks < 0 ? "" : ", switched after " + ChatColor.AQUA
                + f.switchTicks + ChatColor.WHITE + " ticks") + ".";
        if (f.flags > 0) {
            return verdictWord(ChatColor.RED, "KILLAURA") + "hit the hidden clone through the guard (flagged "
                    + f.flags + "x)." + numbers;
        }
        if (f.proven > 0) {
            return verdictWord(ChatColor.GOLD, "SUSPICIOUS") + "hit the clone through the guard, but too few times"
                    + " for a flag." + numbers;
        }
        if (f.hits > 0) {
            return verdictWord(ChatColor.GREEN, "CLEAN") + "only hit the clone where a legit player can too.";
        }
        return verdictWord(ChatColor.GREEN, "CLEAN") + "never went for the clone.";
    }

    /** A verdict's first word: bold and coloured, then white text. */
    private static String verdictWord(ChatColor color, String word) {
        return color.toString() + ChatColor.BOLD + word + ChatColor.RESET + ChatColor.WHITE + " ";
    }

    private boolean waitingFor(Player attacker) {
        return attacker != null && waiting.containsKey(attacker.getUniqueId());
    }

    /** What one attacker's ended clones of one guard saw. */
    private static final class Fight {
        int clones;
        long hits;
        long proven;
        int flags;
        int switchTicks = -1;
        long last;
    }

    /** Main thread, every {@link #TICK_PERIOD} ticks: end clones whose fight is over or whose identity got unsafe. */
    private void tick() {
        long now = System.nanoTime();
        ConfigurationSection cfg = section();
        long keep = (long) (cfg.getDouble("keep-seconds", 6.0D) * 1.0e9D);
        double maxDistance = cfg.getDouble("max-distance", 8.0D);
        boolean on = enabled();
        for (Iterator<Map<UUID, Fight>> it = fights.values().iterator(); it.hasNext(); ) {
            Map<UUID, Fight> m = it.next();
            m.values().removeIf(f -> now - f.last > FIGHT_MEMORY_NANOS);
            if (m.isEmpty()) {
                it.remove();
            }
        }
        for (Iterator<Map.Entry<UUID, Waiting>> it = waiting.entrySet().iterator(); it.hasNext(); ) {
            if (now - it.next().getValue().lastHit > keep) {
                it.remove();
            }
        }
        for (Clone c : new ArrayList<>(clones.values())) {
            Player attacker = Bukkit.getPlayer(c.attacker);
            Player guard = Bukkit.getPlayer(c.guard);
            if (guard != null && c.testGuardId < 0 && c.low != isLow(guard.getHealth(), cfg)) {
                refreshLow(c.guard, guard.getHealth());
            }
            boolean end = !on || c.removed.get() || attacker == null || guard == null || attacker.isDead()
                    || guard.isDead() || attacker.getWorld() != guard.getWorld() || now - c.lastHitOnGuard > keep
                    || attacker.getLocation().distanceSquared(guard.getLocation()) > maxDistance * maxDistance;
            if (!end && c.identity == Identity.BORROW) {
                Player b = Bukkit.getPlayer(c.borrowed);
                end = b == null || !attacker.canSee(b) || !farEnough(attacker, b, cfg);
            }
            if (end) {
                remove(c);
            }
        }
        if (!on) {
            return;
        }
        // Waiting attackers take free slots.
        int max = Math.max(0, cfg.getInt("max-clones", 16));
        for (Map.Entry<UUID, Waiting> e : new ArrayList<>(waiting.entrySet())) {
            if (clones.size() >= max) {
                break;
            }
            if (clones.containsKey(e.getKey())) {
                continue;
            }
            Player attacker = Bukkit.getPlayer(e.getKey());
            Player guard = Bukkit.getPlayer(e.getValue().guard);
            if (attacker != null && guard != null && !guard.isDead()) {
                tryShow(attacker, guard, guard.getHealth(), now);
            }
        }
    }

    private static boolean farEnough(Player attacker, Player other, ConfigurationSection cfg) {
        if (attacker.getWorld() != other.getWorld()) {
            return true;
        }
        double min = cfg.getDouble("borrow-min-distance", 128.0D);
        return attacker.getLocation().distanceSquared(other.getLocation()) > min * min;
    }

    /** A guard's fight is forgotten this long after its last clone ended without the guard dying. */
    private static final long FIGHT_MEMORY_NANOS = 120_000_000_000L;

    // ---- show and remove --------------------------------------------------------------------------------------------

    /** Main thread. */
    private void show(Player attacker, Player guard, long now) {
        Session session = sessions.get(attacker.getUniqueId());
        if (session == null || session.user() == null || session.check(GuardCloneChecks.class) == null
                || attacker.isDead() || guard.isDead() || attacker.isInsideVehicle()
                || attacker.getGameMode() == org.bukkit.GameMode.SPECTATOR || attacker.getWorld() != guard.getWorld()) {
            return;
        }
        ConfigurationSection cfg = section();
        Clone c = null;
        for (String kind : cfg.getStringList("identities").isEmpty()
                ? java.util.Arrays.asList("borrow", "fake", "own") : cfg.getStringList("identities")) {
            c = identity(kind.toLowerCase(Locale.ROOT), attacker, guard, session, cfg);
            if (c != null) {
                break;
            }
        }
        if (c == null) {
            return;
        }
        GuardCloneChecks.Mode mode = "behind-attacker".equalsIgnoreCase(cfg.getString("mode", "behind-guard"))
                ? GuardCloneChecks.Mode.BEHIND_ATTACKER : GuardCloneChecks.Mode.BEHIND_GUARD;
        // Varied per copy (depth +-30 %, health offset 0.5-1.5 times in half points), so no fixed pattern to learn.
        ThreadLocalRandom vary = ThreadLocalRandom.current();
        double depth = Math.max(0.05D, Math.min(2.0D, cfg.getDouble("depth", 0.5D) * vary.nextDouble(0.7D, 1.3D)));
        double baseOffset = Math.max(0.5D, cfg.getDouble("health-offset", 1.0D));
        float offset = (float) Math.max(0.5D, Math.round(baseOffset * vary.nextDouble(0.5D, 1.5D) * 2.0D) / 2.0D);
        c.healthOffset = offset;
        c.lastHitOnGuard = now;
        c.created = now;
        c.hitsAtSpawn = session.check(GuardCloneChecks.class).hits();
        c.violationsAtSpawn = session.check(GuardCloneChecks.class).violations();
        // What this client is shown of the guard (Anti-ESP may show every player at 20); below it only once the
        // guard is low, until then at or above it so lowest-health targeting keeps the guard.
        ShieldSettings shield = checks.shield();
        Object shownHealth = MetadataSpoof.replacement(6, (float) guard.getHealth(), shield);
        c.shownGuardHealth = shownHealth instanceof Float ? (Float) shownHealth : (float) guard.getHealth();
        c.low = isLow(guard.getHealth(), cfg);
        if (c.low) {
            c.lowSince = now;
        }
        float health = c.health(c.shownGuardHealth);
        List<EntityData<?>> meta = new ArrayList<>(4);
        byte flags = 0;
        if (guard.isSneaking()) {
            flags |= 0x02;
        }
        if (guard.isSprinting()) {
            flags |= 0x08;
        }
        if (guard.isBlocking()) {
            flags |= 0x10;
        }
        meta.add(new EntityData<>(0, EntityDataTypes.BYTE, flags));
        meta.add(new EntityData<>(6, EntityDataTypes.FLOAT, health));
        meta.add(new EntityData<>(10, EntityDataTypes.BYTE, (byte) 0x7F));
        List<Equipment> gear = gear(guard, shield.equipment());
        Location gl = guard.getLocation();
        final Clone clone = c;
        clones.put(attacker.getUniqueId(), clone);
        waiting.remove(attacker.getUniqueId());
        session.setGuardClone(clone);
        shown++;
        ChannelHelper.runInEventLoop(session.user().getChannel(),
                () -> clone.spawn(mode, depth, gl.getYaw(), gl.getPitch(), meta, gear, health));
    }

    /** Main thread: a KillAuraL line for staff ({@code %1$s} the guard, {@code %2$s} the attacker), if enabled. */
    private void notice(Clone c, String format) {
        if (!section().getBoolean("staff-messages", true)) {
            return;
        }
        Player g = Bukkit.getPlayer(c.guard);
        Player a = Bukkit.getPlayer(c.attacker);
        checks.broadcast(ChatTheme.PREFIX + "KillAuraL: " + String.format(Locale.ROOT, format,
                g != null ? g.getName() : "the guard", a != null ? a.getName() : "the attacker"));
    }

    /** The guard's real health at or below {@code low-health} (0: always) lowers the clone below the guard. */
    private static boolean isLow(double guardHealth, ConfigurationSection cfg) {
        double threshold = cfg.getDouble("low-health", 4.0D);
        return threshold <= 0.0D || guardHealth <= threshold;
    }

    /** Main thread: lowers or raises each clone of {@code guard} as its health crosses {@code low-health}. */
    private void refreshLow(UUID guard, double guardHealth) {
        ConfigurationSection cfg = section();
        boolean low = isLow(guardHealth, cfg);
        for (Clone c : clones.values()) {
            if (c.guard.equals(guard) && c.testGuardId < 0 && c.low != low && !c.removed.get()) {
                c.low = low;
                c.lowSince = low ? System.nanoTime() : 0L;
                ChannelHelper.runInEventLoop(c.session.user().getChannel(), c::sendHealth);
            }
        }
    }

    /** Above the guard (never over 20) while the guard is not low: an aura sorting by health keeps the guard. */
    static float raisedHealth(float guardHealth, float offset) {
        return guardHealth <= 0.0F ? guardHealth : Math.max(guardHealth, Math.min(20.0F, guardHealth + offset));
    }

    static float cloneHealth(float guardHealth, float offset) {
        return guardHealth > offset ? guardHealth - offset : Math.max(0.1F, guardHealth * 0.5F);
    }

    private Clone identity(String kind, Player attacker, Player guard, Session session, ConfigurationSection cfg) {
        int entityId = nextEntityId();
        boolean hide = cfg.getBoolean("hide-nametag", true);
        switch (kind) {
            case "borrow": {
                List<Player> far = new ArrayList<>();
                for (Player p : Bukkit.getOnlinePlayers()) {
                    if (p != guard && p != attacker && !p.isDead() && isGuard(p) && attacker.canSee(p)
                            && farEnough(attacker, p, cfg) && !borrowedBy(attacker.getUniqueId(), p.getUniqueId())) {
                        far.add(p);
                    }
                }
                if (far.isEmpty()) {
                    return null;
                }
                Player b = far.get(ThreadLocalRandom.current().nextInt(far.size()));
                Clone c = new Clone(this, session, attacker.getUniqueId(), guard.getUniqueId(), guard.getEntityId(),
                        entityId, b.getUniqueId(), b.getName(), Identity.BORROW, null);
                c.borrowed = b.getUniqueId();
                if (hide) {
                    team(c, attacker, b.getName());
                }
                return c;
            }
            case "fake": {
                String name = fakeName();
                UserProfile profile = new UserProfile(UUID.randomUUID(), name, textures(guard));
                int ping = ping(guard);
                WrapperPlayServerPlayerInfo.PlayerData entry = AuraBaitService.entry(profile,
                        ping > 0 ? ping : ThreadLocalRandom.current().nextInt(25, 90));
                if (entry == null) {
                    return null;
                }
                Clone c = new Clone(this, session, attacker.getUniqueId(), guard.getUniqueId(), guard.getEntityId(),
                        entityId, profile.getUUID(), name, Identity.FAKE, entry);
                if (hide) {
                    team(c, attacker, guard.getName());
                }
                return c;
            }
            case "own":
                // Same UUID and name as the guard: one tab line, the name tags coincide (no team: that would hide
                // the real guard's tag too).
                return new Clone(this, session, attacker.getUniqueId(), guard.getUniqueId(), guard.getEntityId(),
                        entityId, guard.getUniqueId(), guard.getName(), Identity.OWN, null);
            default:
                return null;
        }
    }

    private boolean borrowedBy(UUID attacker, UUID player) {
        Clone c = clones.get(attacker);
        return c != null && player.equals(c.borrowed);
    }

    /** A team only this attacker knows: the source guard's prefix and suffix, the name tag hidden. */
    private void team(Clone c, Player attacker, String sourceName) {
        Team original = attacker.getScoreboard() == null ? null : attacker.getScoreboard().getEntryTeam(sourceName);
        String prefix = original == null ? "" : original.getPrefix();
        String suffix = original == null ? "" : original.getSuffix();
        WrapperPlayServerTeams.ScoreBoardTeamInfo info = teamInfo(prefix, suffix);
        if (info == null) {
            if (!warnedTeam) {
                warnedTeam = true;
                plugin.getLogger().warning("KillAuraL: cannot build a team with this PacketEvents; clone name tags show");
            }
            return;
        }
        StringBuilder name = new StringBuilder(16);
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int i = 0; i < 12; i++) {
            name.append(NAME_CHARS.charAt(r.nextInt(NAME_CHARS.length())));
        }
        c.team = name.toString();
        c.teamInfo = info;
        c.restoreTeam = c.identity == Identity.BORROW && original != null ? original.getName() : null;
    }

    static WrapperPlayServerTeams.ScoreBoardTeamInfo teamInfo(String prefix, String suffix) {
        try {
            Constructor<?> k = teamInfoConstructor;
            if (k == null) {
                for (Constructor<?> x : WrapperPlayServerTeams.ScoreBoardTeamInfo.class.getConstructors()) {
                    if (x.getParameterTypes().length == 7 && x.getParameterTypes()[0] == LegacyComponent.class) {
                        k = x;
                    }
                }
                if (k == null) {
                    return null;
                }
                teamInfoConstructor = k;
            }
            // LegacyComponent's other constructor names Adventure's Component, which is not on the compile path.
            Constructor<LegacyComponent> text = LegacyComponent.class.getConstructor(String.class);
            return (WrapperPlayServerTeams.ScoreBoardTeamInfo) k.newInstance(text.newInstance(""),
                    text.newInstance(prefix == null ? "" : prefix), text.newInstance(suffix == null ? "" : suffix),
                    WrapperPlayServerTeams.NameTagVisibility.NEVER, WrapperPlayServerTeams.CollisionRule.ALWAYS, null,
                    WrapperPlayServerTeams.OptionData.NONE);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    /** A realistic random name nobody online has. */
    static String fakeName() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int attempt = 0; attempt < 20; attempt++) {
            String name = randomName(r);
            if (Bukkit.getPlayerExact(name) == null) {
                return name;
            }
        }
        return "Mads" + r.nextInt(100, 999);
    }

    /** A name as players pick them: letters, digits and underscores, 3-16 characters. */
    static String randomName(ThreadLocalRandom r) {
        StringBuilder b = new StringBuilder(16);
        String first = FIRST[r.nextInt(FIRST.length)];
        switch (r.nextInt(5)) {
            case 0:
                b.append(first).append(r.nextInt(1, 100));
                break;
            case 1:
                b.append(first).append('_').append(WORDS[r.nextInt(WORDS.length)]);
                break;
            case 2:
                b.append(first.toLowerCase(Locale.ROOT)).append(r.nextInt(2000, 2016));
                break;
            case 3:
                b.append(WORDS[r.nextInt(WORDS.length)]).append(first).append(r.nextInt(10));
                break;
            default:
                b.append(first).append(WORDS[r.nextInt(WORDS.length)]).append(r.nextInt(1, 10));
                break;
        }
        if (b.length() > 16) {
            b.setLength(16);
        }
        return b.toString();
    }

    /** The player's signed skin, from its game profile (reflection: authlib is not on the compile path). */
    static List<TextureProperty> textures(Player player) {
        List<TextureProperty> out = new ArrayList<>(1);
        try {
            Object profile = player.getClass().getMethod("getProfile").invoke(player);
            Object props = profile.getClass().getMethod("getProperties").invoke(profile);
            Object list = props.getClass().getMethod("get", Object.class).invoke(props, "textures");
            for (Object p : (Collection<?>) list) {
                Class<?> k = p.getClass();
                out.add(new TextureProperty((String) k.getMethod("getName").invoke(p),
                        (String) k.getMethod("getValue").invoke(p), (String) k.getMethod("getSignature").invoke(p)));
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // No skin: the client shows Steve/Alex.
        }
        return out;
    }

    /** The ping the tab list shows for {@code player}, or -1. */
    static int ping(Player player) {
        try {
            Object handle = player.getClass().getMethod("getHandle").invoke(player);
            return handle.getClass().getField("ping").getInt(handle);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }

    /**
     * Main thread: the next id of the server's own entity counter ({@code Entity.entityCount}), so the clone's id
     * looks like any other entity's and is never handed to a real one. Falls back to a random id above every
     * online player's.
     */
    static int nextEntityId() {
        int id = counterId();
        if (id >= 0) {
            return id;
        }
        int max = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            max = Math.max(max, p.getEntityId());
        }
        return max + ThreadLocalRandom.current().nextInt(200, 2000);
    }

    /** Main thread: an id taken from the server's own entity counter, or -1 where that cannot be reached. */
    static int counterId() {
        if (!entityCountFailed) {
            try {
                Field f = entityCount;
                if (f == null) {
                    String pkg = Bukkit.getServer().getClass().getPackage().getName();
                    String version = pkg.substring(pkg.lastIndexOf('.') + 1);
                    f = Class.forName("net.minecraft.server." + version + ".Entity").getDeclaredField("entityCount");
                    f.setAccessible(true);
                    entityCount = f;
                }
                int id = f.getInt(null);
                f.setInt(null, id + 1);
                return id;
            } catch (ReflectiveOperationException | RuntimeException e) {
                entityCountFailed = true;
            }
        }
        return -1;
    }

    /** What {@code player} holds and wears, as other clients are shown it ({@code strip}: by Anti-ESP). */
    static List<Equipment> gear(Player player, boolean strip) {
        org.bukkit.inventory.ItemStack[] armor = player.getInventory().getArmorContents();
        List<Equipment> gear = new ArrayList<>(5);
        gear.add(new Equipment(EquipmentSlot.MAIN_HAND, item(player.getItemInHand(), strip)));
        gear.add(new Equipment(EquipmentSlot.BOOTS, item(armor.length > 0 ? armor[0] : null, strip)));
        gear.add(new Equipment(EquipmentSlot.LEGGINGS, item(armor.length > 1 ? armor[1] : null, strip)));
        gear.add(new Equipment(EquipmentSlot.CHEST_PLATE, item(armor.length > 2 ? armor[2] : null, strip)));
        gear.add(new Equipment(EquipmentSlot.HELMET, item(armor.length > 3 ? armor[3] : null, strip)));
        return gear;
    }

    /** The gear of a staff test's fake players: an iron sword and full iron armor. */
    static List<Equipment> ironGear() {
        List<Equipment> gear = new ArrayList<>(5);
        gear.add(new Equipment(EquipmentSlot.MAIN_HAND, item(new org.bukkit.inventory.ItemStack(
                org.bukkit.Material.IRON_SWORD))));
        gear.add(new Equipment(EquipmentSlot.BOOTS, item(new org.bukkit.inventory.ItemStack(
                org.bukkit.Material.IRON_BOOTS))));
        gear.add(new Equipment(EquipmentSlot.LEGGINGS, item(new org.bukkit.inventory.ItemStack(
                org.bukkit.Material.IRON_LEGGINGS))));
        gear.add(new Equipment(EquipmentSlot.CHEST_PLATE, item(new org.bukkit.inventory.ItemStack(
                org.bukkit.Material.IRON_CHESTPLATE))));
        gear.add(new Equipment(EquipmentSlot.HELMET, item(new org.bukkit.inventory.ItemStack(
                org.bukkit.Material.IRON_HELMET))));
        return gear;
    }

    /** As the client is shown it: stripped like Anti-ESP strips other players' gear when {@code strip}. */
    private static ItemStack item(org.bukkit.inventory.ItemStack stack, boolean strip) {
        ItemStack item = item(stack);
        return strip && !item.isEmpty() ? EspShield.strip(item) : item;
    }

    private static ItemStack item(org.bukkit.inventory.ItemStack stack) {
        if (stack == null || stack.getType() == org.bukkit.Material.AIR) {
            return ItemStack.EMPTY;
        }
        if (!fromBukkitItemFailed) {
            try {
                Method m = fromBukkitItem;
                if (m == null) {
                    m = Class.forName("io.github.retrooper.packetevents.util.SpigotConversionUtil")
                            .getMethod("fromBukkitItemStack", org.bukkit.inventory.ItemStack.class);
                    fromBukkitItem = m;
                }
                return (ItemStack) m.invoke(null, stack);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                fromBukkitItemFailed = true;
            }
        }
        return ItemStack.EMPTY;
    }

    /** Main thread: ends the clone (its packets go out on the attacker's network thread). */
    private void remove(Clone c) {
        if (clones.remove(c.attacker, c) && c.testGuardId < 0 && c.everShown) {
            Fight f = fights.computeIfAbsent(c.guard, k -> new HashMap<>()).computeIfAbsent(c.attacker,
                    k -> new Fight());
            f.clones++;
            f.hits += c.cloneHits;
            f.proven += c.cloneProven;
            f.flags += Math.max(0, c.checks.violations() - c.violationsAtSpawn);
            if (c.switchTicks >= 0 && (f.switchTicks < 0 || c.switchTicks < f.switchTicks)) {
                f.switchTicks = c.switchTicks;
            }
            f.last = System.nanoTime();
        }
        if (c.session.guardClone() == c) {
            c.session.setGuardClone(null);
        }
        ChannelHelper.runInEventLoop(c.session.user().getChannel(), () -> c.despawn(System.nanoTime()));
    }

    // ---- staff test -------------------------------------------------------------------------------------------------

    /** Ticks a test runs by default and at most. */
    static final int TEST_SECONDS = 20;
    static final int MAX_TEST_SECONDS = 120;

    /**
     * Main thread: {@code /ac probe <player> lasthit [seconds]}, for one person alone on a test server. Shows only
     * {@code target} a fake guard 2.8 blocks in front (tab entry, realistic name, the target's skin, iron armor and
     * sword, 20 health, strafing side to side) and the KillAuraL clone behind it, exactly as built for a real guard
     * (fake identity, 19 health, name tag hidden). Hits on either never reach the server. After {@code seconds} both
     * go and {@code staff} gets the result: which one the aura took, and whether the clone hits were proven hidden.
     * Also with KillAuraL off; nothing is reported as a violation. Null when started, else why not.
     */
    String test(Player target, CommandSender staff, int seconds) {
        Session session = sessions.get(target.getUniqueId());
        if (session == null || session.user() == null || session.check(GuardCloneChecks.class) == null) {
            return "this client is not checked, so it cannot be tested";
        }
        if (target.isDead() || target.isInsideVehicle() || target.isSleeping()
                || target.getGameMode() == org.bukkit.GameMode.SPECTATOR) {
            return "the player is dead, riding, sleeping or in spectator; try again";
        }
        if (clones.containsKey(target.getUniqueId()) || session.guardClone() != null) {
            return "the player already has a clone (fight or test running); try again in a moment";
        }
        ConfigurationSection cfg = section();
        ThreadLocalRandom r = ThreadLocalRandom.current();
        Location at = target.getLocation();
        double yawRad = Math.toRadians(at.getYaw());
        double gx = at.getX() - Math.sin(yawRad) * 2.8D;
        double gy = at.getY();
        double gz = at.getZ() + Math.cos(yawRad) * 2.8D;
        float guardYaw = (float) Math.toDegrees(Math.atan2(-(at.getX() - gx), at.getZ() - gz));
        List<TextureProperty> skin = textures(target);
        int guardId = nextEntityId();
        String guardName = fakeName();
        UserProfile guardProfile = new UserProfile(UUID.randomUUID(), guardName, skin);
        int guardPing = r.nextInt(25, 90);
        WrapperPlayServerPlayerInfo.PlayerData guardEntry = AuraBaitService.entry(guardProfile, guardPing);
        String cloneName = fakeName();
        while (cloneName.equals(guardName)) {
            cloneName = fakeName();
        }
        UserProfile cloneProfile = new UserProfile(UUID.randomUUID(), cloneName, skin);
        int clonePing = r.nextInt(25, 90);
        WrapperPlayServerPlayerInfo.PlayerData cloneEntry = AuraBaitService.entry(cloneProfile, clonePing);
        if (guardEntry == null || cloneEntry == null) {
            return "cannot make tab-list lines with this PacketEvents";
        }
        Clone c = new Clone(this, session, target.getUniqueId(), guardProfile.getUUID(), guardId, nextEntityId(),
                cloneProfile.getUUID(), cloneName, Identity.FAKE, cloneEntry);
        c.testGuardId = guardId;
        c.testGuardEntry = guardEntry;
        if (cfg.getBoolean("hide-nametag", true)) {
            team(c, target, guardName);
        }
        double depth = Math.max(0.05D, Math.min(2.0D, cfg.getDouble("depth", 0.5D)));
        float offset = (float) Math.max(0.5D, cfg.getDouble("health-offset", 1.0D));
        c.healthOffset = offset;
        List<Equipment> gear = ironGear();
        List<EntityData<?>> guardMeta = new ArrayList<>(3);
        guardMeta.add(new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0));
        guardMeta.add(new EntityData<>(6, EntityDataTypes.FLOAT, 20.0F));
        guardMeta.add(new EntityData<>(10, EntityDataTypes.BYTE, (byte) 0x7F));
        float cloneHealth = cloneHealth(20.0F, offset);
        List<EntityData<?>> cloneMeta = new ArrayList<>(3);
        cloneMeta.add(new EntityData<>(0, EntityDataTypes.BYTE, (byte) 0));
        cloneMeta.add(new EntityData<>(6, EntityDataTypes.FLOAT, cloneHealth));
        cloneMeta.add(new EntityData<>(10, EntityDataTypes.BYTE, (byte) 0x7F));
        session.setGuardClone(c);
        final int fx = GuardCloneChecks.fixed(gx);
        final int fy = GuardCloneChecks.fixed(gy);
        final int fz = GuardCloneChecks.fixed(gz);
        User user = session.user();
        Object channel = user.getChannel();
        ChannelHelper.runInEventLoop(channel, () -> {
            long now = System.nanoTime();
            user.sendPacketSilently(new WrapperPlayServerPlayerInfo(WrapperPlayServerPlayerInfo.Action.ADD_PLAYER,
                    guardEntry));
            user.sendPacketSilently(new WrapperPlayServerSpawnPlayer(guardId, guardProfile.getUUID(),
                    new Vector3d(fx / 32.0D, fy / 32.0D, fz / 32.0D), guardYaw, 0.0F, guardMeta));
            for (Equipment e : gear) {
                user.sendPacketSilently(new WrapperPlayServerEntityEquipment(guardId, Collections.singletonList(e)));
            }
            user.sendPacketSilently(new WrapperPlayServerEntityHeadLook(guardId, guardYaw));
            // The core tracks the fake guard like a real one: the clone is placed behind it and proven against it.
            session.sink().serverSpawnPlayer(now, guardId, fx, fy, fz);
            c.testSpawned = true;
            c.spawn(GuardCloneChecks.Mode.BEHIND_GUARD, depth, guardYaw, 0.0F, cloneMeta, gear, cloneHealth);
            if (c.spawned) {
                c.checks.markTest();
                c.testStartHits = c.checks.hits();
                c.testStartProven = c.checks.provenHidden();
                c.testStartOpen = c.checks.openHits();
                c.testStartAimed = c.checks.aimedThrough();
                c.testStartMissed = c.checks.missedHits();
                c.spawnedAt = now;
                c.testDepth = depth;
            }
        });
        // Strafe 1.5 blocks side to side (AntiBots skip players that never move), then end and report.
        final int ticks = Math.max(1, Math.min(MAX_TEST_SECONDS, seconds)) * 20;
        final double sideX = Math.cos(yawRad);
        final double sideZ = Math.sin(yawRad);
        final String targetName = target.getName();
        final int[] step = {0};
        final int[] offsetFixed = {0, 0};
        BukkitTask[] task = new BukkitTask[1];
        task[0] = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            int i = ++step[0];
            if (i > ticks || c.removed.get()) {
                task[0].cancel();
                ChannelHelper.runInEventLoop(channel, () -> {
                    c.despawn(System.nanoTime());
                    String report = c.testReport(targetName, ticks / 20, guardName, guardId, guardPing, clonePing,
                            cloneHealth);
                    onMainStatic(plugin, () -> {
                        if (session.guardClone() == c) {
                            session.setGuardClone(null);
                        }
                        for (String line : report.split("\n")) {
                            staff.sendMessage(line);
                        }
                    });
                });
                return;
            }
            // 0.1 blocks per tick, turning every 15 ticks.
            double s = ((i / 15) % 2 == 0 ? 1 : -1) * 0.1D;
            double ox = (offsetFixed[0] / 32.0D) + sideX * s;
            double oz = (offsetFixed[1] / 32.0D) + sideZ * s;
            int nx = GuardCloneChecks.fixed(gx + ox) - fx;
            int nz = GuardCloneChecks.fixed(gz + oz) - fz;
            int dx = nx - offsetFixed[0];
            int dz = nz - offsetFixed[1];
            offsetFixed[0] = nx;
            offsetFixed[1] = nz;
            if (dx == 0 && dz == 0) {
                return;
            }
            ChannelHelper.runInEventLoop(channel, () -> {
                if (!c.testSpawned) {
                    return;
                }
                user.sendPacketSilently(new WrapperPlayServerEntityRelativeMove(guardId, dx / 32.0D, 0.0D, dz / 32.0D,
                        true));
                session.sink().serverEntityRelativeMove(System.nanoTime(), guardId, dx, 0, dz, true);
                // The clone follows in the same flush, as for a real guard (Clone.onSend).
                c.checks.guardMoved(session.context());
            });
        }, 1L, 1L);
        return null;
    }

    private static void onMainStatic(JavaPlugin plugin, Runnable r) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, r);
        }
    }

    // ---- counters ---------------------------------------------------------------------------------------------------

    long shown() {
        return shown;
    }

    int active() {
        return clones.size();
    }

    /**
     * One clone for one attacker. Its fields are set on the main thread before {@link #spawn} is queued on the
     * network thread; after that only the network thread writes packets, the main thread only sets
     * {@link #lastHitOnGuard} and asks for {@link #despawn}.
     */
    static final class Clone implements GuardCloneChecks.Writer {
        final GuardCloneService service;
        final Session session;
        final GuardCloneChecks checks;
        final UUID attacker;
        final UUID guard;
        final int guardEntityId;
        final int entityId;
        final UUID uuid;
        final String name;
        final Identity identity;
        final WrapperPlayServerPlayerInfo.PlayerData tabEntry;
        final AtomicBoolean removed = new AtomicBoolean();
        UUID borrowed;
        String team;
        WrapperPlayServerTeams.ScoreBoardTeamInfo teamInfo;
        String restoreTeam;
        volatile float healthOffset;
        /** Below the guard (the guard is low); until then at or above it. The staff test is always low. */
        volatile boolean low = true;
        /** When the copy last went below the guard (0 while above); the ticks to the next hit on it (-1: none). */
        volatile long lowSince;
        volatile int switchTicks = -1;
        /** The guard's health as this client was last shown it. Network thread writes. */
        volatile float shownGuardHealth = 20.0F;
        volatile long lastHitOnGuard;
        long created;
        long hitsAtSpawn;
        int violationsAtSpawn;
        /** Hits on this clone and how many of them were proven hidden (network thread writes, main thread reads). */
        volatile int cloneHits;
        volatile int cloneProven;
        volatile boolean everShown;
        /** Staff test: the fake guard's entity id (-1 for a real guard), its tab entry, and results. */
        int testGuardId = -1;
        WrapperPlayServerPlayerInfo.PlayerData testGuardEntry;
        // Network thread only.
        boolean testSpawned;
        long testStartHits;
        long testStartProven;
        long testStartOpen;
        long testStartAimed;
        long testStartMissed;
        long spawnedAt;
        double testDepth;
        long firstCloneHit = Long.MIN_VALUE;
        long firstGuardHit = Long.MIN_VALUE;
        int testGuardHits;
        private long lastGuardHurt = Long.MIN_VALUE;
        private boolean spawned;
        private long lastHurtNanos = Long.MIN_VALUE;

        Clone(GuardCloneService service, Session session, UUID attacker, UUID guard, int guardEntityId, int entityId,
              UUID uuid, String name, Identity identity, WrapperPlayServerPlayerInfo.PlayerData tabEntry) {
            this.service = service;
            this.session = session;
            this.checks = session.check(GuardCloneChecks.class);
            this.attacker = attacker;
            this.guard = guard;
            this.guardEntityId = guardEntityId;
            this.entityId = entityId;
            this.uuid = uuid;
            this.name = name;
            this.identity = identity;
            this.tabEntry = tabEntry;
        }

        private User user() {
            return session.user();
        }

        /** Network thread. */
        void spawn(GuardCloneChecks.Mode mode, double depth, float yaw, float pitch, List<EntityData<?>> meta,
                   List<Equipment> gear, float health) {
            if (removed.get()) {
                return;
            }
            double[] at = new double[3];
            if (!checks.place(session.context(), mode, depth, guardEntityId, at)) {
                // The guard is not in this client's world (or the eye sits on it): try again on the next hit.
                removed.set(true);
                onMain(() -> service.dropUnshown(this));
                return;
            }
            int fx = GuardCloneChecks.fixed(at[0]);
            int fy = GuardCloneChecks.fixed(at[1]);
            int fz = GuardCloneChecks.fixed(at[2]);
            User user = user();
            if (tabEntry != null) {
                user.sendPacketSilently(new WrapperPlayServerPlayerInfo(
                        WrapperPlayServerPlayerInfo.Action.ADD_PLAYER, tabEntry));
            }
            if (team != null) {
                user.sendPacketSilently(new WrapperPlayServerTeams(team, WrapperPlayServerTeams.TeamMode.CREATE,
                        teamInfo, Collections.singletonList(name)));
            }
            user.sendPacketSilently(new WrapperPlayServerSpawnPlayer(entityId, uuid,
                    new Vector3d(fx / 32.0D, fy / 32.0D, fz / 32.0D), yaw, pitch, meta));
            for (Equipment e : gear) {
                user.sendPacketSilently(new WrapperPlayServerEntityEquipment(entityId,
                        Collections.singletonList(e)));
            }
            user.sendPacketSilently(new WrapperPlayServerEntityHeadLook(entityId, yaw));
            checks.spawned(session.context(), entityId, guardEntityId, mode, depth, fx, fy, fz, yaw, pitch,
                    this);
            showFlags(meta);
            spawned = true;
            everShown = true;
            if (health != health(shownGuardHealth)) {
                // The guard crossed low-health between the main thread's snapshot and this spawn.
                sendHealth();
            }
            if (testGuardId < 0) {
                onMain(() -> service.notice(this, "guard clone shown behind %s for %s (" + name + ", "
                        + String.format(Locale.ROOT, "%.1f", health) + " health)"));
            }
        }

        /** Network thread: the clone was just sent {@code meta}; its sneak flag sets the box a 1.9+ client shows. */
        private void showFlags(List<EntityData<?>> meta) {
            for (EntityData<?> d : meta) {
                if (d.getIndex() == 0 && d.getValue() instanceof Byte) {
                    checks.cloneFlags(session.context(), (Byte) d.getValue());
                }
            }
        }

        float health(float guardShown) {
            return low ? cloneHealth(guardShown, healthOffset) : raisedHealth(guardShown, healthOffset);
        }

        /** Network thread: resends the clone's health after the guard crossed {@code low-health}. */
        void sendHealth() {
            if (!spawned) {
                return;
            }
            List<EntityData<?>> meta = new ArrayList<>(1);
            meta.add(new EntityData<>(6, EntityDataTypes.FLOAT, health(shownGuardHealth)));
            user().sendPacketSilently(new WrapperPlayServerEntityMetadata(entityId, meta));
        }

        /** Network thread: KillAuraL's verdict on one hit on the clone ({@link GuardCloneChecks#HIDDEN}, ...). */
        @Override
        public void hitJudged(int verdict, long now) {
            int n = cloneHits + 1;
            cloneHits = n;
            boolean proven = verdict == GuardCloneChecks.HIDDEN || verdict == GuardCloneChecks.AIMED
                    || verdict == GuardCloneChecks.MISSED;
            if (proven) {
                cloneProven++;
            }
            long since = lowSince;
            int ticks = -1;
            if (since != 0L && switchTicks < 0) {
                // Other players' health shows nowhere in vanilla: a player who goes for the copy as soon as it
                // drops below the guard reads metadata.
                ticks = (int) Math.max(0L, (now - since) / 50_000_000L);
                switchTicks = ticks;
            }
            if (testGuardId < 0 && (n == 1 || ticks >= 0)) {
                String what = verdict == GuardCloneChecks.HIDDEN
                        ? "through the guard (hidden on every line of sight, KillAuraL judges the hit)"
                        : verdict == GuardCloneChecks.AIMED
                        ? "aimed through the guard (every look ray crossed the guard first, KillAuraL judges the hit)"
                        : verdict == GuardCloneChecks.MISSED
                        ? "with no look ray reaching it (it stood behind the guard, KillAuraL judges the hit)"
                        : verdict == GuardCloneChecks.OPEN
                        ? "where a legit player could too (it peeked out from behind the guard; the hit went on to the"
                        + " guard)"
                        : "without a verdict (the look could not be judged; the hit went on to the guard)";
                String when = ticks >= 0 ? ", " + ticks + " ticks after the clone got lower health than the guard" : "";
                onMain(() -> service.notice(this, "%2$s hit the clone of %1$s " + what + when));
            }
        }

        private void onMain(Runnable r) {
            if (service.plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(service.plugin, r);
            }
        }

        /** Network thread: destroy, team and tab entry; once. */
        void despawn(long now) {
            removed.set(true);
            if (testSpawned) {
                testSpawned = false;
                user().sendPacketSilently(new WrapperPlayServerDestroyEntities(testGuardId));
                user().sendPacketSilently(new WrapperPlayServerPlayerInfo(
                        WrapperPlayServerPlayerInfo.Action.REMOVE_PLAYER, testGuardEntry));
                session.sink().serverDestroyEntities(now, new int[]{testGuardId});
            }
            if (!spawned) {
                return;
            }
            spawned = false;
            User user = user();
            user.sendPacketSilently(new WrapperPlayServerDestroyEntities(entityId));
            if (team != null) {
                user.sendPacketSilently(new WrapperPlayServerTeams(team, WrapperPlayServerTeams.TeamMode.REMOVE,
                        (WrapperPlayServerTeams.ScoreBoardTeamInfo) null, Collections.<String>emptyList()));
                if (restoreTeam != null) {
                    user.sendPacketSilently(new WrapperPlayServerTeams(restoreTeam,
                            WrapperPlayServerTeams.TeamMode.ADD_ENTITIES,
                            (WrapperPlayServerTeams.ScoreBoardTeamInfo) null, Collections.singletonList(name)));
                }
            }
            if (tabEntry != null) {
                user.sendPacketSilently(new WrapperPlayServerPlayerInfo(
                        WrapperPlayServerPlayerInfo.Action.REMOVE_PLAYER, tabEntry));
            }
            checks.removed(session.context(), now, entityId);
        }

        /** Network thread: the clone's end came from a packet (guard died or left, borrowed guard came close). */
        private void endFromPacket(long now) {
            despawn(now);
            onMain(() -> service.remove(this));
        }

        @Override
        public void move(int id, int dx, int dy, int dz, float yaw, float pitch, boolean onGround) {
            user().sendPacketSilently(new WrapperPlayServerEntityRelativeMoveAndRotation(id, dx / 32.0D, dy / 32.0D,
                    dz / 32.0D, yaw, pitch, onGround));
        }

        @Override
        public void teleport(int id, int fx, int fy, int fz, float yaw, float pitch, boolean onGround) {
            user().sendPacketSilently(new WrapperPlayServerEntityTeleport(id,
                    new Vector3d(fx / 32.0D, fy / 32.0D, fz / 32.0D), yaw, pitch, onGround));
        }

        /** Network thread: the attacker hit the test's fake guard. */
        void onTestGuardHit(long now) {
            testGuardHits++;
            if (firstGuardHit == Long.MIN_VALUE) {
                firstGuardHit = now;
            }
            if (testSpawned && (lastGuardHurt == Long.MIN_VALUE || now - lastGuardHurt >= 500_000_000L)) {
                lastGuardHurt = now;
                user().sendPacketSilently(new WrapperPlayServerEntityStatus(testGuardId, 2));
            }
        }

        /** Network thread: the staff test's result for chat: the verdict first, then the hits and a tip. */
        String testReport(String target, int seconds, String guardName, int guardId, int guardPing, int clonePing,
                          float cloneHealth) {
            long hits = checks.hits() - testStartHits;
            long proven = checks.provenHidden() - testStartProven;
            long open = checks.openHits() - testStartOpen;
            StringBuilder b = new StringBuilder();
            b.append(ChatTheme.PREFIX).append("Lasthit test on ").append(ChatColor.AQUA).append(target)
                    .append(ChatColor.WHITE).append(" (").append(seconds).append(" s)\n");
            String result;
            String tip = null;
            if (spawnedAt == 0L) {
                result = verdictWord(ChatColor.RED, "DID NOT RUN") + "the clone could not be placed.";
                tip = "Stand a bit further from the dummy and try again.";
            } else if (hits > 0 && proven > 0) {
                result = verdictWord(ChatColor.GREEN, "CAUGHT") + "the aura hit the hidden clone through the dummy."
                        + " KillAuraL catches this cheat.";
            } else if (hits > 0 && open == hits) {
                result = verdictWord(ChatColor.YELLOW, "NO CHEAT SEEN") + "the clone was only hit where a legit"
                        + " player can hit it too.";
                tip = "Testing a cheat? Stand still right in front of the dummy.";
            } else if (hits > 0) {
                result = verdictWord(ChatColor.YELLOW, "UNCLEAR") + "the aura went for the clone, but no hit was"
                        + " proven through the dummy.";
                tip = "Stand still right in front of the dummy and try again.";
            } else if (testGuardHits > 0) {
                result = verdictWord(ChatColor.RED, "NOT CAUGHT") + "the aura only hit the dummy.";
                tip = "Set the aura's target sorting to health, or turn off its antibot.";
            } else {
                result = verdictWord(ChatColor.RED, "NO HITS") + "the aura hit nothing.";
                tip = "Check the aura's range, teams/friends and antibot.";
            }
            b.append(ChatColor.WHITE).append(" Result: ").append(result).append('\n');
            if (spawnedAt != 0L) {
                b.append(ChatColor.WHITE).append(" Hits: dummy ").append(ChatColor.AQUA).append(testGuardHits)
                        .append(ChatColor.WHITE).append(", clone ").append(ChatColor.AQUA).append(hits)
                        .append(ChatColor.WHITE).append(" (").append(ChatColor.AQUA).append(proven)
                        .append(ChatColor.WHITE).append(" proven through the dummy)\n");
            }
            if (tip != null) {
                b.append(ChatColor.YELLOW).append(" Tip: ").append(ChatColor.WHITE).append(tip).append('\n');
            }
            return b.toString();
        }

        /** Network thread: the attacker hit the clone. A hurt flash at most every 0.5 s, as the server would. */
        void onHit(long now) {
            if (firstCloneHit == Long.MIN_VALUE) {
                firstCloneHit = now;
            }
            if (spawned && (lastHurtNanos == Long.MIN_VALUE || now - lastHurtNanos >= 500_000_000L)) {
                lastHurtNanos = now;
                user().sendPacketSilently(new WrapperPlayServerEntityStatus(entityId, 2));
            }
        }

        /**
         * Network thread, from {@link OutboundBridge}: a packet the server sends this attacker. Packets about the
         * guard are mirrored onto the clone (look, ground, head, swings, hurt, equipment, metadata with less health);
         * the guard's death or removal, the borrowed guard's own spawn, or the tab removal of the clone's UUID end it.
         */
        void onSend(PacketSendEvent event, PacketTypeCommon type, long now) {
            if (!spawned) {
                return;
            }
            User user = user();
            // A move of the guard: the clone's own move follows in the same flush (the core already has the guard's
            // new position), so the client interpolates both from the same tick and the clone stays hidden.
            if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE) {
                WrapperPlayServerEntityRelativeMove p = new WrapperPlayServerEntityRelativeMove(event);
                if (p.getEntityId() == guardEntityId) {
                    checks.guardGround(p.isOnGround());
                    checks.guardMoved(session.context());
                }
            } else if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
                WrapperPlayServerEntityRelativeMoveAndRotation p = new WrapperPlayServerEntityRelativeMoveAndRotation(
                        event);
                if (p.getEntityId() == guardEntityId) {
                    checks.guardLook(p.getYaw(), p.getPitch(), p.isOnGround());
                    checks.guardMoved(session.context());
                }
            } else if (type == PacketType.Play.Server.ENTITY_ROTATION) {
                WrapperPlayServerEntityRotation p = new WrapperPlayServerEntityRotation(event);
                if (p.getEntityId() == guardEntityId) {
                    checks.guardLook(p.getYaw(), p.getPitch(), p.isOnGround());
                }
            } else if (type == PacketType.Play.Server.ENTITY_TELEPORT) {
                WrapperPlayServerEntityTeleport p = new WrapperPlayServerEntityTeleport(event);
                if (p.getEntityId() == guardEntityId) {
                    checks.guardLook(p.getYaw(), p.getPitch(), p.isOnGround());
                    checks.guardMoved(session.context());
                }
            } else if (type == PacketType.Play.Server.ENTITY_HEAD_LOOK) {
                WrapperPlayServerEntityHeadLook p = new WrapperPlayServerEntityHeadLook(event);
                if (p.getEntityId() == guardEntityId) {
                    user.sendPacketSilently(new WrapperPlayServerEntityHeadLook(entityId, p.getHeadYaw()));
                }
            } else if (type == PacketType.Play.Server.ENTITY_ANIMATION) {
                WrapperPlayServerEntityAnimation p = new WrapperPlayServerEntityAnimation(event);
                if (p.getEntityId() == guardEntityId) {
                    user.sendPacketSilently(new WrapperPlayServerEntityAnimation(entityId, p.getType()));
                }
            } else if (type == PacketType.Play.Server.ENTITY_STATUS) {
                WrapperPlayServerEntityStatus p = new WrapperPlayServerEntityStatus(event);
                if (p.getEntityId() == guardEntityId) {
                    if (p.getStatus() == 3) {
                        endFromPacket(now);
                    } else if (p.getStatus() == 2) {
                        lastHurtNanos = now;
                        user.sendPacketSilently(new WrapperPlayServerEntityStatus(entityId, 2));
                    }
                }
            } else if (type == PacketType.Play.Server.ENTITY_EQUIPMENT) {
                WrapperPlayServerEntityEquipment p = new WrapperPlayServerEntityEquipment(event);
                if (p.getEntityId() == guardEntityId) {
                    boolean strip = service.checks.shield().equipment();
                    List<Equipment> copy = new ArrayList<>(p.getEquipment().size());
                    for (Equipment e : p.getEquipment()) {
                        copy.add(new Equipment(e.getSlot(), strip && e.getItem() != null && !e.getItem().isEmpty()
                                ? EspShield.strip(e.getItem()) : e.getItem()));
                    }
                    user.sendPacketSilently(new WrapperPlayServerEntityEquipment(entityId, copy));
                }
            } else if (type == PacketType.Play.Server.ENTITY_METADATA) {
                WrapperPlayServerEntityMetadata p = new WrapperPlayServerEntityMetadata(event);
                if (p.getEntityId() == guardEntityId) {
                    // As Anti-ESP shows the guard (idempotent if this already reads its rewrite), health lowered.
                    ShieldSettings shield = service.checks.shield();
                    List<EntityData<?>> copy = new ArrayList<>(p.getEntityMetadata());
                    for (int i = 0; i < copy.size(); i++) {
                        EntityData<?> d = copy.get(i);
                        Object v = MetadataSpoof.replacement(d.getIndex(), d.getValue(), shield);
                        if (d.getIndex() == 6 && v instanceof Float) {
                            shownGuardHealth = (Float) v;
                            copy.set(i, new EntityData<>(6, EntityDataTypes.FLOAT, health((Float) v)));
                        } else if (v != d.getValue()) {
                            copy.set(i, entry(d, v));
                        }
                    }
                    user.sendPacketSilently(new WrapperPlayServerEntityMetadata(entityId, copy));
                    showFlags(copy);
                }
            } else if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
                for (int id : new WrapperPlayServerDestroyEntities(event).getEntityIds()) {
                    if (id == guardEntityId) {
                        endFromPacket(now);
                        return;
                    }
                }
            } else if (type == PacketType.Play.Server.SPAWN_PLAYER) {
                if (identity == Identity.BORROW && uuid.equals(new WrapperPlayServerSpawnPlayer(event).getUUID())) {
                    endFromPacket(now);
                }
            } else if (type == PacketType.Play.Server.PLAYER_INFO) {
                if (identity != Identity.FAKE) {
                    WrapperPlayServerPlayerInfo p = new WrapperPlayServerPlayerInfo(event);
                    if (p.getAction() == WrapperPlayServerPlayerInfo.Action.REMOVE_PLAYER) {
                        for (WrapperPlayServerPlayerInfo.PlayerData d : p.getPlayerDataList()) {
                            if (d.getUserProfile() != null && uuid.equals(d.getUserProfile().getUUID())) {
                                endFromPacket(now);
                                return;
                            }
                        }
                    }
                }
            } else if (type == PacketType.Play.Server.RESPAWN) {
                // The client builds a new world: the clone is gone there.
                endFromPacket(now);
            }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static EntityData<?> entry(EntityData<?> d, Object value) {
        return new EntityData(d.getIndex(), (com.github.retrooper.packetevents.protocol.entity.data.EntityDataType) d.getType(),
                value);
    }

    /** Main thread: a clone that could not be placed frees its slot; the attacker waits for the next hit. */
    private void dropUnshown(Clone c) {
        clones.remove(c.attacker, c);
        if (c.session.guardClone() == c) {
            c.session.setGuardClone(null);
        }
    }

}
