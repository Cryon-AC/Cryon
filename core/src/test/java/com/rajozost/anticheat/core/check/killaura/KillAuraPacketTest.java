package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** KillAuraA and KillAuraB on hand-written packet sequences. The player stands at (0.5, 64, 0.5) looking at +x. */
class KillAuraPacketTest {

    private static final int FRONT = 7;
    private static final int BEHIND = 8;
    private static final int FRONT_FAR = 9;
    private static final int MOB = 10;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final CameraWatch camera = new CameraWatch();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add, camera);
    private long t = 10;
    private short nextTransaction = -3;

    KillAuraPacketTest() {
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.addDigListener(checks);
        ctx.addPlaceListener(checks);
        ctx.addItemUseListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverPlayerPosLook(0, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(1, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.serverSpawnPlayer(2, FRONT, 80, 64 * 32, 16);        // x 2.5: 2 blocks in front
        ctx.serverSpawnPlayer(2, BEHIND, -48, 64 * 32, 16);      // x -1.5: 2 blocks behind
        ctx.serverSpawnPlayer(2, FRONT_FAR, 112, 64 * 32, 16);   // x 3.5: in line behind FRONT
        ctx.serverSpawnMob(2, MOB, 54, 16, 64 * 32, 80);         // a zombie at z 2.5
        ctx.serverTransaction(2, 0, (short) -2, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        ctx.clientTransaction(3, 0, (short) -2, true);
        tick();
        tick();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, -90F, 0F, true);
    }

    private void click(int target) {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, target);
    }

    private short serverTransaction() {
        short id = nextTransaction--;
        ctx.serverTransaction(t++, 0, id, false);
        return id;
    }

    private List<Violation> of(CheckType type) {
        return raised.stream().filter(v -> v.check == type).collect(Collectors.toList());
    }

    private void dig(int action) {
        ctx.clientDigging(t++, action);
        if (action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH) {
            ctx.digTarget(t++, 2, 63, 0, 1, 0, 0);
        }
    }

    @Test
    void attackThatAbortsTheDigPasses() {
        // A player steps in front of the block: clickMouse attacks, sendClickBlockToController aborts in that tick.
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START);
        tick();
        for (int i = 0; i < 5; i++) {
            ctx.clientSwing(t++);
            tick();
        }
        click(FRONT);
        dig(ConnectionEvents.DIG_ABORT);
        tick();
        click(FRONT); // the dig is closed: no further ABORT
        tick();
        // Back on the block with the button held: it goes on without a START, and a hit in between sends no ABORT.
        ctx.clientSwing(t++);
        tick();
        click(FRONT);
        tick();
        dig(ConnectionEvents.DIG_FINISH);
        ctx.clientSwing(t++);
        tick();
        assertEquals(0, of(CheckType.KILLAURA_A).size(), raised.toString());
    }

    @Test
    void attackAfterABlockBrokenAtOncePasses() {
        // Grass, or creative: START leaves no open dig, so the attack sends no ABORT and the next stop has its START.
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START);
        tick();
        click(FRONT);
        tick();
        ctx.clientSwing(t++);
        dig(ConnectionEvents.DIG_START);
        tick();
        dig(ConnectionEvents.DIG_ABORT);
        tick();
        assertEquals(0, of(CheckType.KILLAURA_A).size(), raised.toString());
    }

    @Test
    void attackInTheMiddleOfADigFails() {
        for (int stop : new int[] {ConnectionEvents.DIG_FINISH, ConnectionEvents.DIG_ABORT}) {
            raised.clear();
            dig(ConnectionEvents.DIG_START);
            ctx.clientSwing(t++);
            tick();
            click(FRONT);
            tick();
            tick();
            click(FRONT);
            tick();
            assertEquals(0, of(CheckType.KILLAURA_A).size(), "not proven before the dig ends: " + raised);
            dig(stop);
            ctx.clientSwing(t++);
            tick();
            assertEquals(1, of(CheckType.KILLAURA_A).size(), raised.toString());
            assertTrue(raised.get(0).detail.contains("2 attack ticks"), raised.toString());
        }
    }

    @Test
    void attackBeforeAUseInTheTickMayLeaveTheDigOpen() {
        // sendClickBlockToController does nothing while an item is in use (a 1.8.0 client may use one mid-dig).
        dig(ConnectionEvents.DIG_START);
        ctx.clientSwing(t++);
        tick();
        click(FRONT);
        ctx.clientBlockPlace(t++, ConnectionEvents.PLACE_FACE_USE_ITEM);
        tick();
        dig(ConnectionEvents.DIG_ABORT);
        tick();
        assertEquals(0, of(CheckType.KILLAURA_A).size(), raised.toString());
    }

    @Test
    void vanillaClicksPass() {
        for (int i = 0; i < 20; i++) {
            short id = serverTransaction();
            ctx.clientTransaction(t++, 0, id, true);
            click(FRONT);
            if (i % 3 == 0) {
                click(FRONT);
            }
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
            tick();
            ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SPRINTING);
            tick();
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(27, checks.judged(CheckType.KILLAURA_A));
        assertEquals(20, checks.judged(CheckType.KILLAURA_B));
    }

    @Test
    void attackWithoutSwingFailsEveryTime() {
        for (int i = 0; i < 3; i++) {
            ctx.clientAttack(t++, FRONT);
            tick();
        }
        List<Violation> a = of(CheckType.KILLAURA_A);
        assertEquals(3, a.size());
        assertTrue(a.get(0).detail.contains("without arm swing"), a.get(0).detail);
        assertFalse(a.get(0).confirmed, "one failure adds at most 2 to the buffer");
        assertTrue(a.get(1).confirmed);
    }

    @Test
    void attackAfterSprintChangeFails() {
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_STOP_SPRINTING);
        click(FRONT);
        tick();
        List<Violation> a = of(CheckType.KILLAURA_A);
        assertEquals(1, a.size());
        assertTrue(a.get(0).detail.contains("after sprint/sneak change"), a.get(0).detail);
    }

    @Test
    void attackAfterItsTicksTransactionAnswerFails() {
        short id = serverTransaction();
        click(FRONT);
        ctx.clientTransaction(t++, 0, id, true);
        tick();
        List<Violation> a = of(CheckType.KILLAURA_A);
        assertEquals(1, a.size());
        assertTrue(a.get(0).detail.contains("sent after its tick's movement packet"), a.get(0).detail);
    }

    @Test
    void postIsNotJudgedInATickWithAServerRotation() {
        ctx.serverPlayerPosLook(t++, 0.5, 64, 0.5, -90F, 0F, 0x18);
        short id = serverTransaction();
        click(FRONT);
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.clientTransaction(t++, 0, id, true);
        tick();
        assertTrue(of(CheckType.KILLAURA_A).isEmpty(), raised.toString());
    }

    @Test
    void twoTargetsInOneTickFail() {
        click(FRONT);
        click(BEHIND);
        tick();
        List<Violation> b = of(CheckType.KILLAURA_B);
        assertEquals(1, b.size());
        assertTrue(b.get(0).detail.contains("#7 and #8"), b.get(0).detail);
        assertTrue(of(CheckType.KILLAURA_A).isEmpty());
    }

    @Test
    void twoTargetsInOneLineFailToo() {
        // One look ray passes through both, but the tick's one mouse-over picks only the nearer one (T3).
        click(FRONT);
        click(FRONT_FAR);
        tick();
        assertEquals(1, of(CheckType.KILLAURA_B).size(), raised.toString());
    }

    @Test
    void twoTargetsInDifferentFramesPass() {
        // A transaction answer between the attacks puts them in different frames: they did not share one mouse-over
        // (KillAuraA judges that order instead).
        short id = serverTransaction();
        click(FRONT);
        ctx.clientTransaction(t++, 0, id, true);
        click(BEHIND);
        tick();
        assertTrue(of(CheckType.KILLAURA_B).isEmpty(), raised.toString());
    }

    @Test
    void aPlayerAndAMobInOneTickFail() {
        // One mouse-over per tick whatever the targets are (review 2026-12-20: only two evaluated players were judged).
        click(FRONT);
        click(MOB);
        tick();
        assertEquals(1, of(CheckType.KILLAURA_B).size(), raised.toString());
    }

    @Test
    void anIdTheClientWasNeverSentIsNotASecondTarget() {
        click(FRONT);
        click(4242);
        tick();
        assertTrue(of(CheckType.KILLAURA_B).isEmpty(), raised.toString());
    }

    @Test
    void sameTargetTwicePasses() {
        click(BEHIND);
        click(BEHIND);
        tick();
        assertTrue(of(CheckType.KILLAURA_B).isEmpty(), raised.toString());
    }

    @Test
    void spectatorAttacksAreNotJudged() {
        short id = serverTransaction();
        ctx.serverGameMode(t++, ConnectionEvents.GAME_MODE_SPECTATOR);
        ctx.clientTransaction(t++, 0, id, true);
        ctx.clientAttack(t++, FRONT);
        ctx.clientAttack(t++, BEHIND);
        tick();
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void attacksOfASpanThatLeftSpectatorModeAreNotJudged() {
        short id = serverTransaction();
        ctx.serverGameMode(t++, ConnectionEvents.GAME_MODE_SPECTATOR);
        ctx.clientTransaction(t++, 0, id, true);
        tick();
        ctx.clientAttack(t++, FRONT);
        ctx.clientAttack(t++, BEHIND);
        id = serverTransaction();
        ctx.serverGameMode(t++, ConnectionEvents.GAME_MODE_SURVIVAL);
        short after = serverTransaction();
        ctx.clientTransaction(t++, 0, id, true);
        ctx.clientTransaction(t++, 0, after, true);
        // Survival for certain at this flying packet, but the attacks came while the client was a spectator.
        tick();
        assertTrue(raised.isEmpty(), raised.toString());
        ctx.clientAttack(t++, FRONT);
        tick();
        assertEquals(1, of(CheckType.KILLAURA_A).size(), "judged again from the next span on");
    }

    /**
     * The client's camera on another entity ({@code S43}, here from a plugin): the client sends no flying packets, so
     * a sneak change of one tick and the clicks of later ticks and frames reach the server with no flying packet in
     * between (client reference M1).
     */
    private void spanWithoutFlyingPackets() {
        ctx.clientEntityAction(t++, ConnectionEvents.ACTION_START_SNEAKING);
        click(FRONT);
        short id = serverTransaction();
        ctx.clientTransaction(t++, 0, id, true);
        click(BEHIND);
        id = serverTransaction();
        ctx.clientTransaction(t++, 0, id, true);
        tick();
    }

    @Test
    void aSpanWithTheCameraOnAnotherEntityIsNotJudged() {
        short before = serverTransaction();
        camera.cameraAway(ctx.latency().sentSequence());
        short after = serverTransaction();
        ctx.clientTransaction(t++, 0, before, true);
        ctx.clientTransaction(t++, 0, after, true);
        spanWithoutFlyingPackets();
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void theSameSpanWithoutACameraPacketFails() {
        spanWithoutFlyingPackets();
        List<Violation> a = of(CheckType.KILLAURA_A);
        assertEquals(2, a.size(), raised.toString());
        assertTrue(a.get(0).detail.contains("after sprint/sneak change"), a.get(0).detail);
        assertTrue(a.get(0).detail.contains("sent after its tick's movement packet"), a.get(0).detail);
    }

    @Test
    void aCameraPacketProcessedBeforeThePreviousFlyingPacketHidesNothingLater() {
        short before = serverTransaction();
        camera.cameraAway(ctx.latency().sentSequence());
        short after = serverTransaction();
        ctx.clientTransaction(t++, 0, before, true);
        ctx.clientTransaction(t++, 0, after, true);
        // Back on the player (camera packet onto itself) before this flying packet, which proves it.
        tick();
        ctx.clientAttack(t++, FRONT);
        tick();
        assertEquals(1, of(CheckType.KILLAURA_A).size(), raised.toString());
    }
}
