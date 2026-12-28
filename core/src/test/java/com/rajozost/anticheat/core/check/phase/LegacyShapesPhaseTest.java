package com.rajozost.anticheat.core.check.phase;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

/** PhaseC and PhaseD judge a 1.7 client by the shapes 1.7.10 has, and by the blocks ViaRewind sends it. */
class LegacyShapesPhaseTest {

    private static final int CARPET = 171 << 4;
    private static final int CAKE = 92 << 4;
    private static final int CHEST = 54 << 4 | 2;
    private static final int FENCE = 188 << 4;
    /** A gate that is shut and powered, facing south. */
    private static final int POWERED_GATE = 107 << 4 | 8;

    /** Walks 0.2 a tick along x 0.5 to 2.9 with its feet at {@code y}; the block is at 2, 64, 0. */
    private static Map<String, Integer> walk(int protocol, int block, double y) {
        GlitchGuardTest.World world = new GlitchGuardTest.World();
        for (int x = -2; x <= 5; x++) {
            for (int z = -2; z <= 2; z++) {
                world.both(x, 63, z, 1 << 4);
            }
        }
        world.both(2, 64, 0, block);
        Map<String, Integer> flags = new TreeMap<>();
        PhaseChecks phase = new PhaseChecks(CheckConfig::defaults, v -> flags.merge(v.check.id(), 1, Integer::sum));
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        player.addTickListener(phase);
        player.clientVersion(0L, protocol);
        player.serverJoinGame(0L, 1);
        for (int i = 0; i <= 12; i++) {
            player.clientFlying((i + 20) * 50_000_000L, true, 0.5D + 0.2D * i, y, 0.5D, true, 0.0F, 0.0F, true);
            phase.drain((bx, by, bz, acked) -> false, world, false);
        }
        return flags;
    }

    private static void check(boolean legit17, boolean legit18, int block, double y) {
        Map<String, Integer> old = walk(Protocols.V1_7_6, block, y);
        assertEquals(legit17, old.isEmpty(), "1.7.10, block " + (block >> 4) + " at " + y + ": " + old);
        Map<String, Integer> now = walk(Protocols.V1_8, block, y);
        assertEquals(legit18, now.isEmpty(), "1.8.9, block " + (block >> 4) + " at " + y + ": " + now);
    }

    /** 1.7.10's carpet has no height: its player stays on the floor under it (it was set back for that). */
    @Test
    void aCarpetIsFlatOn17() {
        check(true, false, CARPET, 64.0D);
        check(true, true, CARPET, 64.0625D);
    }

    @Test
    void aCakeIsLowerOn17() {
        check(true, false, CAKE, 64.4375D);
        check(false, false, CAKE, 64.4D);
        check(true, true, CAKE, 64.5D);
    }

    /** What both versions have is judged for both. */
    @Test
    void otherShapesStopA17ClientToo() {
        check(false, false, CHEST, 64.0D);
        check(false, false, FENCE, 64.0D);
        check(false, false, POWERED_GATE, 64.0D);
    }
}
