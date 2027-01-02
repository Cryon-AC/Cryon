package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.net.InetAddress;

/** What stands between a player and this server, as far as the addresses tell ({@link TcpQueueProbe}). */
enum NetRoute {

    NOT_ASSESSED("not assessed yet (happens every 5 seconds)", ConnectionEvents.PEER_UNKNOWN),
    /** The player's own machine is at the other end of the socket. */
    DIRECT(PeerGuard.Verdict.OWN.text, ConnectionEvents.PEER_PLAYER),
    /** The same, from an address that a few accounts share. */
    SHOWN("direct (a few accounts share this IP)", ConnectionEvents.PEER_PLAYER),
    /** A proxy that ends TCP and tells the player's address: the socket is the way to it, and all of that. */
    FORWARDED("behind TCPShield, HAProxy or another proxy with IP forwarding", ConnectionEvents.PEER_PROXY),
    /** The kernel has no connection from the player's address: PROXY protocol that changes the channel's address. */
    REWRITTEN("behind a proxy that rewrites the address (PROXY protocol)", ConnectionEvents.PEER_PROXY),
    /** The socket shows the way to the last proxy. What stands in front of that one is not known. */
    BUNGEE("behind BungeeCord/Velocity", ConnectionEvents.PEER_PROXY),
    /**
     * Perhaps a proxy, perhaps not: an address translated on the host's own network looks the same, and then the socket
     * shows the whole way to the player.
     */
    RESERVED(PeerGuard.Verdict.RESERVED.text, ConnectionEvents.PEER_PROXY),
    SHARED(PeerGuard.Verdict.SHARED.text, ConnectionEvents.PEER_PROXY),
    /** As {@link #SHARED}, until the connection shows otherwise. */
    HOUSEHOLD(PeerGuard.Verdict.HOUSEHOLD.text, ConnectionEvents.PEER_PROXY),
    UNCONFIRMED(PeerGuard.Verdict.UNCONFIRMED.text, ConnectionEvents.PEER_UNKNOWN);

    /** {@code /cryon net} shows it. */
    final String text;
    /** One of the {@code ConnectionEvents.PEER_*}. */
    final int peer;

    NetRoute(String text, int peer) {
        this.text = text;
        this.peer = peer;
    }

    /** The kernel's round trip of the socket is a part of the way to the player that is known to end at a proxy. */
    boolean measuresProxy() {
        return this == FORWARDED;
    }

    /**
     * @param bungee  {@code bungeecord: true}
     * @param socket  the address at the other end of the socket, or null
     * @param game    the address the game has for the player, which a proxy may have told it, or null before the join
     * @param verdict {@link PeerGuard}'s about {@code socket}, or null if it is not asked
     * @param missing the kernel has no connection with {@code socket} at its other end
     * @param shown   {@link OwnMachine#shown}
     */
    static NetRoute of(boolean bungee, InetAddress socket, InetAddress game, PeerGuard.Verdict verdict,
                       boolean missing, boolean shown) {
        if (bungee) {
            return BUNGEE;
        }
        if (socket == null || game == null) {
            return NOT_ASSESSED;
        }
        if (!socket.equals(game)) {
            return FORWARDED;
        }
        if (missing) {
            return REWRITTEN;
        }
        if (verdict == null) {
            return PeerGuard.reserved(socket) ? RESERVED : UNCONFIRMED;
        }
        switch (verdict) {
            case OWN:
                return DIRECT;
            case RESERVED:
                return RESERVED;
            case HOUSEHOLD:
                return shown ? SHOWN : HOUSEHOLD;
            case SHARED:
                return SHARED;
            default:
                return UNCONFIRMED;
        }
    }
}
