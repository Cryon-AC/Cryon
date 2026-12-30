package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.WindowState;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.movement.ClientFlight;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.UUID;

/** What the parts of {@link PredictionChecks} share of one player, so that none needs the check itself. */
final class PredictionState {

    final ViolationSink sink;

    // ---- written by the network thread ------------------------------------------------------------------------------
    /**
     * A 1.7 client (ViaRewind): ticks are predicted in {@link TickReader#legacyWorld}, the blocks and moves 1.7.10 has.
     */
    volatile boolean legacy;
    /**
     * The client's protocol. A 1.9+ client (ViaVersion) is predicted by its release's movement code ({@link
     * PlayerPhysics} version branches) in {@link TickReader#modernWorld}; PredictionA and the movement checks with a
     * version branch judge it (see {@link PredictionChecks#drain}).
     */
    volatile int protocol = Protocols.V1_8;
    /** The server's, which counts its falls. */
    volatile int serverProtocol = Protocols.V1_8;
    /**
     * The client skips idle ticks (1.9+ without the tick-end packet): its packets do not count its ticks, so the target
     * is run on by the clock ({@link TargetRun#project}).
     */
    volatile boolean skips;
    /** The connection's latency tracker, for {@link LatencyTracker#sentSequence} on the main thread. */
    volatile LatencyTracker latency;
    /** The connection's window, for what the main thread knows of it ({@link WindowState#closedByPortal}). */
    volatile WindowState window;
    volatile UUID uuid;
    volatile String name;
    volatile long pingNanos;

    // ---- main thread ------------------------------------------------------------------------------------------------
    final MovementPredictor predictor = new MovementPredictor();
    /** The tick being judged. */
    final ClientTick tick = new ClientTick();
    /** {@link PredictionChecks#drain}'s time. */
    long drainNanos;
    /**
     * The drained tick may have moved flying ({@link ClientFlight#mayFly}, the client's own {@code isFlying}): the
     * fall and KillAuraH skip it. Being allowed to fly is no exemption (a double-jump hub walks like any
     * other place); the checks that read the prediction judge flying ticks with the flight physics.
     */
    boolean mayFly;
    /** KillAuraH: this tick is within {@link TickWriter#FIGHT_TICKS} of an attack. */
    boolean fight;

    PredictionState(ViolationSink sink) {
        this.sink = sink;
        tick.depthStrider = -1;
    }
}
