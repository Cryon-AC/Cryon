package com.rajozost.anticheat.core.check.autofish;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoFishA and AutoFishB (the bait) on hand-written packet sequences of a fishing player. */
class AutoFishChecksTest {

    private static final long MS = 1_000_000L;
    private static final CheckConfig CONFIG = CheckConfig.defaults().with(CheckType.AUTOFISH_B,
            CheckType.AUTOFISH_B.rule().settings.withEnabled(true));
    /** AutoFishB switched off by the owner (on by default since 2026-12-20). */
    private static final CheckConfig B_OFF = CheckConfig.defaults().with(CheckType.AUTOFISH_B,
            CheckType.AUTOFISH_B.rule().settings.withEnabled(false));

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final AutoFishChecks checks = new AutoFishChecks(() -> CONFIG, raised::add);
    private long t = 10 * MS;
    private short nextTransaction = -1;

    AutoFishChecksTest() {
        ctx.addFishListener(checks);
        ctx.addTransactionListener(checks);
        ctx.addTickListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addFlagListener(checks);
        ctx.serverJoinGame(0, 1);
        transaction();
        answer();
        tick();
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 30F, true);
        t += 50 * MS;
    }

    private void transaction() {
        ctx.serverTransaction(t, 0, nextTransaction, false);
    }

    private void answer() {
        ctx.clientTransaction(t + MS, 0, nextTransaction--, true);
    }

    /** The bite: the splash, then the transaction written after it. */
    private void bite() {
        ctx.serverFishBite(t);
        transaction();
    }

    private void reel() {
        ctx.traceItemUse(t, ConnectionEvents.USE_NONE);
        ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    /** A bite heard, then {@code ticks} ticks without input, then a reel-in. */
    private void fish(int ticks) {
        for (int i = 0; i < 5; i++) {
            tick();
        }
        bite();
        tick();
        answer();
        for (int i = 0; i < ticks; i++) {
            tick();
        }
        reel();
        tick();
    }

    @Test
    void humanReactionsPass() {
        for (int i = 0; i < 30; i++) {
            fish(3 + i % 6);
        }
        assertEquals(0, checks.failures(), raised.toString());
        assertEquals(30, checks.judged());
    }

    @Test
    void instantReelInsFail() {
        fish(0);
        fish(1);
        fish(0);
        assertEquals(3, checks.failures());
        assertFalse(raised.get(1).confirmed);
        assertTrue(raised.get(2).confirmed);
    }

    @Test
    void aSlowReelInDecays() {
        fish(0);
        fish(0);
        fish(5);
        fish(0);
        assertEquals(3, checks.failures());
        assertFalse(raised.get(2).confirmed);
    }

    @Test
    void reelInBeforeTheBiteIsHeardIsNotJudged() {
        for (int i = 0; i < 5; i++) {
            bite();
            reel();      // clicked before the client answered the bite's transaction
            tick();
            answer();
            tick();
            tick();
        }
        assertEquals(0, checks.judged());
    }

    @Test
    void slotChangeOrLateClickIsNotJudged() {
        bite();
        tick();
        answer();
        ctx.clientHeldItemChange(t, 3);
        reel();
        tick();
        bite();
        tick();
        answer();
        for (int i = 0; i <= AutoFishChecks.BITE_WINDOW_TICKS; i++) {
            tick();
        }
        reel();
        tick();
        assertEquals(0, checks.judged());
    }

    @Test
    void stalledClientIsNotFast() {
        // The client froze 300 ms right after the bite and then ran its ticks at once: one tick, but not 100 ms.
        for (int i = 0; i < 5; i++) {
            bite();
            tick();
            answer();
            t += 300 * MS;
            reel();
            tick();
            tick();
        }
        assertEquals(5, checks.judged());
        assertEquals(0, checks.failures(), raised.toString());
    }

    @Test
    void anotherItemInUseIsNotJudged() {
        bite();
        tick();
        answer();
        ctx.traceItemUse(t, ConnectionEvents.USE_BLOCK);
        ctx.clientBlockPlace(t, ConnectionEvents.PLACE_FACE_USE_ITEM);
        tick();
        assertEquals(0, checks.judged());
    }

    // ---- AutoFishB: the bait -----------------------------------------------------------------------------------

    /** The platform's bait: the silent splash and nudge, then the transaction written after them. */
    private void bait() {
        assertTrue(checks.baitAllowed());
        checks.baitSent(ctx);
        transaction();
    }

    /** A bait heard, then {@code ticks} ticks, then a reel-in ({@code ticks} < 0: no reel-in until it expires). */
    private void baited(int ticks) {
        for (int i = 0; i < 5; i++) {
            tick();
        }
        bait();
        tick();
        answer();
        int wait = ticks < 0 ? AutoFishChecks.BAIT_WINDOW_TICKS + 2 : ticks;
        for (int i = 0; i < wait; i++) {
            tick();
        }
        if (ticks >= 0) {
            reel();
        }
        tick();
    }

    @Test
    void takenBaitsFailAndTheThirdConfirms() {
        baited(0);
        baited(AutoFishChecks.BAIT_WINDOW_TICKS);
        baited(4);
        assertEquals(3, checks.baitFailures());
        assertEquals(0, checks.failures(), "AutoFishA judges only real bites");
        assertFalse(raised.get(1).confirmed);
        assertTrue(raised.get(2).confirmed);
        assertEquals(CheckType.AUTOFISH_B, raised.get(2).check);
    }

    @Test
    void humansLeaveTheBaitAlone() {
        for (int i = 0; i < 20; i++) {
            baited(-1);
            fish(3 + i % 6);   // the real bite that comes later is answered like a human
        }
        assertEquals(20, checks.baitsJudged());
        assertEquals(0, checks.baitFailures(), raised.toString());
        assertEquals(0, checks.failures(), raised.toString());
    }

    @Test
    void aBaitLeftAloneDecays() {
        baited(0);
        baited(0);
        baited(-1);
        baited(0);
        assertEquals(3, checks.baitFailures());
        assertFalse(raised.get(2).confirmed);
    }

    @Test
    void reelInAfterTheWindowPasses() {
        baited(AutoFishChecks.BAIT_WINDOW_TICKS + 1);
        assertEquals(1, checks.baitsJudged());
        assertEquals(0, checks.baitFailures());
    }

    @Test
    void realBiteVoidsTheBait() {
        bait();
        tick();
        answer();
        tick();
        bite();       // a real fish bites right after: the reel-in may answer it
        tick();
        answer();
        for (int i = 0; i < 4; i++) {
            tick();
        }
        reel();
        tick();
        assertEquals(0, checks.baitsJudged());
        assertEquals(0, checks.baitFailures());
    }

    @Test
    void noBaitWhileABiteIsPending() {
        bite();
        assertFalse(checks.baitAllowed());
        tick();
        answer();
        assertFalse(checks.baitAllowed());
        reel();
        tick();
        assertTrue(checks.baitAllowed());
        bait();
        assertFalse(checks.baitAllowed());
    }

    @Test
    void reelInBeforeTheBaitIsHeardOrSlotChangeIsNotJudged() {
        bait();
        reel();
        tick();
        answer();
        tick();
        bait();
        tick();
        answer();
        ctx.clientHeldItemChange(t, 2);
        reel();
        tick();
        assertEquals(0, checks.baitsJudged());
    }

    @Test
    void onByDefault() {
        assertTrue(CheckConfig.defaults().get(CheckType.AUTOFISH_B).enabled);
    }

    @Test
    void offWhenDisabled() {
        AutoFishChecks off = new AutoFishChecks(() -> B_OFF, raised::add);
        ctx.addTickListener(off);
        ctx.addTransactionListener(off);
        ctx.addItemUseListener(off);
        off.baitSent(ctx);
        transaction();
        tick();
        answer();
        reel();
        tick();
        assertEquals(0, off.baitsJudged());
        assertEquals(0, off.baitFailures());
    }

    @Test
    void forcedBaitReportsEvenWhenOff() {
        AutoFishChecks off = new AutoFishChecks(() -> B_OFF, raised::add);
        ctx.addTickListener(off);
        ctx.addTransactionListener(off);
        ctx.addItemUseListener(off);
        ctx.addFishListener(off);
        ctx.addFlagListener(off);
        List<Integer> results = new ArrayList<>();
        off.baitSent(ctx, results::add);   // taken after 2 ticks
        transaction();
        tick();
        answer();
        tick();
        tick();
        reel();
        tick();
        off.baitSent(ctx, results::add);   // left alone
        transaction();
        tick();
        answer();
        for (int i = 0; i < AutoFishChecks.BAIT_WINDOW_TICKS + 2; i++) {
            tick();
        }
        off.baitSent(ctx, results::add);   // a real bite comes first: void
        transaction();
        tick();
        answer();
        bite();
        tick();
        answer();
        for (int i = 0; i < 4; i++) {
            tick();
        }
        reel();
        tick();
        assertEquals(java.util.Arrays.asList(2, AutoFishChecks.BAIT_LEFT_ALONE, AutoFishChecks.BAIT_VOIDED), results);
        assertEquals(0, off.baitFailures());
        assertTrue(raised.isEmpty(), raised.toString());
    }
}
