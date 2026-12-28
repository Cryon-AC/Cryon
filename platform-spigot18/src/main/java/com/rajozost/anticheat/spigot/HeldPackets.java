package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.version.EarlyAnswer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.UseRotations;

/**
 * One client's flying packets that only its next packet tells the meaning of: written for a use-item packet
 * ({@link UseRotations}) or as the answer to a teleport ({@link EarlyAnswer}). Until then the checks are not told of them.
 * Network thread only.
 */
final class HeldPackets {

    private final Session session;
    // Position-and-look packets that may have been written for a use-item packet (1.17-1.20.6: the client's own,
    // 1.21+: ViaVersion's). What the server writes in between is reported first: it says nothing about the held one, and
    // taken for a tick it made the client a tick too fast.
    private final UseRotations uses = new UseRotations();
    /** Modern servers: one that may answer the teleport the client confirms next. */
    private final EarlyAnswer early = new EarlyAnswer();
    /** Modern servers: the client confirmed a teleport, so its next flying packet is the answer. */
    private boolean confirmed;
    /**
     * Modern servers: the last flying packet was a teleport's answer. A teleport does not change what the client last
     * reported ({@code LocalPlayer.xLast}, {@code yRotLast}), so its tick may send the same position and rotation again.
     */
    private boolean answered;

    HeldPackets(Session session) {
        this.session = session;
    }

    /** Holds a flying packet that may belong to a use-item packet; false if it is passed on. */
    boolean offerUse(long nanos, double x, double y, double z, float yaw, float pitch, boolean onGround) {
        // A modern client's teleport answer is told by its confirmation and never held.
        int pending = session.engine().protocol() == Protocols.V1_8 ? session.context().pendingTeleports() : 0;
        return uses.offer(session.protocol(), session.context().self(), pending, nanos, x, y, z, yaw, pitch, onGround,
                session.sink());
    }

    /** The held packets were followed by something else than a use-item packet. */
    void flushUse() {
        if (uses.held() == 0) {
            return;
        }
        if (answered) {
            answered = false;
            uses.release(session.sink());
        } else {
            uses.flush(session.context().self(), session.sink());
        }
    }

    /** A use-item packet follows the held ones at once: they were written for it. */
    void takeUse() {
        uses.take(session.sink());
    }

    /** Modern servers: holds a flying packet that may be a teleport's answer; false if it is passed on. */
    boolean offerAnswer(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw, float pitch,
                        boolean onGround) {
        return session.engine().protocol() >= Protocols.V1_21_2 && early.offer(session.protocol(),
                session.context().pendingTeleports(), nanos, hasPos, x, y, z, hasLook, yaw, pitch, onGround);
    }

    /** The one held for a teleport was followed by something else than its confirmation: it was a tick's. */
    void flushAnswer() {
        if (early.held()) {
            ticked();
            early.release(session.sink());
            session.tickMoved(true);
        }
    }

    /** {@code ACCEPT_TELEPORTATION}. True if the answer had come before it: nothing more is to be told. */
    boolean confirmed(int id) {
        confirmed = !early.held();
        answered |= !confirmed;
        if (!confirmed) {
            early.confirmed(id, session.sink());
        }
        return !confirmed;
    }

    /** Before a flying packet is passed on or held: whether it answers a teleport. */
    boolean takeConfirmed() {
        boolean answer = confirmed;
        confirmed = false;
        answered |= answer;
        return answer;
    }

    /** A flying packet of the client's own tick was passed on. */
    void ticked() {
        answered = false;
    }
}
