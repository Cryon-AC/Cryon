package com.rajozost.anticheat.core.check.killaura;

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
 * Cheap ways around KillAuraF (SnapCheck) and KillAuraG (SilentAimCheck) found in review, and the hands they must not
 * catch. Same setup as SnapTest/SilentAimTest: the target stands 2 blocks east of the player at (0.5, 64, 0.5), so yaw
 * -90 faces its centre.
 */
class SnapEvasionTest {

    private static final int TARGET = 7;
    private static final int DECOY = 4242; // an entity id the client never saw: the server ignores the attack
    private static final float ON_TARGET = -90.0F;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;

    SnapEvasionTest() {
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.addFlagListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addPlaceListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        tick(0.0F, 0.0F);
        tick(0.0F, 0.0F);
    }

    private void tick(float yaw, float pitch) {
        tickAt(0.5, yaw, pitch);
    }

    private void tickAt(double z, float yaw, float pitch) {
        ctx.clientFlying(t++, true, 0.5, 64, z, true, yaw, pitch, true);
    }

    private void attack(int id) {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, id);
    }

    /** Minecraft yaw from (0.5, z) to the target's centre (2.5, 0.5). */
    private static float aimFrom(double z) {
        return (float) (Math.toDegrees(Math.atan2(0.5 - z, 2.0)) - 90.0D);
    }

    private String report() {
        return raised + " F judged " + checks.judged(CheckType.KILLAURA_F) + ", G judged "
                + checks.judged(CheckType.KILLAURA_G);
    }

    // ---- KillAuraF -------------------------------------------------------------------------------------------------

    /** The aura snaps exactly onto the centre, then moves only its pitch by 1.2 degrees (more than the settle). */
    @Test
    void snapThenPitchNudgeFailsF() {
        for (int i = 0; i < 10; i++) {
            attack(TARGET);
            tick(ON_TARGET, 0.0F);     // 90 degrees in one tick, exactly onto the centre
            tick(ON_TARGET, 1.2F);     // yaw stays dead on the centre; only pitch moves
            tick(0.0F, 0.0F);
            tick(0.0F, 0.0F);
        }
        assertEquals(10, checks.failures(CheckType.KILLAURA_F), report());
    }

    /** The aura keeps re-aiming at the centre while the player strafes 0.25 b/t (6-7 degrees a tick, no settle). */
    @Test
    void snapThatKeepsTrackingWhileStrafingFailsF() {
        double z = 0.5;
        for (int i = 0; i < 10; i++) {
            attack(TARGET);
            z += 0.25;
            tickAt(z, aimFrom(z), 0.0F);   // snap onto the exact centre seen from the new eye
            z += 0.25;
            tickAt(z, aimFrom(z), 0.0F);   // re-aim at the exact centre: ~6-7 degrees of yaw, no "settle"
            z -= 0.5;
            tickAt(z, 0.0F, 0.0F);
            tickAt(z, 0.0F, 0.0F);
        }
        assertEquals(10, checks.failures(CheckType.KILLAURA_F), report());
    }

    /** Snap exactly onto the centre and hold it, but attack two ticks later. */
    @Test
    void snapThenAttackTwoTicksLaterFailsF() {
        for (int i = 0; i < 10; i++) {
            tick(ON_TARGET, 0.0F);     // snap, no attack
            tick(ON_TARGET, 0.0F);     // still on it, no attack yet
            attack(TARGET);            // vanilla mouse delay: this attack aims with the yaw sent above, on the centre
            tick(ON_TARGET, 0.0F);
            tick(0.0F, 0.0F);
            tick(0.0F, 0.0F);
        }
        assertEquals(10, checks.failures(CheckType.KILLAURA_F), report());
    }

    // ---- KillAuraG -------------------------------------------------------------------------------------------------

    /** Silent aim whose server-side rotation lingers one extra tick on the target, 0.3 degrees off its centre. */
    @Test
    void silentAimHeldOneExtraTickFailsG() {
        for (int i = 0; i < 10; i++) {
            tick(-30.0F, 0.0F);        // camera: never moves
            attack(TARGET);
            tick(ON_TARGET + 0.3F, 0.0F);
            tick(ON_TARGET + 0.3F, 0.0F); // one extra tick on the target
            tick(-30.0F, 0.0F);        // back exactly to the camera
        }
        assertEquals(10, checks.failures(CheckType.KILLAURA_G), report());
    }

    /** Silent aim while the player turns the camera 3 degrees per tick: the return lands on the camera's path. */
    @Test
    void silentAimWithTurningCameraFailsG() {
        for (int i = 0; i < 10; i++) {
            float camera = -20.0F;
            for (int j = 0; j < 4; j++) {
                tick(camera, 0.0F);
                camera -= 3.0F;
            }
            attack(TARGET);
            tick(ON_TARGET + 0.3F, 0.0F); // the camera moves on, unseen
            camera -= 3.0F;
            tick(camera, 0.0F);        // the camera's own rotation, two turns on from the one before the jump
            tick(camera - 3.0F, 0.0F);
        }
        assertEquals(10, checks.failures(CheckType.KILLAURA_G), report());
    }

    /** A hand sweeping faster and faster onto the target and staying there passes (the path of a fast turn is not used). */
    @Test
    void fastSweepOntoTheTargetPasses() {
        for (int i = 0; i < 10; i++) {
            tick(102.4F, 0.0F);
            tick(54.7F, 0.0F);         // 47.7 degrees a tick
            tick(7.0F, 0.0F);
            attack(TARGET);
            tick(ON_TARGET + 0.5F, 0.0F); // 96.5 degrees onto it
            tick(ON_TARGET + 0.46F, 0.0F); // stays, 1.6 degrees from where the sweep was heading
            tick(ON_TARGET - 1.0F, 0.0F);
            tick(ON_TARGET - 2.5F, 0.0F);
        }
        assertTrue(checks.judged(CheckType.KILLAURA_G) >= 10, report());
        assertEquals(0, checks.failures(CheckType.KILLAURA_G), report());
    }

    /** An extra swing + attack on an unknown entity id first in the tick does not hide the silent aim. */
    @Test
    void decoyAttackDoesNotHideSilentAim() {
        for (int i = 0; i < 10; i++) {
            tick(-30.0F, 0.0F);
            attack(DECOY);             // server: world.getEntity(id) == null, nothing happens
            attack(TARGET);
            tick(ON_TARGET + 3.0F, 0.0F); // the exact pattern SilentAimTest.preAuraSilentRotationFails flags
            tick(-30.5F, 0.0F);
        }
        assertEquals(10, checks.failures(CheckType.KILLAURA_G), report());
    }

    /** Silent aim mostly in pitch (camera at the floor, yaw 6 degrees off): the gain is measured in yaw only. */
    @Test
    void pitchSilentAimIsNotCaught() {
        tick(ON_TARGET - 6.0F, 80.0F);
        tick(ON_TARGET - 6.0F, 80.0F);
        long before = checks.judged(CheckType.KILLAURA_G);
        for (int i = 0; i < 10; i++) {
            tick(ON_TARGET - 6.0F, 80.0F); // looking at the floor (bridging, potting): cannot hit
            attack(TARGET);
            tick(ON_TARGET, 5.0F);     // 75-degree silent jump onto the target for the attack
            tick(ON_TARGET - 6.0F, 80.0F); // exactly back
        }
        assertEquals(before, checks.judged(CheckType.KILLAURA_G), report());
        assertEquals(0, checks.failures(CheckType.KILLAURA_G), report());
    }
}
