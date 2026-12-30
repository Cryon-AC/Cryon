package com.rajozost.anticheat.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.sim.ModernClientSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** On a modern server: no move is proof that a client left no tick out where it did, and most of the others are. */
class ModernMoveProofTest {

    private static final int[] RELEASES = {763, 764, 765, Protocols.V1_20_5, Protocols.V1_21};
    private static final int TICKS = 6_000;

    /** Farther than a tick from rest leads on level ground, and nearer than any sprint is. */
    private static final double RUNS = 0.2D;

    /** Ticks behind one that was left out, and those of them with a proof that none was. */
    private long behind;
    private long denied;
    /** Other ticks of a run that did not begin or end a jump, and those of them with a proof. */
    private long ran;
    private long proven;

    private void play(int protocol, long seed, int features) {
        PlayerContext player = new PlayerContext(new UUID(protocol, seed), "t");
        ModernMovementSimulation sim = new ModernMovementSimulation(protocol, seed, TICKS, Cheat.NONE, false, features, 0,
                player);
        sim.server = Protocols.V1_21;
        long[] idle = new long[1];
        double[] last = new double[3];
        player.addTickListener((p, nanos) -> {
            boolean proof = p.spans().movedEveryTick();
            double moved = Math.hypot(p.self().x() - last[0], p.self().z() - last[2]);
            if (sim.idle > idle[0]) {
                behind++;
                denied += proof ? 1 : 0;
            } else if (moved > RUNS && p.self().y() <= last[1] && !p.pushMayBeUnseen()) {
                ran++;
                proven += proof ? 1 : 0;
            }
            idle[0] = sim.idle;
            last[0] = p.self().x();
            last[1] = p.self().y();
            last[2] = p.self().z();
        });
        sim.run();
    }

    @Test
    void noTickIsDenied() {
        int everything = ModernClientSimulation.SURFACES | ModernClientSimulation.JOINS | ModernClientSimulation.SHAPES;
        for (int protocol : RELEASES) {
            for (long seed = 1; seed <= 12; seed++) {
                play(protocol, seed, seed % 2 == 0 ? 0 : everything);
                assertEquals(0L, denied, protocol + " seed " + seed);
            }
        }
        System.out.println("PROOF " + behind + " behind one left out, of " + ran + " others that ran " + proven);
        assertTrue(behind > 1_000, "left out " + behind);
        // The others let go of an item, held the sneak key just before, or ran where a block hangs at their head.
        assertTrue(proven > 0.8D * ran, proven + " of " + ran);
    }

    private enum Way { LEGS, FAR_PISTON, PISTON, GLIDE, TRIDENT, BOAT, SILENCE, SNEAK, PUSH }

    /** It stands, and then moves half a block level in one tick. */
    private static boolean proof(Way way, int server) {
        PlayerContext player = new PlayerContext(new UUID(0L, 1L), "t");
        long nanos = 1_000_000_000L;
        player.serverVersion(nanos, server);
        player.clientVersion(nanos, Protocols.V1_21);
        player.serverJoinGame(nanos, 1);
        player.serverGameMode(nanos, ConnectionEvents.GAME_MODE_SURVIVAL);
        boolean[] proof = new boolean[1];
        player.addTickListener((p, n) -> proof[0] = p.spans().movedEveryTick());
        short id = -1;
        for (int i = 0; i < 40; i++) {
            nanos += 50_000_000L;
            player.serverTransaction(nanos, 0, id, false);
            player.clientTransaction(nanos, 0, id--, true);
            if (i == 20 && way == Way.BOAT) {
                player.serverEntityBody(nanos, 7, 1.8D, 64.0D, 0.5D, 0.6875D, 0.5625D);
            }
            if (i == 30 && (way == Way.PISTON || way == Way.FAR_PISTON)) {
                player.serverPiston(nanos, way == Way.PISTON ? -12 : -40, 64, 0);
            }
            if (i % 20 == 0 || i == 38) {
                player.clientFlying(nanos, true, 0.5D, 64.0D, 0.5D, false, 0.0F, 0.0F, true);
            }
        }
        nanos += way == Way.SILENCE ? 2_000_000_000L : 50_000_000L;
        if (way == Way.GLIDE) {
            player.clientEntityAction(nanos, ConnectionEvents.ACTION_START_GLIDING);
        } else if (way == Way.TRIDENT) {
            player.clientDigging(nanos, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        } else if (way == Way.SNEAK) {
            player.clientEntityAction(nanos, ConnectionEvents.ACTION_START_SNEAKING);
        } else if (way == Way.PUSH) {
            player.serverEntityVelocity(nanos, 1, 4000, 0, 0);
        }
        player.clientFlying(nanos, true, 1.0D, 64.0D, 0.5D, false, 0.0F, 0.0F, true);
        return proof[0];
    }

    @Test
    void onlyItsLegsProve() {
        for (Way way : Way.values()) {
            assertEquals(way == Way.LEGS || way == Way.FAR_PISTON, proof(way, Protocols.V1_21), way.toString());
        }
        // The same client on a 1.8.8 server.
        assertTrue(proof(Way.LEGS, Protocols.V1_8));
        assertTrue(proof(Way.FAR_PISTON, Protocols.V1_8));
        assertFalse(proof(Way.PISTON, Protocols.V1_8));
    }
}
