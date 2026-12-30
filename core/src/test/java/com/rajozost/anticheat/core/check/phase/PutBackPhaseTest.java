package com.rajozost.anticheat.core.check.phase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.tracking.ClientWorld;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

/** Phase and a 1.19+ client that may be put back where it changed a block: no way through a block. */
class PutBackPhaseTest {

    private static final int STONE = 1;
    private static final int DOOR = 64;
    private static final int ENDER_CHEST = 130;
    private static final int[] RELEASES = {759, 763, 767, 774};

    /** Air over a floor, with a wall of one block, two high, across z = 5. */
    private static final class World implements PredictionWorld, BlockView {
        final int wall;

        World(int wall) {
            this.wall = wall;
        }

        @Override
        public boolean legacy() {
            return false;
        }

        @Override
        public int state(int x, int y, int z) {
            if (y < 1) {
                return STONE << 4;
            }
            // The upper half of a door has the 8 bit; closed, on the north side of its cell.
            return z != 5 || y > 2 ? 0 : wall << 4 | (wall != DOOR ? 2 : y == 2 ? 8 : 1);
        }

        @Override
        public boolean solid(int x, int y, int z, long acked) {
            return state(x, y, z) >>> 4 == STONE;
        }

        @Override
        public void at(long acked) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    private enum Act { NOTHING, CLICK, DIG }

    /** Walks from z = 4.3 to z = 7 and does {@code act} at the cell it stands in and the wall's, every tick. */
    private static Map<String, Integer> walk(int protocol, int wall, Act act, double forward, double back) {
        Map<String, Integer> flags = new TreeMap<>();
        PhaseChecks phase = new PhaseChecks(CheckConfig::defaults, v -> flags.merge(v.check.id(), 1, Integer::sum));
        World world = new World(wall);
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        player.addTickListener(phase);
        player.clientVersion(0L, protocol);
        player.serverJoinGame(0L, 1);
        long nanos = 1_000_000_000L;
        short id = -1;
        double z = 4.3D;
        for (int i = 0; z < 7.0D; i++) {
            player.serverTransaction(nanos, 0, id, false);
            player.clientTransaction(nanos, 0, id--, true);
            if (i > 0 && act != Act.NOTHING) {
                for (int cell : new int[] {(int) Math.floor(z), 5}) {
                    if (act == Act.CLICK) {
                        player.clientBlockPlace(nanos, 1);
                        player.placeTarget(nanos, 0, 1, cell, 8, 8, 8);
                    } else {
                        player.clientDigging(nanos, ConnectionEvents.DIG_START);
                        player.digTarget(nanos, 0, 1, cell, STONE, 0, 0);
                    }
                }
            }
            player.clientFlying(nanos, true, 0.5D, 1.0D, z, false, 0.0F, 0.0F, true);
            phase.drain(world, world, false);
            nanos += 50_000_000L;
            z += i % 2 == 0 ? forward : -back;
        }
        return flags;
    }

    @Test
    void clicksAndDigsAreNoWayThroughAWall() {
        for (int protocol : RELEASES) {
            for (int wall : new int[] {STONE, ENDER_CHEST, DOOR}) {
                for (double[] step : new double[][] {{0.25D, 0.05D}, {0.2D, -0.2D}, {2.5D, 0.05D}}) {
                    String what = protocol + " wall " + wall + " step " + step[0];
                    Map<String, Integer> plain = walk(protocol, wall, Act.NOTHING, step[0], step[1]);
                    assertTrue(!plain.isEmpty(), what + ": not flagged without a click either");
                    for (Act act : new Act[] {Act.CLICK, Act.DIG}) {
                        assertEquals(plain.keySet(), walk(protocol, wall, act, step[0], step[1]).keySet(),
                                what + " " + act);
                    }
                }
            }
        }
    }

    /** Down a hole in blocks the server keeps, and back up where it dug: one failure from the last position, none from there. */
    @Test
    void putBackOutOfTheBlockItDug() {
        for (int protocol : RELEASES) {
            Map<String, Integer> flags = new TreeMap<>();
            PhaseChecks phase = new PhaseChecks(CheckConfig::defaults,
                    v -> flags.merge(v.check.id(), 1, Integer::sum));
            boolean[] dug = {true};
            BlockView view = (x, y, z, acked) -> y < 1 && !(dug[0] && x == 0 && z == 0 && y > -3)
                    || !dug[0] && y == 2 && x != 0;
            PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
            player.addTickListener(phase);
            player.clientVersion(0L, protocol);
            player.serverJoinGame(0L, 1);
            double[] height = {1.0D, 1.0D, 0.9216D, 0.76636D, 0.53584D, 1.0D, 1.0D};
            long nanos = 1_000_000_000L;
            short id = -1;
            for (int i = 0; i < height.length; i++) {
                player.serverTransaction(nanos, 0, id, false);
                player.clientTransaction(nanos, 0, id--, true);
                player.clientFlying(nanos, true, 0.5D + 1.0E-3D * i, height[i], 0.5D, false, 0.0F, 0.0F, false);
                if (i == 1) {
                    player.clientDigging(nanos, ConnectionEvents.DIG_START);
                    player.digTarget(nanos, 0, 0, 0, STONE, 0, 0);
                }
                dug[0] = i < 4;
                phase.drain(view, false);
                nanos += 50_000_000L;
            }
            assertEquals("{}", flags.toString(), protocol + "");
        }
    }

    /** A modern server with a stone floor, on which only what the client places changes: {@code placed}. */
    private static final class Hanging implements ClientBlocks.World {
        boolean placed;

        @Override
        public int state(int x, int y, int z) {
            return y < 1 || placed && x == 0 && y == 1 && z == 0 ? BlockTable.FIRST : 0;
        }

        @Override
        public boolean unsent(int x, int y, int z) {
            return false;
        }

        @Override
        public boolean breaks(int x, int y, int z) {
            return false;
        }

        @Override
        public int block(int x, int y, int z) {
            return 0;
        }

        @Override
        public int handled() {
            return -1;
        }
    }

    /**
     * The server hangs while the client places 30 blocks from 30 places. It refuses the first, which puts the client back
     * to where it stood then: inside the second, which it places beside that.
     */
    @Test
    void putBackIntoWhatItPlacedWhileTheServerHung() {
        BlockTable.Builder stone = new BlockTable.Builder();
        double[] cube = {0, 0, 0, 1, 1, 1};
        stone.add(cube, cube, 0.6F, 1F, 1F, 0, 0);
        BlockTable table = stone.build();
        Map<String, Integer> flags = new TreeMap<>();
        PhaseChecks phase = new PhaseChecks(CheckConfig::defaults, v -> flags.merge(v.detail, 1, Integer::sum));
        PlayerContext player = new PlayerContext(new UUID(0, 1), "t");
        long nanos = 1_000_000_000L;
        player.serverVersion(nanos, Protocols.V1_21);
        player.clientVersion(nanos, Protocols.V1_21);
        player.addTickListener(phase);
        player.serverJoinGame(nanos, 1);
        Hanging server = new Hanging();
        ClientBlocks blocks = new ClientBlocks(table);
        ClientWorld client = new ClientWorld(table, server).of(blocks, Protocols.V1_21);
        short ping = -1;
        for (int i = 0; i < 3; i++) {
            player.serverTransaction(nanos, 0, ping, false);
            player.clientTransaction(nanos, 0, ping--, true);
            player.clientFlying(nanos += 50_000_000L, true, 1.2D, 1.0D, 0.5D, false, 0.0F, 0.0F, true);
        }
        double x = 1.2D;
        for (int i = 0; i < 30; i++) {
            blocks.stands(x, 1.0D, 0.5D);
            boolean second = i == 5;
            blocks.act(ClientBlocks.MAYBE, second ? 0 : 1 + i, 1, second ? 0 : 1, 0, BlockTable.FIRST, i, nanos + 1L,
                    player.latency().ackedSequence(), player.latency().sentSequence());
            x += 0.1D;
            player.clientFlying(nanos += 50_000_000L, true, x, 1.0D, 0.5D, false, 0.0F, 0.0F, true);
        }
        server.placed = true;
        blocks.sent(0, 1, 0, BlockTable.FIRST, player.latency().sentSequence());
        blocks.answered(29, player.latency().sentSequence());
        player.serverTransaction(nanos, 0, ping, false);
        player.clientTransaction(nanos, 0, ping, true);
        for (int i = 0; i < 4; i++) {
            player.clientFlying(nanos += 50_000_000L, true, 1.21D + 0.03D * i, 1.0D, 0.5D, false, 0.0F, 0.0F, true);
        }
        blocks.settle(server, player.latency().ackedSequence(), true, Long.MAX_VALUE);
        phase.drain(client, client, false);
        assertEquals("{}", flags.toString());
        assertTrue(phase.judged() > 25L, "judged " + phase.judged());
    }
}
