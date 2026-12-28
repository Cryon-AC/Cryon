package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.ConnectionEvents;

/**
 * A 1.21.2/1.21.3 client writes its new position before the confirmation of the teleport that put it there
 * ({@code ClientPacketListener.handleMovePlayer}); every other release writes it after. A packet of that shape is held
 * until the client's next one tells what it was, and the checks get the two in the others' order.
 *
 * <p>Network thread only (the connection's single writer); fixed fields, no allocation.
 */
public final class EarlyAnswer {

    private boolean held;
    private long nanos;
    private double x;
    private double y;
    private double z;
    private float yaw;
    private float pitch;

    /** Holds a flying packet that may be such an answer; false if the caller passes it on. */
    public boolean offer(int protocol, int pendingTeleports, long nanos, boolean hasPos, double x, double y, double z,
            boolean hasLook, float yaw, float pitch, boolean onGround) {
        if (protocol != Protocols.V1_21_2 || pendingTeleports == 0 || !hasPos || !hasLook || onGround) {
            return false;
        }
        held = true;
        this.nanos = nanos;
        this.x = x;
        this.y = y;
        this.z = z;
        this.yaw = yaw;
        this.pitch = pitch;
        return true;
    }

    public boolean held() {
        return held;
    }

    /** The confirmation came next: that first, then its answer. */
    public void confirmed(int id, ConnectionEvents sink) {
        sink.clientTeleportConfirm(nanos, id);
        release(sink);
    }

    /** Anything else came next: it was a tick's. */
    public void release(ConnectionEvents sink) {
        held = false;
        sink.clientFlying(nanos, true, x, y, z, true, yaw, pitch, false);
    }
}
