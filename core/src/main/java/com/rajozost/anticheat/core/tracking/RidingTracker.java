package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.util.IntObjectMap;

/**
 * Which entities ride which vehicle, as one viewer's client sees it ({@code S1B AttachEntity}, leashes excluded). A
 * rider's position on the client comes from its vehicle ({@code Entity.updateRidden}), so the combat model bounds it by
 * the vehicle's tracked position (see {@code AttackQueue}). A change is uncertain until a transaction written after it
 * is acknowledged; both the state before it and the new one count as possible until then. The server re-sends the
 * attach of a rider every 60 ticks; one that names the same vehicle changes nothing on the client and is ignored.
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
    }

    private final IntObjectMap<State> states = new IntObjectMap<>(16);

    /** {@code entityId} rides {@code vehicleId} (-1: dismounted), written after transaction {@code seqBefore}. */
    public void onAttach(int entityId, int vehicleId, long seqBefore) {
        boolean riding = vehicleId != -1;
        State s = states.get(entityId);
        if (s == null) {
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
        s.riding = riding;
        s.vehicle = vehicleId;
        s.changedSeq = seqBefore;
    }

    /** True if the client may see {@code entityId} riding (now riding, or the last change is not certainly applied). */
    public boolean possiblyRiding(int entityId, long ackedSeq) {
        State s = states.get(entityId);
        return s != null && (s.riding || s.changedSeq >= ackedSeq);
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
    }
}
