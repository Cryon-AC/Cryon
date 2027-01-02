package com.rajozost.anticheat.recorder;

import com.rajozost.anticheat.core.version.Protocols;
import io.netty.buffer.ByteBuf;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Which release a client is: from ViaVersion on this server, or as ViaVersion on the proxy names it after the join. */
final class ClientVersion {

    private static final String PROXY_DETAILS = "vv:proxy_details";
    private static final int MAX_DETAILS = 1024;
    private static final Pattern VERSION = Pattern.compile("\"version\"\\s*:\\s*(\\d{1,8})\\b");

    private final boolean behindProxy;
    private int protocol;
    private boolean known;

    /** {@code protocol}: ViaVersion's number for the client, or -1 without ViaVersion here. */
    ClientVersion(int protocol, boolean behindProxy) {
        this.behindProxy = behindProxy && protocol < 0;
        this.known = !this.behindProxy;
        this.protocol = protocol < 0 ? Protocols.V1_8 : Protocols.rules(protocol);
    }

    int protocol() {
        return protocol;
    }

    /** The header comment of the traces. */
    String comment() {
        return known ? "fight" : "fight, client version unknown";
    }

    /** A plugin message: only ViaVersion's own is read, and only its version number. */
    void payload(Connection c, ByteBuf buf, long now) {
        if (known || !PROXY_DETAILS.equals(Wire.string(buf)) || buf.readableBytes() > MAX_DETAILS) {
            return;
        }
        Matcher m = VERSION.matcher(buf.toString(StandardCharsets.UTF_8));
        if (m.find()) {
            known = true;
            protocol = Protocols.rules(Integer.parseInt(m.group(1)));
            if (protocol != Protocols.V1_8) {
                c.sink.clientVersion(now, protocol);
            }
        }
    }
}
