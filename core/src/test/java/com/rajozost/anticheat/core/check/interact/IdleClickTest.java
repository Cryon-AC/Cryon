package com.rajozost.anticheat.core.check.interact;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.tracking.ClientWorld;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A client before 1.21.2 that stands still clicks a block, and a second later the packet that ends its tick comes: the
 * click is judged then, among the blocks the client had when it clicked.
 */
class IdleClickTest implements ClientBlocks.World {

    private static final int STONE = BlockTable.FIRST;
    private static final BlockTable TABLE;

    static {
        BlockTable.Builder stone = new BlockTable.Builder();
        double[] cube = {0, 0, 0, 1, 1, 1};
        stone.add(cube, cube, 0.6F, 1F, 1F, 0, 0);
        TABLE = stone.build();
    }

    /** The heights and depths of the stones, straight ahead. */
    private final Set<Integer> stones = new HashSet<>();
    private final List<Violation> raised = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
    private final BlockClickChecks checks = new BlockClickChecks(CheckConfig::defaults, raised::add);
    private final ClientBlocks blocks = new ClientBlocks(TABLE);
    private final ClientWorld lane = new ClientWorld(TABLE, this).of(blocks, Protocols.V1_21);
    private long now = 1_000_000_000L;
    private short ping;

    private void answersAPing() {
        player.serverTransaction(now, 0, --ping, false);
        player.clientTransaction(now, 0, ping, true);
    }

    private void drain() {
        now += 50_000_000L;
        blocks.settle(this, player.latency().ackedSequence(), true, checks.answeredBefore());
        checks.drain(lane);
    }

    private void moves(double x) {
        player.clientFlying(now, true, x, 64.0D, 0.5D, true, 0.0F, 0.0F, true);
        drain();
    }

    private void clicks(int z) {
        player.clientClickPoint(now, false, 0, 65, z, 2, 0.5F, 0.62F, 0.0F);
        player.clientBlockPlace(now, 2);
    }

    private void placed(int z) {
        answersAPing();
        stones.add(z);
        blocks.sent(0, 65, z, STONE, player.latency().sentSequence());
        answersAPing();
        drain();
    }

    @Test
    void amongTheBlocksOfItsTime() {
        player.serverVersion(now, Protocols.V1_21);
        player.clientVersion(now, Protocols.V1_21);
        player.addListeners(checks);
        player.serverJoinGame(now, 1);
        player.serverGameMode(now, ConnectionEvents.GAME_MODE_SURVIVAL);
        player.serverTeleport(now, 1, 0.5D, 64.0D, 0.5D, 0.0D, 0.0D, 0.0D, 0.0F, 0.0F, 0);
        player.clientTeleportConfirm(now, 1);
        player.clientFlying(now, true, 0.5D, 64.0D, 0.5D, true, 0.0F, 0.0F, false);
        stones.add(4);
        answersAPing();
        moves(0.5D);
        moves(0.5D);
        // It builds towards itself, each block against the one before.
        clicks(4);
        placed(3);
        clicks(3);
        placed(2);
        for (int i = 0; i < 10; i++) {
            answersAPing();
            drain();
        }
        moves(0.5D);
        assertEquals(new ArrayList<>(), raised);
        assertEquals(2L, checks.judged());
        clicks(4);
        moves(0.5D);
        assertEquals(1, raised.size());
        assertEquals(CheckType.INTERACT_A, raised.get(0).check);
    }

    @Override
    public int state(int x, int y, int z) {
        return x == 0 && y == 65 && stones.contains(z) ? STONE : 0;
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
