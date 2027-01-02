package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.xray.XrayChecks;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.spigot.engine.HiddenRock;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * XRayA's ores ({@code docs/checks/xray.md}). While a player mines at the depth of diamonds or ancient debris, places deep
 * in the rock around it are searched, a few blocks a tick, and once there are enough its client alone is shown them
 * ({@link OrePlaces}), one of them drawn at random with an ore. The server's world is never changed.
 *
 * <p>Main thread; the packets are written on the player's network thread. A tick costs a look at the players who have
 * places, and at most {@value #TRIES_PER_TICK} candidates for all who search; once a second one volatile read per player.
 */
final class OreBaitService {

    /** Between two draws for a player, while it goes on mining. */
    static final int MIN_SECONDS = 10;
    static final int MAX_SECONDS = 30;
    /** So many places are worth a draw, if there is no room for {@link XrayChecks#MOST}. */
    static final int FEWEST = 8;
    /** How far from the player they lie, to each side and up and down. */
    static final int NEAREST = 8;
    static final int FARTHEST = 24;
    static final int UP_DOWN = 8;
    /** The player is gone when it is this far from where it was; that must not depend on the draw. */
    private static final int LEFT = 40;
    private static final int TRIES_PER_TICK = 8;
    private static final int TRIES_PER_PLAYER = 2;
    private static final int SEARCH_TICKS = 300;
    private static final int SHOWN_TICKS = 20 * 300;
    /** A client this far behind could dig on to an ore before it is taken back. */
    private static final long SLOWEST_NANOS = 300_000_000L;

    private final JavaPlugin plugin;
    private final SessionRegistry sessions;
    private final CheckService checks;
    private final HiddenRock rock;
    private final Map<UUID, OrePlaces> places = new HashMap<>();
    /** Per player: the tick its next search may begin. */
    private final Map<UUID, Integer> next = new HashMap<>();
    private BukkitTask task;
    private int ticks;
    private int triesLeft;

    OreBaitService(JavaPlugin plugin, SessionRegistry sessions, CheckService checks) {
        this.plugin = plugin;
        this.sessions = sessions;
        this.checks = checks;
        this.rock = sessions.engine().rock();
    }

    /** What stops it again. */
    Runnable start() {
        if (rock != null) {
            task = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::tick), 1L, 1L);
        }
        return this::stop;
    }

    /** Gives every client its rock back: the clients stay when the plugin goes. */
    private void stop() {
        if (task != null) {
            task.cancel();
        }
        places.values().forEach(p -> p.end(true));
        places.clear();
    }

    private void tick() {
        ticks++;
        triesLeft = TRIES_PER_TICK;
        boolean on = !checks.watch().on() && checks.rules().config().get(CheckType.XRAY_A).enabled;
        for (Iterator<Map.Entry<UUID, OrePlaces>> it = places.entrySet().iterator(); it.hasNext(); ) {
            Map.Entry<UUID, OrePlaces> entry = it.next();
            if (over(Bukkit.getPlayer(entry.getKey()), entry.getValue(), on)) {
                it.remove();
                next.put(entry.getKey(), ticks + 20 * ThreadLocalRandom.current().nextInt(MIN_SECONDS, MAX_SECONDS + 1));
            }
        }
        if (on && ticks % 20 == 0) {
            next.values().removeIf(due -> due <= ticks);
            long now = System.nanoTime();
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (!next.containsKey(player.getUniqueId()) && !places.containsKey(player.getUniqueId())) {
                    begin(player, now);
                }
            }
        }
    }

    private void begin(Player player, long now) {
        Session session = sessions.get(player.getUniqueId());
        XrayChecks xray = session == null ? null : session.check(XrayChecks.class);
        if (xray == null || session.user() == null || session.blocks() == null || !xray.mining(now) || !canTake(player)
                || session.context().latency().medianRttNanos() > SLOWEST_NANOS) {
            return;
        }
        Location at = player.getLocation();
        if (at.getY() - UP_DOWN > rock.highest(at.getWorld())) {
            return;
        }
        HiddenRock.Cover cover = rock.cover(at.getWorld());
        if (cover != HiddenRock.Cover.USELESS) {
            places.put(player.getUniqueId(), new OrePlaces(session, xray, rock, cover, at, ticks + SEARCH_TICKS));
        }
    }

    /** True once nothing is left of the player's places. */
    private boolean over(Player player, OrePlaces p, boolean on) {
        if (player == null || sessions.get(player.getUniqueId()) != p.session) {
            return true;
        }
        Location at = player.getLocation();
        boolean same = at.getWorld() == p.world;
        if (!on || !same || !canTake(player) || Math.abs(at.getBlockX() - p.fromX) > LEFT
                || Math.abs(at.getBlockY() - p.fromY) > LEFT || Math.abs(at.getBlockZ() - p.fromZ) > LEFT) {
            p.end(same);
            return true;
        }
        if (p.shown()) {
            if (ticks >= p.until) {
                p.end(true);
                return true;
            }
            return p.restore();
        }
        return search(at, p);
    }

    /** True if there are not enough places here. */
    private boolean search(Location at, OrePlaces p) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int lowest = Math.max(rock.lowest(p.world), p.fromY - UP_DOWN);
        int highest = Math.min(rock.highest(p.world), p.fromY + UP_DOWN);
        for (int i = 0; i < TRIES_PER_PLAYER && triesLeft > 0 && p.count() < XrayChecks.MOST && lowest <= highest; i++) {
            triesLeft--;
            int dx = random.nextInt(-FARTHEST, FARTHEST + 1);
            int dz = random.nextInt(-FARTHEST, FARTHEST + 1);
            if (Math.max(Math.abs(dx), Math.abs(dz)) >= NEAREST) {
                p.consider(p.fromX + dx, random.nextInt(lowest, highest + 1), p.fromZ + dz);
            }
        }
        if (p.count() < XrayChecks.MOST && ticks < p.until) {
            return false;
        }
        p.prune(at, NEAREST);
        if (p.count() < FEWEST) {
            return true;
        }
        p.show(random.nextInt(p.count()), ticks + SHOWN_TICKS);
        return false;
    }

    /** Who cannot look into the rock by a game mode of its own. */
    private static boolean canTake(Player player) {
        return player.getGameMode() == GameMode.SURVIVAL && !player.isDead() && !player.hasPermission(Permissions.BYPASS);
    }
}
