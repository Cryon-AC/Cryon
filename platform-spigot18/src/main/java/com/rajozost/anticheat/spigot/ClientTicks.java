package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.function.Consumer;

/**
 * The keys and the tick ends of one 1.21.2+ client, from where they are read: before ViaVersion on a 1.8.8 server
 * ({@link ViaInputTap}), off the wire on a modern one ({@link ModernInboundBridge}). Network thread only.
 */
final class ClientTicks implements ViaInputTap.Reader {

    private final Session session;
    private Consumer<Session> after;

    ClientTicks(Session session) {
        this.session = session;
    }

    /** What happens once the checks had everything of a tick. */
    void afterEach(Consumer<Session> after) {
        this.after = after;
    }

    /** The packets held for a use were followed by this one, so they go first. */
    @Override
    public void clientInput(long nanos, int flags) {
        session.held.flushUse();
        session.sink().clientInput(nanos, flags);
    }

    @Override
    public void clientSneak(long nanos, boolean sneaks) {
        session.held.flushAnswer();
        session.held.flushUse();
        session.sink().clientEntityAction(nanos, sneaks ? ConnectionEvents.ACTION_START_SNEAKING
                : ConnectionEvents.ACTION_STOP_SNEAKING);
    }

    @Override
    public void clientAccepted(long nanos, int teleport) {
        session.held.flushUse();
        if (!session.held.confirmed(teleport)) {
            session.sink().clientTeleportConfirm(nanos, teleport);
        }
    }

    /**
     * The client ended a tick, whatever ViaVersion made of that. One that sent no movement (idle, dead, loading, looking
     * through another entity) becomes the flying packet a 1.8 client would have sent: ViaVersion writes it from 5.13 on,
     * but not in the tick after a teleport's answer. It tells of a change of the on-ground, so without a packet it is
     * the last tick's, not the answer's.
     */
    @Override
    public void clientTickDone(long nanos) {
        PlayerContext context = session.context();
        session.joinFirst(nanos);
        session.held.flushAnswer();
        session.held.flushUse();
        if (!context.tickEndReported()) {
            if (session.engine().protocol() == Protocols.V1_8 && !context.idleFillerHidden()) {
                return; // ViaVersion's own idle packets come on another clock: no telling which one ends a tick
            }
            session.sink().clientTickEnd(nanos);
        }
        session.packets.markInWorld();
        session.packets.markFlying(nanos);
        if (context.ends().moves() == 0 && !context.ticksMissing(nanos)) {
            session.sink().clientFlying(nanos, false, 0, 0, 0, false, 0F, 0F, context.self().tickGround());
            session.setback.noteTeleportAnswers(); // as the bridges after every other flying packet
        }
        session.sink().clientTickDone(nanos);
        if (after != null) {
            after.accept(session);
        }
    }
}
