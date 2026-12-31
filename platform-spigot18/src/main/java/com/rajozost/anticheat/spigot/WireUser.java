package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;

/**
 * A 1.8 client of a modern server, as {@link ClientWire} reads it: what is sent to it is written in its own protocol,
 * behind ViaVersion's encoder, where a 1.8.8 server's PacketEvents writes. PacketEvents' own {@link #joined} is the user
 * of the server's side of the same connection.
 */
final class WireUser extends User {

    final User joined;
    /** The Bukkit player, once it has joined. */
    volatile Object player;
    volatile ClientWire wire;

    WireUser(User joined) {
        super(joined.getChannel(), ConnectionState.PLAY, ClientVersion.V_1_8, joined.getProfile());
        this.joined = joined;
    }

    /** The version {@link ClientWire}'s events are read in. */
    @Override
    public ClientVersion getPacketVersion() {
        return ClientVersion.V_1_8;
    }

    @Override
    public void sendPacket(Object buffer) {
        write(buffer, true, true);
    }

    @Override
    public void sendPacket(PacketWrapper<?> packet) {
        write(encoded(packet), true, true);
    }

    @Override
    public void sendPacketSilently(Object buffer) {
        write(buffer, false, true);
    }

    @Override
    public void sendPacketSilently(PacketWrapper<?> packet) {
        write(encoded(packet), false, true);
    }

    @Override
    public void writePacket(Object buffer) {
        write(buffer, true, false);
    }

    @Override
    public void writePacket(PacketWrapper<?> packet) {
        write(encoded(packet), true, false);
    }

    @Override
    public void writePacketSilently(Object buffer) {
        write(buffer, false, false);
    }

    @Override
    public void writePacketSilently(PacketWrapper<?> packet) {
        write(encoded(packet), false, false);
    }

    /** {@code told}: through {@link ClientWire}, as a packet of the server's. */
    private void write(Object buffer, boolean told, boolean flush) {
        ChannelHandlerContext from = ((Channel) getChannel()).pipeline()
                .context(told ? ViaAttributeTap.VIA_ENCODER : ClientWire.OUT);
        if (from == null) {
            ByteBufHelper.release(buffer); // the connection closed
        } else if (flush) {
            from.writeAndFlush(buffer);
        } else {
            from.write(buffer);
        }
    }

    private Object encoded(PacketWrapper<?> packet) {
        packet.prepareForSend(getChannel(), true, true); // in the client's version, not the server's
        Object buffer = packet.getBuffer();
        packet.setBuffer(null);
        return buffer;
    }
}
