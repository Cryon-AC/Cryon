package com.rajozost.anticheat.core.check.phase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

/** The anvil at 2, 64, 0 turns around a 1.8 client that looks at another anvil, but not for one that comes from outside. */
class TurnedShapesPhaseTest {

    private static final int ANVIL = 145 << 4;
    private static final int TURNED = 145 << 4 | 1;
    private static final int FENCE = 85 << 4;

    /** Sends these x positions (z 0.5), the player 0.6 wide. */
    private static Map<String, Integer> walk(int protocol, int block, int other, double... xs) {
        GlitchGuardTest.World world = new GlitchGuardTest.World();
        for (int x = -2; x <= 6; x++) {
            for (int z = -2; z <= 2; z++) {
                world.both(x, 63, z, 1 << 4);
            }
        }
        world.both(2, 64, 0, block);
        world.both(3, 64, 2, other);
        Map<String, Integer> flags = new TreeMap<>();
        PhaseChecks phase = new PhaseChecks(CheckConfig::defaults, v -> flags.merge(v.check.id(), 1, Integer::sum));
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        player.addTickListener(phase);
        player.clientVersion(0L, protocol);
        player.serverJoinGame(0L, 1);
        for (int i = 0; i < xs.length; i++) {
            player.clientFlying((i + 20) * 50_000_000L, true, xs[i], 64.0D, 0.5D, true, 0.0F, 0.0F, true);
            phase.drain((bx, by, bz, acked) -> false, world, false);
        }
        return flags;
    }

    /** It stood in the 1/8 beside the anvil that the other shape fills, looked at one that is turned, and walked on. */
    @Test
    void whoStoodInTheOtherShapeWalksOn() {
        double[] on = {1.6D, 1.8D, 1.82D, 2.0D, 2.2D, 2.4D, 2.6D, 2.8D, 3.0D, 3.2D, 3.4D};
        assertEquals(new TreeMap<>(), walk(Protocols.V1_8, ANVIL, TURNED, on));
        assertTrue(walk(Protocols.V1_8, FENCE, TURNED, on).containsKey("PhaseC"), "a fence never turns");
        assertTrue(walk(Protocols.V1_8, ANVIL, ANVIL, on).containsKey("PhaseC"), "no other shape near");
    }

    @Test
    void fromOutsideEveryShapeItIsAWall() {
        assertEquals("[PhaseC]", walk(Protocols.V1_8, ANVIL, TURNED, 1.2D, 1.5D, 2.2D).keySet().toString());
        assertEquals("[PhaseD]", walk(Protocols.V1_8, ANVIL, TURNED, 1.2D, 1.5D, 3.5D).keySet().toString());
    }
}
