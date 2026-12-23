package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.latency.LatencyTracker;

/** Which entity a client looks through ({@code S43}): it sends no flying packets while that is another one. */
public final class CameraView {

    private final PlayerContext player;
    private final LatencyTracker latency;
    private final ServerRotations serverRotations;

    /** Transaction written before the latest camera packet onto another entity. */
    private long cameraAwaySeq = Long.MIN_VALUE;
    private int cameraEntityId = -1;
    private boolean cameraAwayThisTick;

    CameraView(PlayerContext player, LatencyTracker latency, ServerRotations serverRotations) {
        this.player = player;
        this.latency = latency;
        this.serverRotations = serverRotations;
    }

    void onServer(int entityId) {
        int self = player.selfEntityId();
        if (self == -1 || entityId != self || player.tickEndReported() && elsewhere(cameraEntityId)) {
            // Back on the player only once the client processed it: a tick end is no proof, a 1.8 flying packet is.
            cameraAwaySeq = latency.sentSequence();
        }
        cameraEntityId = entityId;
    }

    /** A new player entity becomes the camera. */
    void newPlayer() {
        cameraEntityId = -1;
    }

    private boolean elsewhere(int entityId) {
        return entityId != -1 && entityId != player.selfEntityId();
    }

    /** At the packet that proves where the tick's clicks were aimed from. */
    void latch() {
        cameraAwayThisTick = cameraMayBeAway();
    }

    /** The client may have looked through another entity since its previous flying packet: 1.8 sends none then. */
    public boolean cameraMayBeAway() {
        return cameraAwaySeq != Long.MIN_VALUE && cameraAwaySeq >= serverRotations.ackedAtLastTick()
                || player.tickEndReported() && elsewhere(cameraEntityId);
    }

    /**
     * Valid during attack and {@link PlayerEvents.TickListener} callbacks: true if the client may have rendered through
     * another entity (S43) since the previous tick-ending flying packet. Such a span can hold many ticks without flying
     * packets, and its clicks aim from the other entity's eyes.
     */
    public boolean cameraAwayThisTick() {
        return cameraAwayThisTick;
    }

    /** Entity id of the last camera packet, or -1 if none was sent (the player's own view). */
    public int cameraEntityId() {
        return cameraEntityId;
    }
}
