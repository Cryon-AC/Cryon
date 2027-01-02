package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.util.Arrays;

/** The start of a recording ({@link KeyframeRecords}): the state the client is in, as records a trace can start with. */
abstract class Keyframe {

    private static final int EFFECTS = 64;

    /** Writes what the platform adds, after the context's own records; null for nothing. */
    volatile KeyframeExtra extra;

    // What neither the player's context nor SeenState keeps.
    /** Per effect id of the player: amplifier + 1, or 0. */
    private final int[] effects = new int[EFFECTS];
    private boolean hasAbilities;
    private int abilityFlags;
    private float abilityFlySpeed;
    private float abilityWalkSpeed;
    private double speedBase = Double.NaN;
    private long[] speedUuidMost;
    private long[] speedUuidLeast;
    private double[] speedAmounts;
    private int[] speedOperations;
    /** The client's world border since the last INITIALIZE after a join (written again as one at a keyframe). */
    /** The vehicle the client moves itself, as {@code serverVehicle} last told it. */
    private int vehicle = -1;
    private int vehicleKind;
    private final float[] vehicleFacts = new float[5];
    private double vehicleGravity;

    private boolean borderSeen;
    private double borderCenterX;
    private double borderCenterZ;
    private double borderFrom;
    private double borderTo;
    private long borderMillis;
    private long borderNanos;
    private int borderSize;

    void onRespawn() {
        Arrays.fill(effects, 0);
    }

    void onJoin() {
        Arrays.fill(effects, 0);
        borderSeen = false;
    }

    /** {@code level}: amplifier + 1, or 0 when it is removed. */
    void onEffect(int entityId, int effectId, int level) {
        if (entityId == self() && effectId > 0 && effectId < EFFECTS) {
            effects[effectId] = level;
        }
    }

    void onVehicle(int entityId, int kind, float width, float height, float speed, float step, float jump, double gravity) {
        vehicle = entityId;
        vehicleKind = kind;
        vehicleFacts[0] = width;
        vehicleFacts[1] = height;
        vehicleFacts[2] = speed;
        vehicleFacts[3] = step;
        vehicleFacts[4] = jump;
        vehicleGravity = gravity;
    }

    void onAbilities(int flags, float flySpeed, float walkSpeed) {
        hasAbilities = true;
        abilityFlags = flags;
        abilityFlySpeed = flySpeed;
        abilityWalkSpeed = walkSpeed;
    }

    void onMovementSpeed(double base, long[] uuidMost, long[] uuidLeast, double[] amounts, int[] operations) {
        speedBase = base;
        speedUuidMost = uuidMost.clone();
        speedUuidLeast = uuidLeast.clone();
        speedAmounts = amounts.clone();
        speedOperations = operations.clone();
    }

    void onWorldBorder(long nanos, int action, double centerX, double centerZ, double oldDiameter, double newDiameter,
                       long lerpMillis, int worldSize) {
        if (action == 2 || action == 3) {
            borderCenterX = centerX;
            borderCenterZ = centerZ;
        }
        if (action == 3) {
            borderSeen = true;
            borderSize = worldSize;
        }
        if (action != 2) {
            borderFrom = action == 0 ? newDiameter : oldDiameter;
            borderTo = newDiameter;
            borderMillis = action == 0 ? 0L : lerpMillis;
            borderNanos = nanos;
        }
    }

    /** The records a trace started now needs to know the state the client is in (see {@code Diagnostics}). */
    abstract void write(ConnectionEvents w, long now);

    /** The player's own entity id, -1 before its join. */
    abstract int self();

    final void writeEffects(ConnectionEvents w, long now) {
        for (int id = 1; id < EFFECTS; id++) {
            if (effects[id] > 0) {
                w.serverEntityEffect(now, self(), id, effects[id] - 1);
            }
        }
    }

    /** The border, the vehicle, the abilities and the speed, with what the platform adds. */
    final void writeKept(ConnectionEvents w, long now) {
        if (borderSeen) {
            writeBorder(w, now);
        }
        if (vehicle != -1) {
            w.serverVehicle(now, vehicle, vehicleKind, vehicleFacts[0], vehicleFacts[1], vehicleFacts[2], vehicleFacts[3],
                    vehicleFacts[4], vehicleGravity);
        }
        if (hasAbilities) {
            w.serverAbilities(now, abilityFlags, abilityFlySpeed, abilityWalkSpeed);
        }
        KeyframeExtra more = extra;
        if (more != null) {
            more.write(w, now);
        }
        if (!Double.isNaN(speedBase)) {
            w.serverMovementSpeed(now, speedBase, speedUuidMost, speedUuidLeast, speedAmounts, speedOperations);
        }
    }

    /** The border as it stands now: what is left of a lerp from the size it has reached. */
    private void writeBorder(ConnectionEvents w, long now) {
        long elapsed = (now - borderNanos) / 1_000_000L;
        boolean lerping = borderMillis > 0L && elapsed < borderMillis;
        double size = lerping
                ? borderFrom + (borderTo - borderFrom) * ((double) elapsed / (double) borderMillis) : borderTo;
        w.serverWorldBorder(now, 3, borderCenterX, borderCenterZ, size, borderTo,
                lerping ? borderMillis - elapsed : 0L, borderSize);
    }
}
