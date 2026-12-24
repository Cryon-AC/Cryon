package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** KillAuraG on hand-written rotations: the target stands 2 blocks east of the player (yaw -90 faces it). */
class SilentAimTest {

    private static final int TARGET = 7;
    private static final float ON_TARGET = -90.0F;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;

    SilentAimTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        tick(0.0F);
        tick(0.0F);
    }

    private void tick(float yaw) {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, yaw, 0F, true);
    }

    private void attack() {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, TARGET);
    }

    private long failures() {
        return checks.failures(CheckType.KILLAURA_G);
    }

    @Test
    void preAuraSilentRotationFails() {
        for (int i = 0; i < 2; i++) {
            tick(-30.0F);
            attack();
            tick(ON_TARGET + 3.0F);   // rotation sent with the attack's tick, 63 degrees onto the target
            tick(-30.5F);             // camera never moved: back within 2 degrees
        }
        assertEquals(2, failures(), raised.toString());
        assertEquals(1, checks.violations(CheckType.KILLAURA_G));
        assertTrue(raised.get(0).detail.contains("onto #7"), raised.get(0).detail);
    }

    @Test
    void postAuraSilentRotationFails() {
        tick(-30.0F);
        tick(ON_TARGET);
        attack();                     // after the jumped flying packet
        tick(-30.0F);
        assertEquals(1, failures(), raised.toString());
    }

    /** Review 2026-12-20: a return within 2-5 degrees of the camera (an aura that eases back) fails too. */
    @Test
    void returnWithinFiveDegreesFails() {
        for (int i = 0; i < 2; i++) {
            tick(-30.0F);
            attack();
            tick(ON_TARGET + 3.0F);
            tick(-34.5F);
        }
        assertEquals(2, failures(), raised.toString());
    }

    @Test
    void hitFlickAwayAndMouseFlicksPass() {
        for (int i = 0; i < 20; i++) {
            tick(ON_TARGET);
            attack();
            tick(ON_TARGET + 40.0F);  // hit-flick turns away from the target and back: KnockbackDisplace's job
            tick(ON_TARGET);
            tick(-30.0F);
            attack();
            tick(ON_TARGET);          // flick onto the target that stays (longer than a held silent rotation)
            tick(ON_TARGET + 1.0F);
            tick(ON_TARGET + 1.5F);
            tick(ON_TARGET + 2.0F);
            tick(-30.0F);
            attack();
            tick(ON_TARGET);          // flick onto it and back, but not within 5 degrees (12, as close as 11.6 legit)
            tick(-42.0F);
        }
        assertEquals(0, failures(), raised.toString());
        assertTrue(checks.judged(CheckType.KILLAURA_G) >= 40);
    }

    @Test
    void silentTurnOntoAnEndCrystalFailsFor19Only() {
        for (int protocol : new int[]{Protocols.V1_21_11, Protocols.V1_8}) {
            PlayerContext c = new PlayerContext(UUID.randomUUID(), "t");
            KillAuraChecks k = new KillAuraChecks(CheckConfig::defaults, raised::add);
            c.addListeners(k);
            c.clientVersion(0, protocol);
            c.clientTickEnd(0);
            c.serverJoinGame(0, 1);
            c.serverSpawnObject(2, TARGET, ConnectionEvents.OBJECT_ENDER_CRYSTAL, 80, 64 * 32, 16, 0, 0, 0);
            c.serverTransaction(2, 0, (short) -1, false);
            c.clientTransaction(3, 0, (short) -1, true);
            // The first turn comes back to the camera, the second one goes on to another place.
            float[] yaws = {0F, 0F, ON_TARGET, 1F, 1F, 1F, ON_TARGET, 40F, 40F, 40F};
            for (int i = 0; i < yaws.length; i++) {
                if (yaws[i] == ON_TARGET) {
                    c.clientSwing(t++);
                    c.clientAttack(t++, TARGET);
                    c.clientSwing(t++);
                }
                c.clientFlying(t++, true, 0.5, 64, 0.5, true, yaws[i], 0F, true);
            }
            assertEquals(protocol == Protocols.V1_8 ? 0L : 1L, k.failures(CheckType.KILLAURA_G), "protocol " + protocol);
            assertEquals(protocol == Protocols.V1_8 ? 0L : 2L, k.judged(CheckType.KILLAURA_G), "protocol " + protocol);
        }
    }
}
