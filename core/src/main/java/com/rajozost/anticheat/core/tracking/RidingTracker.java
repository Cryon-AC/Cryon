package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.util.IntObjectMap;

/**
 * Which entities ride which vehicle, as one viewer's client sees it ({@code S1B AttachEntity}, leashes excluded). A
 * rider's position on the client comes from its vehicle ({@code Entity.updateRidden}), so the combat model bounds it by
 * the vehicle's tracked position (see {@code AttackQueue}). A change is uncertain until a transaction written after it
 * is acknowledged; both the state before it and the new one count as possible until then. The server re-sends the
 * attach of a rider every 60 ticks; one that names the same vehicle changes nothing on the client and is ignored.
 *
 * <p>A ride also ends when the client removes the vehicle or the rider ({@code World.removeEntity}, an {@code S13}): the
 * caller asks for every {@link #riderOf} the entity and dismounts it, and then for {@link #onRemoved}.
 */
public final class RidingTracker {

    private static final class State {
        boolean riding;
        int vehicle = -1;
        long changedSeq;
        /** The state before the last change, which the client shows until it processes that change. */
        boolean previousRiding;
        int previousVehicle = -1;
        /** When the state before the last change was itself set; Long.MIN_VALUE: the entity's first state. */
        long previousChangedSeq = Long.MIN_VALUE;
        /**
         * {@link #PLACED}, or put off a vehicle of unknown place ({@link #unplace}): {@link #NEVER} until the server
         * writes its place, then the transaction before that.
         */
        long unplacedUntil = PLACED;
    }

    private static final long PLACED = Long.MIN_VALUE;
    private static final long NEVER = Long.MAX_VALUE;
    /** States kept before the settled ones are dropped (a drop scans every slot). */
    private static final int PURGE_SIZE = 64;

    private final IntObjectMap<State> states = new IntObjectMap<>(16);
    /** Entities with {@link State#riding}. */
    private int riders;
    /** Entities whose place was written after an {@link #unplace} and not yet handled by a tick. */
    private int placing;
    private int purgeSize = PURGE_SIZE;

    /**
     * {@code entityId} rides {@code vehicleId} (-1: dismounted), written after transaction {@code seqBefore}.
     * {@code ackedSeq}: no later question is about an older acknowledged sequence.
     */
    public void onAttach(int entityId, int vehicleId, long seqBefore, long ackedSeq) {
        boolean riding = vehicleId != -1;
        State s = states.get(entityId);
        if (s == null) {
            if (!riding) {
                // It rides nothing already.
                return;
            }
            if (states.size() >= purgeSize) {
                purge(ackedSeq);
            }
            s = new State();
            // On foot since before anything was written for it.
            s.changedSeq = Long.MIN_VALUE;
            states.put(entityId, s);
        } else if (s.riding == riding && s.vehicle == vehicleId) {
            // The periodic re-send (EntityTrackerEntry, every 60 ticks): the client is already on it.
            return;
        }
        s.previousRiding = s.riding;
        s.previousVehicle = s.vehicle;
        s.previousChangedSeq = s.changedSeq;
        if (s.riding != riding) {
            riders += riding ? 1 : -1;
        }
        s.riding = riding;
        s.vehicle = vehicleId;
        s.changedSeq = seqBefore;
        settle(s);
    }

    /**
     * An entity on foot with its dismount certainly processed answers every question as one that never rode: without
     * this the map would keep one state for every entity that ever did, until the next world.
     */
    private void purge(long ackedSeq) {
        for (int slot = 0; slot < states.capacity(); slot++) {
            State s = states.valueAt(slot);
            if (s != null && !s.riding && s.changedSeq < ackedSeq && s.unplacedUntil == PLACED) {
                states.remove(states.keyAt(slot));
                // The map may move entries on removal: scan this slot again.
                slot--;
            }
        }
        purgeSize = Math.max(PURGE_SIZE, 2 * states.size());
    }

    /** An entity on {@code vehicleId} according to the latest packets the server wrote, or -1 if none is. */
    public int riderOf(int vehicleId) {
        if (riders > 0) {
            for (int slot = 0; slot < states.capacity(); slot++) {
                State s = states.valueAt(slot);
                if (s != null && s.riding && s.vehicle == vehicleId) {
                    return states.keyAt(slot);
                }
            }
        }
        return -1;
    }

    /** The client removes {@code entityId} from its world (an {@code S13} after transaction {@code seqBefore}). */
    public void onRemoved(int entityId, long seqBefore, long ackedSeq) {
        State s = states.get(entityId);
        if (s == null) {
            return;
        }
        settle(s);
        if (s.riding) {
            onAttach(entityId, -1, seqBefore, ackedSeq);
        }
    }

    /**
     * {@code entityId} was just dismounted from a vehicle whose place is not known: the client has it on top of that
     * vehicle, wherever it is, until it moves on from there in a tick after the next absolute position the server
     * writes for it ({@link #placed}); the player itself until it ends a tick there ({@link #onOwnTick}).
     */
    public void unplace(int entityId) {
        State s = states.get(entityId);
        if (s != null && !s.riding) {
            settle(s);
            s.unplacedUntil = NEVER;
        }
    }

    /** True from {@link #unplace} until the entity's own model holds its place again. */
    public boolean unplaced(int entityId) {
        State s = states.get(entityId);
        return s != null && s.unplacedUntil != PLACED;
    }

    /** The server wrote {@code entityId} an absolute position after transaction {@code seqBefore}. */
    public void placed(int entityId, long seqBefore) {
        State s = states.get(entityId);
        if (s != null && s.unplacedUntil == NEVER) {
            s.unplacedUntil = seqBefore;
            placing++;
        }
    }

    private void settle(State s) {
        if (s.unplacedUntil != PLACED && s.unplacedUntil != NEVER) {
            placing--;
        }
        s.unplacedUntil = PLACED;
    }

    /**
     * The entities ended a tick on the client after it had acknowledged {@code ackedSeq}: one whose place it may have
     * handled by then is wherever {@link TrackedPlayer#onPutOff its model} says, from this tick on.
     */
    public void onTick(long ackedSeq) {
        for (int slot = 0; placing > 0 && slot < states.capacity(); slot++) {
            State s = states.valueAt(slot);
            if (s != null && s.unplacedUntil != PLACED && s.unplacedUntil <= ackedSeq) {
                settle(s);
            }
        }
    }

    /**
     * The player's own client sent the flying packet of a tick, or answered a teleport, after it had acknowledged
     * {@code ackedSeq}: if it had processed the dismount by then, that packet says where it is (without a position,
     * within the 0.03 the client leaves out of its last one).
     */
    public void onOwnTick(int selfId, long ackedSeq) {
        State s = states.get(selfId);
        if (s != null && s.changedSeq < ackedSeq) {
            settle(s);
        }
    }

    /**
     * True if the client may see {@code entityId} riding (now riding, or the last change is not certainly applied), or
     * where a vehicle of unknown place left it.
     */
    public boolean possiblyRiding(int entityId, long ackedSeq) {
        State s = states.get(entityId);
        return s != null && (s.riding || s.unplacedUntil != PLACED || s.changedSeq >= ackedSeq);
    }

    /** True if the client certainly has {@code entityId} on no vehicle, though perhaps still {@link #unplaced}. */
    public boolean certainlyOnFoot(int entityId, long ackedSeq) {
        State s = states.get(entityId);
        return s == null || !s.riding && s.changedSeq < ackedSeq;
    }

    /** True if the entity rides according to the latest packet the server wrote. */
    public boolean riding(int entityId) {
        State s = states.get(entityId);
        return s != null && s.riding;
    }

    /** The vehicle of the latest packet the server wrote, or -1. */
    public int vehicle(int entityId) {
        State s = states.get(entityId);
        return s != null && s.riding ? s.vehicle : -1;
    }

    /**
     * True if the client's state of {@code entityId} is one of {@link #possiblyOnFoot} and {@link #possibleVehicle}:
     * at most the last change is unprocessed. False while two or more changes may be (a mount and a dismount within one
     * round trip): the client may then show any of them.
     */
    public boolean known(int entityId, long ackedSeq) {
        State s = states.get(entityId);
        return s == null || s.changedSeq < ackedSeq || s.previousChangedSeq < ackedSeq;
    }

    /** True if the client may show {@code entityId} on foot (valid when {@link #known}). */
    public boolean possiblyOnFoot(int entityId, long ackedSeq) {
        State s = states.get(entityId);
        return s == null || !s.riding || s.changedSeq >= ackedSeq && !s.previousRiding;
    }

    /**
     * A vehicle the client may show {@code entityId} on (valid when {@link #known}): {@code which} 0 is the latest
     * packet's, 1 the one before it while that packet is not certainly processed. -1 for none.
     */
    public int possibleVehicle(int entityId, long ackedSeq, int which) {
        State s = states.get(entityId);
        if (s == null) {
            return -1;
        }
        if (which == 0) {
            return s.riding ? s.vehicle : -1;
        }
        return s.changedSeq >= ackedSeq && s.previousRiding ? s.previousVehicle : -1;
    }

    public void clear() {
        states.clear();
        riders = 0;
        placing = 0;
        purgeSize = PURGE_SIZE;
    }

    /** Entities the tracker holds a state for (tests: it stays bounded). */
    int size() {
        return states.size();
    }
}
