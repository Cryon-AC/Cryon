package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;

/** The keyframe of a connection that is only recorded: the state is its {@link SeenState}. */
final class SeenKeyframe extends Keyframe {

    private final SeenState state;

    SeenKeyframe(SeenState state) {
        this.state = state;
    }

    @Override
    int self() {
        return state.selfEntityId();
    }

    @Override
    void write(ConnectionEvents w, long now) {
        state.writeClient(w, now);
        if (self() != -1) {
            w.serverJoinGame(now, self());
            writeEffects(w, now);
            state.writeSeat(w, now);
        }
        writeKept(w, now);
        state.writeEntities(w, now);
        state.writeView(w, now);
    }
}
