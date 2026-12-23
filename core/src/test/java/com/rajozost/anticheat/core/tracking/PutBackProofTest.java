package com.rajozost.anticheat.core.tracking;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A player that walks on is proven to have sent every tick, also while it clicks the blocks it walks on. */
class PutBackProofTest {

    private static int proven(int protocol, int every, double step) {
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        player.clientVersion(0L, protocol);
        player.serverJoinGame(0L, 1);
        int[] proven = new int[1];
        player.addTickListener((p, n) -> proven[0] += p.spans().movedEveryTick() ? 1 : 0);
        long nanos = 1_000_000_000L;
        short id = -1;
        double x = 0.5D;
        for (int i = 0; i < 200; i++) {
            player.serverTransaction(nanos, 0, id, false);
            player.clientTransaction(nanos + 1, 0, id--, true);
            nanos += 50_000_000L;
            if (every > 0 && i % every == 0) {
                player.placeTarget(nanos, (int) Math.floor(x), 3, 0, 8, 16, 8);
            }
            x += step;
            player.clientFlying(nanos, true, x, 4.0D, 0.5D, false, 0.0F, 0.0F, true);
        }
        return proven[0];
    }

    @Test
    void clickingTheBlocksItWalksOnHidesNoTick() {
        for (int protocol : new int[] {Protocols.V1_9, Protocols.V1_19, Protocols.V1_21}) {
            for (double step : new double[] {0.21D, 0.28D}) {
                int without = proven(protocol, 0, step);
                for (int every : new int[] {10, 4, 1}) {
                    assertEquals(without, proven(protocol, every, step), protocol + " step " + step + " every " + every);
                }
            }
        }
    }
}
