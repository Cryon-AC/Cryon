package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.Boats;
import com.rajozost.anticheat.core.tracking.Bodies;
import com.rajozost.anticheat.core.tracking.EntityTracker;
import com.rajozost.anticheat.core.tracking.Fireballs;
import com.rajozost.anticheat.core.tracking.Generation;
import com.rajozost.anticheat.core.tracking.Hangings;
import com.rajozost.anticheat.core.tracking.MobHulls;
import com.rajozost.anticheat.core.tracking.MobSizes;
import com.rajozost.anticheat.core.tracking.ObjectTypes;
import com.rajozost.anticheat.core.tracking.OtherTargets;
import com.rajozost.anticheat.core.tracking.RidingTracker;
import com.rajozost.anticheat.core.tracking.Shields;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * What the server tells a client about other entities: players ({@link #entities}), mobs with the full model or as a
 * box ({@link MobHulls}), end crystals and fireballs, and clicks on entities the client cannot have.
 */
final class EntityUpdates {

    /** Most mobs given the full model at once per viewer; spawns beyond it are kept as a box ({@link MobHulls}). */
    static final int MAX_MOBS = 96;
    /** Mobs beyond {@link #MAX_MOBS} kept as a box each; beyond this, the rest of a mob farm is not judged. */
    static final int MAX_MOB_HULLS = 1024;

    private final PlayerContext player;
    private final LatencyTracker latency;
    private final ContextListeners listeners;
    /** Both trackers are ticked one after the other on the connection thread, so they build branches in one place. */
    private final Generation branchScratch = new Generation();
    private final EntityTracker entities = new EntityTracker(branchScratch);
    /** Players only this client is shown ({@link PlayerContext#decoys}). */
    private final EntityTracker decoys = new EntityTracker(branchScratch);
    /** Mobs of a {@link MobSizes#tracked} type, for Reach/Hitbox on mobs (players stay in {@link #entities}). */
    private final EntityTracker mobs = new EntityTracker(branchScratch);
    /** Mobs of a tracked type beyond {@link #MAX_MOBS}: the box of their server positions only (ReachB). */
    private final MobHulls mobHulls = new MobHulls(MAX_MOB_HULLS);
    /** What else the client can hit; ids only. */
    private final OtherTargets others = new OtherTargets();
    /** Fireballs as the client moves them (AntiFireball); empty storage until one is spawned. */
    private final FireballPackets fireballPackets;
    /** The boats of a 1.8 client, which its player cannot move through (PredictionA). */
    private final Boats boats = new Boats();
    private boolean followsBoats = true;
    /** A modern server's: whom the client's own player may be pushed or stopped by (PredictionA). */
    private final Bodies bodies = new Bodies();
    /** Paintings and item frames. */
    private final Hangings hangings = new Hangings();
    /** A modern server's: who has a shield up. */
    private final Shields shields = new Shields();
    private final RidingTracker riding = new RidingTracker();
    private final RemovedEntities removed = new RemovedEntities();
    /** Clicks of a 1.9+ client on entities it was never sent (crystal auras that guess the next entity id). */
    private final UnspawnedTargets unspawned = new UnspawnedTargets();
    private final double[] dismountScratch = new double[6];
    /** What a trace or replay segment starts with. */
    private final SnapshotView snapshot = new SnapshotView();

    EntityUpdates(PlayerContext player, LatencyTracker latency, ContextListeners listeners) {
        this.player = player;
        this.latency = latency;
        this.listeners = listeners;
        this.fireballPackets = new FireballPackets(player, latency, this);
    }

    // ---- spawns ------------------------------------------------------------------------------------------------

    void spawnPlayer(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
        mobs.forget(entityId);
        mobHulls.forget(entityId);
        entities.onSpawn(entityId, fixedX, fixedY, fixedZ, latency.sentSequence());
        snapshot.spawned(entities.get(entityId), nanos);
        entitySpawned(entityId, nanos);
    }

    /** {@link ConnectionEvents#serverEntitySpawn}, on a modern server. */
    void spawnModern(long nanos, int entityId, int type, double x, double y, double z) {
        entitySpawned(entityId, nanos);
        if (type >= ConnectionEvents.SPAWN_OTHER) {
            others.onSpawnMob(entityId, type - ConnectionEvents.SPAWN_OTHER);
            return;
        }
        if (type == ConnectionEvents.SPAWN_END_CRYSTAL) {
            int fixedX = (int) Math.floor(x * 32.0D);
            int fixedY = (int) Math.floor(y * 32.0D);
            int fixedZ = (int) Math.floor(z * 32.0D);
            if (fixedX == x * 32.0D && fixedY == y * 32.0D && fixedZ == z * 32.0D) {
                // A placed one stands in the middle of its block; one off the 1/32 grid is a command's or a plugin's.
                spawnCrystal(nanos, entityId, fixedX, fixedY, fixedZ);
            }
            return;
        }
        if (type != -1) {
            // The mobs of a modern server are in Bodies: other boxes than MobSizes.
            return;
        }
        entities.onSpawnAt(entityId, x, y, z, latency.sentSequence());
        bodies.put(entityId, true, x, y, z, PlayerPhysics.HALF_WIDTH, PlayerPhysics.HEIGHT, latency.sentSequence());
        snapshot.spawned(entities.get(entityId), nanos);
    }

    void spawnMob(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ) {
        mobs.forget(entityId);
        mobHulls.forget(entityId);
        entitySpawned(entityId, nanos);
        boolean slime = MobSizes.slime(type);
        if (!slime && !MobSizes.tracked(type, player.protocol())) {
            others.onSpawnMob(entityId, type);
            return;
        }
        if (mobs.size() >= MAX_MOBS) {
            if (slime || Protocols.legacy(player.protocol())) {
                // A hull has its type's box around the server's positions; a 1.7 client moves mobs beyond them.
                others.onSpawnMob(entityId, type);
                return;
            }
            mobHulls.onSpawn(entityId, type, fixedX, fixedY, fixedZ, latency.sentSequence(), latency.ackedSequence());
            return;
        }
        mobs.onSpawnMob(entityId, type, fixedX, fixedY, fixedZ, latency.sentSequence());
        if (!slime) {
            snapshot.spawned(mobs.get(entityId), nanos);
        }
    }

    /** {@link ConnectionEvents#serverSlimeSize}. */
    void slimeSize(long nanos, int entityId, int size) {
        snapshot.spawned(mobs.onSlimeSize(entityId, size, latency.sentSequence()), nanos);
    }

    /** {@code S0E}; {@code floor}: {@link TickSpans#skipClockFloor}. */
    void spawnObject(long nanos, int entityId, int type, int fixedX, int fixedY, int fixedZ, int speedX, int speedY,
                     int speedZ, double floor) {
        if (type == ConnectionEvents.OBJECT_ENDER_CRYSTAL && Protocols.newerThan18(player.protocol())) {
            spawnCrystal(nanos, entityId, fixedX, fixedY, fixedZ);
            return;
        }
        entitySpawned(entityId, nanos);
        if (ObjectTypes.isPicked(type)) {
            others.onSpawn(entityId);
        }
        if (type == Boats.TYPE && followsBoats) {
            boats.onSpawn(entityId, fixedX, fixedY, fixedZ, latency.sentSequence());
        }
        fireballPackets.spawnObject(entityId, type, fixedX, fixedY, fixedZ, speedX, speedY, speedZ, floor);
    }

    /** {@link ConnectionEvents#serverSpawnHanging}. */
    void spawnHanging(long nanos, int entityId, int width, int height, int x, int y, int z, int facing) {
        entitySpawned(entityId, nanos);
        others.onSpawn(entityId);
        hangings.onSpawn(entityId, width, height, x, y, z, facing, latency.sentSequence(), latency.ackedSequence());
    }

    /** A box that stands still, for Reach/Hitbox as a mob's; forgotten when a plugin moves it ({@link #mobMoved}). */
    private void spawnCrystal(long nanos, int entityId, int fixedX, int fixedY, int fixedZ) {
        spawnMob(nanos, entityId, MobSizes.ENDER_CRYSTAL, fixedX, fixedY, fixedZ);
        listeners.onCrystalSpawn(entityId, fixedX, fixedY, fixedZ);
    }

    /** A spawn of {@code id} is being written, of any kind: a plugin may show a player it removed as a mob. */
    void entitySpawned(int id, long nanos) {
        if (!removed.isEmpty()) {
            removed.remove(id);
        }
        if (unspawned.spawned(id, latency.sentSequence())) {
            listeners.onUnspawnedTarget(id, false, nanos);
        }
    }

    // ---- moves -------------------------------------------------------------------------------------------------

    void delta(long nanos, int entityId, int deltaX, int deltaY, int deltaZ) {
        fireballPackets.flown().onDelta(entityId, deltaX, deltaY, deltaZ, latency.sentSequence());
        bodies.moved(entityId, deltaX, deltaY, deltaZ, latency.sentSequence());
        if (entities.onDelta(entityId, deltaX, deltaY, deltaZ, latency.sentSequence()) != null) {
            listeners.onEntityMove(entityId, latency.sentSequence(), nanos);
        }
    }

    void position(long nanos, int entityId, double x, double y, double z, boolean base) {
        fireballPackets.flown().onTeleport(entityId, x, y, z, base, latency.sentSequence());
        bodies.placed(entityId, x, y, z, base, latency.sentSequence());
        riding.placed(entityId, latency.sentSequence());
        if (entities.onPosition(entityId, x, y, z, base, latency.sentSequence()) != null) {
            listeners.onEntityMove(entityId, latency.sentSequence(), nanos);
        }
    }

    void relativeMove(long nanos, int entityId, int deltaX, int deltaY, int deltaZ, boolean onGround) {
        boats.onMove(entityId, deltaX, deltaY, deltaZ, onGround, latency.sentSequence());
        fireballPackets.move(entityId, deltaX, deltaY, deltaZ);
        hangings.onMove(entityId, deltaX, deltaY, deltaZ);
        TrackedPlayer moved = entities.onRelativeMove(entityId, deltaX, deltaY, deltaZ, latency.sentSequence());
        if (mobHulls.size() > 0) {
            promoteMob(entityId);
            mobHulls.onRelativeMove(entityId, deltaX, deltaY, deltaZ);
        }
        mobMoved(mobs.onRelativeMove(entityId, deltaX, deltaY, deltaZ, latency.sentSequence()), onGround);
        if (moved != null) {
            listeners.onEntityMove(entityId, latency.sentSequence(), nanos);
        }
    }

    void rotation(long nanos, int entityId, boolean onGround) {
        boats.onMove(entityId, 0, 0, 0, onGround, latency.sentSequence());
        fireballPackets.rotation(entityId);
        hangings.onMove(entityId, 0, 0, 0);
        TrackedPlayer turned = entities.onRotation(entityId, latency.sentSequence());
        if (mobHulls.size() > 0) {
            promoteMob(entityId);
            mobHulls.onRelativeMove(entityId, 0, 0, 0);
        }
        TrackedPlayer mob = mobs.onRotation(entityId, latency.sentSequence());
        if (mob != null) {
            mob.onGround(onGround, latency.sentSequence());
        }
        if (turned != null) {
            listeners.onEntityMove(entityId, latency.sentSequence(), nanos);
        }
    }

    void teleport(long nanos, int entityId, int fixedX, int fixedY, int fixedZ, boolean onGround) {
        boats.onTeleport(entityId, fixedX, fixedY, fixedZ, onGround, latency.sentSequence());
        fireballPackets.teleport(entityId, fixedX, fixedY, fixedZ);
        riding.placed(entityId, latency.sentSequence());
        hangings.onTeleport(entityId, fixedX, fixedY, fixedZ);
        TrackedPlayer moved = entities.onTeleport(entityId, fixedX, fixedY, fixedZ, latency.sentSequence());
        if (mobHulls.size() > 0) {
            promoteMob(entityId);
            mobHulls.onTeleport(entityId, fixedX, fixedY, fixedZ);
        }
        mobMoved(mobs.onTeleport(entityId, fixedX, fixedY, fixedZ, latency.sentSequence()), onGround);
        if (moved != null) {
            listeners.onEntityMove(entityId, latency.sentSequence(), nanos);
        }
    }

    /** End crystals have no interpolation model: the server never moves one, so one a plugin moves is not judged. */
    private void mobMoved(TrackedPlayer mob, boolean onGround) {
        if (mob != null) {
            mob.onGround(onGround, latency.sentSequence());
        }
        if (mob != null && mob.mobType() == MobSizes.ENDER_CRYSTAL) {
            mobs.forget(mob.entityId());
        }
    }

    /**
     * A mob kept as a box ({@link MobHulls}) gets the full model once it has room, at its server position with its box
     * as the hull (its client position is somewhere in it), before its next update is queued.
     */
    private void promoteMob(int entityId) {
        MobHulls.Hull h = mobHulls.get(entityId);
        if (h == null || mobs.size() >= MAX_MOBS || h.destroyWritten()) {
            return;
        }
        mobs.onSpawnMob(entityId, h.type, h.serverX(), h.serverY(), h.serverZ(), h.spawnSeq);
        TrackedPlayer mob = mobs.get(entityId);
        h.positionBox(dismountScratch);
        mob.seatWithin(dismountScratch);
        mobHulls.forget(entityId);
    }

    // ---- removal and riding ------------------------------------------------------------------------------------

    void destroy(int entityId) {
        long seq = latency.sentSequence();
        TrackedPlayer gone = entities.get(entityId);
        if (gone != null) {
            removed.add(entityId, seq);
            gone.onDestroy(seq);
            shields.set(entityId, false, seq);
        }
        if (!listeners.crystal.isEmpty()) {
            crystalDestroyed(entityId, seq);
        }
        mobs.onDestroy(entityId, seq);
        mobHulls.onDestroy(entityId, seq);
        fireballPackets.flown().onDestroy(entityId, seq);
        boats.onDestroy(entityId, seq);
        hangings.onDestroy(entityId, seq);
        others.onDestroy(entityId, seq);
        bodies.destroyed(entityId, seq);
        unspawned.destroyed(entityId);
    }

    private void crystalDestroyed(int entityId, long seq) {
        TrackedPlayer mob = mobs.get(entityId);
        if (mob == null || mob.mobType() != MobSizes.ENDER_CRYSTAL) {
            return;
        }
        removed.add(entityId, seq);
        listeners.onCrystalDestroy(entityId);
    }

    /**
     * A new world: the client keeps its old one and its player entity until it processes the S07, so attacks in flight
     * resolve against the entities as it saw them.
     */
    void destroyAll() {
        fireballPackets.flown().clear();
        boats.clear();
        hangings.clear();
        others.clear();
        shields.clear();
        entities.destroyAll(latency.sentSequence());
        mobs.destroyAll(latency.sentSequence());
        decoys.destroyAll(latency.sentSequence());
        mobHulls.destroyAll(latency.sentSequence());
        bodies.newWorld(latency.sentSequence());
        riding.clear();
    }

    /** {@code S1B}; {@code vehicleId} -1 when it only gets off. */
    void attach(int entityId, int vehicleId, RidingReach seats) {
        int from = riding.vehicle(entityId);
        boats.onAttach(from, vehicleId, entityId == player.selfEntityId(), latency.sentSequence());
        riding.onAttach(entityId, vehicleId, latency.sentSequence(), player.pickAcked());
        bodies.rides(entityId, vehicleId, latency.sentSequence());
        if (entityId == player.selfEntityId()) {
            bodies.left(from, latency.sentSequence());
        }
        if (vehicleId != -1 || from == -1) {
            return;
        }
        // The client puts it on top of its vehicle (Entity.mountEntity(null)): there or at its old place until it moves.
        TrackedPlayer rider = trackedEntity(entityId);
        if (rider != null && seats.dismountBox(from, dismountScratch)) {
            rider.seatWithin(dismountScratch);
        } else if (rider != null) {
            // A boat, a minecart, a seat of armor stands: no model of where it is.
            riding.unplace(entityId);
            rider.onPutOff();
        } else if (entityId == player.selfEntityId()) {
            // The player says where it is in its next tick; its last position is from before the ride.
            riding.unplace(entityId);
        }
    }

    /** The full model of a player or mob, or null. */
    TrackedPlayer trackedEntity(int entityId) {
        TrackedPlayer player = entities.get(entityId);
        return player != null ? player : mobs.get(entityId);
    }

    // ---- clicks on entities ------------------------------------------------------------------------------------

    void removedTarget(int id, boolean attack, long nanos) {
        if (Protocols.newerThan18(player.protocol()) && unspawned.clicked(id, latency.ackedSequence())) {
            listeners.onUnspawnedTarget(id, true, nanos);
        }
        if (!removed.isEmpty() && removed.certainlyRemoved(id, player.pickAcked())) {
            listeners.onRemovedTarget(id, attack, nanos);
        }
    }

    // ---- ticks -------------------------------------------------------------------------------------------------

    private double viewerX() {
        SelfState self = player.self();
        return self.hasPosition() ? self.x() : Double.NaN;
    }

    private double viewerZ() {
        SelfState self = player.self();
        return self.hasPosition() ? self.z() : Double.NaN;
    }

    /** The client's tick, with {@code fresh} ({@link HeldAnswers#freshSeqAtTick}) the oldest update it must show. */
    void tick(long fresh) {
        entities.tick(latency.ackedSequence(), viewerX(), viewerZ(), fresh);
        mobs.tick(latency.ackedSequence(), viewerX(), viewerZ(), fresh);
        tickOthers();
    }

    /** The client's tick, on a line where nothing tells how fresh its view must be. */
    void tick() {
        entities.tick(latency.ackedSequence(), viewerX(), viewerZ());
        mobs.tick(latency.ackedSequence(), viewerX(), viewerZ());
        tickOthers();
    }

    private void tickOthers() {
        shields.tick(latency.ackedSequence());
        bodies.tick(latency.ackedSequence());
        if (decoys.size() > 0) {
            decoys.tick(latency.ackedSequence(), viewerX(), viewerZ());
        }
    }

    /** The packet may have ended a tick or not. */
    void optionalTick() {
        entities.optionalTick(latency.ackedSequence(), viewerX(), viewerZ());
        mobs.optionalTick(latency.ackedSequence(), viewerX(), viewerZ());
        decoys.optionalTick(latency.ackedSequence(), viewerX(), viewerZ());
    }

    /** As above, for a client whose ticks are held to a skip clock. */
    void optionalTick(double allowance) {
        entities.optionalTick(latency.ackedSequence(), viewerX(), viewerZ(), allowance);
        mobs.optionalTick(latency.ackedSequence(), viewerX(), viewerZ(), allowance);
        decoys.optionalTick(latency.ackedSequence(), viewerX(), viewerZ(), allowance);
    }

    void skippedTicks(long from, long acked, int count, double allowance) {
        double viewerX = viewerX();
        double viewerZ = viewerZ();
        entities.skippedTicks(from, acked, count, allowance, viewerX, viewerZ);
        mobs.skippedTicks(from, acked, count, allowance, viewerX, viewerZ);
        decoys.skippedTicks(from, acked, count, allowance, viewerX, viewerZ);
    }

    void hiddenTicks(long from, long acked, int count) {
        double viewerX = viewerX();
        double viewerZ = viewerZ();
        entities.hiddenTicks(from, acked, count, viewerX, viewerZ);
        mobs.hiddenTicks(from, acked, count, viewerX, viewerZ);
        decoys.hiddenTicks(from, acked, count, viewerX, viewerZ);
    }

    void settleClock(double now, double floor) {
        fireballPackets.flown().settleClock(now, floor);
        entities.settleClock(now, floor);
        mobs.settleClock(now, floor);
        decoys.settleClock(now, floor);
    }

    // ---- parts -------------------------------------------------------------------------------------------------

    void setVersion(int protocol, int serverProtocol) {
        // A modern server sends the pose itself (serverEntityPose).
        boolean flagPoses = serverProtocol == Protocols.V1_8;
        entities.setSneakBoxes(flagPoses && Protocols.othersCrouch(protocol),
                flagPoses && Protocols.othersShrink(protocol));
        entities.setVersion(protocol, serverProtocol);
        decoys.setSneakBoxes(flagPoses && Protocols.othersCrouch(protocol),
                flagPoses && Protocols.othersShrink(protocol));
        decoys.setVersion(protocol, serverProtocol);
        mobs.setVersion(protocol, serverProtocol);
        fireballPackets.flown().setVersion(protocol, serverProtocol);
        followsBoats = protocol == Protocols.V1_8;
        if (!followsBoats) {
            boats.clear();
        }
        hangings.setVersion(protocol, serverProtocol);
    }

    EntityTracker entities() {
        return entities;
    }

    EntityTracker decoys() {
        return decoys;
    }

    EntityTracker mobs() {
        return mobs;
    }

    MobHulls mobHulls() {
        return mobHulls;
    }

    SnapshotView snapshot() {
        return snapshot;
    }

    OtherTargets others() {
        return others;
    }

    Fireballs fireballs() {
        return fireballPackets.flown();
    }

    FireballPackets fireballPackets() {
        return fireballPackets;
    }

    Boats boats() {
        return boats;
    }

    Bodies bodies() {
        return bodies;
    }

    Hangings hangings() {
        return hangings;
    }

    Shields shields() {
        return shields;
    }

    RidingTracker riding() {
        return riding;
    }

    UnspawnedTargets unspawned() {
        return unspawned;
    }
}
