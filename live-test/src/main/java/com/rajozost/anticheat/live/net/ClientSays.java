package com.rajozost.anticheat.live.net;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** What a bot says of itself in the configuration phase, before it joins: its brand, its settings and its channels. */
public final class ClientSays {

    /** As the game without mods does. */
    public static final ClientSays VANILLA = new ClientSays("vanilla");
    /** Nothing at all, which no client does. */
    public static final ClientSays NOTHING = new ClientSays(null);

    private final String brand;
    private final String[] channels;

    public ClientSays(String brand, String... channels) {
        this.brand = brand;
        this.channels = channels;
    }

    /** {@code ClientHandshakePacketListenerImpl.handleLoginFinished}; a mod loader's channels after it. */
    void send(Connection to) throws IOException {
        if (brand == null) {
            return;
        }
        int payload = Connection.BOTS < OlderClient.PROTOCOL_1_20_6 ? 0x01 : 0x02;
        to.send(payload, new Buf().writeString("minecraft:brand").writeString(brand));
        // Client Information: locale, view distance, chat mode, colours, skin parts, main hand, filtering, listing,
        // particles.
        Buf settings = new Buf().writeString("en_us").writeByte(4).writeVarInt(0).writeBoolean(true).writeByte(0x7F)
                .writeVarInt(1).writeBoolean(false).writeBoolean(true);
        to.send(0x00, Connection.BOTS <= OlderClient.PROTOCOL ? settings : settings.writeVarInt(0));
        if (channels.length > 0) {
            Buf register = new Buf().writeString("minecraft:register");
            for (byte b : String.join("\0", channels).getBytes(StandardCharsets.UTF_8)) {
                register.writeByte(b);
            }
            to.send(payload, register);
        }
    }
}
