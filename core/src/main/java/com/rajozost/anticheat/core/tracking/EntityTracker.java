package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.util.IntObjectMap;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * All other players one viewer's client knows about, keyed by entity id. Owned by the viewer's connection thread.
 */
public final class EntityTracker {

    private final IntObjectMap<TrackedPlayer> players = new IntObjectMap<>(64);
    /** A slime just spawned, whose size comes next, or null. */
    private TrackedPlayer sizeless;
    /** The viewer gives sneaking players the crouching pose (1.14+, {@code Protocols.othersCrouch}). */
    private boolean poses;
    /** The viewer shrinks sneaking players (1.9-1.13.2, {@code Protocols.othersShrink}). */
    private boolean shrinks;
    /** The viewer's release ({@link TrackedPlayer#setVersion}); 1.8 until known. */
    private int protocol = Protocols.V1_8;
    private int serverProtocol = Protocols.V1_8;
    private final int[] removalScratch = new int[64];
    /** Where each entity's next generation of branches is built in turn. */
    private final Generation generation;
    /** Who has a shield up; null until somebody has. */
    private Shields shields;

    public EntityTracker() {
        this(new Generation());
    }

    /**
     * A tracker that builds its entities' branches in {@code generation}, which other trackers ticked on the same
     * thread (never at the same time) may share.
     */
    public EntityTracker(Generation generation) {
        this.generation = generation;
    }

    public TrackedPlayer get(int entityId) {
        return players.get(entityId);
    }

    public int size() {
        return players.size();
    }

    public void onSpawn(int entityId, int fixedX, int fixedY, int fixedZ, long seqBefore) {
        track(new TrackedPlayer(entityId, fixedX, fixedY, fixedZ, seqBefore));
    }

    private void track(TrackedPlayer p) {
        p.setPoses(poses);
        p.setShrinks(shrinks);
        p.setVersion(protocol, serverProtocol);
        players.put(p.entityId(), p);
    }

    /** The viewer's release and the server's: how that client applies every tracked entity's updates from now on. */
    public void setVersion(int protocol, int serverProtocol) {
        this.protocol = protocol;
        this.serverProtocol = serverProtocol;
        for (int slot = 0; slot < players.capacity(); slot++) {
            TrackedPlayer p = players.valueAt(slot);
            if (p != null) {
                p.setVersion(protocol, serverProtocol);
            }
        }
    }

    /**
     * How the viewer's client shows sneaking players: with the crouching pose (1.14+, {@code poses}) or a lower box
     * (1.9-1.13.2, {@code shrinks}); applies to every tracked player.
     */
    public void setSneakBoxes(boolean poses, boolean shrinks) {
        this.poses = poses;
        this.shrinks = shrinks;
        for (int slot = 0; slot < players.capacity(); slot++) {
            TrackedPlayer p = players.valueAt(slot);
            if (p != null) {
                p.setPoses(poses);
                p.setShrinks(shrinks);
            }
        }
    }

    /** A mob of a {@link MobSizes#tracked} type, or a slime, which is tracked once its size comes. */
    public void onSpawnMob(int entityId, int type, int fixedX, int fixedY, int fixedZ, long seqBefore) {
        TrackedPlayer mob = new TrackedPlayer(entityId, type, fixedX, fixedY, fixedZ, seqBefore);
        mob.setVersion(protocol, serverProtocol);
        if (MobSizes.slime(type)) {
            sizeless = mob;
        } else {
            players.put(entityId, mob);
        }
    }

    /**
     * The size of a slime or magma cube: the one just spawned, which it returns, or a change of a tracked one (null). A
     * size no slime has leaves it unknown.
     */
    public TrackedPlayer onSlimeSize(int entityId, int size, long seqBefore) {
        TrackedPlayer spawned = sizeless;
        sizeless = null;
        if (size <= 0) {
            players.remove(entityId);
            return null;
        }
        if (spawned != null && spawned.entityId() == entityId) {
            spawned.spawnSlime(size);
            players.put(entityId, spawned);
            return spawned;
        }
        TrackedPlayer mob = players.get(entityId);
        if (mob != null && MobSizes.slime(mob.mobType())) {
            mob.onMobSize(size, seqBefore);
        }
        return null;
    }

    /** Whether a mob is a baby, where that has a box of its own ({@link MobSizes#grows}). */
    public void onMobBaby(int entityId, boolean baby, long seqBefore) {
        TrackedPlayer mob = players.get(entityId);
        if (mob != null && MobSizes.grows(mob.mobType(), protocol)) {
            mob.onMobSize(baby ? MobSizes.BABY : MobSizes.GROWN, seqBefore);
        }
    }

    /** A player from a modern server's spawn packet, whose position is in blocks. */
    public void onSpawnAt(int entityId, double x, double y, double z, long seqBefore) {
        track(TrackedPlayer.spawnedAt(entityId, -1, x, y, z, seqBefore));
    }

    /** A mob's own motion ({@link TrackedPlayer#onMotion}); its spawn packet's comes before a slime's size. */
    public void onMotion(int entityId, int x, int y, int z, long seqBefore) {
        TrackedPlayer p = sizeless != null && sizeless.entityId() == entityId ? sizeless : players.get(entityId);
        if (p != null) {
            p.onMotion(x, y, z, seqBefore);
        }
    }

    /** Forgets an entity at once (its id was taken by another spawn). */
    public void forget(int entityId) {
        sizeless = null;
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

    /** A rotation-only packet ({@link TrackedPlayer#onRotation}). Returns the entity, or null if it is not tracked. */
    public TrackedPlayer onRotation(int entityId, long seqBefore) {
        TrackedPlayer p = players.get(entityId);
        if (p != null) {
            p.onRotation(seqBefore);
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

    /** A modern server's relative move ({@link TrackedPlayer#onDelta}). Returns the entity, or null if not tracked. */
    public TrackedPlayer onDelta(int entityId, int dx, int dy, int dz, long seqBefore) {
        TrackedPlayer p = players.get(entityId);
        if (p != null) {
            p.onDelta(dx, dy, dz, seqBefore);
        }
        return p;
    }

    /**
     * A modern server's absolute position ({@link TrackedPlayer#onPosition}, or {@link TrackedPlayer#onTarget} when
     * later relative moves do not add to it). Returns the entity, or null if not tracked.
     */
    public TrackedPlayer onPosition(int entityId, double x, double y, double z, boolean base, long seqBefore) {
        TrackedPlayer p = players.get(entityId);
        if (p != null) {
            if (base) {
                p.onPosition(x, y, z, seqBefore);
            } else {
                p.onTarget(x, y, z, seqBefore);
            }
        }
        return p;
    }

    public void onDestroy(int entityId, long seqBefore) {
        TrackedPlayer p = players.get(entityId);
        if (p != null) {
            p.onDestroy(seqBefore);
            onShield(entityId, false, seqBefore);
        }
    }

    /** A modern server shows the viewer that a player lifts a shield, or has it up no more. */
    public void onShield(int entityId, boolean up, long seqBefore) {
        if (players.get(entityId) == null || shields == null && !up) {
            return;
        }
        if (shields == null) {
            shields = new Shields();
        }
        shields.set(entityId, up, seqBefore);
    }

    /** Some player had a shield up in the viewer's last tick, or lifts one. */
    public boolean anyShield() {
        return shields != null && !shields.none();
    }

    /** The ticks the viewer has begun with this player's shield up, or 0. */
    public int shieldTicks(int entityId) {
        return shields == null ? 0 : shields.ticks(entityId);
    }

    /**
     * Every tracked entity goes with a respawn written after transaction {@code seqBefore}: each stays in the client's
     * possible view until that respawn is certainly processed, like a destroy (an earlier destroy keeps its own seq).
     */
    public void destroyAll(long seqBefore) {
        shields = null;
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

    /**
     * Most ticks without a flying packet {@link #skippedTicks} follows one by one; more are covered by a radius
     * ({@link TrackedPlayer#coverUnseenTicks}). Each optional tick multiplies the branches by up to the number of
     * update counts in its range before merging, so this bounds the work after a long idle gap.
     */
    public static final int MAX_SKIPPED_TICKS = 5;

    /**
     * Before the tick of a flying packet from a client that may have run {@code count} ticks without one since its
     * previous flying packet ({@code PlayerContext.skipsTicks}, {@link SkippedTicks}): each was run at some acknowledged
     * sequence from {@code ackedLo} (at the previous flying packet) to {@code ackedHi} (now), so each is an optional
     * tick over that range, taken only by branches whose skip clock is within {@code allowance}
     * ({@link SkippedTicks#allowance}). Beyond {@link #MAX_SKIPPED_TICKS}, every branch first grows to cover any number
     * of them.
     */
    public void skippedTicks(long ackedLo, long ackedHi, int count, double allowance, double viewerX, double viewerZ) {
        if (count <= 0) {
            return;
        }
        if (count > MAX_SKIPPED_TICKS) {
            // Branches whose skip clock allows more than are followed one by one: the latest clock that does.
            double beyond = allowance - (MAX_SKIPPED_TICKS + 1) * (double) SkippedTicks.TICK_NANOS;
            for (int slot = 0; slot < players.capacity(); slot++) {
                TrackedPlayer p = players.valueAt(slot);
                if (p != null) {
                    p.coverUnseenTicks(ackedHi, beyond, generation);
                }
            }
        }
        for (int i = Math.min(count, MAX_SKIPPED_TICKS); i > 0; i--) {
            tick(ackedLo, ackedHi, viewerX, viewerZ, true, allowance, SkippedTicks.TICK_NANOS);
        }
    }

    /**
     * As {@link #skippedTicks} for a client that ends every tick with a flying packet but for up to {@code count} here
     * ({@code PlayerContext.answersHideTicks}): no clock counts them.
     */
    public void hiddenTicks(long ackedLo, long ackedHi, int count, double viewerX, double viewerZ) {
        if (freshViews > 0) {
            // They would need the same ticks; the next held tick starts them again.
            for (int slot = players.next(0); slot >= 0; slot = players.next(slot + 1)) {
                players.valueAt(slot).endFresh();
            }
            freshViews = 0;
        }
        if (count > MAX_SKIPPED_TICKS) {
            for (int slot = players.next(0); slot >= 0; slot = players.next(slot + 1)) {
                players.valueAt(slot).coverUnseenTicks(ackedHi, Double.POSITIVE_INFINITY, generation);
            }
        }
        for (int i = Math.min(count, MAX_SKIPPED_TICKS); i > 0; i--) {
            tick(ackedLo, ackedHi, viewerX, viewerZ, true, Double.POSITIVE_INFINITY, 0.0D);
        }
    }

    /**
     * How many entities may touch a player box at ({@code x}, {@code z}) on the client: the server has them within
     * both boxes' half widths plus {@code lag} on both horizontal axes. No allocation.
     */
    public int near(double x, double z, double halfWidth, double lag) {
        int count = 0;
        for (int slot = 0; slot < players.capacity(); slot++) {
            TrackedPlayer p = players.valueAt(slot);
            if (p == null || p.mobType() == MobSizes.ENDER_CRYSTAL) {
                continue;
            }
            double reach = halfWidth + p.halfWidth() + lag;
            if (Math.abs(p.serverX() - x) < reach && Math.abs(p.serverZ() - z) < reach) {
                count++;
            }
        }
        return count;
    }

    /**
     * As {@link #optionalTick(long, double, double)} for a tick without a flying packet of a client that skips ticks:
     * taken only by branches whose skip clock is within {@code allowance}, at the cost of a tick.
     */
    public void optionalTick(long ackedSeq, double viewerX, double viewerZ, double allowance) {
        tick(ackedSeq, ackedSeq, viewerX, viewerZ, true, allowance, SkippedTicks.TICK_NANOS);
    }

    /** After the real tick of a flying packet from such a client: {@link TrackedPlayer#settleClock} for every entity. */
    public void settleClock(double now, double floor) {
        for (int slot = players.next(0); slot >= 0; slot = players.next(slot + 1)) {
            players.valueAt(slot).settleClock(now, floor);
        }
    }

    private void tick(long ackedSeq, double viewerX, double viewerZ, boolean optional) {
        if (shields != null && !optional) {
            shields.tick(ackedSeq);
        }
        tick(ackedSeq, ackedSeq, viewerX, viewerZ, optional, Double.POSITIVE_INFINITY, 0.0D);
    }

    /** Horizontal distance, squared, within which a held client's fresh view is followed: any hit's, and room to turn. */
    private static final double FRESH_DISTANCE_SQUARED = 8.0D * 8.0D;
    /** The entities whose fresh view is followed ({@link TrackedPlayer#fresh}): the nearest first come, bounded. */
    private static final int MAX_FRESH = 8;
    private int freshViews;

    /**
     * As {@link #tick(long, double, double)} for a client that ends every tick with a flying packet, where one that
     * answers within its window would have answered through {@code freshSeq} (at least {@code ackedSeq}) by this tick:
     * while that is more, the entities near the viewer also follow what such a client shows.
     */
    public void tick(long ackedSeq, double viewerX, double viewerZ, long freshSeq) {
        boolean held = freshSeq > ackedSeq;
        if (held) {
            startFresh(viewerX, viewerZ);
        }
        tick(ackedSeq, viewerX, viewerZ, false);
        if (freshViews == 0) {
            return;
        }
        freshViews = 0;
        for (int slot = 0; slot < players.capacity(); slot++) {
            TrackedPlayer p = players.valueAt(slot);
            if (p != null && p.fresh() != null) {
                p.tickFresh(freshSeq, held, generation);
                if (p.fresh() != null) {
                    freshViews++;
                }
            }
        }
    }

    private void startFresh(double viewerX, double viewerZ) {
        for (int slot = 0; slot < players.capacity() && freshViews < MAX_FRESH; slot++) {
            TrackedPlayer p = players.valueAt(slot);
            if (p == null || p.fresh() != null) {
                continue;
            }
            double dx = p.serverX() - viewerX;
            double dz = p.serverZ() - viewerZ;
            if (dx * dx + dz * dz <= FRESH_DISTANCE_SQUARED && p.startFresh()) {
                freshViews++;
            }
        }
    }

    private void tick(long ackedLo, long ackedHi, double viewerX, double viewerZ, boolean optional, double allowance,
                      double cost) {
        double coarseSquared = COARSE_DISTANCE * COARSE_DISTANCE;
        int removals = 0;
        generation.newTick();
        for (int slot = 0; slot < players.capacity(); slot++) {
            TrackedPlayer p = players.valueAt(slot);
            if (p == null) {
                continue;
            }
            if (p.removableAt(ackedLo)) {
                if (removals < removalScratch.length) {
                    removalScratch[removals++] = p.entityId();
                }
                continue;
            }
            double dx = p.serverX() - viewerX;
            double dz = p.serverZ() - viewerZ;
            // A tick that may not have happened keeps every branch twice (as it is and advanced), and over a range of
            // acknowledged sequences each also once per update count: compatible ones are merged at once (same count,
            // steps left and target, so the radius shrinks back as they step on together) to keep within the limit.
            boolean coarse = dx * dx + dz * dz > coarseSquared || optional && ackedHi != ackedLo;
            p.tick(ackedLo, ackedHi, coarse, generation, optional, allowance, cost);
        }
        for (int i = 0; i < removals; i++) {
            players.remove(removalScratch[i]);
        }
        while (removals == removalScratch.length) {
            // More removals than the scratch holds (a mass despawn): sweep again until none is left.
            removals = 0;
            for (int slot = 0; slot < players.capacity() && removals < removalScratch.length; slot++) {
                TrackedPlayer p = players.valueAt(slot);
                if (p != null && p.removableAt(ackedLo)) {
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
        for (int slot = players.next(0); slot >= 0; slot = players.next(slot + 1)) {
            action.accept(players.valueAt(slot));
        }
    }
}
