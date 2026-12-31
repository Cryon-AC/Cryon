package com.rajozost.anticheat.core.check.interact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.tracking.ClientWorld;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A client whose eye is in a leg of the scaffolding it stands in clicks the plate above it. Its pick begins 0.0045
 * along the look ({@code VoxelShape.clip}): from closer than that to the side of the leg it does not see the leg. What it
 * hits from inside is hit where the pick begins, with a spear a part of the spear's own, longer ray.
 */
class InsideAPartTest implements ClientBlocks.World {

    private static final int SCAFFOLDING = BlockTable.FIRST;
    private static final BlockTable TABLE;
    private static final int PROTOCOL = Protocols.V1_21_11;

    static {
        BlockTable.Builder table = new BlockTable.Builder();
        double low = 0.125D;
        double high = 0.875D;
        double[] boxes = {0, high, 0, 1, 1, 1, 0, 0, 0, low, 1, low, high, 0, 0, 1, 1, low, 0, 0, high, low, 1, 1,
            high, 0, high, 1, 1, 1};
        table.add(new double[0], boxes, 0.6F, 1F, 1F, 0, BlockTable.INNER_SHAPE);
        TABLE = table.build();
    }

    private final List<Violation> raised = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
    private final BlockClickChecks checks = new BlockClickChecks(CheckConfig::defaults, raised::add);
    private final ClientBlocks blocks = new ClientBlocks(TABLE);
    private final ClientWorld lane = new ClientWorld(TABLE, this).of(blocks, PROTOCOL);
    private long now = 1_000_000_000L;
    private short ping;

    private void moves(double z) {
        player.clientFlying(now, true, 0.06D, 64.0D, z, true, 0.0F, -20.0F, true);
        player.serverTransaction(now, 0, --ping, false);
        player.clientTransaction(now, 0, ping, true);
        now += 50_000_000L;
        blocks.settle(this, player.latency().ackedSequence(), true, checks.answeredBefore());
        checks.drain(lane);
    }

    /** The plate from below; the side is that of the whole block ({@code getInteractionShape}). */
    private void clicksFrom(double z) {
        Vec3 look = LookVector.variant(Protocols.lookFormula(PROTOCOL), 0, 0.0F, -20.0F, new Vec3());
        double way = (65.875D - 64.0D - (double) 1.62F) / look.y;
        player.clientClickPoint(now, false, 0, 65, 0, 2, (float) (0.06D + way * look.x), 0.875F,
                (float) (z + way * look.z));
        player.clientBlockPlace(now, 2);
    }

    /** The leg its eye is in, where a ray of this length begins. */
    private void clicksInside(double z, double ray, boolean spear) {
        Vec3 look = LookVector.variant(Protocols.lookFormula(PROTOCOL), 0, 0.0F, -20.0F, new Vec3());
        player.clientClickPoint(now, false, 0, 65, 0, 2, (float) (0.06D + 0.001D * ray * look.x),
                (float) (64.0D + (double) 1.62F + 0.001D * ray * look.y - 65.0D), (float) (z + 0.001D * ray * look.z));
        if (spear) {
            player.traceUsedItem(now, ConnectionEvents.ITEM_SPEAR, 0);
        }
        player.clientBlockPlace(now, 2);
    }

    private void joins() {
        player.serverVersion(now, PROTOCOL);
        player.clientVersion(now, PROTOCOL);
        player.addListeners(checks);
        player.serverJoinGame(now, 1);
        player.serverGameMode(now, ConnectionEvents.GAME_MODE_SURVIVAL);
        player.serverTeleport(now, 1, 0.06D, 64.0D, 0.05D, 0.0D, 0.0D, 0.0D, 0.0F, 0.0F, 0);
        player.clientTeleportConfirm(now, 1);
        player.clientFlying(now, true, 0.06D, 64.0D, 0.05D, true, 0.0F, -20.0F, false);
        moves(0.05D);
        moves(0.05D);
    }

    @Test
    void aSpearsRayIsLonger() {
        joins();
        for (double ray : new double[] {4.5D, 4.5785D, 6.5D, 10.4D}) {
            clicksInside(0.05D, ray, true);
            moves(0.05D);
        }
        clicksInside(0.05D, 4.5D, false);
        moves(0.05D);
        assertEquals(new ArrayList<>(), raised);
        assertEquals(5L, checks.judged());
        clicksInside(0.05D, 6.5D, false);
        moves(0.05D);
        assertEquals(1, raised.size(), "no other item's is");
        clicksInside(0.05D, 30.0D, true);
        moves(0.05D);
        assertTrue(raised.size() > 1, "a point deep in the block");
    }

    @Test
    void besideTheSideOfTheLeg() {
        player.serverVersion(now, PROTOCOL);
        player.clientVersion(now, PROTOCOL);
        player.addListeners(checks);
        player.serverJoinGame(now, 1);
        player.serverGameMode(now, ConnectionEvents.GAME_MODE_SURVIVAL);
        player.serverTeleport(now, 1, 0.06D, 64.0D, 0.122D, 0.0D, 0.0D, 0.0D, 0.0F, 0.0F, 0);
        player.clientTeleportConfirm(now, 1);
        player.clientFlying(now, true, 0.06D, 64.0D, 0.122D, true, 0.0F, -20.0F, false);
        moves(0.122D);
        moves(0.122D);
        clicksFrom(0.122D);
        moves(0.122D);
        assertEquals(new ArrayList<>(), raised);
        assertEquals(1L, checks.judged());
        moves(0.05D);
        moves(0.05D);
        clicksFrom(0.05D);
        moves(0.05D);
        assertEquals(1, raised.size(), "it sees the leg from inside");
        assertEquals(CheckType.SCAFFOLD_H, raised.get(0).check);
    }

    @Override
    public int state(int x, int y, int z) {
        return x == 0 && y == 65 && z == 0 ? SCAFFOLDING : 0;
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
