package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * Respawns ({@code S07}) on their way to a client, and whether it still loads the world after one or after the join.
 */
final class RespawnState {

    private final PlayerContext player;
    private final LatencyTracker latency;
    private final SelfState self;
    private final KeyInput keys;

    private int respawnsPending;
    private long respawnSeq = -1;
    /** {@link PlayerContext#serverRespawnKeeps} for the next S07, and what every S07 not certainly processed keeps. */
    private int nextRespawnKeeps = RESPAWN_KEEPS_ALL;
    private int respawnKeeps = RESPAWN_KEEPS_ALL;
    private static final int RESPAWN_KEEPS_ALL = -1;
    private int newEntities;
    /**
     * Ticks since the client made its player entity (join, respawn) that showed no movement of it; -1 after the first.
     */
    private int loadingTicks = -1;
    /**
     * For at most how many ticks after the join a proxy may still name the version (its 2 s in {@code ClientVersions}).
     */
    static final int LATE_VERSION_TICKS = 40;
    /** {@link PlayerContext#clientVersion} was reported; never for a 1.8.9 client. */
    private boolean versionNamed;
    /**
     * Since the join no version was named: the client may be one that loads its world ({@link #LATE_VERSION_TICKS}).
     */
    private boolean versionOpen;

    RespawnState(PlayerContext player, LatencyTracker latency, SelfState self, KeyInput keys) {
        this.player = player;
        this.latency = latency;
        this.self = self;
        this.keys = keys;
    }

    void versionNamed() {
        versionNamed = true;
        versionOpen = false;
    }

    void joinWritten() {
        keys.mayBeReplaced();
        loadingTicks = 0;
        versionOpen = !versionNamed;
    }

    /** {@link ConnectionEvents#serverRespawnKeeps}: for the next {@link #written}. */
    void nextKeeps(int kept) {
        nextRespawnKeeps = kept;
    }

    int nextKeeps() {
        return nextRespawnKeeps;
    }

    void written() {
        keys.mayBeReplaced();
        keys.respawnWritten(respawnsPending == 0);
        if (respawnsPending == 0) {
            respawnKeeps = RESPAWN_KEEPS_ALL;
        }
        respawnKeeps &= nextRespawnKeeps;
        nextRespawnKeeps = RESPAWN_KEEPS_ALL;
        respawnsPending++;
        respawnSeq = latency.sentSequence();
    }

    /** Whether the last one's transaction is answered, so the client processed them all. */
    boolean certainlyProcessed() {
        return respawnsPending > 0 && latency.ackedSequence() > respawnSeq;
    }

    /** The client processed the last S07: what follows comes from its new player entity. */
    void processed() {
        keys.mayBeReplaced();
        boolean unmoved = loadingTicks >= 0 || respawnsPending > 1;
        respawnsPending = 0;
        newEntities++;
        loadingTicks = 0;
        versionOpen = false;
        int protocol = player.protocol();
        boolean keepsKeys = Protocols.respawnKeepsKeys(protocol, respawnKeeps);
        if (keepsKeys) {
            self.resetKeepingKeys();
            if (protocol < Protocols.V1_21_6 ? unmoved : !keys.everReported()) {
                // isShiftKeyDown() of a player that never ticked is false; and ViaVersion's SneakStorage forgot the key
                // when the server wrote the packet.
                self.newEntityMayStand(protocol >= Protocols.V1_21_6);
            }
        } else {
            self.newEntity();
        }
        if (!keys.everReported() || Protocols.respawnKeepsInput(protocol, respawnKeeps)) {
            return;
        }
        keys.newPlayer();
        if (!keepsKeys && protocol >= Protocols.V1_21_6) {
            self.newEntitySneaks((keys.inputKeys() & InputKeys.SHIFT) != 0, keys.unsure());
        }
    }

    /** A flying packet that ends a tick; {@code moved}: it carries a position or a look. */
    void onTick(boolean moved) {
        if (loadingTicks >= 0 && (moved
                || ++loadingTicks >= (versionOpen ? LATE_VERSION_TICKS
                : Protocols.worldLoadTicks(player.protocol())))) {
            loadingTicks = -1;
            versionOpen = false;
        }
    }

    int pending() {
        return respawnsPending;
    }

    int newEntities() {
        return newEntities;
    }

    /** {@link PlayerContext#loadingWorld()}. */
    boolean loadingWorld() {
        return versionOpen ? loadingTicks >= 0 : player.tickEndReported() && (loadingTicks >= 0 || respawnsPending > 0)
                && Protocols.worldLoadTicks(player.protocol()) > 0;
    }
}
