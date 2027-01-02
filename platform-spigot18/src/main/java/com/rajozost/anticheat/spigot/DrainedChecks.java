package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.interact.BlockClickChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.vehicle.VehicleChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;

/**
 * A session's checks the main thread asks for on every tick, each null if not registered: a field instead of a lookup
 * by class ({@link Session#check}) per check, player and tick. Any thread.
 */
final class DrainedChecks {
    volatile PredictionChecks prediction;
    volatile VehicleChecks vehicle;
    volatile PhaseChecks phase;
    volatile WallChecks walls;
    volatile EntityWallChecks entityWalls;
    volatile InteractChecks interact;
    volatile ScaffoldChecks scaffold;
    volatile NukerChecks nuker;
    volatile LagChecks lag;
    volatile BlockClickChecks clicks;
    /** At the end of the last tick the server kept packets of it from the client. Main thread, read on drain lanes. */
    boolean heldBack;
    /** Whom walls hide from it ({@link SightService}). Main thread and its lanes; {@code hidden}: network thread. */
    final ViewerSight sight = new ViewerSight();

    /** {@code check} was registered. */
    void keep(Object check) {
        set(check.getClass(), check);
    }

    /** The one of that type was taken out. */
    void drop(Class<?> type) {
        set(type, null);
    }

    private void set(Class<?> type, Object check) {
        if (type == PredictionChecks.class) {
            prediction = (PredictionChecks) check;
        } else if (type == VehicleChecks.class) {
            vehicle = (VehicleChecks) check;
        } else if (type == PhaseChecks.class) {
            phase = (PhaseChecks) check;
        } else if (type == WallChecks.class) {
            walls = (WallChecks) check;
        } else if (type == EntityWallChecks.class) {
            entityWalls = (EntityWallChecks) check;
        } else if (type == InteractChecks.class) {
            interact = (InteractChecks) check;
        } else if (type == ScaffoldChecks.class) {
            scaffold = (ScaffoldChecks) check;
        } else if (type == NukerChecks.class) {
            nuker = (NukerChecks) check;
        } else if (type == LagChecks.class) {
            lag = (LagChecks) check;
        } else if (type == BlockClickChecks.class) {
            clicks = (BlockClickChecks) check;
        }
    }
}
