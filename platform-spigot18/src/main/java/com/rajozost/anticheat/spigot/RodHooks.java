package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;

/**
 * The fishing hooks the client sees on a modern server, and which of them hold its own player: reeled in, such a hook
 * has the client pull itself towards the angler ({@code FishingHook.handleEntityEvent}). The server sends no velocity
 * for that. Owned by the connection's thread.
 */
final class RodHooks {

    /** {@code EntityEvent.FISHING_ROD_REEL_IN}. */
    private static final int REELED_IN = 31;
    /** {@code FishingHook.DATA_HOOKED_ENTITY}, behind the eight of every entity: its id and one, or 0. */
    private static final int HOOKED_INDEX = 8;
    /** More at once than a player ever has around it; the oldest gives way. */
    private static final int MOST = 64;

    private final int[] hooks = new int[MOST];
    private final boolean[] holds = new boolean[MOST];
    private int size;
    private int next;

    void spawned(int entityId) {
        int i = at(entityId);
        if (i < 0) {
            i = next;
            next = (next + 1) % MOST;
            size = Math.min(MOST, size + 1);
        }
        hooks[i] = entityId;
        holds[i] = false;
    }

    private int at(int entityId) {
        for (int i = 0; i < size; i++) {
            if (hooks[i] == entityId) {
                return i;
            }
        }
        return -1;
    }

    boolean has(int entityId) {
        return at(entityId) >= 0;
    }

    /** The metadata of a hook it {@link #has}: whom it holds. */
    void metadata(PacketSendEvent event, int self) {
        WrapperPlayServerEntityMetadata metadata = new WrapperPlayServerEntityMetadata(event);
        for (EntityData<?> data : metadata.getEntityMetadata()) {
            if (data.getIndex() == HOOKED_INDEX && data.getValue() instanceof Integer) {
                holds[at(metadata.getEntityId())] = (Integer) data.getValue() == self + 1;
            }
        }
    }

    /** Whether this status has the client pull its own player. */
    boolean pulls(int entityId, int status) {
        int i = status == REELED_IN ? at(entityId) : -1;
        return i >= 0 && holds[i];
    }
}
