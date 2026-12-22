package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * InteractE: the dug face must face the eye. The player stands at (0.5, 64, 0.5), eye 65.62, position exact.
 * Faces are 1.8 {@code EnumFacing} indices: 0 down, 1 up, 2 north, 3 south, 4 west, 5 east.
 */
class InteractFaceTest {

    private static final long MS = 1_000_000L;
    private static final int STONE = 1;
    private static final int SLAB = 44;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final InteractChecks checks = new InteractChecks(CheckConfig::defaults, raised::add);
    private long now;
    private float yaw;

    InteractFaceTest() {
        ctx.addPlaceListener(checks);
        ctx.addDigListener(checks);
        ctx.addTickListener(checks);
        ctx.addPacketFieldListener(checks);
        ctx.serverJoinGame(now, 1);
        ctx.serverPlayerPosLook(now, 0.5, 64, 0.5, 0F, 0F, 0);
        ctx.clientFlying(now += MS, true, 0.5, 64, 0.5, true, 0F, 0F, false);
        ctx.serverTransaction(now += MS, 0, (short) -1, false);
        ctx.clientTransaction(now += MS, 0, (short) -1, true);
        for (int i = 0; i < 80; i++) {
            tick();
        }
    }

    private void tick() {
        yaw += 0.15F;
        ctx.clientFlying(now += 50 * MS, true, 0.5, 64, 0.5, true, yaw, 10F, true);
    }

    /** A dig as the platform writes it: raw fields, the packet, then what it dug. */
    private void dig(int action, int x, int y, int z, int face, int blockId) {
        ctx.clientRawFields(now += MS, ConnectionEvents.RAW_DIG, action, x, y, z, face);
        ctx.clientDigging(now, action);
        ctx.digTarget(now, x, y, z, blockId, 0, 0);
        tick();
    }

    private long failures() {
        return checks.failures(CheckType.INTERACT_E);
    }

    @Test
    void visibleFacesPass() {
        dig(ConnectionEvents.DIG_START, 3, 64, 0, 4, STONE); // west face of a block to the east
        dig(ConnectionEvents.DIG_FINISH, 3, 64, 0, 4, STONE);
        dig(ConnectionEvents.DIG_START, 0, 63, 0, 1, STONE); // top of the block under the feet
        dig(ConnectionEvents.DIG_START, 0, 66, 0, 0, STONE); // bottom of the block above the head
        dig(ConnectionEvents.DIG_START, 0, 64, -2, 3, STONE); // south face of a block to the north
        dig(ConnectionEvents.DIG_START, -2, 65, 0, 5, STONE); // east face of a block to the west
        dig(ConnectionEvents.DIG_START, 0, 64, 2, 2, STONE); // north face of a block to the south
        assertEquals(0, failures());
        assertEquals(7, checks.facesJudged());
    }

    @Test
    void facesBehindTheEyeFail() {
        dig(ConnectionEvents.DIG_START, 3, 64, 0, 5, STONE); // east face, eye on the west side
        dig(ConnectionEvents.DIG_START, 0, 66, 0, 1, STONE); // top of a block above the head
        dig(ConnectionEvents.DIG_FINISH, 0, 63, 0, 0, STONE); // bottom of the block under the feet
        assertEquals(3, failures());
        assertTrue(checks.violations(CheckType.INTERACT_E) > 0);
    }

    @Test
    void onlyFullCubesAreJudged() {
        dig(ConnectionEvents.DIG_START, 0, 66, 0, 1, SLAB); // a slab's top is not the cell's
        dig(ConnectionEvents.DIG_START, 0, 66, 0, 1, -1); // chunk not loaded
        assertEquals(0, failures());
        assertEquals(0, checks.facesJudged());
    }

    @Test
    void eyeInsideTheBlockIsNotJudged() {
        dig(ConnectionEvents.DIG_START, 0, 65, 0, 1, STONE); // the eye (65.62) is in this cell
        assertEquals(0, failures());
    }

    @Test
    void abortIsNotJudged() {
        // clickBlock aborts the old block with the new block's face.
        dig(ConnectionEvents.DIG_ABORT, 3, 64, 0, 5, STONE);
        assertEquals(0, failures());
    }
}
