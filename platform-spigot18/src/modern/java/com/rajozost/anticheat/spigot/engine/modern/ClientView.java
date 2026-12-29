package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Arrays;

/** The server's blocks as the clients of one release have them. Block state ids are the server's own throughout. */
final class ClientView {

    /** {@link ServerBlocks#TABLE}'s state per block state id. */
    private final short[] states;
    /** The id of the block that is shown instead, {@link ShownBlocks}; null if every block is shown as it is. */
    private final int[] shown;

    private ClientView(short[] states, int[] shown) {
        this.states = states;
        this.shown = shown;
    }

    /** A client's of the server's own release. */
    static ClientView own() {
        return new ClientView(ServerBlocks.STATES, null);
    }

    /** Null for a client whose blocks are not known: before 1.20.5, or older than the server and no ViaVersion here. */
    static ClientView of(int client, int server) {
        int[] shown = client < server ? ShownBlocks.of(client, server, ServerBlocks.STATES.length) : null;
        if (client < Protocols.V1_20_5 || client < server && shown == null) {
            return null;
        }
        short[] states = ServerBlocks.STATES.clone();
        for (ServerBlockReader.Changed c : ServerBlocks.CHANGED) {
            if (client >= c.release != server >= c.release) {
                states[c.id] = c.otherwise;
            }
        }
        if (shown == null) {
            return new ClientView(states, null);
        }
        short[] seen = new short[states.length];
        for (int id = 0; id < seen.length; id++) {
            seen[id] = shown[id] >= 0 && shown[id] < states.length ? states[shown[id]] : (short) BlockStates.UNKNOWN;
        }
        return new ClientView(seen, shown);
    }

    /** The table's state for a block state id, as the server's packets and its world carry them. */
    int state(int id) {
        return id >= 0 && id < states.length ? states[id] : BlockStates.UNKNOWN;
    }

    /** The id of the block that the client has there. */
    int shown(int id) {
        return shown == null ? id : shown[id];
    }

    /** Which block that is one of, counted from 0; -1 if not known. */
    int block(int id) {
        int there = shown(id);
        return there < 0 ? -1 : ServerBlocks.block(there);
    }

    /** True if both are the same to every client. */
    @Override
    public boolean equals(Object other) {
        return other instanceof ClientView && Arrays.equals(states, ((ClientView) other).states)
                && Arrays.equals(shown, ((ClientView) other).shown);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(states);
    }

    /** True if some blocks are shown as others. */
    boolean shows() {
        return shown != null;
    }
}
