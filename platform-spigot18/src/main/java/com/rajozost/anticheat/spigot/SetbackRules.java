package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.punish.SetbackGovernor;
import org.bukkit.configuration.ConfigurationSection;

/**
 * How setbacks are sent (immutable, replaced as a whole on reload): the loop limit of {@link SetbackGovernor} and the
 * block resync around the target.
 */
final class SetbackRules {

    static final int DEFAULT_MAX_UNANSWERED = 3;
    static final double DEFAULT_WINDOW_SECONDS = 5.0D;

    static final SetbackRules DEFAULT = new SetbackRules(DEFAULT_MAX_UNANSWERED,
            (long) (DEFAULT_WINDOW_SECONDS * 1e9), true);

    /** At most this many setbacks the client has not answered (any teleport answer counts), then none until one. */
    final int maxUnanswered;
    /** Setbacks older than this no longer count towards {@link #maxUnanswered}; 0 = all since the last answer. */
    final long windowNanos;
    /** On every setback, the 3x3x3 blocks around the target's feet are sent again (a desynced block cannot recur). */
    final boolean resyncBlocks;

    SetbackRules(int maxUnanswered, long windowNanos, boolean resyncBlocks) {
        this.maxUnanswered = maxUnanswered;
        this.windowNanos = windowNanos;
        this.resyncBlocks = resyncBlocks;
    }

    static SetbackRules read(ConfigurationSection file) {
        int max = Math.max(1, Math.min(SetbackGovernor.MAX_LIMIT,
                file.getInt("mitigation.setback-loop.max-unanswered", DEFAULT_MAX_UNANSWERED)));
        double window = Math.max(0.0D, file.getDouble("mitigation.setback-loop.window-seconds",
                DEFAULT_WINDOW_SECONDS));
        return new SetbackRules(max, (long) (window * 1e9),
                file.getBoolean("mitigation.setback-resync-blocks", true));
    }
}
