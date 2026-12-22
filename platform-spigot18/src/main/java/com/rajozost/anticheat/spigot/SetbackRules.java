package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.punish.SetbackGovernor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * How setbacks are sent (immutable, replaced as a whole on reload): the loop limit of {@link SetbackGovernor} and the
 * block resync around the target; and the pure rules for the safe position ({@link #failedWithin},
 * {@link #placesSafely}).
 */
final class SetbackRules {

    static final int DEFAULT_MAX_UNANSWERED = 3;
    static final double DEFAULT_WINDOW_SECONDS = 5.0D;

    static final SetbackRules DEFAULT = new SetbackRules(DEFAULT_MAX_UNANSWERED,
            (long) (DEFAULT_WINDOW_SECONDS * 1e9), true, true);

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

    SetbackRules(int maxUnanswered, long windowNanos, boolean resyncBlocks, boolean keepRotation) {
        this.maxUnanswered = maxUnanswered;
        this.windowNanos = windowNanos;
        this.resyncBlocks = resyncBlocks;
        this.keepRotation = keepRotation;
    }

    /**
     * Whether a movement check failed less than {@code windowNanos} before {@code now}. {@code Long.MIN_VALUE} is
     * "never": {@code now - Long.MIN_VALUE} overflows to a negative number, which would read as "just failed" forever.
     */
    static boolean failedWithin(long lastFail, long now, long windowNanos) {
        return lastFail != Long.MIN_VALUE && now - lastFail < windowNanos;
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
                file.getBoolean("mitigation.setback-keep-rotation", true));
    }
}
