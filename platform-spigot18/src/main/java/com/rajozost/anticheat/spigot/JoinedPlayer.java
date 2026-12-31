package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;

/**
 * Whom PacketEvents says its packets are from. It hands its handlers the player from the main thread, while the network
 * thread may be replacing them (compression begins as the player joins): the new ones then have none, and every packet of
 * that connection is without a player until it ends.
 */
final class JoinedPlayer {

    private JoinedPlayer() {
    }

    /** Once more, on the network thread, when the handlers are in place. */
    static void keep(Object channel, Object player) {
        ChannelHelper.runInEventLoop(channel, () -> PacketEvents.getAPI().getInjector().setPlayer(channel, player));
    }
}
