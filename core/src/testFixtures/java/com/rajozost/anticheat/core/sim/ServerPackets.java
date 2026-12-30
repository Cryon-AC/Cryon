package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;

/** What a simulated server says of the players it moves, in 1.8.8's packets or in a modern server's. */
final class ServerPackets {

    /** A step of 1/32 in the 1/4096 of a modern move. */
    private static final int DELTA = 128;
    private static final double MOTION = 8000.0D;

    private final ConnectionEvents sink;
    private final int protocol;

    ServerPackets(ConnectionEvents sink, int protocol) {
        this.sink = sink;
        this.protocol = protocol;
    }

    boolean modern() {
        return protocol != Protocols.V1_8;
    }

    void spawnPlayer(long nanos, int id, int fixedX, int fixedY, int fixedZ) {
        if (modern()) {
            sink.serverEntitySpawn(nanos, id, -1, fixedX / 32.0D, fixedY / 32.0D, fixedZ / 32.0D);
        } else {
            sink.serverSpawnPlayer(nanos, id, fixedX, fixedY, fixedZ);
        }
    }

    /** Along x, in 1/32 block. */
    void move(long nanos, int id, int fixedX) {
        if (modern()) {
            if (protocol >= Protocols.V26_3) {
                sink.serverEntityStep(nanos, id, 2, false);
            }
            sink.serverEntityDelta(nanos, id, fixedX * DELTA, 0, 0, true);
        } else {
            sink.serverEntityRelativeMove(nanos, id, fixedX, 0, 0, true);
        }
    }

    /** To the client's own player, in 1/8000 block a tick. */
    void knockback(long nanos, int self, int x, int y) {
        if (modern()) {
            sink.serverOwnMotion(nanos, false, x / MOTION, y / MOTION, 0.0D);
        } else {
            sink.serverEntityVelocity(nanos, self, x, y, 0);
        }
    }
}
