package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.rajozost.anticheat.core.ConnectionEvents;

/** What an {@code S19 EntityStatus} of a 1.8 server tells the client. Network thread. */
final class EntityStatuses {

    private static final int HURT = 2;
    /** Of the own entity: {@code EntityLivingBase.handleStatusUpdate} runs {@code onDeath} on the client. */
    private static final int DEAD = 3;
    /** The server finished what the player ate or drank: the client stops using it. */
    static final int USE_DONE = 9;

    private EntityStatuses() {
    }

    static void sent(PacketSendEvent event, Session session, ConnectionEvents sink, long now) {
        WrapperPlayServerEntityStatus packet = new WrapperPlayServerEntityStatus(event);
        int status = packet.getStatus();
        if (status == HURT) {
            NearLooks.cue(session, now, packet.getEntityId(), ConnectionEvents.CUE_HURT);
        } else if ((status == DEAD || status == USE_DONE) && packet.getEntityId() == session.context().selfEntityId()) {
            if (status == DEAD) {
                sink.serverSelfDeath(now);
            } else {
                sink.serverUseDone(now);
            }
            OutboundBridge.schedulePostTransaction(event, session);
        }
    }
}
