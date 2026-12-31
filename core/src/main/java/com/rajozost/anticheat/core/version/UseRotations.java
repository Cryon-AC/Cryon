package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.PutBacks;

/**
 * Position-and-look packets that are written for a use-item packet, not for a tick, told apart from the client's own
 * flying packets before they reach the checks ({@link ConnectionEvents#clientUseRotation}):
 * <ul>
 *   <li>1.17-1.20.6 ({@link Protocols#useSendsPosition}): the client's own, at its current position, which is the last
 *   sent one or within the move threshold of it, with the onGround last sent; or where the server's answer to a dig has
 *   put it back since ({@link PutBacks}).</li>
 *   <li>1.21+ ({@link Protocols#useCarriesRotation}): ViaVersion's, at its stored last position. For a rider that is not
 *   where a teleport put it: it does not take one, and ViaVersion stores the answer it drops ({@link
 *   Protocols#ridingTeleportConfirmedByTranslator}). A rider sends no position of its own.</li>
 * </ul>
 * Each is held until the next packet tells: a use-item {@code C08} (face 255) right after it makes it and every packet
 * held before it a use rotation. A use ViaVersion cancels (off hand, sword blocking) leaves its packet before the next
 * one's, so up to {@link #CAPACITY} are held. A held packet followed by anything else is a use rotation if it repeats
 * the rotation the last tick sent (a client sends a position-and-look packet for a tick only when it turned since),
 * otherwise the client's flying packet. A teleport answer is not a tick: the first tick after one repeats the answer's
 * position and rotation, which differ from the last tick's. With a teleport under way the held packets may hold its
 * answer: those not proven to be a use's go on as flying packets.
 *
 * <p>Network thread only (the connection's single writer); fixed fields, no allocation.
 */
public final class UseRotations {

    /** Main hand and off hand: two use-item packets per click. */
    static final int CAPACITY = 2;

    private int held;
    private int protocol;
    private long nanos0;
    private long nanos1;
    private double x;
    private double y;
    private double z;
    private float yaw;
    private float pitch;
    private boolean onGround;
    /** Teleports were not yet answered: the first held packet may be an answer. */
    private boolean teleporting;
    /** Not where the client was last: only a use that follows shows that it stood there without a tick. */
    private boolean putBack;

    /**
     * Holds the packet if it may be a use rotation; the caller passes it on otherwise (after {@link #flush}).
     *
     * @param pendingTeleports teleports not yet answered
     */
    public boolean offer(PlayerContext player, int pendingTeleports, long nanos, double x, double y, double z,
            float yaw, float pitch, boolean onGround, ConnectionEvents sink) {
        SelfState self = player.self();
        boolean there = candidate(player.protocol(), self, x, y, z, onGround);
        if (!there && !elsewhere(player, x, y, z, onGround)) {
            flush(self, sink);
            return false;
        }
        if (held > 0 && (held == CAPACITY || x != this.x || y != this.y || z != this.z || yaw != this.yaw
                || pitch != this.pitch || onGround != this.onGround)) {
            // One click's packets are equal: a different one starts anew.
            flush(self, sink);
        }
        if (held == 0) {
            teleporting = pendingTeleports > 0;
            putBack = !there;
            nanos0 = nanos;
            protocol = player.protocol();
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.onGround = onGround;
        } else {
            nanos1 = nanos;
        }
        held++;
        return true;
    }

    /**
     * A use-item packet ({@code C08} with face 255) came next: every held packet was written for a use. With a teleport
     * under way the one before the last may have answered it (in the air the two are equal), and goes on as a flying
     * packet.
     */
    public void take(ConnectionEvents sink) {
        for (int i = 0; i < held; i++) {
            if (teleporting && i < held - 1) {
                sink.clientFlying(nanos0, true, x, y, z, true, yaw, pitch, onGround);
            } else {
                sink.clientUseRotation(i == 0 ? nanos0 : nanos1, x, y, z, yaw, pitch, onGround);
            }
        }
        held = 0;
    }

    /** Anything else came next: the held packets go on in order, each judged against the rotation the last tick sent. */
    public void flush(SelfState self, ConnectionEvents sink) {
        if (putBack) {
            release(sink);
            return;
        }
        for (int i = 0; i < held; i++) {
            long at = i == 0 ? nanos0 : nanos1;
            // The first tick after a teleport's answer is equal to it (the S08 cleared the motion): the client still owes
            // the position it stands at, and no use came.
            boolean owed = self.owesPosition(Protocols.movementThresholdSquared(protocol));
            if (!teleporting && !owed && self.hasPosition() && yaw == self.tickYaw()
                    && pitch == self.tickPitch()) {
                sink.clientUseRotation(at, x, y, z, yaw, pitch, onGround);
            } else {
                sink.clientFlying(at, true, x, y, z, true, yaw, pitch, onGround);
            }
        }
        held = 0;
    }

    /** Anything else came next, and the held packets are known to be the client's own movement. */
    public void release(ConnectionEvents sink) {
        for (int i = 0; i < held; i++) {
            sink.clientFlying(i == 0 ? nanos0 : nanos1, true, x, y, z, true, yaw, pitch, onGround);
        }
        held = 0;
    }

    /** Packets held. */
    public int held() {
        return held;
    }

    /**
     * Not {@link #candidate}, but a 1.21.2+ rider's, or where a 1.19-1.20.6 client may have been put back since its last
     * flying packet.
     */
    private static boolean elsewhere(PlayerContext player, double x, double y, double z, boolean onGround) {
        if (Protocols.ridingTeleportConfirmedByTranslator(player.protocol())) {
            return player.selfPossiblyRiding();
        }
        PutBacks backs = player.putBacks();
        SelfState self = player.self();
        return backs != null && Protocols.useSendsPosition(player.protocol()) && onGround == self.tickGround()
                && self.hasPosition() && backs.mayStandAt(self.x(), self.y(), self.z(), x, y, z);
    }

    /** The packet has the shape of a use's: where the client last reported to be, on the ground it was on. */
    public static boolean candidate(int protocol, SelfState self, double x, double y, double z, boolean onGround) {
        if (!self.hasPosition()) {
            return false;
        }
        if (Protocols.useCarriesRotation(protocol)) {
            return x == self.x() && y == self.y() && z == self.z();
        }
        if (!Protocols.useSendsPosition(protocol) || onGround != self.tickGround()) {
            return false;
        }
        double dx = x - self.x();
        double dy = y - self.y();
        double dz = z - self.z();
        return dx * dx + dy * dy + dz * dz <= Protocols.movementThresholdSquared(protocol);
    }
}
