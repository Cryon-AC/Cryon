package com.rajozost.anticheat.core.check.automine;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoMineA-C on hand-written digs, baits and turns of a player at 0.5, 64, 0.5. */
class AutoMineChecksTest {

    private static final long MS = 1_000_000L;
    private static final double EYE_Y = 64.0D + (double) 1.62F;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final AutoMineChecks checks = new AutoMineChecks(CheckConfig::defaults, v -> { });
    private long t = 10_000 * MS;
    private short transaction = -1;
    private float yaw = 10F;
    private float pitch = 30F;

    AutoMineChecksTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        tick();
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, yaw, pitch, true);
        t += 50 * MS;
    }

    private void ticks(int n) {
        for (int i = 0; i < n; i++) {
            tick();
        }
    }

    private void start(int x, int y, int z) {
        ctx.clientDigging(t, ConnectionEvents.DIG_START);
        ctx.digTarget(t, x, y, z, 1, 257, 0);
    }

    private short send() {
        short id = transaction--;
        ctx.serverTransaction(t, 0, id, false);
        return id;
    }

    private void answer(short id) {
        ctx.clientTransaction(t, 0, id, true);
    }

    // ---- A ----------------------------------------------------------------------------------------------------------

    private static final int[] BAIT = {-1, 67, -2};

    /** One bait; {@code during} is what the client does while it is on its screen. */
    private void bait(int shown, int gone, Runnable during) {
        ctx.serverBlockBait(t, shown, BAIT[0], BAIT[1], BAIT[2], 16);
        short seen = send();
        tick();
        answer(seen);
        during.run();
        ctx.serverBlockBait(t, gone, BAIT[0], BAIT[1], BAIT[2], 0);
        short end = send();
        tick();
        answer(end);
        tick();
    }

    private void digOthers() {
        for (int i = 0; i < 4; i++) {
            start(i, 63, 2);
            tick();
        }
    }

    private void digBait() {
        start(BAIT[0], BAIT[1], BAIT[2]);
        tick();
    }

    @Test
    void theThirdBaitTakenIsReported() {
        for (int i = 0; i < 3; i++) {
            assertEquals(0, checks.violations(CheckType.AUTOMINE_A));
            bait(ConnectionEvents.BAIT_SHOWN, ConnectionEvents.BAIT_GONE, this::digBait);
        }
        assertEquals(1, checks.violations(CheckType.AUTOMINE_A));
        assertEquals(3, checks.baitsJudged());
    }

    @Test
    void baitsLeftAloneTakeTheScoreDownSlowly() {
        for (int i = 0; i < 12; i++) {
            bait(ConnectionEvents.BAIT_SHOWN, ConnectionEvents.BAIT_GONE, this::digOthers);
        }
        assertEquals(0, checks.failures(CheckType.AUTOMINE_A));
        for (int i = 0; i < 3; i++) {
            bait(ConnectionEvents.BAIT_SHOWN, ConnectionEvents.BAIT_GONE, this::digBait);
            bait(ConnectionEvents.BAIT_SHOWN, ConnectionEvents.BAIT_GONE, i == 0 ? this::digOthers : () -> { });
        }
        assertEquals(1, checks.violations(CheckType.AUTOMINE_A));
    }

    @Test
    void aBaitThatSaysNothingIsNotJudged() {
        List<Integer> told = new ArrayList<>();
        checks.reportBait(told::add);
        bait(ConnectionEvents.BAIT_SHOWN, ConnectionEvents.BAIT_VOID, this::digBait);
        checks.reportBait(told::add);
        bait(ConnectionEvents.BAIT_SHOWN, ConnectionEvents.BAIT_GONE, () -> ticks(5));
        checks.reportBait(told::add);
        bait(ConnectionEvents.BAIT_TEST, ConnectionEvents.BAIT_GONE, this::digBait);
        checks.reportBait(told::add);
        bait(ConnectionEvents.BAIT_TEST, ConnectionEvents.BAIT_GONE, this::digOthers);
        assertEquals(Arrays.asList(BlockBait.VOID, BlockBait.VOID, BlockBait.TAKEN, BlockBait.LEFT_ALONE), told);
        assertEquals(0, checks.baitsJudged());
        assertEquals(0, checks.failures(CheckType.AUTOMINE_A));
    }

    @Test
    void digsStopAtTheBaitOnlyWhileItIsThere() {
        bait(ConnectionEvents.BAIT_SHOWN, ConnectionEvents.BAIT_GONE,
                () -> assertTrue(checks.baited(BAIT[0], BAIT[1], BAIT[2])));
        assertFalse(checks.baited(BAIT[0], BAIT[1], BAIT[2]));
        // Real blocks there later.
        digBait();
        assertEquals(0, checks.failures(CheckType.AUTOMINE_A));
    }

    @Test
    void miningIsDiggingBlockAfterBlock() {
        for (int i = 0; i < AutoMineChecks.STEADY_DIGS; i++) {
            assertFalse(checks.mining(t));
            start(i % 4, 63, 2);
            ticks(10);
        }
        assertTrue(checks.mining(t));
        assertEquals(1, checks.lastBlock());
        ticks(50);
        assertFalse(checks.mining(t));
    }

    /** A modern server's blocks have no 1.8 ids: the bait is one of its own. */
    @Test
    void aModernServerNamesItsOwnBlock() {
        ctx.serverVersion(t, Protocols.V1_21_11);
        ctx.clientDigging(t, ConnectionEvents.DIG_START);
        ctx.digSpeed(t, 1234, 8.0F, 1.5F, ConnectionEvents.DIG_DROPS);
        ctx.digTarget(t, 0, -40, 2, -1, 1, 0);
        assertEquals(1234, checks.lastBlock());
        tick();
        // One that the client may not have as the server has it.
        ctx.clientDigging(t, ConnectionEvents.DIG_START);
        ctx.digTarget(t, 1, -40, 2, -1, 1, 0);
        assertEquals(1234, checks.lastBlock());
    }

    // ---- B ----------------------------------------------------------------------------------------------------------

    private void look(double x, double y, double z) {
        double dx = x - 0.5D;
        double dy = y - EYE_Y;
        double dz = z - 0.5D;
        yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0D);
        pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
    }

    /** Digs blocks of the floor in front, aimed at {@code offset} from their middle; the look comes before the dig or after. */
    private void aimed(int blocks, double offset, boolean lookFirst) {
        for (int i = 0; i < blocks; i++) {
            aimed(i, offset, lookFirst, 1);
        }
    }

    /** The {@code i}th of these blocks, aimed only if it is one of {@code every}. */
    private void aimed(int i, double offset, boolean lookFirst, int every) {
        int x = i % 5 - 2;
        int z = 2 + i / 5 % 2;
        double beside = i % every == 0 ? offset : 0.03D;
        look(x + 0.5D + beside, 63.5D + beside / 2, z + 0.5D);
        if (lookFirst) {
            tick();
        }
        start(x, 63, z);
        ticks(4);
    }

    @Test
    void theExactMiddleOfBlockAfterBlockIsReported() {
        aimed(3, 0.0D, true);
        assertEquals(1, checks.violations(CheckType.AUTOMINE_B));
    }

    @Test
    void theExactMiddleIsReportedOnAModernServer() {
        ctx.serverVersion(t, Protocols.V1_21_11);
        ctx.clientVersion(t, Protocols.V1_21_11);
        ctx.clientTickEnd(t);
        aimed(3, 0.0D, true);
        assertEquals(1, checks.violations(CheckType.AUTOMINE_B));
        aimed(12, 0.1D, true);
        assertEquals(1, checks.violations(CheckType.AUTOMINE_B));
    }

    @Test
    void aLookSentAfterTheDigCountsToo() {
        aimed(3, 0.0D, false);
        assertEquals(1, checks.violations(CheckType.AUTOMINE_B));
    }

    @Test
    void besideTheMiddlePasses() {
        aimed(200, 0.03D, true);
        assertEquals(0, checks.failures(CheckType.AUTOMINE_B));
    }

    @Test
    void aLoneCloseLookIsChanceAndARowOfThemIsNot() {
        double close = 0.002D; // some 0.05 degrees
        aimed(1, close, true);
        aimed(3, 0.03D, true);
        aimed(1, close, true);
        assertEquals(0, checks.failures(CheckType.AUTOMINE_B));
        aimed(5, close, true);
        assertEquals(1, checks.violations(CheckType.AUTOMINE_B));
    }

    @Test
    void walkingOnWithoutTurningAimsAtNothingNew() {
        look(0.5D, 63.5D, 2.5D);
        tick();
        for (int i = 0; i < 20; i++) {
            start(0, 63, 2);
            ticks(4);
            start(0, 63, 3);
            ticks(4);
        }
        assertEquals(0, checks.failures(CheckType.AUTOMINE_B), "one look, and a lone one says nothing");
    }

    @Test
    void aLoneExactLookIsChanceAndEveryOtherBlockIsNot() {
        for (int i = 0; i < 200; i++) {
            aimed(i, 0.0D, true, 4);
        }
        assertEquals(0, checks.failures(CheckType.AUTOMINE_B));
        for (int i = 0; i < 6; i++) {
            aimed(i, 0.0D, true, 2);
        }
        assertEquals(1, checks.violations(CheckType.AUTOMINE_B));
    }

    @Test
    void aHandSpreadOverTheBlocksPasses() {
        Random hand = new Random(5);
        for (int i = 0; i < 20_000; i++) {
            int x = hand.nextInt(5) - 2;
            int z = 2 + hand.nextInt(2);
            look(x + 0.5D + hand.nextGaussian() * 0.2D, 63.5D + hand.nextGaussian() * 0.2D, z + 0.5D);
            tick();
            start(x, 63, z);
            ticks(2);
        }
        assertEquals(0, checks.violations(CheckType.AUTOMINE_B));
    }

    // ---- C ----------------------------------------------------------------------------------------------------------

    /** Digs, then turns to {@code to} over three ticks and rests there. */
    private void turn(float toYaw, float toPitch) {
        start(0, 63, 2);
        yaw += (toYaw - yaw) / 2.0F;
        tick();
        yaw = toYaw;
        pitch = toPitch;
        ticks(8);
    }

    @Test
    void aRouteOfTheSameRotationsIsReported() {
        for (int i = 1; i <= 8; i++) {
            turn(90.0F * i, 25.0F);
        }
        // The first four are new, the next four are the same again a whole turn later.
        assertEquals(4, checks.failures(CheckType.AUTOMINE_C));
        assertEquals(1, checks.violations(CheckType.AUTOMINE_C));
    }

    @Test
    void aMouseComesBackBesideWhereItWas() {
        Random hand = new Random(9);
        double step = 0.15D;
        for (int i = 1; i <= 5_000; i++) {
            float toYaw = (float) (Math.rint((i % 2 * 90.0D + hand.nextGaussian() * 2.0D) / step) * step);
            turn(toYaw, (float) (Math.rint((25.0D + hand.nextGaussian() * 2.0D) / step) * step));
        }
        assertEquals(0, checks.violations(CheckType.AUTOMINE_C));
    }

    @Test
    void rotationsTheServerSetsAreNoTurns() {
        for (int i = 1; i <= 12; i++) {
            start(0, 63, 2);
            tick();
            float to = i % 2 * 90.0F;
            ctx.serverPlayerPosLook(t, 0.5, 64, 0.5, to, 0.0F, 0);
            ctx.clientFlying(t, true, 0.5, 64, 0.5, true, to, 0.0F, false);
            yaw = to;
            pitch = 0.0F;
            ticks(10);
        }
        assertEquals(0, checks.failures(CheckType.AUTOMINE_C));
    }
}
