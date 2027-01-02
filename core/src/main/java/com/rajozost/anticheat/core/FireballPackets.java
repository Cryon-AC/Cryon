package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.core.tracking.ObjectTypes;
import com.rajozost.anticheat.core.version.TickSpans;
import com.rajozost.anticheat.core.version.Translation;

/**
 * The server's packets about fireballs, for {@link Fireballs}: in blocks, and their motions as the client's release
 * reads them.
 */
final class FireballPackets {

    private final PlayerContext player;
    private final LatencyTracker latency;
    private final EntityUpdates world;
    private final Fireballs fireballs = new Fireballs();

    FireballPackets(PlayerContext player, LatencyTracker latency, EntityUpdates world) {
        this.player = player;
        this.latency = latency;
        this.world = world;
    }

    Fireballs flown() {
        return fireballs;
    }

    /** {@code S0E} of any type; {@code floor}: {@link TickSpans#skipClockFloor}. */
    void spawnObject(int entityId, int type, int fixedX, int fixedY, int fixedZ, int speedX, int speedY, int speedZ,
                     double floor) {
        if (ObjectTypes.isFireball(type)) {
            flies(entityId, type, fixedX / 32.0D, fixedY / 32.0D, fixedZ / 32.0D, speedX / 8000.0D, speedY / 8000.0D,
                    speedZ / 8000.0D, floor);
        }
    }

    /** {@link ConnectionEvents#serverSpawnFireball}; {@code floor}: {@link TickSpans#skipClockFloor}. */
    void spawn(long nanos, int entityId, int type, double x, double y, double z, double speedX, double speedY,
               double speedZ, double floor) {
        world.entitySpawned(entityId, nanos);
        world.others().onSpawn(entityId);
        flies(entityId, type, x, y, z, speedX, speedY, speedZ, floor);
    }

    private void flies(int entityId, int type, double x, double y, double z, double speedX, double speedY,
                       double speedZ, double floor) {
        Translation speed = player.translation();
        speed.velocity(speedX, speedY, speedZ);
        fireballs.onSpawn(entityId, type, x, y, z, speed.x(), speed.y(), speed.z(), latency.sentSequence(), floor);
    }

    /** {@code S12} in blocks per tick, or {@link ConnectionEvents#serverFireballMotion}. */
    void motion(int entityId, boolean power, double x, double y, double z) {
        if (!fireballs.any()) {
            return;
        }
        if (power) {
            fireballs.onPower(entityId, x, y, z, latency.sentSequence());
            return;
        }
        Translation motion = player.translation();
        motion.velocity(x, y, z);
        fireballs.onVelocity(entityId, motion.x(), motion.y(), motion.z(), latency.sentSequence());
    }

    /** {@code S15}, {@code S16} and {@code S17}, in 1/32 block. */
    void move(int entityId, int deltaX, int deltaY, int deltaZ) {
        if (fireballs.any()) {
            fireballs.onMove(entityId, deltaX / 32.0D, deltaY / 32.0D, deltaZ / 32.0D, latency.sentSequence());
        }
    }

    void rotation(int entityId) {
        if (fireballs.any()) {
            fireballs.onRotation(entityId, latency.sentSequence());
        }
    }

    /** {@code S18}. */
    void teleport(int entityId, int fixedX, int fixedY, int fixedZ) {
        if (fireballs.any()) {
            fireballs.onTeleport(entityId, fixedX / 32.0D, fixedY / 32.0D, fixedZ / 32.0D, true,
                    latency.sentSequence());
        }
    }
}
