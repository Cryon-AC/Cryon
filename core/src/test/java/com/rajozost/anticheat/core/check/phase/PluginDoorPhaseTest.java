package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An iron door a plugin opens on the player's click: until the client has the change, it walks where the server's open
 * leaf already is. The shut door still stops it.
 */
class PluginDoorPhaseTest {
    private static final long TICK = 50_000_000L;
    private static final int SEQUENCE = 9;
    /** Its box is the west 0.1875 of the cell at 2, 64, 0; open, the north 0.1875. */
    private static final int SHUT = 71 << 4;
    private static final int OPEN = SHUT | 4;
    private static final int TOP = 71 << 4 | 8;

    private final BlockSync sync = new BlockSync();
    private int door = SHUT;
    private long now = 100 * TICK;
    private final List<Violation> flags = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "sim");
    private final PhaseChecks checks = new PhaseChecks(CheckConfig::defaults, flags::add);

    private final class World implements PredictionWorld {
        private long tick;

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public void at(long ackedSequence, long tickNanos) {
            tick = tickNanos;
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        @Override
        public int state(int x, int y, int z) {
            if (y < 64) {
                return 1 << 4;
            }
            int state = x == 2 && z == 0 ? y == 64 ? door : y == 65 ? TOP : 0 : 0;
            return sync.clientState(x, y, z, state, null, SEQUENCE - 1, now, tick);
        }
    }

    private final World world = new World();

    PluginDoorPhaseTest() {
        sync.chunkLoaded(0, 0, 1, 0);
        sync.chunkLoaded(0, -1, 1, 0);
        player.addTickListener(checks);
        player.serverJoinGame(0L, 7);
    }

    private void move(double x, double z) {
        now += TICK;
        player.clientFlying(now, true, x, 64.0D, z, true, 0.0F, 0.0F, true);
    }

    private void clickUpperHalf() {
        sync.blockClicked(2, 64, 0, BlockSync.ACTIVATE_BELOW, SEQUENCE, now, SEQUENCE - 1);
        sync.blockClicked(2, 65, 0, BlockSync.ACTIVATE_HERE, SEQUENCE, now, SEQUENCE - 1);
    }

    private void serverOpens() {
        sync.activationSeen(2, 65, 0, TOP);
        sync.activationSeen(2, 64, 0, SHUT);
        door = OPEN;
    }

    private void drain() {
        checks.drain((x, y, z, acked) -> false, world, false);
    }

    @Test
    void walkingWhereTheServersOpenLeafIsAsItOpensIsNoPhase() {
        move(2.6D, -0.5D);
        drain();
        clickUpperHalf();
        move(2.6D, 0.1D);
        serverOpens();
        drain();
        sync.blockSent(2, 64, 0, OPEN, SEQUENCE, now + 1, SEQUENCE - 1);
        move(2.6D, 0.2D);
        drain();
        assertEquals(2, checks.judged());
        assertTrue(flags.isEmpty(), "failed: " + flags);
    }

    @Test
    void walkingIntoTheShutDoorBeforeTheClientHasItOpenIsPhase() {
        move(1.7D, 0.5D);
        drain();
        clickUpperHalf();
        move(1.9D, 0.5D);
        serverOpens();
        drain();
        assertEquals(1, flags.size());
        assertEquals("PhaseC", flags.get(0).check.id());
    }
}
