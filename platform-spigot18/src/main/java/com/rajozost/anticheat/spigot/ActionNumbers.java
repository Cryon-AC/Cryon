package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUseItem;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * The digs and clicks on a modern server, which the server answers by their numbers. A client before 1.19 has none, and
 * ViaVersion gives all of them the same: they get ours ({@link BlockFeed#number}).
 */
final class ActionNumbers {

    private ActionNumbers() {
    }

    static WrapperPlayClientPlayerBlockPlacement useOn(Session session, PacketReceiveEvent event) {
        WrapperPlayClientPlayerBlockPlacement use = new WrapperPlayClientPlayerBlockPlacement(event);
        if (needed(session, event)) {
            use.setSequence(session.blocks().number());
        }
        return use;
    }

    static WrapperPlayClientUseItem use(Session session, PacketReceiveEvent event) {
        WrapperPlayClientUseItem use = new WrapperPlayClientUseItem(event);
        if (needed(session, event)) {
            use.setSequence(session.blocks().number());
        }
        return use;
    }

    static WrapperPlayClientPlayerDigging dig(Session session, PacketReceiveEvent event) {
        WrapperPlayClientPlayerDigging dig = new WrapperPlayClientPlayerDigging(event);
        if (breaks(dig.getAction()) && needed(session, event)) {
            dig.setSequence(session.blocks().number());
        }
        return dig;
    }

    /** The two that may break the block, and that a client numbers. */
    static boolean breaks(DiggingAction action) {
        return action == DiggingAction.START_DIGGING || action == DiggingAction.FINISHED_DIGGING;
    }

    private static boolean needed(Session session, PacketReceiveEvent event) {
        if (session.blocks() == null || session.protocol() >= Protocols.V1_19) {
            return false;
        }
        event.markForReEncode(true);
        return true;
    }
}
