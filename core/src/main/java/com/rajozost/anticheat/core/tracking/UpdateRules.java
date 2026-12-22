package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * How one client release applies the server's position updates to another entity it shows ({@link Protocols}, "Other
 * entities"; docs/CLIENT-1.9.md). Immutable and shared: one instance per combination of facts.
 */
final class UpdateRules {

    private static final UpdateRules[] SHARED = new UpdateRules[2048];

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
    /** {@link Protocols#snapShiftsTarget}. */
    final boolean snapShiftsTarget;
    /** {@link Protocols#keepsRestatedTarget}. */
    final boolean keepsRestatedTarget;
    /** {@link Protocols#teleportMayAddRotation}. */
    final boolean teleportMayAddRotation;
    /** {@link Protocols#steppedInterpolation}. */
    final boolean stepped;
    /** {@link Protocols#queuedInterpolation}. */
    final boolean queued;

    private UpdateRules(int protocol) {
        teleportLift = Protocols.teleportLift(protocol);
        nearTeleportStays = Protocols.nearTeleportStays(protocol);
        rotationOnly = Protocols.rotationOnly(protocol);
        lerpsByFraction = Protocols.lerpsByFraction(protocol);
        teleportSnapsFar = Protocols.teleportSnapsFar(protocol);
        snapShiftsTarget = Protocols.snapShiftsTarget(protocol);
        keepsRestatedTarget = Protocols.keepsRestatedTarget(protocol);
        teleportMayAddRotation = Protocols.teleportMayAddRotation(protocol);
        stepped = Protocols.steppedInterpolation(protocol);
        queued = Protocols.queuedInterpolation(protocol);
    }

    /** The rules of {@code protocol}; the same instance for every release with the same facts. */
    static UpdateRules of(int protocol) {
        int key = (Protocols.teleportLift(protocol) != 0.0D ? 1 : 0)
                | (Protocols.nearTeleportStays(protocol) ? 2 : 0)
                | Protocols.rotationOnly(protocol) << 2
                | (Protocols.lerpsByFraction(protocol) ? 16 : 0)
                | (Protocols.teleportSnapsFar(protocol) ? 32 : 0)
                | (Protocols.keepsRestatedTarget(protocol) ? 64 : 0)
                | (Protocols.teleportMayAddRotation(protocol) ? 128 : 0)
                | (Protocols.steppedInterpolation(protocol) ? 256 : 0)
                | (Protocols.queuedInterpolation(protocol) ? 512 : 0)
                | (Protocols.snapShiftsTarget(protocol) ? 1024 : 0);
        UpdateRules rules = SHARED[key];
        if (rules == null) {
            // A race only makes a second equal instance; both are immutable.
            rules = new UpdateRules(protocol);
            SHARED[key] = rules;
        }
        return rules;
    }
}
