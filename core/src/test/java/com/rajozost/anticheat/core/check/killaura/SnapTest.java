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

/** KillAuraF on hand-written rotations: the target stands 2 blocks east of the player (yaw -90 faces it). */
class SnapTest {

    private static final int TARGET = 7;
    private static final float ON_TARGET = -90.0F;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;

    SnapTest() {
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.addFlagListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addPlaceListener(checks);
        ctx.serverJoinGame(0, 1);
        // x = 80 / 32 = 2.5, z = 16 / 32 = 0.5: 2 blocks east of the player at (0.5, 0.5).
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
        return checks.failures(CheckType.KILLAURA_F);
    }

    @Test
    void auraSnapFailsAndTwoAreConfirmed() {
        for (int i = 0; i < 2; i++) {
            attack();
            tick(ON_TARGET);          // 90 degrees in one tick, exactly onto the centre
            tick(ON_TARGET + 0.05F);  // and it stops
            tick(0.0F);               // looks away again (a turn that does not land: a pass)
            tick(0.0F);
        }
        assertEquals(2, failures(), raised.toString());
        assertEquals(1, checks.violations(CheckType.KILLAURA_F));
        assertTrue(raised.get(0).detail.contains("onto #7"), raised.get(0).detail);
    }

    /** Steps whose arrival is unknown: the candidates cover many degrees, and a turn ends on one of them easily. */
    @Test
    void snapOntoOneOfManyCandidatesWeighsLess() {
        for (int i = 0; i < 8; i++) {
            ctx.serverEntityRelativeMove(t++, TARGET, 0, 0, 8, true);
            tick(0.0F);
        }
        int snaps = 0;
        while (checks.violations(CheckType.KILLAURA_F) == 0 && snaps < 20) {
            attack();
            tick(ON_TARGET);
            tick(ON_TARGET + 0.05F);
            tick(0.0F);
            tick(0.0F);
            snaps++;
        }
        assertEquals(snaps, failures(), raised.toString());
        assertTrue(snaps > 2 && snaps < 20, "confirmed after " + snaps);
    }

    @Test
    void snapOntoOnePlayerWhileAttackingAnotherPasses() {
        // A second player 2 blocks west (yaw 90 faces it) takes the hits; the snap lands on the one in the east.
        ctx.serverSpawnPlayer(t++, TARGET + 1, -48, 64 * 32, 16);
        ctx.serverTransaction(t++, 1, (short) -2, false);
        ctx.clientTransaction(t++, 0, (short) -2, true);
        for (int i = 0; i < 4; i++) {
            ctx.clientSwing(t++);
            ctx.clientAttack(t++, TARGET + 1);
            tick(ON_TARGET);
            tick(ON_TARGET + 0.05F);
            tick(0.0F);
            tick(0.0F);
        }
        assertEquals(0, failures(), raised.toString());
        assertTrue(checks.judged(CheckType.KILLAURA_F) >= 4, "snaps judged: " + checks.judged(CheckType.KILLAURA_F));
    }

    @Test
    void mouseFlickOverSeveralTicksPasses() {
        for (int i = 0; i < 20; i++) {
            tick(-30.0F);
            attack();
            tick(-75.0F);
            tick(-89.9F);             // the last tick of the flick turns 15 degrees but does not stop
            tick(-90.0F);
            tick(0.0F);
        }
        assertEquals(0, failures(), raised.toString());
    }

    @Test
    void snapThatLandsOffTheCentrePasses() {
        for (int i = 0; i < 20; i++) {
            attack();
            tick(ON_TARGET + 0.5F);   // within the hitbox, but half a degree off its centre
            tick(ON_TARGET + 0.5F);
            tick(0.0F);
        }
        assertEquals(0, failures(), raised.toString());
    }

    @Test
    void snapWithoutAttackPasses() {
        for (int i = 0; i < 20; i++) {
            tick(ON_TARGET);
            tick(ON_TARGET);
            tick(0.0F);
        }
        assertEquals(0, failures(), raised.toString());
    }

    @Test
    void serverSetRotationIsNotJudged() {
        for (int i = 0; i < 5; i++) {
            ctx.serverPlayerPosLook(t++, 0.5, 64, 0.5, ON_TARGET, 0F, 0);
            attack();
            ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, ON_TARGET, 0F, false); // the teleport answer
            tick(ON_TARGET);
            tick(ON_TARGET);
            tick(0.0F);
        }
        assertEquals(0, failures(), raised.toString());
    }

    /** A crystal aura of a 1.9+ client turns onto the centre of the next crystal; a 1.8.9 client's is not tracked. */
    @Test
    void snapOntoAnEndCrystalFailsFor19Only() {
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
            float[] yaws = {0F, 0F, ON_TARGET, ON_TARGET, 0F, 0F};
            for (int i = 0; i < yaws.length; i++) {
                if (i == 3) {
                    c.clientSwing(t++);
                    c.clientAttack(t++, TARGET);
                    c.clientSwing(t++);
                }
                c.clientFlying(t++, true, 0.5, 64, 0.5, true, yaws[i], 0F, true);
            }
            assertEquals(protocol == Protocols.V1_8 ? 0L : 1L, k.failures(CheckType.KILLAURA_F), "protocol " + protocol);
        }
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
