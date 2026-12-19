package com.rajozost.anticheat.core.check.fastbow;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** FastBowB on hand-written draws: the release aimed by a one-tick rotation the camera never had. */
class FastBowAimTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final FastBowChecks checks = new FastBowChecks(CheckConfig::defaults, raised::add,
            new TimerChecks(CheckConfig::defaults, v -> { }));
    private long t = 10 * MS;
    private float yaw = 30F;
    private float pitch = 5F;

    FastBowAimTest() {
        ctx.addItemUseListener(checks);
        ctx.addTickListener(checks);
        ctx.addFlagListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverGameMode(0, 0);
        // The client has processed the join (its new player's rotation) once it answers a transaction after it.
        ctx.serverTransaction(0, 0, (short) -1, false);
        ctx.clientTransaction(0, 0, (short) -1, true);
        for (int i = 0; i < 3; i++) {
            tick();
        }
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, yaw, pitch, true);
        t += 50 * MS;
    }

    private long confirmed() {
        return raised.stream().filter(v -> v.check == CheckType.FASTBOW_B && v.confirmed).count();
    }

    private void draw() {
        ctx.traceItemUse(t, ConnectionEvents.USE_BOW);
        ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
        for (int i = 0; i < 20; i++) {
            tick();
        }
    }

    /** Draw, one tick turned by (dYaw, dPitch), then the release and the camera at {@code back} from where it was. */
    private void shoot(float dYaw, float dPitch, float back) {
        draw();
        float oldYaw = yaw;
        float oldPitch = pitch;
        yaw += dYaw;
        pitch += dPitch;
        tick();
        ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        yaw = oldYaw + back;
        pitch = oldPitch;
        tick();
        tick();
    }

    @Test
    void silentAimFailsAndSecondIsConfirmed() {
        shoot(-75F, 8F, 0F);
        assertEquals(1, checks.failures(CheckType.FASTBOW_B));
        assertEquals(0, confirmed());
        shoot(120F, -4F, 0.5F);
        assertEquals(2, checks.failures(CheckType.FASTBOW_B));
        assertEquals(1, confirmed(), raised.toString());
        assertEquals(0, checks.failures(CheckType.FASTBOW_A));
    }

    @Test
    void yawWrapsAroundMinus180() {
        yaw = 170F;
        shoot(40F, 0F, 0F);
        assertEquals(1, checks.failures(CheckType.FASTBOW_B), raised.toString());
    }

    @Test
    void spinningHalfATurnPerTickPasses() {
        for (int i = 0; i < 10; i++) {
            draw();
            yaw -= 180F;
            tick();
            ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            yaw -= 180F;
            tick();
        }
        assertEquals(0, checks.failures(CheckType.FASTBOW_B), raised.toString());
    }

    @Test
    void turningToTheTargetAndStayingPasses() {
        for (int i = 0; i < 10; i++) {
            shoot(60F, 0F, 60F);
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(10, checks.releasesJudged());
    }

    @Test
    void flickAndBackElsewherePasses() {
        for (int i = 0; i < 10; i++) {
            shoot(45F, 0F, i % 2 == 0 ? 6F : -6F);
        }
        assertEquals(0, checks.failures(CheckType.FASTBOW_B), raised.toString());
    }

    @Test
    void smallTurnIsNotJudgedAsAJump() {
        shoot(15F, 0F, 0F);
        assertEquals(0, checks.failures(CheckType.FASTBOW_B), raised.toString());
    }

    @Test
    void releaseWithoutBowIsNotJudged() {
        ctx.traceItemUse(t, ConnectionEvents.USE_CONSUME);
        ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
        tick();
        yaw += 90F;
        tick();
        ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        yaw -= 90F;
        tick();
        assertEquals(0, checks.releasesJudged());
    }

    @Test
    void forcedRotationIsNotJudged() {
        draw();
        ctx.serverPlayerPosLook(t, 0.5, 64, 0.5, yaw + 90F, pitch, 0);
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, yaw + 90F, pitch, false);
        t += 50 * MS;
        ctx.clientDigging(t, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        tick();
        assertEquals(0, checks.failures(CheckType.FASTBOW_B), raised.toString());
    }

    @Test
    void creativeIsNotJudged() {
        ctx.serverGameMode(t, 1);
        shoot(-75F, 8F, 0F);
        assertEquals(0, checks.releasesJudged());
    }
}
