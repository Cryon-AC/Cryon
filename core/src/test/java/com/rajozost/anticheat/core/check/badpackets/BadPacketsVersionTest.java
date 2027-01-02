package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.tracking.SkippedTicks;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BadPackets' version branches for 1.9+ clients (docs/CLIENT-1.9.md, "BadPackets and PacketOrder"). */
class BadPacketsVersionTest {

    private static final long MS = 1_000_000L;
    private static final int SELF = 1;

    private final List<Violation> violations = new ArrayList<>();
    private int answered;
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final BadPacketsChecks checks = new BadPacketsChecks(CheckConfig::defaults, violations::add);

    BadPacketsVersionTest() {
        player.addListeners(checks);
    }

    private void version(int protocol) {
        player.clientVersion(0, protocol);
    }

    private void fly(long ms, boolean pos, double x, boolean look, float yaw) {
        player.clientFlying(ms * MS, pos, x, 64, 1, look, yaw, 10.0F, true);
    }

    /** As {@link #fly}, of a client whose frames are short: it answered a transaction 10 ms before. */
    private void flyInTime(long ms, boolean pos, double x, float yaw) {
        player.serverTransaction((ms - 30) * MS, 0, (short) -++answered, false);
        player.clientTransaction((ms - 10) * MS, 0, (short) -answered, true);
        fly(ms, pos, x, true, yaw);
    }

    private long failures(CheckType type) {
        return checks.failures(type);
    }

    // ---- L and D ---------------------------------------------------------------------------------------------------

    @Test
    void positionAfterSkippedTicksIsNotJudgedL() {
        version(340); // 1.12.2: sends nothing in a tick without a move, a turn or a ground change
        fly(0, true, 1.0, true, 0F);
        long ms = 0;
        for (int i = 1; i <= 5; i++) {
            fly(ms += 50, false, 0, true, i);
        }
        // Fifteen idle ticks without a packet: positionReminder reached 20, so the client sends its position unmoved.
        fly(ms += 16 * 50, true, 1.0, true, 6F);
        assertEquals(0, failures(CheckType.BADPACKETS_L));
        // A second of packets a tick apart proves the spans one tick again (SkippedTicks): an unmoved position is
        // judged then.
        double x = 1.0;
        for (int i = 0; i < SkippedTicks.WINDOW; i++) {
            flyInTime(ms += 50, true, x += 0.05, 7F + i);
        }
        assertEquals(0, failures(CheckType.BADPACKETS_L));
        flyInTime(ms + 50, true, x, 50F);
        assertEquals(1, failures(CheckType.BADPACKETS_L));
    }

    /** What comes at once after a hang is a tick apart, whatever the client left out in between. */
    @Test
    void aBurstAfterAHangHidesTicksL() {
        version(Protocols.V1_17_1);
        double x = 1.0;
        for (int i = 1; i <= 60; i++) {
            player.serverTransaction(i * 50L * MS, 0, (short) -i, false);
            player.clientTransaction((i * 50L + 20) * MS, 0, (short) -i, true);
            fly(i * 50L + 20, true, x += 0.05, true, i);
        }
        long over = 110 * 50L + 20;
        for (int i = 61; i <= 85; i++) {
            fly(over, true, x += 0.05, true, i);
        }
        // It stood still since, and says so in the twentieth tick.
        fly(over, true, x, false, 0);
        assertEquals(0, failures(CheckType.BADPACKETS_L));
    }

    @Test
    void sameStreamOnOneEightFailsL() {
        fly(0, true, 1.0, true, 0F);
        long ms = 0;
        for (int i = 1; i <= 5; i++) {
            fly(ms += 50, false, 0, true, i);
        }
        fly(ms += 50, true, 1.0, true, 6F);
        assertEquals(1, failures(CheckType.BADPACKETS_L));
    }

    @Test
    void useRotationLeftByACancelledUseIsNotJudgedLOrD() {
        version(755); // 1.17: a position-and-look before every use-item packet
        fly(0, true, 1.0, true, 0F);
        fly(50, false, 0, true, 1F);
        // A sword's main-hand use that ViaVersion cancelled: its position-and-look stays a flying packet.
        fly(60, true, 1.0, true, 2F);
        // The tick's own look: the use did not move yRotLast, so it repeats the rotation.
        fly(100, false, 0, true, 2F);
        assertEquals(0, failures(CheckType.BADPACKETS_L));
        assertEquals(0, failures(CheckType.BADPACKETS_D));
        // Two use-shaped packets in a row: the excuse holds for one of them only.
        fly(110, true, 1.0, true, 3F);
        fly(120, true, 1.0, true, 4F);
        assertEquals(1, failures(CheckType.BADPACKETS_L));
        fly(150, false, 0, true, 4F);
        assertEquals(1, failures(CheckType.BADPACKETS_D));
    }

    @Test
    void useShapedPacketEveryTickIsStillJudgedL() {
        version(755);
        fly(0, true, 1.0, true, 0F);
        for (int i = 1; i <= 10; i++) {
            flyInTime(i * 50, true, 1.0, i);
        }
        assertEquals(5, failures(CheckType.BADPACKETS_L));
    }

    @Test
    void useShapedPacketOnOneEightIsJudged() {
        fly(0, true, 1.0, true, 0F);
        fly(50, false, 0, true, 1F);
        fly(60, true, 1.0, true, 2F);
        fly(100, false, 0, true, 2F);
        assertEquals(1, failures(CheckType.BADPACKETS_L));
        assertEquals(1, failures(CheckType.BADPACKETS_D));
    }

    // ---- E, F, G, K ------------------------------------------------------------------------------------------------

    /** 1.21.4+ ticks its player in a chunk it does not have too: only a join or respawn stops it. */
    @Test
    void teleportToAChunkNotLoadedOwesItsPositionE() {
        version(769);
        player.clientTickEnd(0);
        fly(0, true, 1.0, true, 0F);
        player.serverPlayerPosLook(10 * MS, 500.0, 64, 1, 90F, 10F, 0);
        player.serverTransaction(11 * MS, 0, (short) -1, false);
        player.clientFlying(20 * MS, true, 500.0, 64, 1, true, 90F, 10F, false);
        player.clientTransaction(21 * MS, 0, (short) -1, true);
        long ms = 20;
        for (int i = 0; i < 22; i++) {
            fly(ms += 50, false, 0, false, 0F);
        }
        assertEquals(1, failures(CheckType.BADPACKETS_E));
    }

    @Test
    void translatorIdleFillersDoNotCountE() {
        version(340);
        fly(0, true, 1.0, false, 0F);
        for (int i = 1; i <= 40; i++) {
            // ViaVersion's idle filler: status only, the ground unchanged.
            fly(i * 50, false, 0, false, 0F);
        }
        assertEquals(0, failures(CheckType.BADPACKETS_E));
    }

    @Test
    void sprintTogglesAcrossSkippedTicksAreNotJudgedF() {
        version(340);
        fly(0, true, 1.0, true, 0F);
        fly(50, false, 0, true, 1F);
        player.clientEntityAction(60 * MS, ConnectionEvents.ACTION_START_SPRINTING);
        player.clientEntityAction(160 * MS, ConnectionEvents.ACTION_STOP_SPRINTING); // two ticks later, no packet between
        long ms = 200;
        fly(ms, false, 0, true, 2F);
        assertEquals(0, failures(CheckType.BADPACKETS_F));
        for (int i = 0; i < SkippedTicks.WINDOW; i++) {
            flyInTime(ms += 50, false, 0, 3F + i);
        }
        player.clientEntityAction((ms + 10) * MS, ConnectionEvents.ACTION_START_SPRINTING);
        player.clientEntityAction((ms + 20) * MS, ConnectionEvents.ACTION_STOP_SPRINTING);
        fly(ms + 50, false, 0, true, 50F);
        assertEquals(1, failures(CheckType.BADPACKETS_F));
    }

    /** Since 1.19.3 a rider's sprint is its tick's last packet, and one that got off sends its next before the move. */
    @Test
    void aRidersSprintIsTheLastTicksF() {
        version(Protocols.V1_21_11);
        player.serverJoinGame(0, 1);
        player.serverSpawnMob(0, 9, 100, 0, 64 * 32, 0);
        fly(0, true, 1.0, true, 0F);
        player.serverAttachEntity(1 * MS, 1, 9);
        player.serverTransaction(2 * MS, 0, (short) -2, false);
        player.clientTransaction(2 * MS, 0, (short) -2, true);
        long ms = 0;
        for (int i = 0; i < SkippedTicks.WINDOW; i++) {
            fly(ms += 50, false, 0, true, 3F + i);
        }
        player.clientEntityAction((ms + 1) * MS, ConnectionEvents.ACTION_START_SPRINTING);
        player.serverAttachEntity((ms + 10) * MS, 1, -1);
        player.serverTransaction((ms + 10) * MS, 0, (short) -9, false);
        player.clientEntityAction((ms + 40) * MS, ConnectionEvents.ACTION_STOP_SPRINTING);
        fly(ms += 50, true, 1.0, true, 60F);
        assertEquals(0, failures(CheckType.BADPACKETS_F));
        player.clientTransaction((ms + 1) * MS, 0, (short) -9, true);
        // On foot again: twice in one tick is a sprint reset.
        for (int i = 0; i < SkippedTicks.WINDOW; i++) {
            fly(ms += 50, true, 1.1 + 0.05 * i, true, 61F + i);
        }
        player.clientEntityAction((ms + 10) * MS, ConnectionEvents.ACTION_START_SPRINTING);
        player.clientEntityAction((ms + 20) * MS, ConnectionEvents.ACTION_STOP_SPRINTING);
        fly(ms + 50, true, 9, true, 0F);
        assertEquals(1, failures(CheckType.BADPACKETS_F));
    }

    @Test
    void sprintWhileBlockingIsNotJudgedForModernClientsG() {
        version(340); // no sword blocking: ViaVersion's shield
        player.clientEntityAction(0, ConnectionEvents.ACTION_START_SPRINTING);
        fly(0, true, 1.0, true, 0F);
        player.clientBlockPlace(40 * MS, ConnectionEvents.PLACE_FACE_USE_ITEM);
        for (int i = 1; i <= 10; i++) {
            fly(i * 50, true, 1.0 + i, true, i);
        }
        assertEquals(0, failures(CheckType.BADPACKETS_G));
    }

    @Test
    void windowClicksOfThirteenAndLaterAreNoTickActionsK() {
        version(393); // 1.13: screen input from GLFW callbacks after the frame's ticks
        fly(40, true, 1.0, true, 0F);
        for (int i = 1; i <= 10; i++) {
            player.serverTransaction(i * 50 * MS, 0, (short) -i, false);
            player.clientClickAction(i * 50 * MS + 10 * MS, i);
            player.clientWindowClick(i * 50 * MS + 10 * MS, 0, 10, 0, 0);
            player.clientTransaction(i * 50 * MS + 20 * MS, 0, (short) -i, true);
            fly(i * 50 + 40, true, 1.0 + i, true, i);
        }
        assertEquals(0, failures(CheckType.BADPACKETS_K));
    }

    /** Frames a little longer than a tick: now and then one runs two ticks, and the second turns nowhere but swings. */
    private long swingInTheSecondTickOfAFrame(long frameMs) {
        version(Protocols.V1_17_1);
        int tick = 0;
        float yaw = 0F;
        for (int frame = 0; frame < 1000; frame++) {
            long ms = 1000 + frame * frameMs;
            player.serverTransaction((ms - 40) * MS, 0, (short) (-1 - frame), false);
            player.clientTransaction(ms * MS, 0, (short) (-1 - frame), true);
            for (int first = tick; 1000 + tick * 50L <= ms; tick++) {
                if (tick == first) {
                    fly(ms, false, 0, true, yaw += 1F);
                } else {
                    player.clientSwing(ms * MS);
                }
            }
        }
        return failures(CheckType.BADPACKETS_K);
    }

    @Test
    void aSwingInATickWithoutAPacketAtTwentyFramesK() {
        assertEquals(0, swingInTheSecondTickOfAFrame(51));
    }

    @Test
    void windowClicksOfTwelveAreTickActionsK() {
        version(340); // 1.12.2: currentScreen.handleInput() inside runTick
        fly(40, true, 1.0, true, 0F);
        for (int i = 1; i <= 10; i++) {
            player.serverTransaction(i * 50 * MS, 0, (short) -i, false);
            player.clientClickAction(i * 50 * MS + 10 * MS, i);
            player.clientWindowClick(i * 50 * MS + 10 * MS, 0, 10, 0, 0);
            player.clientTransaction(i * 50 * MS + 20 * MS, 0, (short) -i, true);
            fly(i * 50 + 40, true, 1.0 + i, true, i);
        }
        assertEquals(10, failures(CheckType.BADPACKETS_K));
    }

    // ---- J and M ---------------------------------------------------------------------------------------------------

    private void teleport(int id, double x, float yaw, float pitch) {
        player.serverTransaction(id * -50L * MS, 0, (short) id, false);
        player.serverPlayerPosLook(id * -50L * MS, x, 70, 5, yaw, pitch, 0);
    }

    private void answer(int id) {
        player.clientTransaction(-id * 50 * MS + 30 * MS, 0, (short) id, true);
    }

    private void teleportAnswer(int id, double x, float yaw, float pitch) {
        answer(id);
        player.clientFlying(id * -50L * MS + 40 * MS, true, x, 70, 5, true, yaw, pitch, false);
    }

    @Test
    void teleportRotationFollowsTheReleaseJ() {
        version(340); // 1.9-1.19.2: yaw % 360, pitch clamped
        teleport(-1, 5, 450.0F, 95.0F);
        teleportAnswer(-1, 5, 90.0F, 90.0F);
        assertEquals(0, failures(CheckType.BADPACKETS_J));
        version(761); // 1.19.3-1.21.1: as sent
        teleport(-2, 6, 450.0F, 95.0F);
        teleportAnswer(-2, 6, 450.0F, 95.0F);
        assertEquals(0, failures(CheckType.BADPACKETS_J));
        teleport(-3, 7, 450.0F, 95.0F);
        teleportAnswer(-3, 7, 90.0F, 90.0F);
        player.serverTransaction(0, 0, (short) -5, false);
        answer(-5);
        assertEquals(1, failures(CheckType.BADPACKETS_J));
        version(768); // 1.21.2+: pitch % 360, then clamped
        teleport(-4, 8, 450.0F, 400.0F);
        teleportAnswer(-4, 8, 450.0F, 40.0F);
        assertEquals(1, failures(CheckType.BADPACKETS_J));
    }

    private void mount() {
        player.serverJoinGame(0, SELF);
        player.serverTransaction(-10 * MS, 0, (short) -10, false);
        player.serverAttachEntity(-10 * MS, SELF, 50);
        player.serverTransaction(-10 * MS, 0, (short) -11, false);
        player.clientTransaction(-5 * MS, 0, (short) -10, true);
        player.clientTransaction(-5 * MS, 0, (short) -11, true);
    }

    @Test
    void translatorConfirmsTheTeleportOfARidingModernClientM() {
        version(768);
        mount();
        teleport(-1, 5, 90.0F, 10.0F);
        answer(-1);
        // ViaVersion 5.13.1+: a position at the target, onGround false, in place of the client's answer at its seat.
        player.clientFlying(-10 * MS, true, 5, 70, 5, false, 0F, 0F, false);
        assertEquals(1, player.teleportAnswers());
        player.serverTransaction(0, 0, (short) -2, false);
        answer(-2);
        player.clientFlying(40 * MS, false, 0, 0, 0, true, 12.0F, 10.0F, false);
        assertEquals(0, player.unansweredTeleports());
        assertEquals(0, failures(CheckType.BADPACKETS_M));
        assertEquals(0, failures(CheckType.BADPACKETS_J));
    }

    @Test
    void ridingModernClientWithoutConfirmationIsNotCountedM() {
        version(768);
        mount();
        teleport(-1, 5, 90.0F, 10.0F);
        answer(-1);
        // An older ViaVersion passes the answer the client gave at its seat.
        player.clientFlying(-10 * MS, true, 40, 71, 40, true, 12.0F, 10.0F, false);
        player.serverTransaction(0, 0, (short) -2, false);
        answer(-2);
        player.clientFlying(40 * MS, false, 0, 0, 0, true, 13.0F, 10.0F, false);
        assertEquals(0, player.unansweredTeleports());
        assertEquals(0, failures(CheckType.BADPACKETS_M));
    }

    @Test
    void positionAtTheTargetWithoutRidingIsNoAnswerM() {
        version(768);
        player.serverJoinGame(0, SELF);
        teleport(-1, 5, 90.0F, 10.0F);
        answer(-1);
        player.clientFlying(-10 * MS, true, 5, 70, 5, false, 0F, 0F, false);
        player.serverTransaction(0, 0, (short) -2, false);
        answer(-2);
        player.clientFlying(40 * MS, true, 5, 70, 5, true, 13.0F, 10.0F, true);
        assertEquals(1, player.unansweredTeleports());
        assertEquals(1, failures(CheckType.BADPACKETS_M));
    }

    /** A death, then ten teleports no answer reaches the server for, and the respawn with its own. */
    private void loseTeleportsWhileDead() {
        player.serverJoinGame(0, SELF);
        teleport(-1, 5, 90.0F, 10.0F);
        teleportAnswer(-1, 5, 90.0F, 10.0F);
        player.serverHealth(0, 0.0F, 20);
        fly(0, false, 0, false, 0F); // the first ones still come
        for (int id = -2; id >= -11; id--) {
            teleport(id, 5, 90.0F, 10.0F);
            answer(id);
        }
        player.serverTransaction(600 * MS, 0, (short) -12, false);
        answer(-12);
        player.serverRespawn(640 * MS);
        teleport(-13, 9, 90.0F, 10.0F);
        answer(-13);
    }

    @Test
    void answersTheTranslatorDropsForTheDeadAreNoIgnoredTeleportsM() {
        version(763);
        loseTeleportsWhileDead();
        player.clientFlying(700 * MS, true, 9, 70, 5, true, 90.0F, 10.0F, false);
        fly(750, true, 9, false, 0F);
        assertEquals(0, player.unansweredTeleports());
        assertEquals(0, failures(CheckType.BADPACKETS_M));
    }

    @Test
    void teleportIgnoredAfterTheRespawnFailsM() {
        version(763);
        loseTeleportsWhileDead();
        fly(700, true, 1, false, 0F); // moves come again, and this is no answer
        player.serverTransaction(700 * MS, 0, (short) -14, false);
        answer(-14);
        fly(750, true, 1.1, false, 0F);
        assertEquals(1, failures(CheckType.BADPACKETS_M));
    }

    @Test
    void aOneEightClientAnswersTeleportsWhileDeadM() {
        loseTeleportsWhileDead();
        fly(750, true, 9, false, 0F);
        assertEquals(10, failures(CheckType.BADPACKETS_M));
    }

    // ---- Q and S ---------------------------------------------------------------------------------------------------

    private void click(long ms, int window) {
        player.clientClickAction(ms * MS, 0); // 1.17+: ViaVersion writes 0
        player.clientWindowClick(ms * MS, window, 10, 0, 0);
    }

    private void ownPing() {
        player.serverTransaction(-500 * MS, 0, (short) -1, false);
        player.clientTransaction(-450 * MS, 0, (short) -1, true);
    }

    @Test
    void translatorAnswerAfterAClickIsNotJudgedQ() {
        version(766); // 1.20.5-1.21.4 with ignore-1_20_5-1_21_4-click-items
        ownPing();
        for (int i = 0; i < 5; i++) {
            click(i * 10, 0);
            player.clientTransaction(i * 10 * MS + MS, 0, (short) 0, true);
        }
        assertEquals(0, failures(CheckType.BADPACKETS_Q));
        assertEquals(0, failures(CheckType.BADPACKETS_S), "1.17+ clicks carry no counter");
    }

    @Test
    void translatorAnswerAfterADroppedClickIsNotJudgedQ() {
        version(766);
        ownPing();
        player.clientClickAction(0, 0); // CrasherB dropped the click itself
        player.clientTransaction(MS, 3, (short) 0, true);
        assertEquals(0, failures(CheckType.BADPACKETS_Q));
        player.clientTransaction(2 * MS, 3, (short) 0, true);
        assertEquals(1, failures(CheckType.BADPACKETS_Q));
    }

    @Test
    void sameAnswerFromLaterReleasesFailsQ() {
        version(770); // 1.21.5+: ViaVersion writes no answer of its own
        ownPing();
        click(0, 0);
        player.clientTransaction(MS, 0, (short) 0, true);
        assertEquals(1, failures(CheckType.BADPACKETS_Q));
    }

    @Test
    void answerNotRightAfterTheClickFailsQ() {
        version(766);
        ownPing();
        click(0, 0);
        player.clientSwing(MS);
        player.clientTransaction(2 * MS, 0, (short) 0, true);
        assertEquals(1, failures(CheckType.BADPACKETS_Q));
    }

    @Test
    void clickCountersBeforeSeventeenAreJudgedS() {
        version(754); // 1.16.5: AbstractContainerMenu.backup() is ++changeUid, as 1.8
        player.serverJoinGame(-900 * MS, 42);
        player.serverTransaction(-890 * MS, 0, (short) -1, false);
        player.serverOpenWindow(-890 * MS, 7);
        player.serverTransaction(-890 * MS, 0, (short) -2, false);
        player.clientTransaction(-885 * MS, 0, (short) -1, true);
        player.clientTransaction(-885 * MS, 0, (short) -2, true);
        player.clientClickAction(-880 * MS, 0);
        player.clientWindowClick(-880 * MS, 7, 10, 0, 0);
        player.clientClickAction(-879 * MS, 0);
        player.clientWindowClick(-879 * MS, 7, 10, 0, 0);
        assertEquals(2, failures(CheckType.BADPACKETS_S));
        assertTrue(checks.violations(CheckType.BADPACKETS_S) > 0);
    }

    private void merchantWindow(int protocol) {
        version(protocol);
        player.serverJoinGame(-900 * MS, 42);
        player.serverTransaction(-890 * MS, 0, (short) -1, false);
        player.serverOpenWindow(-890 * MS, 7);
        player.serverTransaction(-890 * MS, 0, (short) -2, false);
        player.clientTransaction(-885 * MS, 0, (short) -1, true);
        player.clientTransaction(-885 * MS, 0, (short) -2, true);
        player.clientClickAction(-880 * MS, 1);
        player.clientWindowClick(-880 * MS, 7, 0, 0, 0);
        // A trade selected: ViaVersion's resync click (drag end, random number) between the client's own clicks.
        player.clientClickAction(-870 * MS, 12345);
        player.clientWindowClick(-870 * MS, 7, -999, 2, 5);
        player.clientClickAction(-860 * MS, 2);
        player.clientWindowClick(-860 * MS, 7, 2, 0, 0);
    }

    @Test
    void translatorTradeResyncIsNotJudgedS() {
        merchantWindow(498); // 1.14.4: ItemPacketRewriter1_14 writes the click for SELECT_TRADE
        assertEquals(0, failures(CheckType.BADPACKETS_S));
        player.clientClickAction(-850 * MS, 4);
        player.clientWindowClick(-850 * MS, 7, 2, 0, 0);
        assertEquals(1, failures(CheckType.BADPACKETS_S));
    }

    @Test
    void dragEndWithAWrongNumberBeforeFourteenFailsS() {
        merchantWindow(404); // 1.13.2: no SELECT_TRADE, ViaVersion writes no click
        assertTrue(failures(CheckType.BADPACKETS_S) > 0);
    }

    // ---- E ---------------------------------------------------------------------------------------------------------

    /** {@code count} ticks of a client that sent no movement: ViaVersion's flying packet for each tick end. */
    private long tickEnds(long ms, int count) {
        for (int i = 0; i < count; i++) {
            fly(ms += 50, false, 0, false, 0F);
        }
        return ms;
    }

    private short transaction;

    /** The client answered a transaction written after everything so far. */
    private void answered(long ms) {
        player.serverTransaction(ms * MS, 0, --transaction, false);
        player.clientTransaction(ms * MS, 0, transaction, true);
    }

    private long joined(int protocol) {
        version(protocol);
        player.clientTickEnd(0);
        player.serverJoinGame(0, 7);
        player.serverPlayerPosLook(0, 1, 64, 1, 0F, 10F, 0);
        player.clientFlying(10 * MS, true, 1, 64, 1, true, 0F, 10F, false);
        answered(10);
        return 10;
    }

    @Test
    void worldLoadingAfterAJoinSendsNoPositionE() {
        long ms = joined(Protocols.V1_21_4);
        ms = tickEnds(ms, 59); // clientLoadedTimeoutTimer: the 60th tick runs at the latest
        assertEquals(0, failures(CheckType.BADPACKETS_E));
        fly(ms += 50, true, 1.0, true, 5F);
        ms = tickEnds(ms, 20);
        assertEquals(0, failures(CheckType.BADPACKETS_E));
        tickEnds(ms, 1); // its own movement began: the position refresh is due
        assertEquals(1, failures(CheckType.BADPACKETS_E));
    }

    @Test
    void worldLoadingAfterARespawnSendsNoPositionE() {
        long ms = joined(Protocols.V1_21_4);
        fly(ms += 50, true, 1.0, true, 5F);
        player.serverRespawn(ms * MS);
        player.serverPlayerPosLook(ms * MS, 1, 64, 1, 0F, 10F, 0);
        player.clientFlying(ms * MS, true, 1, 64, 1, true, 0F, 10F, false);
        answered(ms);
        ms = tickEnds(ms, 59);
        assertEquals(0, failures(CheckType.BADPACKETS_E));
        // The world is loaded by now: no reason to send no position is left.
        tickEnds(ms, 22);
        assertEquals(1, failures(CheckType.BADPACKETS_E));
    }

    @Test
    void releasesThatTickWhileLoadingAreJudgedE() {
        tickEnds(joined(Protocols.V1_21_2), 22); // the first may still be the teleport's
        assertEquals(1, failures(CheckType.BADPACKETS_E));
    }

    @Test
    void cameraOnAnotherEntitySendsNoPositionE() {
        long ms = joined(Protocols.V1_21_4);
        fly(ms += 50, true, 1.0, true, 5F);
        player.serverCamera(ms * MS, 99);
        ms = tickEnds(ms, 100);
        assertEquals(0, failures(CheckType.BADPACKETS_E));
        // Back on the player from the tick that processed it: a tick end alone does not prove it.
        player.serverCamera(ms * MS, 7);
        player.serverTransaction(ms * MS, 0, --transaction, false);
        ms = tickEnds(ms, 30);
        assertEquals(0, failures(CheckType.BADPACKETS_E));
        player.clientTransaction(ms * MS, 0, transaction, true);
        ms = tickEnds(ms, 21);
        assertEquals(0, failures(CheckType.BADPACKETS_E));
        tickEnds(ms, 1);
        assertEquals(1, failures(CheckType.BADPACKETS_E));
    }
}
