package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.punish.SetbackGovernor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * How setbacks are sent (immutable, replaced as a whole on reload): the loop limit of {@link SetbackGovernor} and the
 * block resync around the target; and the pure rule for the safe position ({@link #placesSafely}).
 */
final class SetbackRules {

    static final int DEFAULT_MAX_UNANSWERED = 3;
    static final double DEFAULT_WINDOW_SECONDS = 5.0D;

    static final SetbackRules DEFAULT = new SetbackRules(DEFAULT_MAX_UNANSWERED,
            (long) (DEFAULT_WINDOW_SECONDS * 1e9), true, true, false);

    /**
     * At most this many setbacks the client has not processed (answered, or moved on past the transaction after it
     * without an answer: {@link SetbackGovernor#processed}), then none until it processes one.
     */
    final int maxUnanswered;
    /** Setbacks older than this no longer count towards {@link #maxUnanswered}; 0 = all since the last answer. */
    final long windowNanos;
    /** On every setback, the 3x3x3 blocks around the target's feet are sent again (a desynced block cannot recur). */
    final boolean resyncBlocks;
    /**
     * Setbacks go out with relative yaw/pitch of 0, so the client keeps its own look instead of snapping back to the
     * server's last known rotation ({@link com.rajozost.anticheat.core.punish.SetbackRotation}). Not for 1.7 clients.
     */
    final boolean keepRotation;
    /**
     * The movement checks set 1.9+ clients back too ({@code mitigation.setback-newer-clients}). Off: they only flag
     * them, as every check that judges a newer client ({@link CheckService#viaFlagOnly(String)}).
     */
    final boolean newerClients;

    SetbackRules(int maxUnanswered, long windowNanos, boolean resyncBlocks, boolean keepRotation,
            boolean newerClients) {
        this.maxUnanswered = maxUnanswered;
        this.windowNanos = windowNanos;
        this.resyncBlocks = resyncBlocks;
        this.keepRotation = keepRotation;
        this.newerClients = newerClients;
    }

    /**
     * Whether a check that only flags 1.9+ clients sets one back anyway ({@link #newerClients}). Never on a modern
     * server (one without {@code fullPlatform}), where no check acts yet.
     */
    boolean setsBackNewer(Punishments.Kind kind, boolean fullPlatform) {
        return newerClients && fullPlatform && kind == Punishments.Kind.SETBACK;
    }

    /**
     * Whether a teleport's destination may become the safe position. Not {@code UNKNOWN}: that is the cause of the
     * server's own corrections ("moved wrongly" puts the player back where the server had accepted it, which can be
     * a place a cheat reached), of a redirected {@code PlayerMoveEvent}, of the vanilla {@code /tp} with coordinates
     * and of our own setbacks (their target already is the safe position, or PredictionA's). Every other cause (a
     * plugin, a command naming a player, an ender pearl, a portal, spectating) is a place the server chose.
     */
    static boolean placesSafely(PlayerTeleportEvent.TeleportCause cause) {
        return cause != null && cause != PlayerTeleportEvent.TeleportCause.UNKNOWN;
    }

    /**
     * Whether a check's setback stands on where the player is. Not TimerA, InventoryWalkA and NoSlowA: they judge the
     * time, the window or the item, and the fall they may be confirmed in is a real one.
     */
    static boolean judgesPlace(CheckType type) {
        return type != CheckType.TIMER_A && type != CheckType.INVENTORY_WALK_A && type != CheckType.NOSLOW_A;
    }

    /** Fall distance from which a player counts as falling: above a tick on a ladder or in water, which clears it. */
    static final float FALLING = 1.0F;

    /**
     * Whether the safe position would lift a player out of a fall (back on the ledge it fell from): in the air, fallen
     * {@link #FALLING} or more, and the target is above it.
     */
    static boolean liftsOutOfFall(boolean onGround, float fallen, double fromY, double toY) {
        return !onGround && fallen >= FALLING && toY > fromY;
    }

    /**
     * A check that judges the position asks this many times in one fall for the safe position that would lift the player
     * out of it ({@link #liftsOutOfFall}) before it gets it, with the fall still owed. Until then PredictionA's target,
     * which goes on down from where the cheat began, has time: FlyA is confirmed in the second tick of a hover and
     * PredictionA judges a few ticks late, so the safe position came first and gave the ledge back for free. Reached
     * only where PredictionA does not judge (off, unknown blocks). The other checks never lift out of a fall.
     */
    static final int FALL_ASKS = 10;

    /*
     * The fall distance after a setback. The 1.8.8 server counts a fall from the client's moves only: a teleport keeps
     * the distance as it was, so the way a setback carries a player down is never counted (a hovering client brought
     * down by setbacks landed without damage), and a player set back up falls the same way twice.
     */

    /**
     * After a setback to the safe position (on the ground): what the fall down to it adds up to. The height above it
     * counts only for a player already falling, so one who climbed or swam up from it is not hurt.
     */
    static float fallAtSafe(float fallen, double fromY, double toY) {
        return toY < fromY && fallen < FALLING ? fallen : (float) Math.max(0.0D, fallen + (fromY - toY));
    }

    /** After a Blink setback: what the player had fallen when the held stall began (0 once it landed since). */
    static float fallAtStall(float fallen, double fromY, double toY) {
        return (float) Math.max(0.0D, fallen - Math.max(0.0D, toY - fromY));
    }

    /**
     * After a PredictionA setback with {@code motionY} sent after it: up, the way fallen too far is taken back; down,
     * the drop of the tick the target ends is added, read from the motion that tick left ({@code (dy - 0.08) * 0.98}).
     * No more than that one tick: the rest of the way down can be height the cheat gained, not a fall.
     */
    static float fallAtTarget(float fallen, double fromY, double toY, double motionY) {
        if (toY >= fromY) {
            return (float) Math.max(0.0D, fallen - (toY - fromY));
        }
        double drop = -(motionY / 0.98D + 0.08D);
        return (float) (fallen + Math.max(0.0D, Math.min(fromY - toY, drop)));
    }

    /** Most cells of the resync area in one chunk column (all 27 when the 3x3 lies inside one). */
    static final int MAX_RESYNC_CELLS = 27;

    /**
     * The resync area's cells inside chunk column {@code chunkX, chunkZ}: the 3x3 columns around block {@code bx, bz},
     * layers {@code by - 1} to {@code by + 1} within 0..255, as x, y, z triples in {@code xyz} (at least
     * {@code 3 * MAX_RESYNC_CELLS} long). The columns the area touches are {@code (bx - 1) >> 4} to
     * {@code (bx + 1) >> 4} and the same for z (1 to 4); together they hold each cell once. Returns the count.
     */
    static int resyncCells(int bx, int by, int bz, int chunkX, int chunkZ, int[] xyz) {
        int n = 0;
        for (int x = Math.max(bx - 1, chunkX << 4); x <= Math.min(bx + 1, (chunkX << 4) + 15); x++) {
            for (int z = Math.max(bz - 1, chunkZ << 4); z <= Math.min(bz + 1, (chunkZ << 4) + 15); z++) {
                for (int y = Math.max(0, by - 1); y <= Math.min(255, by + 1); y++) {
                    xyz[3 * n] = x;
                    xyz[3 * n + 1] = y;
                    xyz[3 * n + 2] = z;
                    n++;
                }
            }
        }
        return n;
    }

    static SetbackRules read(ConfigurationSection file) {
        int max = Math.max(1, Math.min(SetbackGovernor.MAX_LIMIT,
                file.getInt("mitigation.setback-loop.max-unanswered", DEFAULT_MAX_UNANSWERED)));
        double window = Math.max(0.0D, file.getDouble("mitigation.setback-loop.window-seconds",
                DEFAULT_WINDOW_SECONDS));
        return new SetbackRules(max, (long) (window * 1e9),
                file.getBoolean("mitigation.setback-resync-blocks", true),
                file.getBoolean("mitigation.setback-keep-rotation", true),
                file.getBoolean("mitigation.setback-newer-clients", false));
    }
}
