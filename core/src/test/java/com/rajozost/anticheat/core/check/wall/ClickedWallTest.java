package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.fastbreak.BreakSpeed;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An aura hits a player behind a wall of wool and clicks or digs at the wall all the while. A wall counts only if the
 * client certainly held it, and every click or dig by the client itself used to make that unsure for 3 s, so one every
 * 3 s was enough never to be judged. The world here is what the platform's {@code BukkitBlockView} asks: the server's
 * blocks through {@link BlockSync}, fed as the platform's bridges feed it, on a 100 ms line.
 */
class ClickedWallTest {

    private static final long MS = 1_000_000L;
    private static final long TICK = 50 * MS;
    private static final int TARGET = 7;
    private static final int WOOL = 35;
    private static final int SWORD = 276;
    private static final int SHEARS = 359;
    private static final int WALL_X = 2;
    /** Ticks a packet needs from the server to the client and its answer back. */
    private static final int ROUND_TRIP = 2;

    /** What the client does to the wall block under its crosshair. */
    enum Touch {
        /** The use key with a sword (block-hitting): the server echoes the block. */
        CLICK,
        /** The attack key: a dig started and cancelled a tick later. */
        DIG,
        /** Both, in turns. */
        BOTH,
        /** The dig goes on until the block breaks on the client; the server puts it back (a protected region). */
        MINE,
        /** The attack key in creative or with a tool that breaks wool at once; the server puts it back. */
        BREAK_AT_ONCE
    }

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final BlockSync sync = new BlockSync();
    private final List<Violation> raised = new ArrayList<>();
    private final WallChecks checks = new WallChecks(CheckConfig::defaults, raised::add, new CameraWatch());
    private long now = 10_000 * MS;
    private long mark;
    private int tick;

    private final BlockView view = (x, y, z, acked) -> x == WALL_X && y >= 60 && y <= 70 && z >= -5 && z <= 5
            && sync.held(x, y, z, WOOL, acked, now);

    ClickedWallTest() {
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(now, 1);
        for (int cx = -1; cx <= 0; cx++) {
            for (int cz = -1; cz <= 0; cz++) {
                sync.chunkLoaded(cx, cz, 0, now);
            }
        }
        ctx.serverPlayerPosLook(now, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(now += MS, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.serverSpawnPlayer(now, TARGET, 112, 64 * 32, 16);
        for (int i = 0; i < 80; i++) {
            step();
        }
    }

    /** One server tick (its transaction, the drain) and one client tick, which answered {@link #ROUND_TRIP} ticks back. */
    private void step() {
        now += TICK;
        tick++;
        ctx.serverTransaction(now, 0, (short) -tick, false);
        if (tick > ROUND_TRIP) {
            ctx.clientTransaction(now + MS, 0, (short) -(tick - ROUND_TRIP), true);
        }
        checks.drain(view, now + 2 * MS, WallChecks.NEVER, ++mark, mark);
        ctx.clientFlying(now + 10 * MS, true, 0.5, 64, 0.5, true, -90F, 0F, true);
    }

    private void attack() {
        ctx.clientSwing(now + 5 * MS);
        ctx.clientAttack(now + 6 * MS, TARGET);
    }

    private void click() {
        long sent = ctx.latency().sentSequence();
        long acked = ctx.latency().ackedSequence();
        // ClientBlockChanges.placed: the clicked block, the one before its face, the ones above and below.
        sync.blockClicked(WALL_X, 65, 0, BlockSync.ACTIVATE_HERE, sent, now + 4 * MS, acked);
        sync.blockClicked(WALL_X - 1, 65, 0, BlockSync.ACTIVATE_NONE, sent, now + 4 * MS, acked);
        sync.blockClicked(WALL_X, 64, 0, BlockSync.ACTIVATE_BELOW, sent, now + 4 * MS, acked);
        sync.blockClicked(WALL_X, 66, 0, BlockSync.ACTIVATE_NONE, sent, now + 4 * MS, acked);
        echo(WALL_X - 1, 0);
        echo(WALL_X, WOOL << 4);
    }

    private void echo(int x, int state) {
        sync.blockSent(x, 65, 0, state, ctx.latency().sentSequence(), now + 45 * MS, ctx.latency().ackedSequence());
    }

    /** A {@code C07} as InboundBridge reports it. */
    private void dig(int action, int item, int efficiency, boolean creative) {
        boolean mayBreak = action != ConnectionEvents.DIG_ABORT && (action == ConnectionEvents.DIG_FINISH || creative
                || BreakSpeed.mayBreakAtOnce(WOOL, item, efficiency, 0, Protocols.V1_8));
        sync.blockDug(WALL_X, 65, 0, action == ConnectionEvents.DIG_FINISH, mayBreak,
                action == ConnectionEvents.DIG_ABORT ? -1 : WOOL << 4, ctx.latency().sentSequence(), now + 4 * MS,
                ctx.latency().ackedSequence());
    }

    /** 20 s of an aura through the wall, 5 hits a second, with {@code touch} on the wall every {@code every} ticks. */
    private void fight(Touch touch, int every) {
        int turn = 0;
        for (int i = 0; i < 400; i++) {
            step();
            int phase = i % every;
            boolean dig = touch == Touch.DIG || touch == Touch.BOTH && turn % 2 == 1;
            if (phase == 0 && (touch == Touch.CLICK || touch == Touch.BOTH && turn % 2 == 0)) {
                click();
            } else if (phase == 0 && dig) {
                dig(ConnectionEvents.DIG_START, SWORD, 0, false);
            } else if (phase == 1 && dig) {
                dig(ConnectionEvents.DIG_ABORT, SWORD, 0, false);
            } else if (phase == 0 && touch == Touch.BREAK_AT_ONCE) {
                dig(ConnectionEvents.DIG_START, SHEARS, 5, i % (2 * every) == 0);
                echo(WALL_X, WOOL << 4);
            } else if (phase == 0 && touch == Touch.MINE) {
                dig(ConnectionEvents.DIG_START, SWORD, 0, false);
                dig(ConnectionEvents.DIG_FINISH, SWORD, 0, false);
                echo(WALL_X, WOOL << 4);
            }
            if (phase == every - 1) {
                turn++;
            }
            if (i % 4 == 2) {
                attack();
            }
        }
        for (int i = 0; i < 5; i++) {
            step();
        }
    }

    @ParameterizedTest
    @EnumSource(value = Touch.class, names = {"CLICK", "DIG", "BOTH"})
    void anAuraThatKeepsClickingTheWallIsStillJudgedOnIt(Touch touch) {
        for (int every : new int[]{10, 20, 59}) {
            raised.clear();
            long failed = checks.failures();
            fight(touch, every);
            long caught = checks.failures() - failed;
            // Clicks: not from the first click on the settled wall until its echo was handled (up to 3 of 100 hits here).
            assertTrue(caught >= 95, touch + " every " + every + " ticks: " + caught + " of 100 hits");
            assertTrue(raised.stream().allMatch(v -> v.check == CheckType.WALL_A), raised.toString());
            assertTrue(raised.stream().anyMatch(v -> v.confirmed));
            rest();
        }
    }

    /** Somebody built the wall 2 s before the aura starts to touch it: unsure until it is 3 s old, and no longer. */
    @ParameterizedTest
    @EnumSource(value = Touch.class, names = {"CLICK", "DIG", "BOTH"})
    void aWallBuiltJustBeforeIsJudgedOnceItSettled(Touch touch) {
        for (int y = 60; y <= 70; y++) {
            for (int z = -5; z <= 5; z++) {
                sync.blockSent(WALL_X, y, z, WOOL << 4, ctx.latency().sentSequence(), now + 45 * MS,
                        ctx.latency().ackedSequence());
            }
        }
        for (int i = 0; i < 40; i++) {
            step();
        }
        fight(touch, 20);
        // The hits of the first second are left out (4 of 100).
        assertTrue(checks.failures() >= 93 && checks.failures() <= 97, touch + ": " + checks.failures());
    }

    /** The client broke the block itself and may have hit through the hole: nothing is proven for 3 s. */
    @ParameterizedTest
    @EnumSource(value = Touch.class, names = {"MINE", "BREAK_AT_ONCE"})
    void aBlockTheClientMayHaveBrokenIsNoWall(Touch touch) {
        // The wall was whole at the first hit already.
        fight(touch, 20);
        assertEquals(0, checks.failures(), raised.toString());
    }

    private void rest() {
        for (int i = 0; i < 80; i++) {
            step();
        }
    }
}
