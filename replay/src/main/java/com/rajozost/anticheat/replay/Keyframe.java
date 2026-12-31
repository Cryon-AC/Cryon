package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.Arrays;

/** The start of a recording ({@link KeyframeRecords}): the state the client is in, as records a trace can start with. */
final class Keyframe {

    private static final int EFFECTS = 64;

    private final PlayerContext ctx;
    /** Writes what the platform adds, after the context's own records; null for nothing. */
    volatile ReplayRecorder.KeyframeExtra extra;
    /** {@link #writeView} scratch: min x, y, z, max x, y, z. */
    private final double[] viewScratch = new double[6];

    // State the context does not keep.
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

    Keyframe(PlayerContext ctx) {
        this.ctx = ctx;
    }

    void onRespawn() {
        Arrays.fill(effects, 0);
    }

    void onJoin() {
        Arrays.fill(effects, 0);
        borderSeen = false;
    }

    /** {@code level}: amplifier + 1, or 0 when it is removed. */
    void onEffect(int entityId, int effectId, int level) {
        if (entityId == ctx.selfEntityId() && effectId > 0 && effectId < EFFECTS) {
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
    void write(ConnectionEvents w, long now) {
        writeClient(w, now);
        ctx.self().write(w, now);
        if (ctx.hand().heldSlot() >= 0) {
            w.serverHeldItemChange(now, ctx.hand().heldSlot());
        }
        int self = ctx.selfEntityId();
        if (self != -1) {
            w.serverJoinGame(now, self);
            for (int id = 1; id < EFFECTS; id++) {
                if (effects[id] > 0) {
                    w.serverEntityEffect(now, self, id, effects[id] - 1);
                }
            }
            if (ctx.riding().riding(self)) {
                w.serverAttachEntity(now, self, 0);
            }
        }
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
        ReplayRecorder.KeyframeExtra more = extra;
        if (more != null) {
            more.write(w, now);
        }
        if (!Double.isNaN(speedBase)) {
            w.serverMovementSpeed(now, speedBase, speedUuidMost, speedUuidLeast, speedAmounts, speedOperations);
        }
        writeEntities(w, now);
        if (ctx.camera().cameraEntityId() != -1 && ctx.camera().cameraEntityId() != self) {
            w.serverCamera(now, ctx.camera().cameraEntityId());
        }
        w.serverGameMode(now, ctx.gameMode().applied());
        if (ctx.gameMode().latest() != ctx.gameMode().applied()) {
            w.serverGameMode(now, ctx.gameMode().latest());
        }
    }

    /** What the client is and what it reports. */
    private void writeClient(ConnectionEvents w, long now) {
        if (ctx.serverProtocol() != 47) {
            w.serverVersion(now, ctx.serverProtocol());
        }
        if (ctx.protocol() != 47) {
            w.clientVersion(now, ctx.protocol());
        }
        if (ctx.tickEndReported()) {
            w.clientTickEnd(now);
        }
        if (ctx.tickRate() != null) {
            w.serverTickRate(now, ctx.tickRate().rate(), ctx.tickRate().frozen());
        }
        if (ctx.viaSettingsReported()) {
            w.clientViaSettings(now, ctx.viaSettings());
        }
        if (ctx.keys().inputReported()) {
            w.clientInput(now, InputKeys.STATE | ctx.keys().inputKeys());
        }
        if (ctx.attackCharge().viaSpeed() > 0.0F) {
            w.serverViaAttackSpeed(now, ctx.attackCharge().viaSpeed());
        }
        if (ctx.selfFlagsReported()) {
            w.serverSelfFlags(now, -1);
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

    /**
     * What the client sees of the others. A modern server sends positions in blocks and tells the client its reach, scale
     * and pose.
     */
    private void writeEntities(ConnectionEvents w, long now) {
        boolean blocks = ctx.modernSelf() != null;
        if (blocks) {
            ctx.modernSelf().write(w, now, ctx.selfEntityId());
        }
        ctx.entities().forEach(p -> {
            p.writeSpawn(w, now, blocks);
            writeView(w, now, p);
            p.writeSize(w, now);
            if (ctx.riding().riding(p.entityId())) {
                w.serverAttachEntity(now, p.entityId(), 0);
            }
        });
        ctx.mobs().forEach(m -> {
            m.writeSpawn(w, now, blocks);
            writeView(w, now, m);
            if (ctx.riding().riding(m.entityId())) {
                w.serverAttachEntity(now, m.entityId(), 0);
            }
        });
        ctx.hangings().writeSpawns(w, now);
        ctx.bodies().write(w, now, ctx.entities());
    }

    /**
     * After an entity's spawn in a keyframe: the box the client may show it in, since the spawn carries only the server
     * position ({@code traceEntityView}).
     */
    private void writeView(ConnectionEvents w, long now, TrackedPlayer p) {
        double[] b = viewScratch;
        p.viewBounds(b);
        w.traceEntityView(now, p.entityId(), b[0], b[1], b[2], b[3], b[4], b[5]);
    }
}
