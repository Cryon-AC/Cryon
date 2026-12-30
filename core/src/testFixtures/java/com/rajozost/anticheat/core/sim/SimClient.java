package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayList;
import java.util.List;

/** A simulated client's release, its way to the server, and the server's release. */
public final class SimClient {

    public final int protocol;
    /** Its idle ticks are filled by ViaVersion's own clock. */
    public final boolean filler;
    /** Every tick ends with a packet the server sees. */
    public final boolean tickEnd;
    public final int server;

    /** Through ViaVersion on a 1.8.8 server; 1.8.9 itself. */
    public SimClient(int protocol, boolean filler, boolean tickEnd) {
        this(protocol, filler, tickEnd, Protocols.V1_8);
    }

    private SimClient(int protocol, boolean filler, boolean tickEnd, int server) {
        this.protocol = protocol;
        this.filler = filler;
        this.tickEnd = tickEnd;
        this.server = server;
    }

    /** On a modern server, which sees every tick a 1.21.2+ client ends. */
    public static SimClient on(int server, int protocol) {
        return new SimClient(protocol, false, Protocols.sendsTickEnd(protocol), server);
    }

    /** Players of modern servers: of the server's release and older. */
    public static List<SimClient> modern() {
        List<SimClient> list = new ArrayList<>();
        list.add(on(Protocols.V1_20_3, Protocols.V1_20_3));
        list.add(on(Protocols.V1_20_5, Protocols.V1_20_5));
        list.add(on(Protocols.V1_21_11, Protocols.V1_21));
        list.add(on(Protocols.V1_21_11, Protocols.V1_21_11));
        list.add(on(Protocols.V26_4, Protocols.V26_4));
        return list;
    }

    /** Each release through ViaVersion on a 1.8.8 server, a 1.21.2+ one also with the tick end; then {@link #modern}. */
    public static List<SimClient> all(int... protocols) {
        List<SimClient> list = new ArrayList<>();
        for (int protocol : protocols) {
            list.add(new SimClient(protocol, false, false));
            if (Protocols.sendsTickEnd(protocol)) {
                list.add(new SimClient(protocol, false, true));
            }
        }
        list.addAll(modern());
        return list;
    }

    /** It sends nothing in a tick in which nothing changed. */
    public boolean skipsTicks() {
        return Protocols.skipsTicks(protocol, tickEnd);
    }

    @Override
    public String toString() {
        return Protocols.name(protocol) + (filler ? " filler" : "") + (tickEnd ? " tick end" : "")
                + (server == Protocols.V1_8 ? "" : " on " + Protocols.name(server));
    }
}
