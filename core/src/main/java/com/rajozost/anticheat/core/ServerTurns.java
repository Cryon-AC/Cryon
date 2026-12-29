package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * Rotations a modern server set on its own ({@link ConnectionEvents#serverRotation}, 1.21.2+: {@code
 * ClientboundPlayerRotationPacket}) that the client has not answered yet. The client answers each from its packet handler
 * with a movement packet in the rotation it now has, on the ground false ({@code ClientPacketListener.handleRotatePlayer},
 * 1.21.11): no tick of its own, so it must not count as one. The answer comes after the one to the transaction written
 * before the rotation and before the one written after it (TCP keeps the order).
 *
 * <p>An absolute rotation is answered in exactly that rotation; one relative to the client's own can only be told by the
 * packet's shape. Taking a tick's packet for such an answer takes the answer for the tick: the count stays right. Network
 * thread, bounded, no allocation.
 */
final class ServerTurns {

    private static final int CAPACITY = 16;

    private final long[] seqs = new long[CAPACITY];
    private final float[] yaws = new float[CAPACITY];
    private final float[] pitches = new float[CAPACITY];
    private int count;
    private long answers;
    private long unanswered;
    /** The next packet may be ViaBackwards' own. */
    private boolean answeredForIt;

    /** Written after transaction {@code seq}; NaN for an axis that is relative. */
    void add(int protocol, long seq, float yaw, float pitch) {
        answeredForIt = protocol < Protocols.V1_21_2;
        if (count == CAPACITY) {
            removeFirst();
        }
        seqs[count] = seq;
        yaws[count] = yaw;
        pitches[count] = pitch;
        count++;
    }

    /**
     * Whether this packet, a rotation in the air alone if {@code turn}, is ViaBackwards': a client before 1.21.2, which
     * is told to look at a place, does not answer, so ViaBackwards answers the server at once, before the client has it.
     */
    boolean madeUp(boolean turn, float yaw, float pitch) {
        boolean first = answeredForIt;
        answeredForIt = false;
        if (!first || !turn || count == 0 || !same(yaws[count - 1], yaw) || !same(pitches[count - 1], pitch)) {
            return false;
        }
        count--;
        return true;
    }

    /** Whether this flying packet answers the oldest rotation, the client having answered {@code acked}. */
    boolean onFlying(long acked, int protocol, boolean hasPos, boolean hasLook, float yaw, float pitch,
                     boolean onGround) {
        // An older client is told of a rotation by its translator, as a teleport to where it stands.
        if (count == 0 || !hasLook || onGround || hasPos && protocol >= Protocols.V1_21_2 || acked < seqs[0]
                || !same(yaws[0], yaw) || !same(pitches[0], pitch) && !same(clamped(pitches[0]), pitch)) {
            return false;
        }
        removeFirst();
        answers++;
        return true;
    }

    /** The client answered {@code acked}: older rotations without an answer were ignored. */
    void onAcked(long acked, int protocol) {
        while (count > 0 && acked > seqs[0]) {
            removeFirst();
            if (protocol >= Protocols.V1_21_2) {
                unanswered++;
            }
        }
    }

    /** One was written that the client has not answered. */
    boolean pending() {
        return count > 0;
    }

    /** Answers so far: movement packets that are no tick. */
    long answers() {
        return answers;
    }

    /** Rotations the client passed without an answer. */
    long unanswered() {
        return unanswered;
    }

    private static boolean same(float set, float answered) {
        return set != set || set == answered;
    }

    /** {@code Entity.setXRot}. */
    private static float clamped(float pitch) {
        return Math.max(-90.0F, Math.min(90.0F, pitch % 360.0F));
    }

    private void removeFirst() {
        count--;
        System.arraycopy(seqs, 1, seqs, 0, count);
        System.arraycopy(yaws, 1, yaws, 0, count);
        System.arraycopy(pitches, 1, pitches, 0, count);
    }
}
