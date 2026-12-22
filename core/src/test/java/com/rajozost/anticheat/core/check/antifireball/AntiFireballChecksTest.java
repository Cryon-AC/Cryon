package com.rajozost.anticheat.core.check.antifireball;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.tracking.Fireballs;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The player stands at 0.5, 64, 0.5 and looks along +z; a fireball at eye height is met at its centre minus 1.5. */
class AntiFireballChecksTest {

    private static final long MS = 1_000_000L;
    private static final int SELF = 1;
    /** Fireball feet that centre it on the eye (64 + 1.62). */
    private static final int EYE_Y = (int) (65.12D * 32.0D);
    /** Centre z where the grown box is exactly 3.0 blocks away: 0.5 + 3.0 + 1.5. */
    private static final double LIMIT_Z = 5.0D;

    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final AntiFireballChecks checks = new AntiFireballChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;
    private short nextTransaction = -1;
    private float yaw;

    AntiFireballChecksTest() {
        player.addAttackListener((p, a) -> { });
        player.addTickListener(checks);
        player.serverJoinGame(0, SELF);
        player.serverGameMode(0, 0);
        exchange();
        tick();
        tick();
    }

    private short send() {
        short id = nextTransaction--;
        player.serverTransaction(t, 0, id, false);
        return id;
    }

    private void answer(short id) {
        player.clientTransaction(t, 0, id, true);
    }

    private void exchange() {
        answer(send());
    }

    private void tick() {
        player.clientFlying(t, true, 0.5D, 64.0D, 0.5D, true, yaw, 0.0F, true);
        t += 50 * MS;
    }

    private void spawn(int id, int type, double z) {
        player.serverSpawnObject(t, id, type, 16, EYE_Y, (int) (z * 32.0D), 0, 0, -800);
        exchange();
    }

    private void hit(int id) {
        player.clientSwing(t);
        player.clientAttack(t, id);
        tick();
    }

    private long confirmed(CheckType type) {
        return raised.stream().filter(v -> v.check == type && v.confirmed).count();
    }

    @Test
    void hitWithinReachPasses() {
        spawn(10, Fireballs.LARGE, LIMIT_Z - 0.0625D);
        hit(10);
        assertEquals(1, checks.judged());
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void hitBeyondReachFailsAndTheSecondIsConfirmed() {
        spawn(10, Fireballs.LARGE, LIMIT_Z + 0.0625D);
        hit(10);
        assertEquals(1, checks.failures(CheckType.ANTIFIREBALL_A));
        assertEquals(0, confirmed(CheckType.ANTIFIREBALL_A));
        spawn(11, Fireballs.LARGE, LIMIT_Z + 1.5D);
        hit(11);
        assertEquals(2, checks.failures(CheckType.ANTIFIREBALL_A));
        assertEquals(1, confirmed(CheckType.ANTIFIREBALL_A), raised.toString());
    }

    @Test
    void hitWithoutLookingFails() {
        yaw = 180.0F;
        tick();
        tick();
        spawn(10, Fireballs.LARGE, 4.0D);
        hit(10);
        assertEquals(1, checks.failures(CheckType.ANTIFIREBALL_A));
    }

    @Test
    void theFireballIsJudgedWhereItsTicksTookIt() {
        // From 5.5: motion 0 in the first tick, then -0.095, -0.18525, -0.27099: 4.949 after four ticks.
        spawn(10, Fireballs.LARGE, 5.5D);
        for (int i = 0; i < 4; i++) {
            tick();
        }
        hit(10);
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures(CheckType.ANTIFIREBALL_A));
        spawn(11, Fireballs.LARGE, 5.5D);
        for (int i = 0; i < 3; i++) {
            tick();
        }
        hit(11);
        assertEquals(1, checks.failures(CheckType.ANTIFIREBALL_A), "one tick earlier it is still out of reach");
    }

    @Test
    void aTeleportTheClientMayHaveAppliedCounts() {
        spawn(10, Fireballs.LARGE, 8.0D);
        short before = send();
        player.serverEntityTeleport(t, 10, 16, EYE_Y, (int) (4.0D * 32.0D), false);
        send();
        answer(before);
        hit(10);
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures(CheckType.ANTIFIREBALL_A));
    }

    @Test
    void aRotationPacketPutsItBackAtTheServerPosition() {
        // Flies 0.1 more per tick towards the player; S16 sets the position to serverPos / 32, the spawn's.
        spawn(10, Fireballs.LARGE, 6.0D);
        for (int i = 0; i < 6; i++) {
            tick();
        }
        player.serverEntityRotation(t, 10, false);
        exchange();
        hit(10);
        assertEquals(1, checks.judged());
        assertEquals(1, checks.failures(CheckType.ANTIFIREBALL_A), "back at 6.0, 4.0 from the eye");
    }

    @Test
    void aRotationPacketNotAnsweredLeavesBothPositions() {
        spawn(10, Fireballs.LARGE, 6.0D);
        for (int i = 0; i < 6; i++) {
            tick();
        }
        player.serverEntityRotation(t, 10, false);
        hit(10);
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures(CheckType.ANTIFIREBALL_A), "without it, it flew into reach");
    }

    @Test
    void aMovedFireballMayHaveBeenLiftedOutOfABlockButNotMovedCloser() {
        // Box top 1 above its feet, border 1: from 2 blocks below, a level look passes over it unless it was lifted.
        spawn(10, Fireballs.LARGE, 4.0D);
        player.serverEntityRelativeMove(t, 10, 0, -2 * 32 - 16, 0, false);
        exchange();
        hit(10);
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures(CheckType.ANTIFIREBALL_A));
        spawn(11, Fireballs.LARGE, 6.0D);
        player.serverEntityRelativeMove(t, 11, 0, 0, -16, false);
        exchange();
        hit(11);
        assertEquals(1, checks.failures(CheckType.ANTIFIREBALL_A), "5.5 is out of reach however high it is");
    }

    @Test
    void aTeleportTheClientCannotHaveAppliedDoesNot() {
        spawn(10, Fireballs.LARGE, 8.0D);
        send();
        player.serverEntityTeleport(t, 10, 16, EYE_Y, (int) (4.0D * 32.0D), false);
        hit(10);
        assertEquals(1, checks.failures(CheckType.ANTIFIREBALL_A));
    }

    @Test
    void onlyTheFirstHitOfAFireballIsJudged() {
        // The client deflects it itself, along a look the server does not know exactly.
        spawn(10, Fireballs.LARGE, 4.5D);
        hit(10);
        for (int i = 0; i < 20; i++) {
            hit(10);
        }
        assertEquals(1, checks.judged());
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void smallFireballsAndSkullsCannotBePicked() {
        spawn(10, Fireballs.SMALL, 3.0D);
        hit(10);
        assertEquals(1, checks.failures(CheckType.ANTIFIREBALL_B));
        spawn(11, Fireballs.WITHER_SKULL, 3.0D);
        hit(11);
        assertEquals(2, checks.failures(CheckType.ANTIFIREBALL_B));
        assertEquals(1, confirmed(CheckType.ANTIFIREBALL_B), raised.toString());
        assertEquals(0, checks.judged());
    }

    @Test
    void aFireballWithoutShooterIsNotJudged() {
        player.serverSpawnObject(t, 10, Fireballs.LARGE, 16, EYE_Y, 9 * 32, 0, 0, 0);
        exchange();
        hit(10);
        assertEquals(0, checks.judged());
    }

    @Test
    void playersAndUnknownEntitiesAreNotJudged() {
        player.serverSpawnPlayer(t, 20, 16, 64 * 32, 9 * 32);
        exchange();
        hit(20);
        hit(99);
        assertEquals(0, checks.judged());
        assertTrue(raised.isEmpty(), raised.toString());
    }
}
