package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.util.IntObjectMap;

/**
 * Mobs of a tracked type ({@link MobSizes}) spawned while the full model ({@link EntityTracker}, capped per player) was
 * full. Each keeps only the box of every server position it was sent at (spawn, moves, teleports): a tracked type's
 * client position only ever moves towards the latest of them (interpolation, no motion of its own), so it stays in that
 * box, and ReachB can judge hits on it (review 2026-12-21: they were allowed unjudged). About 70 bytes each, bounded;
 * removed mobs are forgotten in batches once the client has them gone. A mob gets the full model back with its box once
 * the model has room ({@link TrackedPlayer#seatWithin}).
 */
public final class MobHulls {

    /** One mob outside the full model. */
    public static final class Hull {
        public final int type;
        public final long spawnSeq;
        int serverX;
        int serverY;
        int serverZ;
        int minX;
        int minY;
        int minZ;
        int maxX;
        int maxY;
        int maxZ;
        long destroySeq = -1;

        Hull(int type, int x, int y, int z, long spawnSeq) {
            this.type = type;
            this.spawnSeq = spawnSeq;
            serverX = x;
            serverY = y;
            serverZ = z;
            minX = maxX = x;
            minY = maxY = y;
            minZ = maxZ = z;
        }

        private void at(int x, int y, int z) {
            serverX = x;
            serverY = y;
            serverZ = z;
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
        }

        /** True once a destroy (or respawn) was written for it. */
        public boolean destroyWritten() {
            return destroySeq >= 0;
        }

        /** True once the client has certainly processed the spawn. */
        public boolean spawnedOnClient(long ackedSeq) {
            return ackedSeq > spawnSeq;
        }

        public int serverX() {
            return serverX;
        }

        public int serverY() {
            return serverY;
        }

        public int serverZ() {
            return serverZ;
        }

        /** The box of every position (min x, y, z, max x, y, z) the client can show the mob at, in {@code out}. */
        public void positionBox(double[] out) {
            out[0] = minX / 32.0D;
            out[1] = minY / 32.0D;
            out[2] = minZ / 32.0D;
            out[3] = maxX / 32.0D;
            out[4] = maxY / 32.0D;
            out[5] = maxZ / 32.0D;
        }
    }

    /** Removed mobs kept before a purge pays for itself (a purge scans every slot). */
    private static final int PURGE_BATCH = 64;

    private final int capacity;
    private final IntObjectMap<Hull> hulls = new IntObjectMap<>(16);
    /** Mobs with a destroy written and not yet purged. */
    private int destroyed;

    public MobHulls(int capacity) {
        this.capacity = capacity;
    }

    /** A mob of a tracked type the full model has no room for, spawned after transaction {@code seqBefore}. */
    public void onSpawn(int entityId, int type, int x, int y, int z, long seqBefore, long ackedSeq) {
        forget(entityId);
        if (hulls.size() >= capacity || destroyed >= PURGE_BATCH && destroyed * 2 >= hulls.size()) {
            purge(ackedSeq);
            if (hulls.size() >= capacity) {
                return;
            }
        }
        hulls.put(entityId, new Hull(type, x, y, z, seqBefore));
    }

    /** The mob's hull, or null if it has none. */
    public Hull get(int entityId) {
        return hulls.get(entityId);
    }

    public void onRelativeMove(int entityId, int dx, int dy, int dz) {
        Hull h = hulls.get(entityId);
        if (h != null) {
            h.at(h.serverX + dx, h.serverY + dy, h.serverZ + dz);
        }
    }

    public void onTeleport(int entityId, int x, int y, int z) {
        Hull h = hulls.get(entityId);
        if (h != null) {
            h.at(x, y, z);
        }
    }

    /** Destroyed after transaction {@code seqBefore}: the client may show it until it processed that. */
    public void onDestroy(int entityId, long seqBefore) {
        Hull h = hulls.get(entityId);
        if (h != null && h.destroySeq < 0) {
            h.destroySeq = seqBefore;
            destroyed++;
        }
    }

    /** Every mob goes with a respawn written after transaction {@code seqBefore} (see {@link EntityTracker#destroyAll}). */
    public void destroyAll(long seqBefore) {
        for (int slot = 0; slot < hulls.capacity(); slot++) {
            Hull h = hulls.valueAt(slot);
            if (h != null && h.destroySeq < 0) {
                h.destroySeq = seqBefore;
                destroyed++;
            }
        }
    }

    /** Forgets the mob (its id was taken, or it moved into the full model). */
    public void forget(int entityId) {
        Hull h = hulls.remove(entityId);
        if (h != null && h.destroySeq >= 0) {
            destroyed--;
        }
    }

    public int size() {
        return hulls.size();
    }

    public void clear() {
        hulls.clear();
        destroyed = 0;
    }

    /** Forgets every mob the client has certainly removed. */
    private void purge(long ackedSeq) {
        for (int slot = 0; slot < hulls.capacity(); slot++) {
            Hull h = hulls.valueAt(slot);
            if (h != null && h.destroySeq >= 0 && ackedSeq > h.destroySeq) {
                hulls.remove(hulls.keyAt(slot));
                destroyed--;
                // The map may move entries on removal: scan this slot again.
                slot--;
            }
        }
    }
}
