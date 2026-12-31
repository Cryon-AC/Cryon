package com.rajozost.anticheat.spigot.engine.modern;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Arrays;

/**
 * The server's blocks and items as the clients of one release have them. Block state ids and item ids are the server's
 * own throughout.
 */
final class ClientView {

    /** The clients'. */
    final int protocol;
    /** {@link ServerBlocks#TABLE}'s state per block state id. */
    private final short[] states;
    /** The id of the block that is shown instead ({@link ShownByVia}, {@link NewerBlocks}); null if none is. */
    private final int[] shown;
    /** The same of the items; empty if the two releases have the same. */
    private final int[] items;

    private ClientView(int protocol, short[] states, int[] shown, int[] items) {
        this.protocol = protocol;
        this.states = states;
        this.shown = shown;
        this.items = items;
    }

    /** A client's of the server's own release. */
    static ClientView own(int server) {
        return new ClientView(server, ServerBlocks.STATES, null, null);
    }

    /** Null for a client whose blocks are not known: before 1.16.2, or before 1.17 through a proxy. */
    static ClientView of(int client, int server) {
        if (!Protocols.followedOnModern(client)) {
            return null;
        }
        int[][] via = client < server ? ShownByVia.of(client, server, ServerBlocks.STATES.length) : null;
        if (client < server && via == null) {
            if (client < Protocols.V1_17) {
                return null;
            }
            via = NewerBlocks.of(client, ServerBlocks.STATES.length); // it came through a proxy
        }
        short[] states = ServerBlocks.STATES.clone();
        for (ServerBlockReader.Changed c : ServerBlocks.CHANGED) {
            if (client >= c.release != server >= c.release) {
                states[c.id] = c.otherwise;
            }
        }
        if (via == null) {
            return new ClientView(client, states, null, null);
        }
        int[] shown = via[0];
        short[] seen = new short[states.length];
        for (int id = 0; id < seen.length; id++) {
            seen[id] = shown[id] >= 0 && shown[id] < states.length ? states[shown[id]] : (short) BlockStates.UNKNOWN;
        }
        return new ClientView(client, seen, shown, via[1]);
    }

    /** As {@link #state(int)}, at that height. */
    int state(int id, int y) {
        return Protocols.seesHeight(protocol, y) ? state(id) : BlockStates.UNKNOWN;
    }

    /** The table's state for a block state id, as the server's packets and its world carry them. */
    int state(int id) {
        return id >= 0 && id < states.length ? states[id] : BlockStates.UNKNOWN;
    }

    /** The id of the block that the client has there. */
    int shown(int id) {
        return shown == null ? id : shown[id];
    }

    /** The id of the item that the client has for an {@code item}, -1 if not known. */
    int item(int item) {
        return items == null || items.length == 0 ? item : item < items.length ? items[item] : -1;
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
                && Arrays.equals(shown, ((ClientView) other).shown)
                && Arrays.equals(items, ((ClientView) other).items);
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
