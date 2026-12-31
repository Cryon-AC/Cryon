package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.function.Consumer;

/** Whether another player is certainly within reach: on every branch, from every eye the client may have. No allocation. */
public final class ReachScan implements Consumer<TrackedPlayer> {

    private final double reach;
    /** Farther away than this on the ground, nobody is worth the exact distance. */
    private final double farSquared;
    /** Set for the scan only. */
    private PlayerContext player;
    private double x;
    private double z;
    private long acked;
    private boolean found;

    public ReachScan(double reach) {
        this.reach = reach;
        this.farSquared = (reach + 1.0D) * (reach + 1.0D);
    }

    /** After the client's tick was applied: some player is certainly within reach of it. */
    public boolean anyone(PlayerContext player) {
        this.player = player;
        x = player.self().x();
        z = player.self().z();
        acked = player.latency().ackedSequence();
        found = false;
        player.entities().forEach(this);
        this.player = null;
        return found;
    }

    @Override
    public void accept(TrackedPlayer target) {
        if (found || target.degraded() || target.branchCount() == 0 || !target.spawnedOnClient(acked)) {
            return;
        }
        for (int b = 0; b < target.branchCount(); b++) {
            double dx = target.branchX(b) - x;
            double dz = target.branchZ(b) - z;
            if (dx * dx + dz * dz > farSquared) {
                return;
            }
        }
        found = player.maxPointDistance(target) <= reach;
    }
}
