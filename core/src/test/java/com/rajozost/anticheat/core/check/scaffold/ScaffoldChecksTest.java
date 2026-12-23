package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.core.self.GameModeTracker;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        // The look jumps to a random one every 2 ticks (not human): only the geometric checks are asserted here.
        violations.removeIf(v -> v.check == CheckType.SCAFFOLD_D || v.check == CheckType.SCAFFOLD_E);
        assertTrue(violations.isEmpty(), violations.toString());
    }

    /**
     * A setback, its answer and a tick that leaves out the position: the client stands within 0.03 of what it last
     * reported itself, not of the teleport's place (its idle move back from there was not sent).
     */
    @Test
    void clicksFromItsOwnPlaceAfterATeleportItWalkedAwayFrom() {
        float yaw = 187.5F;
        float pitch = 44.0F;
        for (int i = 0; i < 10; i++) {
            px = 0.5;
            pz = 0.5;
            flying(yaw, pitch);
            t += 50 * MS;
            player.serverPlayerPosLook(t, 0.5, 64.0, 0.75, yaw, pitch, 0);
            player.serverTransaction(t, 0, (short) (-1 - i), false);
            player.clientFlying(t, true, 0.5, 64.0, 0.75, true, yaw, pitch, false);
            player.clientTransaction(t, 0, (short) (-1 - i), true);
            for (int tick = 0; tick < 2; tick++) {
                t += 50 * MS;
                player.clientFlying(t, false, 0, 0, 0, true, yaw, pitch, true);
            }
            assertTrue(clickFloor(yaw, pitch));
            flying(yaw, pitch);
        }
        assertTrue(checks.judged() >= 10, "judged " + checks.judged());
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
    void creativeFromLoginWithoutJoinPacketPassesReach() {
        // The session registered after JOIN_GAME: the platform supplies the game mode from the server at login.
        assertFalse(player.gameMode().known());
        player.serverGameMode(t, GameModeTracker.CREATIVE);
        for (int i = 0; i < 3; i++) {
            flying(-90.0F, 19.3F);
            click(5, 63, 0, 1, 5.1, 64.0, 0.5);
            flying(-90.0F, 19.3F);
        }
        assertEquals(3, checks.judged());
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_C));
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

    // ---- ScaffoldD -------------------------------------------------------------------------------------------------

    /** One silent click: the look snaps from (0, 10) to (180, 80), the floor behind is clicked, the look snaps back. */
    private void silentClick() {
        flying(180.0F, 80.0F);
        clickFloor(180.0F, 80.0F);
        flying(0.0F, 10.0F);
        for (int k = 0; k < 5; k++) {
            flying(0.0F, 10.0F);
        }
    }

    @Test
    void silentRotationClicksFail() {
        for (int k = 0; k < 5; k++) {
            flying(0.0F, 10.0F);
        }
        for (int i = 0; i < 4; i++) {
            silentClick();
        }
        assertEquals(4, checks.failures(CheckType.SCAFFOLD_D));
        assertTrue(checks.violations(CheckType.SCAFFOLD_D) > 0);
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_B));
    }

    @Test
    void oneFlickClutchIsNotConfirmed() {
        for (int k = 0; k < 5; k++) {
            flying(0.0F, 10.0F);
        }
        silentClick();
        assertEquals(1, checks.failures(CheckType.SCAFFOLD_D));
        assertEquals(0, checks.violations(CheckType.SCAFFOLD_D));
    }

    @Test
    void smoothTurnToTheBlockPasses() {
        // A hand never retraces its looks to the float (ScaffoldI): a slow drift of 0.01 deg per tick.
        float drift = 0.0F;
        for (int i = 0; i < 4; i++) {
            // Turn over 6 ticks to the block behind, click, keep looking, turn back slowly.
            for (int k = 0; k <= 6; k++) {
                flying(30.0F * k + (drift += 0.01F), 10.0F + 70.0F * k / 6.0F);
            }
            clickFloor(180.0F + drift, 80.0F);
            flying(180.0F + drift, 80.0F);
            for (int k = 6; k >= 0; k--) {
                flying(30.0F * k + (drift += 0.01F), 10.0F + 70.0F * k / 6.0F);
            }
        }
        flying(drift, 10.0F);
        for (int k = 0; k < 5; k++) {
            flying(drift, 10.0F);
        }
        assertEquals(4, checks.snapsJudged());
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_D));
        assertTrue(violations.isEmpty(), violations.toString());
    }

    // ---- ScaffoldE -------------------------------------------------------------------------------------------------

    /** Looks at (hx, 64, hz) on top of floor block (bx, 63, 0) from the current eye and clicks it. */
    private void aimAndClick(int bx, double hx, double hz) {
        double dx = hx - px;
        double dy = 64.0 - (py + EYE);
        double dz = hz - pz;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        flying(yaw, pitch);
        click(bx, 63, 0, 1, hx, 64.0, hz);
        flying(yaw, pitch);
    }

    @Test
    void sameCellOfEveryNewBlockFails() {
        px = 0.3;
        for (int i = 0; i < 8; i++) {
            // Bridging along -x, clicking at uneven steps; the aim is always the centre cell (8, 8) of the next block.
            int bx = -1 - i;
            aimAndClick(bx, bx + 8.5 / 16.0, 8.5 / 16.0);
            px -= 0.7 + 0.05 * (i % 3);
        }
        assertEquals(6, checks.failures(CheckType.SCAFFOLD_E));
        assertTrue(checks.violations(CheckType.SCAFFOLD_E) > 0);
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_B));
    }

    @Test
    void changingCellsPass() {
        px = 0.3;
        for (int i = 0; i < 8; i++) {
            int bx = -1 - i;
            aimAndClick(bx, bx + (2 + 3 * (i % 4)) / 16.0, (4 + 2 * (i % 5)) / 16.0);
            px -= 0.7 + 0.05 * (i % 3);
        }
        assertTrue(checks.anchorsJudged() >= 2, "judged " + checks.anchorsJudged());
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_E));
    }

    @Test
    void oneRepeatedCellIsChance() {
        px = 0.3;
        for (int i = 0; i < 8; i++) {
            // A hand aiming around the centre lands on the previous click's cell once (clicks 3 and 4).
            int bx = -1 - i;
            int c = i == 3 ? 2 + 3 * (2 % 4) : 2 + 3 * (i % 4);
            int d = i == 3 ? 4 + 2 * (2 % 5) : 4 + 2 * (i % 5);
            aimAndClick(bx, bx + (c + 0.5) / 16.0, (d + 0.5) / 16.0);
            px -= 0.7 + 0.05 * (i % 3);
        }
        assertTrue(checks.anchorsJudged() >= 2, "judged " + checks.anchorsJudged());
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_E));
    }

    @Test
    void sameCellWithoutMovingIsNotJudged() {
        for (int i = 0; i < 8; i++) {
            // Standing still and clicking the same point: the old look still lands there.
            aimAndClick(-1, -1 + 8.5 / 16.0, 8.5 / 16.0);
        }
        assertEquals(0, checks.anchorsJudged());
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_E));
    }

    /** Looks from the current eye at (3, hy, hz) on the west face of wall block (3, y, z), off by a hand's noise. */
    private void aimWallAndClick(int y, int z, double hy, double hz, double noise, Random random) {
        double dx = 3.0 - px;
        double dy = hy - (py + EYE);
        double dz = hz - pz;
        float yaw = (float) (Math.toDegrees(Math.atan2(-dx, dz)) + random.nextGaussian() * noise);
        float pitch = (float) (Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz))) + random.nextGaussian() * noise);
        flying(yaw, pitch);
        // The pick of the next tick: where this look really meets the face.
        Vec3 d = LookVector.vanilla(yaw, pitch, new Vec3());
        double tt = (3.0 - px) / d.x;
        click(3, y, z, 4, 3.0, py + EYE + d.y * tt, pz + d.z * tt);
        flying(yaw, pitch);
        flying(yaw, pitch);
    }

    @Test
    void standingStillRowAimedAtFaceCentresPassesE() {
        // External review: standing still and placing rows along a wall, aiming at the centre of each wall block's face
        // (a hand: 0.2 deg of noise, about one mouse step at the default sensitivity). The centre lies on a cell corner,
        // so the cell repeats often (39 failures over these 40 runs before 2026-12-21); the exact point does not.
        long judged = 0;
        long failures = 0;
        for (int seed = 0; seed < 40; seed++) {
            ScaffoldChecksTest run = new ScaffoldChecksTest();
            Random random = new Random(seed);
            for (int row = 64; row <= 66; row++) {
                for (int z = -3; z <= 3; z++) {
                    run.aimWallAndClick(row, z, row + 0.5, z + 0.5, 0.2, random);
                }
            }
            assertEquals(0, run.checks.failures(CheckType.SCAFFOLD_B));
            judged += run.checks.anchorsJudged();
            failures += run.checks.failures(CheckType.SCAFFOLD_E);
        }
        assertTrue(judged >= 600, "judged " + judged);
        assertEquals(0, failures);
    }

    @Test
    void standingStillRowWithComputedAimFailsE() {
        Random random = new Random(7);
        for (int z = -3; z <= 3; z++) {
            aimWallAndClick(65, z, 65.53, z + 0.53, 0.0, random);
        }
        assertEquals(5, checks.failures(CheckType.SCAFFOLD_E));
        assertTrue(checks.violations(CheckType.SCAFFOLD_E) > 0);
    }

    @Test
    void eyeInsideTheClickedBlockIsNotJudgedB() {
        // Legit trace (tunnel mining, suffocating): the head was inside the clicked block, the pick leaves it through
        // the north face, and the reported position was up to 0.03 old.
        px = 0.3;
        pz = 0.69;
        for (int i = 0; i < 4; i++) {
            flying(180.0F, 0.0F);
            click(0, 65, 0, 2, 0.45, 65.7, 0.0); // 0.15 beside the straight-ahead exit point
            flying(180.0F, 0.0F);
        }
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_B));
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_A));
    }

    @Test
    void sameCellOfASmallerShapeIsNotJudged() {
        // Live trace 2026-12-20: standing still and clicking the west face of a ladder (x 14/16 of its block) over and
        // over. Measured on the cube's plane at x = 1 the old look missed the cell by 0.48.
        px = 0.37;
        pz = 1.05;
        for (int i = 0; i < 6; i++) {
            double hx = 1.875;
            double hy = 66.45;
            double hz = 0.71;
            double dx = hx - px;
            double dy = hy - (py + EYE);
            double dz = hz - pz;
            float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz)) - 0.15F * i;
            float pitch = (float) Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
            flying(yaw, pitch);
            click(1, 66, 0, 4, hx, hy, hz);
            flying(yaw, pitch);
            flying(yaw, pitch);
        }
        assertEquals(0, checks.anchorsJudged());
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_E));
    }

    /** ScaffoldF: a click on air, a liquid or fire fails (twice: confirmed); a click on a real block passes. */
    @Test
    void clickOnAirOrLiquidFailsScaffoldF() {
        checks.clickedBlock(player, 0, 63, 0, 1 << 4);
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_F));
        checks.clickedBlock(player, 0, 64, 0, 0);
        assertEquals(1, checks.failures(CheckType.SCAFFOLD_F));
        assertEquals(0, checks.violations(CheckType.SCAFFOLD_F));
        checks.clickedBlock(player, 0, 64, 0, 9 << 4);
        assertEquals(2, checks.failures(CheckType.SCAFFOLD_F));
        assertEquals(1, checks.violations(CheckType.SCAFFOLD_F));
        for (int id : new int[] {8, 10, 11, 51}) {
            assertTrue(ScaffoldChecks.unpickable(id));
        }
        // Pickable without a collision box: tall grass, flowers, torches, snow layers, string.
        for (int id : new int[] {31, 37, 50, 78, 132, 106, 175}) {
            assertFalse(ScaffoldChecks.unpickable(id));
        }
        assertEquals(3, checks.clicksJudged());
    }

    // ---- ScaffoldG -------------------------------------------------------------------------------------------------

    /** Turns by (dy, dp) in the click's tick, then back over three ticks; yaw grows so the floats differ each time. */
    private void turnAndClick(float base, float dy, float dp) {
        flying(base, 70.0F);
        click(0, 63, 1, 1, 0.5, 64.0, 1.5);
        flying(base + dy, 70.0F + dp);
        flying(base + dy * 0.5F, 70.0F + dp * 0.5F);
        flying(base + dy * 0.2F, 70.0F + dp * 0.2F);
    }

    @Test
    void sameTurnForEveryClickFailsScaffoldG() {
        // A snap to the block: 40 deg yaw and -15 deg pitch are many mouse steps even at the largest step.
        for (int i = 0; i < 6; i++) {
            turnAndClick(10.0F * i, 40.0F, -15.0F);
        }
        assertEquals(5, checks.turnsJudged());
        assertEquals(5, checks.failures(CheckType.SCAFFOLD_G));
        assertTrue(checks.violations(CheckType.SCAFFOLD_G) > 0);
    }

    @Test
    void handTurnsPassScaffoldG() {
        // Same yaw count of mouse steps but another pitch, then varying turns, then turns under 2 degrees.
        float[] dys = {7.5F, 7.5F, 6.9F, 8.25F, 5.1F, 1.5F, 1.5F};
        float[] dps = {-3.25F, -2.4F, -3.0F, -3.25F, 0.0F, 0.0F, 0.0F};
        for (int i = 0; i < dys.length; i++) {
            turnAndClick(10.0F * i, dys[i], dps[i]);
        }
        assertEquals(4, checks.turnsJudged());
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_G));
    }

    @Test
    void steadyTurnWithLevelPitchPassesScaffoldG() {
        // External review: holding right click (a click every 4 ticks) while turning steadily by 20 mouse steps of
        // 0.15 deg per tick, pitch held still: the yaw change repeats and the pitch change is 0 both times.
        float step = 0.15F;
        float yaw = 0.0F;
        for (int k = 0; k < 60; k++) {
            if (k % 4 == 0) {
                click(0, 63, 1, 1, 0.5, 64.0, 1.5);
            }
            yaw += 20 * step;
            flying(yaw, 0.0F);
        }
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_G));
    }

    @Test
    void smallMouseCountRepeatsPassScaffoldG() {
        // #39 (bridging simulator, telly bridge): a hand at a step of 0.363 deg repeats 8 and 3 mouse counts, with
        // single-count corrections in between.
        float step = 0.363F;
        float yaw = 0.0F;
        float pitch = 70.0F;
        for (int i = 0; i < 12; i++) {
            pitch += step;
            flying(yaw, pitch);
            pitch -= step;
            flying(yaw, pitch);
            click(0, 63, 1, 1, 0.5, 64.0, 1.5);
            yaw += 8 * step;
            pitch -= 3 * step;
            flying(yaw, pitch);
            pitch += 3 * step;
            flying(yaw, pitch);
        }
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_G));
    }

    @Test
    void computedTurnsOffTheMouseGridFailScaffoldG() {
        // A module that turns 7.5/-3.25 deg to the block each time and otherwise moves the look by arbitrary small
        // floats: changes no hand could make with a step this small, so a moderate turn is already evidence.
        for (int i = 0; i < 6; i++) {
            flying(10.0F * i + 0.0137F, 70.0F);
            turnAndClick(10.0F * i, 7.5F, -3.25F);
        }
        assertTrue(checks.failures(CheckType.SCAFFOLD_G) > 0);
        assertTrue(checks.violations(CheckType.SCAFFOLD_G) > 0);
    }

    // ---- ScaffoldI -------------------------------------------------------------------------------------------------

    /**
     * Turns from the camera's look to the floor behind in {@code steps} ticks (spread, so ScaffoldD never sees a 1-tick
     * snap), clicks there, holds {@code hold} ticks, turns back in {@code steps} ticks to {@code backYaw/backPitch},
     * then holds that look 8 ticks.
     */
    private void excursion(float camYaw, float camPitch, int steps, int hold, float backYaw, float backPitch) {
        float aimYaw = camYaw + 180.0F;
        float aimPitch = 80.0F;
        for (int k = 1; k <= steps; k++) {
            flying(camYaw + (aimYaw - camYaw) * k / steps, camPitch + (aimPitch - camPitch) * k / steps);
        }
        clickFloor(aimYaw, aimPitch);
        for (int k = 0; k < hold; k++) {
            flying(aimYaw, aimPitch);
        }
        for (int k = 1; k <= steps; k++) {
            float f = (float) k / steps;
            flying(aimYaw + (backYaw - aimYaw) * f, aimPitch + (backPitch - aimPitch) * f);
        }
        for (int k = 0; k < 8; k++) {
            flying(backYaw, backPitch);
        }
    }

    @Test
    void exactLookBackAfterTheClickFailsScaffoldI() {
        for (int k = 0; k < 5; k++) {
            flying(12.3F, 21.7F);
        }
        for (int i = 0; i < 6; i++) {
            // Two-tick turns (D needs one-tick ones), the camera's own look handed back bit for bit.
            excursion(12.3F, 21.7F, 2, 2, 12.3F, 21.7F);
        }
        // No small mouse step seen: the first return is held, the second counts for both.
        assertEquals(5, checks.failures(CheckType.SCAFFOLD_I));
        assertTrue(checks.violations(CheckType.SCAFFOLD_I) > 0);
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_D));
        assertEquals(6, checks.returnsJudged());
    }

    @Test
    void aModuleThatPlacesAfterItsTurnedFlyingFailsScaffoldI() {
        // flying(aim), C08, flying(camera): the click arrives in the return's tick.
        for (int k = 0; k < 5; k++) {
            flying(0.0F, 10.0F);
        }
        for (int i = 0; i < 5; i++) {
            silentClick();
        }
        assertEquals(4, checks.failures(CheckType.SCAFFOLD_I));
        assertTrue(checks.violations(CheckType.SCAFFOLD_I) > 0);
    }

    @Test
    void oneChanceReturnOfACoarseMouseIsNoFailureOfScaffoldI() {
        // A 0.4-degree mouse comes back to the exact look once: held, and forgotten after a minute.
        for (int k = 0; k < 5; k++) {
            flying(12.0F, 21.6F + 0.4F * k);
        }
        excursion(12.0F, 23.2F, 3, 2, 12.0F, 23.2F);
        assertEquals(1, checks.returnsJudged());
        for (int k = 0; k < 1300; k++) {
            flying(12.0F + 0.4F * (k % 2), 23.2F);
        }
        excursion(12.0F, 23.2F, 3, 2, 12.0F, 23.2F);
        assertEquals(2, checks.returnsJudged());
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_I));
    }

    @Test
    void aHandLandsElsewherePassesScaffoldI() {
        float yaw = 12.3F;
        float pitch = 21.7F;
        for (int k = 0; k < 5; k++) {
            flying(yaw, pitch);
        }
        Random random = new Random(11);
        for (int i = 0; i < 40; i++) {
            // Back by another whole number of mouse steps (0.15 deg) than went out (and not to an earlier look).
            float backYaw = yaw + 0.15F * (1 + random.nextInt(20));
            float backPitch = pitch + 0.15F * (random.nextInt(9) - 4);
            excursion(yaw, pitch, 3, 2, backYaw, backPitch);
            yaw = backYaw;
            pitch = backPitch;
        }
        for (int k = 0; k < ScaffoldChecks.RETURN_WINDOW; k++) {
            flying(yaw, pitch);
        }
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_I));
        assertEquals(40, checks.returnsJudged());
    }

    @Test
    void smallOrYawOnlyExcursionsAreNotJudgedByScaffoldI() {
        for (int k = 0; k < 5; k++) {
            flying(0.0F, 70.0F);
        }
        for (int i = 0; i < 6; i++) {
            // 25 deg of yaw and 8 of pitch to a block beside and back: below 30/10.
            flying(12.5F, 74.0F);
            flying(25.0F, 78.0F);
            clickFloor(25.0F, 78.0F);
            flying(25.0F, 78.0F);
            flying(12.5F, 74.0F);
            flying(0.0F, 70.0F);
            for (int k = 0; k < 4; k++) {
                flying(0.0F, 70.0F);
            }
        }
        for (int i = 0; i < 6; i++) {
            // A 180 deg turn key (yaw only) and back.
            flying(180.0F, 70.0F);
            clickFloor(180.0F, 70.0F);
            flying(180.0F, 70.0F);
            flying(0.0F, 70.0F);
            for (int k = 0; k < 4; k++) {
                flying(0.0F, 70.0F);
            }
        }
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_I));
    }

    @Test
    void noClickOrATeleportOrALongExcursionIsNotJudgedByScaffoldI() {
        for (int k = 0; k < 5; k++) {
            flying(0.0F, 10.0F);
        }
        for (int i = 0; i < 6; i++) {
            // Looking behind and back without a click.
            flying(90.0F, 45.0F);
            flying(180.0F, 80.0F);
            flying(90.0F, 45.0F);
            flying(0.0F, 10.0F);
        }
        for (int i = 0; i < 6; i++) {
            // The server sets the look in the excursion (S08, answered).
            flying(90.0F, 45.0F);
            flying(180.0F, 80.0F);
            clickFloor(180.0F, 80.0F);
            player.serverPlayerPosLook(t, px, py, pz, 180.0F, 80.0F, 0);
            flying(180.0F, 80.0F);
            flying(90.0F, 45.0F);
            flying(0.0F, 10.0F);
            for (int k = 0; k < 4; k++) {
                flying(0.0F, 10.0F);
            }
        }
        for (int i = 0; i < 3; i++) {
            // Back after more than the window.
            flying(180.0F, 80.0F);
            clickFloor(180.0F, 80.0F);
            for (int k = 0; k < ScaffoldChecks.RETURN_WINDOW; k++) {
                flying(180.0F + 0.15F * (k % 2), 80.0F);
            }
            flying(0.0F, 10.0F);
            for (int k = 0; k < 4; k++) {
                flying(0.0F, 10.0F);
            }
        }
        assertEquals(0, checks.failures(CheckType.SCAFFOLD_I));
    }
}
