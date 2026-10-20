package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.util.IntObjectMap;

/**
 * Which entities ride a vehicle, as one viewer's client sees it ({@code S1B AttachEntity}, leashes excluded). A
 * rider's position comes from its vehicle, which the combat model does not track, so attacks involving a rider are
 * not judged. A change is uncertain until a transaction written after it is acknowledged; both states count as
 * possible until then.
 */
public final class RidingTracker {

    private static final class State {
        boolean riding;
        long changedSeq;
    }

    private final IntObjectMap<State> states = new IntObjectMap<>(16);

    /** {@code entityId} rides a vehicle ({@code riding}) or dismounted, written after transaction {@code seqBefore}. */
    public void onAttach(int entityId, boolean riding, long seqBefore) {
        State s = states.get(entityId);
        if (s == null) {
            s = new State();
            states.put(entityId, s);
        }
        s.riding = riding;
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

    public void clear() {
        states.clear();
    }
}
