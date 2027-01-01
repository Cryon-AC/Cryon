package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.sight.Occluders;
import com.rajozost.anticheat.core.util.Stamps;
import org.bukkit.GameMode;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.LightningStrike;
import org.bukkit.entity.Painting;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What WallB needs from the server's world, kept by {@link ObstacleListener} and {@link WallService}, on a modern
 * server {@link BlockService}, on the main thread and read on network threads:
 * <ul>
 *   <li>Players a client may not ray-trace as a whole player box: dead (1.8.9 shrinks a dying player to 0.2 and drops
 *       it after 20 ticks, while the server keeps it until it respawns), in spectator mode (not ray-traced), or
 *       sleeping (0.2 box). Marked from the event on, before the client hears of it, and for {@link #HOLD_NANOS}
 *       after the state ends.</li>
 *   <li>For each player who attacked recently, whether a non-player entity the client ray-traces stands near its eye
 *       (mobs, armor stands, boats, minecarts, falling blocks): an eye inside such a box lets the client pick the next
 *       box along the ray, so any such entity nearby skips the attack. Paintings and item frames count only where the
 *       packets do not tell their boxes ({@link com.rajozost.anticheat.core.tracking.Hangings#partial}).
 *       The answer is valid for {@link #CLEAR_NANOS}; an attack after a quiet spell is skipped until it is renewed.</li>
 * </ul>
 */
final class PlayerObstacles {

    static final long HOLD_NANOS = 3_000_000_000L;
    static final long CLEAR_NANOS = 150_000_000L;
    /** Players who attacked within this long get the entity scan every tick. */
    static final long ACTIVE_NANOS = 5_000_000_000L;
    /** Larger than half the widest 1.8 entity box (ghast 4.0, plus border) around the player's box. */
    private static final double SCAN_HORIZONTAL = 3.0D;
    private static final double SCAN_VERTICAL = 4.0D;

    /** Modern servers' entities that no crosshair picks ({@code Entity.isPickable}), many of them holograms. */
    private static final Set<String> NEVER_PICKED = new HashSet<>(Arrays.asList("TEXT_DISPLAY", "ITEM_DISPLAY",
            "BLOCK_DISPLAY", "MARKER", "AREA_EFFECT_CLOUD", "EVOKER_FANGS", "OMINOUS_ITEM_SPAWNER"));

    private final Map<Integer, Long> unreliableUntil = new ConcurrentHashMap<>();

    /** The player may not count as cover from now until {@link #HOLD_NANOS} from now. Main thread. */
    void mark(Player player, long now) {
        unreliableUntil.put(player.getEntityId(), now + HOLD_NANOS);
    }

    /** Marks players in a state the client does not ray-trace as a player box. Main thread, every tick. */
    void scan(Iterable<? extends Player> players, long now) {
        for (Player p : players) {
            if (p.isDead() || p.getHealth() <= 0.0D || p.isSleeping() || p.getGameMode() == GameMode.SPECTATOR) {
                mark(p, now);
            }
        }
        unreliableUntil.values().removeIf(until -> now >= until);
    }

    /** Looks around an attacker who fought recently, or is shown the copy of a guard. Main thread. */
    void scanAround(Session session, Player player, long now) {
        EntityWallChecks checks = session.drained.entityWalls;
        LastHitCopy copy = session.lastHitCopy();
        // No hit on a staff test's guard reaches the server.
        if ((checks == null || !Stamps.within(checks.lastAttackNanos(), now, ACTIVE_NANOS))
                && (copy == null || copy.gone())) {
            return;
        }
        boolean followed = !session.startedLate() && !session.context().hangings().partial();
        for (Entity e : player.getNearbyEntities(SCAN_HORIZONTAL, SCAN_VERTICAL, SCAN_HORIZONTAL)) {
            if (followed && (e instanceof Painting || e instanceof ItemFrame)) {
                continue;
            }
            if (!(e instanceof Player || e instanceof Item || e instanceof ExperienceOrb || e instanceof Projectile
                    || e instanceof LightningStrike || NEVER_PICKED.contains(e.getType().name()))) {
                session.setEntitiesClearUntil(Long.MIN_VALUE);
                return;
            }
        }
        session.setEntitiesClearUntil(now + CLEAR_NANOS);
    }

    Occluders view(Session session) {
        return new Occluders() {
            @Override
            public boolean unreliable(int entityId) {
                Long until = unreliableUntil.get(entityId);
                return until != null && System.nanoTime() < until;
            }

            @Override
            public boolean otherEntityNearEye() {
                return System.nanoTime() >= session.entitiesClearUntil();
            }
        };
    }
}
