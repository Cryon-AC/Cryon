package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.util.IntObjectMap;

/**
 * All other players one viewer's client knows about, keyed by entity id. Owned by the viewer's connection thread.
 */
public final class EntityTracker {

    private final IntObjectMap<TrackedPlayer> players = new IntObjectMap<>(64);
    /** The viewer gives sneaking players the crouching pose (1.14+, {@code Protocols.othersCrouch}). */
    private boolean poses;
    private final int[] removalScratch = new int[64];
    /** Where each entity's next generation of branches is built in turn. */
    private final TrackedPlayer.Generation generation;

    public EntityTracker() {
        this(new TrackedPlayer.Generation());
    }

    /**
     * A tracker that builds its entities' branches in {@code generation}, which other trackers ticked on the same
     * thread (never at the same time) may share.
     */
    public EntityTracker(TrackedPlayer.Generation generation) {
        this.generation = generation;
    }

    public TrackedPlayer get(int entityId) {
        return players.get(entityId);
    }

    public int size() {
        return players.size();
    }

    public void onSpawn(int entityId, int fixedX, int fixedY, int fixedZ, long seqBefore) {
        TrackedPlayer p = new TrackedPlayer(entityId, fixedX, fixedY, fixedZ, seqBefore);
        p.setPoses(poses);
        players.put(entityId, p);
    }

    /** Whether the viewer's client gives sneaking players the crouching pose; applies to every tracked player. */
    public void setPoses(boolean on) {
        poses = on;
        for (int slot = 0; slot < players.capacity(); slot++) {
            TrackedPlayer p = players.valueAt(slot);
            if (p != null) {
                p.setPoses(on);
            }
        }
    }

    /** A mob of a {@link MobSizes#tracked} type. */
    public void onSpawnMob(int entityId, int type, int fixedX, int fixedY, int fixedZ, long seqBefore) {
        players.put(entityId, new TrackedPlayer(entityId, type, fixedX, fixedY, fixedZ, seqBefore));
    }

    /** Forgets an entity at once (its id was taken by another spawn). */
    public void forget(int entityId) {
        players.remove(entityId);
    }

    /** Returns the entity, or null if it is not tracked. */
    public TrackedPlayer onRelativeMove(int entityId, int dx, int dy, int dz, long seqBefore) {
        TrackedPlayer p = players.get(entityId);
        if (p != null) {
            p.onRelativeMove(dx, dy, dz, seqBefore);
        }
        return p;
    }

    /** Returns the entity, or null if it is not tracked. */
    public TrackedPlayer onTeleport(int entityId, int fixedX, int fixedY, int fixedZ, long seqBefore) {
        TrackedPlayer p = players.get(entityId);
        if (p != null) {
            p.onTeleport(fixedX, fixedY, fixedZ, seqBefore);
        }
        return p;
    }

    public void onDestroy(int entityId, long seqBefore) {
        TrackedPlayer p = players.get(entityId);
        if (p != null) {
            p.onDestroy(seqBefore);
        }
    }

    /**
     * Every tracked entity goes with a respawn written after transaction {@code seqBefore}: each stays in the client's
     * possible view until that respawn is certainly processed, like a destroy (an earlier destroy keeps its own seq).
     */
    public void destroyAll(long seqBefore) {
        for (int slot = 0; slot < players.capacity(); slot++) {
            TrackedPlayer p = players.valueAt(slot);
            if (p != null && !p.destroyWritten()) {
                p.onDestroy(seqBefore);
            }
        }
    }

    /**
     * Horizontal distance beyond which an entity is tracked coarsely ({@link TrackedPlayer#tick(long, boolean)}): twice
     * the longest reach any check uses, so an entity walking, running or knocked into reach has spent at least ten exact
     * ticks shrinking its extra radius by a third each, to under 2 % of it, before any reader looks at it. Wall covers
     * shrink by the radius, so a coarse view only ever proves less (docs/PERFORMANCE.md).
     */
    public static final double COARSE_DISTANCE = 12.0D;

    /** Advances every tracked player by one client tick and forgets the ones the client has certainly removed. */
    public void tick(long ackedSeq) {
        tick(ackedSeq, Double.NaN, Double.NaN);
    }

    /**
     * As {@link #tick(long)}, with the viewer at ({@code viewerX}, {@code viewerZ}) (NaN: unknown, everything exact);
     * entities more than {@link #COARSE_DISTANCE} away horizontally are tracked coarsely.
     */
    public void tick(long ackedSeq, double viewerX, double viewerZ) {
        tick(ackedSeq, viewerX, viewerZ, false);
    }

    /**
     * As {@link #tick(long, double, double)} for a client that may or may not have ended a tick here: every branch is
     * kept both as it is and advanced ({@link TrackedPlayer}).
     */
    public void optionalTick(long ackedSeq, double viewerX, double viewerZ) {
        tick(ackedSeq, viewerX, viewerZ, true);
    }

    private void tick(long ackedSeq, double viewerX, double viewerZ, boolean optional) {
        double coarseSquared = COARSE_DISTANCE * COARSE_DISTANCE;
        int removals = 0;
        for (int slot = 0; slot < players.capacity(); slot++) {
            TrackedPlayer p = players.valueAt(slot);
            if (p == null) {
                continue;
            }
            if (p.removableAt(ackedSeq)) {
                if (removals < removalScratch.length) {
                    removalScratch[removals++] = p.entityId();
                }
                continue;
            }
            double dx = p.serverX() - viewerX;
            double dz = p.serverZ() - viewerZ;
            p.tick(ackedSeq, dx * dx + dz * dz > coarseSquared, generation, optional);
        }
        for (int i = 0; i < removals; i++) {
            players.remove(removalScratch[i]);
        }
        while (removals == removalScratch.length) {
            // More removals than the scratch holds (a mass despawn): sweep again until none is left.
            removals = 0;
            for (int slot = 0; slot < players.capacity() && removals < removalScratch.length; slot++) {
                TrackedPlayer p = players.valueAt(slot);
                if (p != null && p.removableAt(ackedSeq)) {
                    removalScratch[removals++] = p.entityId();
                }
            }
            for (int i = 0; i < removals; i++) {
                players.remove(removalScratch[i]);
            }
        }
    }

    /** Visits every tracked player, including ones whose removal the client has not acknowledged yet. */
    public void forEach(java.util.function.Consumer<TrackedPlayer> action) {
        for (int slot = 0; slot < players.capacity(); slot++) {
            TrackedPlayer p = players.valueAt(slot);
            if (p != null) {
                action.accept(p);
            }
        }
    }

    public void clear() {
        players.clear();
    }
}
