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

    /** Written after transaction {@code seq}; NaN for an axis that is relative. */
    void add(long seq, float yaw, float pitch) {
        if (count == CAPACITY) {
            removeFirst();
        }
        seqs[count] = seq;
        yaws[count] = yaw;
        pitches[count] = pitch;
        count++;
    }

    /** Whether this flying packet answers the oldest rotation, the client having answered {@code acked}. */
    boolean onFlying(long acked, int protocol, boolean hasPos, boolean hasLook, float yaw, float pitch,
                     boolean onGround) {
        // An older client's translator may tell it of a rotation as a teleport to where it stands (else: toldForIt).
        if (count == 0 || !hasLook || onGround || hasPos && protocol >= Protocols.V1_21_2 || acked < seqs[0]
                || !same(yaws[0], yaw) || !same(pitches[0], pitch) && !same(clamped(pitches[0]), pitch)) {
            return false;
        }
        removeFirst();
        answers++;
        return true;
    }

    /**
     * Whether this look packet is ViaBackwards' own answer for a client before 1.21.2, written as the rotation passes
     * it: the client gets a point to look at ({@code EntityPacketRewriter1_21_2}), turns once that arrives and says so
     * in its next tick.
     */
    boolean toldForIt(int protocol, float yaw, float pitch, boolean onGround) {
        int last = count - 1;
        if (last < 0 || onGround || protocol >= Protocols.V1_21_2 || !same(yaws[last], yaw)
                || !same(pitches[last], pitch)) {
            return false;
        }
        count = last;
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
