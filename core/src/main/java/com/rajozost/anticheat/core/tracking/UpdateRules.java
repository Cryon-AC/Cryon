package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * How one client release applies the server's position updates to another entity it shows ({@link Protocols}, "Other
 * entities"; docs/CLIENT-1.9.md). Immutable and shared: one instance per combination of facts.
 */
final class UpdateRules {

    private static final UpdateRules[] SHARED = new UpdateRules[16384];

    /** 1.8.9, and every client whose version is not known (yet). */
    static final UpdateRules V1_8 = of(Protocols.V1_8);

    /** Added to a teleport's target height ({@link Protocols#teleportLift}). */
    final double teleportLift;
    /** {@link Protocols#nearTeleportStays}. */
    final boolean nearTeleportStays;
    /** {@link Protocols#rotationOnly}: {@code ROTATION_TO_SERVER}, {@code ROTATION_STOPS} or {@code ROTATION_TO_TARGET}. */
    final int rotationOnly;
    /** {@link Protocols#lerpsByFraction}. */
    final boolean lerpsByFraction;
    /** {@link Protocols#teleportSnapsFar}. */
    final boolean teleportSnapsFar;
    /** {@link Protocols#keepsRestatedTarget}. */
    final boolean keepsRestatedTarget;
    /** {@link Protocols#teleportMayAddRotation}. */
    final boolean teleportMayAddRotation;
    /** {@link Protocols#steppedInterpolation}. */
    final boolean stepped;
    /** Whether updates queue up as steps: {@link Protocols#queuedInterpolation}, or {@link #weighted}. */
    final boolean queued;
    /** 26.4+ on a server that states steps ({@link Protocols#statesSteps}): as {@link WeightRows} walks them. */
    final boolean weighted;
    /** {@link Protocols#statesSteps}, for a viewer that queues them: a move without ticks is a step of its interval. */
    final boolean statedSteps;
    /** {@link Protocols#deltaBase}, on a server that sends moves in 1/4096 blocks. */
    final int deltaBase;

    private UpdateRules(int protocol, int serverProtocol) {
        teleportLift = Protocols.teleportLift(protocol);
        nearTeleportStays = Protocols.nearTeleportStays(protocol);
        rotationOnly = Protocols.rotationOnly(protocol);
        lerpsByFraction = Protocols.lerpsByFraction(protocol);
        teleportSnapsFar = Protocols.teleportSnapsFar(protocol);
        keepsRestatedTarget = Protocols.keepsRestatedTarget(protocol);
        teleportMayAddRotation = teleportMayAddRotation(protocol, serverProtocol);
        stepped = Protocols.steppedInterpolation(protocol);
        weighted = weighted(protocol, serverProtocol);
        queued = Protocols.queuedInterpolation(protocol) || weighted;
        statedSteps = queued && Protocols.statesSteps(serverProtocol);
        deltaBase = deltaBase(protocol, serverProtocol);
    }

    /** Only ViaVersion adds one, which translates for a client newer than the server. */
    private static boolean teleportMayAddRotation(int protocol, int serverProtocol) {
        return serverProtocol == Protocols.V1_8 && Protocols.teleportMayAddRotation(protocol);
    }

    private static int deltaBase(int protocol, int serverProtocol) {
        return serverProtocol == Protocols.V1_8 ? Protocols.BASE_NEAREST : Protocols.deltaBase(protocol);
    }

    private static boolean weighted(int protocol, int serverProtocol) {
        return Protocols.steppedInterpolation(protocol) && Protocols.statesSteps(serverProtocol);
    }

    /** The rules of {@code protocol} on a 1.8.8 server. */
    static UpdateRules of(int protocol) {
        return of(protocol, Protocols.V1_8);
    }

    /** The rules of {@code protocol} on such a server; the same instance for every release with the same facts. */
    static UpdateRules of(int protocol, int serverProtocol) {
        int key = (Protocols.teleportLift(protocol) != 0.0D ? 1 : 0)
                | (Protocols.nearTeleportStays(protocol) ? 2 : 0)
                | Protocols.rotationOnly(protocol) << 2
                | (Protocols.lerpsByFraction(protocol) ? 16 : 0)
                | (Protocols.teleportSnapsFar(protocol) ? 32 : 0)
                | (Protocols.keepsRestatedTarget(protocol) ? 64 : 0)
                | (teleportMayAddRotation(protocol, serverProtocol) ? 128 : 0)
                | (Protocols.steppedInterpolation(protocol) ? 256 : 0)
                | (Protocols.queuedInterpolation(protocol) ? 512 : 0)
                | (Protocols.queuedInterpolation(protocol) && Protocols.statesSteps(serverProtocol) ? 1024 : 0)
                | (weighted(protocol, serverProtocol) ? 2048 : 0)
                | deltaBase(protocol, serverProtocol) << 12; // 2 bits: BASE_WHOLE to BASE_REWOUND
        UpdateRules rules = SHARED[key];
        if (rules == null) {
            // A race only makes a second equal instance; both are immutable.
            rules = new UpdateRules(protocol, serverProtocol);
            SHARED[key] = rules;
        }
        return rules;
    }
}
