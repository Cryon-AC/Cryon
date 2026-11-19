package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPluginMessage;

/**
 * Asks a Forge 1.8.9 client for its mod list (ClientB). The client joined in vanilla mode (this server never started
 * Forge's handshake); {@code HandshakeReset} (discriminator -2) puts its {@code FML|HS} state machine back to hello, and
 * {@code ServerHello} (0, protocol 2, dimension override 0) makes it answer {@code ClientHello} and {@code ModList}
 * (discriminator 2). No server mod list follows, so the client never compares mods and is never kicked by FML; it
 * just waits on a handshake that does not continue, while play goes on. Only sent to clients that registered
 * {@code FML|HS}, after their first tick (the join game is handled by then). Message layout from Forge 1.8.9
 * {@code FMLHandshakeMessage} (protocol facts, no code copied).
 */
final class ForgeProbe {

    private static final byte[] RESET = {(byte) -2, 0};
    private static final byte[] SERVER_HELLO = {0, 2, 0, 0, 0, 0};

    private ForgeProbe() {
    }

    static void send(User user) {
        user.sendPacket(new WrapperPlayServerPluginMessage("FML|HS", RESET.clone()));
        user.sendPacket(new WrapperPlayServerPluginMessage("FML|HS", SERVER_HELLO.clone()));
    }
}
