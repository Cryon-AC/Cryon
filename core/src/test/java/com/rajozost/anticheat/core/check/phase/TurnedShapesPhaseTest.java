package com.rajozost.anticheat.core.check.phase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

/**
 * The block at 2, 64, 0 turns around a 1.8 client that looks at another of its kind, but not around one that comes from
 * outside.
 */
class TurnedShapesPhaseTest {

    private static final int ANVIL = 145 << 4;
    private static final int TURNED = 145 << 4 | 1;
    private static final int FENCE = 85 << 4;
    private static final int CHEST = 54 << 4 | 2;
    /** Touches the chest at 2, 64, 0, or stands in the 1/16 beside it, and walks on. */
    private static final double[] TOUCHES = {1.6D, 1.7625D, 1.7625D, 1.9D, 2.1D, 2.3D};

    /** Sends these x positions (z 0.5), the player 0.6 wide. */
    private static Map<String, Integer> walk(int protocol, int block, int other, double... xs) {
        return walk(protocol, new int[][] {{2, 64, 0, block}, {3, 64, 2, other}}, xs);
    }

    private static Map<String, Integer> walk(int protocol, int[][] blocks, double... xs) {
        GlitchGuardTest.World world = new GlitchGuardTest.World();
        for (int x = -2; x <= 6; x++) {
            for (int z = -2; z <= 2; z++) {
                world.both(x, 63, z, 1 << 4);
            }
        }
        for (int[] b : blocks) {
            world.both(b[0], b[1], b[2], b[3]);
        }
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

    /** The client has the block it placed at once; until the server answers, it is one the client may have. */
    @Test
    void aBlockJustPlacedIsLookedAtToo() {
        int placed = CHEST | BlockStates.OR_AIR;
        double[] on = {1.6D, 1.8D, 1.82D, 2.0D, 2.2D, 2.4D, 2.6D, 2.8D, 3.0D, 3.2D, 3.4D};
        assertEquals(new TreeMap<>(), walk(Protocols.V1_8, ANVIL, TURNED | BlockStates.OR_AIR, on));
        // It makes another chest a double one, or this one.
        assertEquals(new TreeMap<>(), walk(Protocols.V1_8, chests(4, 2, CHEST, 3, 2, placed), TOUCHES));
        assertEquals(new TreeMap<>(), walk(Protocols.V1_8, chests(2, 1, placed), TOUCHES));
        // One of two blocks.
        assertEquals(new TreeMap<>(), walk(Protocols.V1_8, chests(2, 1, BlockStates.either(FENCE, CHEST)), TOUCHES));
    }

    @Test
    void aBlockJustPlacedWithTheSameShapeTurnsNothing() {
        int placed = CHEST | BlockStates.OR_AIR;
        assertEquals("[PhaseC]", walk(Protocols.V1_8, chests(), TOUCHES).keySet().toString());
        assertEquals("[PhaseC]", walk(Protocols.V1_8, chests(4, 2, placed), TOUCHES).keySet().toString());
        // The one it joins turns or not, but the client comes from outside every shape.
        assertEquals("[PhaseC]", walk(Protocols.V1_8, chests(2, 1, placed), 1.4D, 1.6D, 2.1D).keySet().toString());
        assertEquals("[PhaseD]", walk(Protocols.V1_8, chests(2, 1, placed), 1.4D, 1.6D, 3.5D).keySet().toString());
    }

    /** The chest at 2, 64, 0 and these (x, z, state). */
    private static int[][] chests(int... others) {
        int[][] blocks = new int[1 + others.length / 3][];
        blocks[0] = new int[] {2, 64, 0, CHEST};
        for (int i = 1; i < blocks.length; i++) {
            blocks[i] = new int[] {others[3 * i - 3], 64, others[3 * i - 2], others[3 * i - 1]};
        }
        return blocks;
    }
}
