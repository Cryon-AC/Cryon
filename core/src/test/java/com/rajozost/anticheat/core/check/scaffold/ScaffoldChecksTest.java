package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScaffoldChecksTest {

    private static final long MS = 1_000_000L;
    private static final double EYE = (double) 1.62F;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final ScaffoldChecks checks = new ScaffoldChecks(CheckConfig::defaults, violations::add);
    private long t;
    private double px = 0.5;
    private double py = 64.0;
    private double pz = 0.5;

    ScaffoldChecksTest() {
        player.addPlaceListener(checks);
        player.addTickListener(checks);
    }

    private void flying(float yaw, float pitch) {
        t += 50 * MS;
        player.clientFlying(t, true, px, py, pz, true, yaw, pitch, true);
    }

    private void click(int x, int y, int z, int face, double hx, double hy, double hz) {
        player.clientBlockPlace(t, face);
        player.placeTarget(t, x, y, z, (int) ((float) (hx - x) * 16.0F) & 0xFF, (int) ((float) (hy - y) * 16.0F) & 0xFF,
                (int) ((float) (hz - z) * 16.0F) & 0xFF);
    }

    /** A vanilla pick: the ray from the eye along (yaw, pitch) onto the floor plane y = 64 (top of y 63). */
    private boolean clickFloor(float yaw, float pitch) {
        Vec3 d = LookVector.vanilla(yaw, pitch, new Vec3());
        if (d.y >= 0) {
            return false;
        }
        double tt = (64.0 - (py + EYE)) / d.y;
        if (tt > 4.5) {
            return false;
        }
        double hx = px + d.x * tt;
        double hz = pz + d.z * tt;
        click((int) Math.floor(hx), 63, (int) Math.floor(hz), 1, hx, 64.0, hz);
        return true;
    }

    /** A vanilla pick onto the west face of a wall at x = 3. */
    private boolean clickWall(float yaw, float pitch) {
        Vec3 d = LookVector.vanilla(yaw, pitch, new Vec3());
        if (d.x <= 0) {
            return false;
        }
        double tt = (3.0 - px) / d.x;
        if (tt > 4.5) {
            return false;
        }
        double hy = py + EYE + d.y * tt;
        double hz = pz + d.z * tt;
        click(3, (int) Math.floor(hy), (int) Math.floor(hz), 4, 3.0, hy, hz);
        return true;
    }

    @Test
    void vanillaPicksPass() {
        Random random = new Random(3);
        int clicks = 0;
        for (int i = 0; i < 3000; i++) {
            float yaw = random.nextFloat() * 360.0F - 180.0F;
            float pitch = random.nextFloat() * 180.0F - 90.0F;
            px = random.nextDouble() * 2;
            pz = random.nextDouble() * 2;
            flying(yaw, pitch);
            if (i % 2 == 0 ? clickFloor(yaw, pitch) : clickWall(yaw, pitch)) {
                clicks++;
            }
            flying(yaw, pitch);
        }
        assertTrue(clicks > 700, "clicks " + clicks);
        assertEquals(clicks, checks.judged());
        assertTrue(violations.isEmpty(), violations.toString());
    }

    @Test
    void vanillaPickUsesPreviousYawAndLivePitch() {
        flying(10.0F, 70.0F);
        // The pick of the next tick uses rotationYawHead (yaw 10) and the pitch the tick then sends (75).
        clickFloor(10.0F, 75.0F);
        flying(40.0F, 75.0F);
        assertEquals(1, checks.judged());
        assertTrue(violations.isEmpty(), violations.toString());
    }

    @Test
    void faceBehindTheEyeFails() {
        for (int i = 0; i < 3; i++) {
            flying(0.0F, -80.0F);
            // Top of a block above the head: the eye (65.62) is below the face at 67.
            click(0, 66, 0, 1, 0.5, 67.0, 0.5);
            flying(0.0F, -80.0F);
        }
        assertEquals(3, checks.failures(CheckType.SCAFFOLD_A));
        assertTrue(checks.violations(CheckType.SCAFFOLD_A) > 0);
    }

    @Test
    void clickWithoutLookingFails() {
        for (int i = 0; i < 3; i++) {
            // Looking straight ahead, clicking the floor block under the feet (Scaffold without rotations).
            flying(0.0F, 0.0F);
            click(0, 63, 0, 1, 0.5, 64.0, 0.5);
            flying(0.0F, 0.0F);
        }
        assertEquals(3, checks.failures(CheckType.SCAFFOLD_B));
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_A));
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_C));
    }

    @Test
    void clickOutOfReachFails() {
        for (int i = 0; i < 3; i++) {
            // Pitch 70 down towards a floor point about 4.9 blocks along the ray.
            flying(-90.0F, 19.3F);
            click(5, 63, 0, 1, 5.1, 64.0, 0.5);
            flying(-90.0F, 19.3F);
        }
        assertEquals(3, checks.failures(CheckType.SCAFFOLD_C));
    }

    @Test
    void eyeInsideTheClickedBlockIsNotJudgedByFaceCheck() {
        flying(0.0F, 90.0F);
        // Tall grass at head height: the ray starts inside it and leaves through the bottom face.
        click(0, 65, 0, 0, 0.5, 65.0, 0.5);
        flying(0.0F, 90.0F);
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_A));
    }

    @Test
    void useItemIsIgnored() {
        flying(0.0F, 0.0F);
        player.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
        flying(0.0F, 0.0F);
        assertEquals(0, checks.judged());
    }
}
