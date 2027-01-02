package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.shield.HiddenPlayers;
import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.sight.EyeReach;
import com.rajozost.anticheat.core.sight.SightLine;
import com.rajozost.anticheat.core.util.IntObjectMap;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.PlayerTracker;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.Arrays;

/**
 * One player for {@link SightService}: where it has been in the last ticks, as a viewer and as somebody others look at,
 * and what it is told of each other player. Main thread, or the lane that has the player while the main thread waits;
 * {@link #hidden} belongs to its network thread.
 */
final class ViewerSight {

    /** What one viewer is told of another player. */
    static final class Pair {
        final SightLine line = new SightLine();
        /** The last tick it could be seen, as far as known. */
        int lastSeen;
        boolean hidden;
        /** The last tick the two were near each other. */
        int tick;
    }

    /** Ticks a client takes to draw a player at the place it was told: it glides there. */
    private static final int GLIDE = 3;
    private static final int KEPT = GLIDE + 1;
    /** What an arm or a sword reaches past the middle of the body, and a head past its height. */
    private static final double BODY = 0.5D;
    private static final double HEIGHT = 2.0D;
    /** The eye above the feet. */
    private static final double STANDING = 1.62D;
    /** A longer way in a tick is a teleport. */
    private static final double TELEPORT = 4.0D;
    private static final double SPRINT = 0.13D;
    private static final long TICK_NANOS = 50_000_000L;
    /** A longer trip counts as this one: else a client that answers late would be told of everybody. */
    private static final int MOST_TICKS = 10;
    private static final int UNKNOWN_TRIP = 4;

    final HiddenPlayers hidden = new HiddenPlayers();
    final IntObjectMap<Pair> pairs = new IntObjectMap<>(16);
    /** This tick's changes: ids to hide and to show again. */
    int[] changed = new int[8];
    int changes;

    /** Those of {@link #pairs} that are hidden. */
    int[] hiddenIds = new int[8];
    int hiddenCount;
    /** Whom its {@link LastHitCopy} stands behind, or -1. */
    int guard;
    /** This tick everyone near was judged, not only the hidden ones. */
    boolean full;
    /** {@link #eye} was asked for in this tick. */
    boolean eyeKnown;
    private double[] eyeBox;

    final EyeReach.Motion motion = new EyeReach.Motion();
    private final EyeReach reach = new EyeReach();
    /** The last places, newest at {@link #at}. */
    private final double[] xs = new double[KEPT];
    private final double[] ys = new double[KEPT];
    private final double[] zs = new double[KEPT];
    private int at;
    private World world;
    /** The box others may draw it in. */
    final double[] body = new double[6];
    /** May be hidden from others now. */
    boolean hideable;
    /** Others may be hidden from it now. */
    boolean judged;
    int range;
    /** In this tick it joined, teleported or changed worlds. */
    boolean moved;
    /** Null until it is a viewer here for the first time. */
    private ViewerActs acts;
    private int trip;

    World world() {
        return world;
    }

    double x() {
        return xs[at];
    }

    /** The eye of one who stands. */
    double eyeY() {
        return ys[at] + STANDING;
    }

    double z() {
        return zs[at];
    }

    /** Main thread, once per tick: takes over where the player is. */
    void read(Session session, Player player, PlayerTracker server, boolean sneakingOnly) {
        if (acts == null) {
            acts = new ViewerActs();
            session.context().addListeners(acts);
        }
        Location l = player.getLocation();
        double dx = l.getX() - xs[at];
        double dy = l.getY() - ys[at];
        double dz = l.getZ() - zs[at];
        moved = l.getWorld() != world || dx * dx + dy * dy + dz * dz > TELEPORT * TELEPORT;
        if (moved) {
            world = l.getWorld();
            range = 0;
            Arrays.fill(xs, l.getX());
            Arrays.fill(ys, l.getY());
            Arrays.fill(zs, l.getZ());
        }
        at = (at + 1) % KEPT;
        xs[at] = l.getX();
        ys[at] = l.getY();
        zs[at] = l.getZ();
        box(body);
        boolean plain = !player.isDead() && player.getGameMode() != GameMode.SPECTATOR && !player.isInsideVehicle();
        hideable = plain && player.getPassenger() == null && !player.isSleeping()
                && (!sneakingOnly || player.isSneaking()) && !server.fishing(player);
        judged = plain && !player.isFlying() && !acts.pushed();
    }

    /** See {@link ViewerActs#dug}. */
    long dug() {
        return acts.dug(x(), eyeY(), z());
    }

    private void box(double[] out) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = minX;
        double minZ = minX;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = maxX;
        double maxZ = maxX;
        for (int i = 0; i < KEPT; i++) {
            minX = Math.min(minX, xs[i]);
            minY = Math.min(minY, ys[i]);
            minZ = Math.min(minZ, zs[i]);
            maxX = Math.max(maxX, xs[i]);
            maxY = Math.max(maxY, ys[i]);
            maxZ = Math.max(maxZ, zs[i]);
        }
        out[0] = minX - BODY;
        out[1] = minY;
        out[2] = minZ - BODY;
        out[3] = maxX + BODY;
        out[4] = maxY + HEIGHT;
        out[5] = maxZ + BODY;
    }

    private void motion(Session session, Player player) {
        EyeReach.Motion m = motion;
        m.x = xs[at];
        m.y = ys[at];
        m.z = zs[at];
        // Several moves may come in one tick and none in the next.
        double minX = 0.0D;
        double maxX = 0.0D;
        double minZ = 0.0D;
        double maxZ = 0.0D;
        for (int i = 0; i < KEPT - 1; i++) {
            int newer = (at - i + KEPT) % KEPT;
            int older = (newer - 1 + KEPT) % KEPT;
            minX = Math.min(minX, xs[newer] - xs[older]);
            maxX = Math.max(maxX, xs[newer] - xs[older]);
            minZ = Math.min(minZ, zs[newer] - zs[older]);
            maxZ = Math.max(maxZ, zs[newer] - zs[older]);
        }
        double push = player.getNoDamageTicks() > player.getMaximumNoDamageTicks() / 2 ? ViewerActs.PUSH : 0.0D;
        m.minVx = minX - push;
        m.maxVx = maxX + push;
        m.minVz = minZ - push;
        m.maxVz = maxZ + push;
        m.vy = ys[at] - ys[(at - 1 + KEPT) % KEPT];
        // A 1.13+ client may lie, a 1.14+ one sneaks lower.
        m.lowEye = session.protocol() >= Protocols.V1_13 ? 0.4D : 1.54D;
        m.highEye = STANDING;
        double speed = player.getWalkSpeed() / 0.2D;
        m.jumpBoost = 0.0D;
        for (PotionEffect e : player.getActivePotionEffects()) {
            if (e.getType().equals(PotionEffectType.SPEED)) {
                speed *= 1.0D + 0.2D * (e.getAmplifier() + 1);
            } else if (e.getType().getName().startsWith("JUMP")) { // JUMP_BOOST on newer servers
                m.jumpBoost = 0.1D * (e.getAmplifier() + 1);
            }
        }
        m.acceleration = SPRINT * speed;
        long median = session.context().latency().medianRttNanos();
        // One tick until the server has handled a move, one until the client has handled the spawn.
        trip = median < 0L ? UNKNOWN_TRIP : (int) Math.min(MOST_TICKS, (median + TICK_NANOS - 1L) / TICK_NANOS + 2L);
    }

    /** Where the eye can be by the time a packet sent now arrives. On the lane, only for one who has somebody to hide. */
    double[] eye(Session session, Player player, BlockView blocks) {
        if (!eyeKnown) {
            motion(session, player);
            eyeBox = reach.after(motion, trip, blocks);
            eyeKnown = true;
        }
        return eyeBox;
    }

    void listHidden(int id, boolean hidden) {
        if (hidden) {
            if (hiddenCount == hiddenIds.length) {
                hiddenIds = Arrays.copyOf(hiddenIds, hiddenCount * 2);
            }
            hiddenIds[hiddenCount++] = id;
            return;
        }
        for (int i = 0; i < hiddenCount; i++) {
            if (hiddenIds[i] == id) {
                hiddenIds[i] = hiddenIds[--hiddenCount];
                return;
            }
        }
    }

    void change(int id) {
        if (changes == changed.length) {
            changed = Arrays.copyOf(changed, changes * 2);
        }
        changed[changes++] = id;
    }
}
