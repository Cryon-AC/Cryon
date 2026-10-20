package com.rajozost.anticheat.core.check;

/**
 * Whether the client may have looked through another entity since its previous tick-ending flying packet. A 1.8.9
 * client sends its flying packet only while it is its own render view entity (client reference M1). While the server
 * keeps its camera on another entity ({@code S43}: spectating in spectator mode, or a plugin), it still sends its
 * sneak/sprint changes, clicks and transaction answers, but no flying packets. So the span between two flying packets
 * can then hold many ticks, and its clicks aim from the other entity's eyes. A flying packet proves the camera is back
 * on the player, so the span before it can hold such ticks exactly when a camera packet onto another entity was
 * written that the client had not certainly processed at the previous flying packet.
 *
 * <p>The platform reports camera packets on the connection's network thread, which also runs the checks.
 */
public final class CameraWatch {

    private long lastAwaySequence = Long.MIN_VALUE;

    /** A camera packet onto another entity was written after transaction sequence {@code sentSequence}. */
    public void cameraAway(long sentSequence) {
        lastAwaySequence = Math.max(lastAwaySequence, sentSequence);
    }

    /**
     * True if the client may have had its camera on another entity after the flying packet at which its acknowledged
     * sequence was {@code ackedAtPreviousTick}: a camera packet written after sequence {@code s} is certainly processed
     * once a later transaction is acknowledged ({@code acked > s}).
     */
    public boolean awaySince(long ackedAtPreviousTick) {
        return lastAwaySequence >= ackedAtPreviousTick;
    }
}
