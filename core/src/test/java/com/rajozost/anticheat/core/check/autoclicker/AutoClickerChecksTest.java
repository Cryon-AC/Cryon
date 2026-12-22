package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.HumanClicks;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;
import java.util.function.IntConsumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutoClickerChecksTest {

    private static final long TICK = 50_000_000L;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final AutoClickerChecks checks = new AutoClickerChecks(CheckConfig::defaults, v -> { });
    private long nanos;

    AutoClickerChecksTest() {
        ctx.addTickListener(checks);
    }

    /** Own transactions, one per server tick, with no server tick for {@code pauseTicks} every {@code pauseEvery}. */
    private boolean serverTicks;
    private int pauseEvery;
    private int pauseTicks;
    private long clientTicks;
    private short txId = -1;

    private void tick() {
        nanos += TICK;
        if (serverTicks && (pauseEvery == 0 || clientTicks % pauseEvery >= pauseTicks)) {
            ctx.serverTransaction(nanos - TICK / 2, 0, txId, false);
            txId = (short) (txId == -30_000 ? -1 : txId - 1);
        }
        clientTicks++;
        ctx.clientFlying(nanos, false, 0, 0, 0, false, 0, 0, true);
    }

    /** {@code pattern[i]} clicks in tick i, repeated for {@code ticks} ticks. */
    private void click(int[] pattern, int ticks) {
        for (int i = 0; i < ticks; i++) {
            for (int c = 0; c < pattern[i % pattern.length]; c++) {
                ctx.clientSwing(nanos);
            }
            tick();
        }
    }

    @Test
    void clicksLastSecondCountsTwentyTicks() {
        // 20 ended ticks at one click each: the oldest drops out, the open tick's clicks are added.
        click(new int[]{1}, 40);
        assertEquals(19, checks.clicksLastSecond(0));
        assertEquals(21, checks.clicksLastSecond(2));
        // 10 ticks of nothing: 9 clicks remain in the last 19 ended ticks.
        click(new int[]{0}, 10);
        assertEquals(9, checks.clicksLastSecond(0));
    }

    @Test
    void clicksLastSecondBeforeOneSecond() {
        click(new int[]{2}, 5);
        assertEquals(11, checks.clicksLastSecond(1));
    }

    @Test
    void humanRateNeverFails() {
        // 14 clicks per second with double clicks mixed in.
        click(new int[]{1, 0, 2, 0, 1, 1, 0, 1, 0, 2, 0, 1, 0, 1, 0, 1, 0, 1, 1, 1}, 2_000);
        assertEquals(14.0D, checks.maxWindowCps(), 1e-9);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_A));
    }

    @Test
    void shortBurstAveragesOut() {
        click(new int[]{0, 1}, 200);
        // One second at 40 clicks per second, then back to 10.
        click(new int[]{2}, 20);
        click(new int[]{0, 1}, 200);
        assertEquals(40, checks.maxSecondClicks());
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_A));
    }

    @Test
    void sustainedHighRateIsConfirmed() {
        click(new int[]{1, 1, 1, 2}, 400);
        assertEquals(25.0D, checks.maxWindowCps(), 1e-9);
        assertTrue(checks.violations(CheckType.AUTOCLICKER_A) > 0);
    }

    /** Clicks with the given gaps (ticks) between them. */
    private void gaps(int[] gaps) {
        for (int g : gaps) {
            for (int i = 1; i < g; i++) {
                tick();
            }
            ctx.clientSwing(nanos);
            tick();
        }
    }

    @Test
    void independentGapsPassRhythm() {
        // A human at ~15 clicks/s: each gap is 2 ticks with probability 0.35, whatever came before.
        Random random = new Random(1);
        int[] g = new int[2_000];
        for (int i = 0; i < g.length; i++) {
            g[i] = random.nextDouble() < 0.35D ? 2 : 1;
        }
        gaps(g);
        assertTrue(checks.minRhythmRatio() > 0.5D, "ratio " + checks.minRhythmRatio());
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_B));
    }

    @Test
    void slowGapsThatNeverPairFailRhythm() {
        // A clicker spacing ~15 clicks/s: a 2-tick gap is always followed by a 1-tick gap.
        Random random = new Random(1);
        int[] g = new int[2_000];
        for (int i = 0; i < g.length; i++) {
            g[i] = i > 0 && g[i - 1] == 2 ? 1 : random.nextDouble() < 0.5D ? 2 : 1;
        }
        gaps(g);
        assertEquals(0.0D, checks.minRhythmRatio(), 1e-9);
        assertTrue(checks.violations(CheckType.AUTOCLICKER_B) > 0);
    }

    @Test
    void burstAtHundredClicksPerSecondIsConfirmedWithinHalfASecond() {
        click(new int[]{0, 1}, 200);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_C));
        click(new int[]{5}, 5);
        assertEquals(1, checks.failures(CheckType.AUTOCLICKER_C));
        click(new int[]{5}, 5);
        assertEquals(2, checks.failures(CheckType.AUTOCLICKER_C));
        assertEquals(1, checks.violations(CheckType.AUTOCLICKER_C));
    }

    @Test
    void attacksWithoutSwingCountForBursts() {
        for (int i = 0; i < 10; i++) {
            for (int c = 0; c < 5; c++) {
                ctx.clientAttack(nanos, 7);
            }
            tick();
        }
        assertTrue(checks.violations(CheckType.AUTOCLICKER_C) > 0);
    }

    @Test
    void fastHumanBurstsPassBurstCheck() {
        // 16 clicks in 10 ticks plus a neighbour: 17, above the 16 seen in legit traces.
        click(new int[]{0, 1}, 100);
        click(new int[]{3, 1, 2, 1, 2, 3, 1, 2, 1, 0}, 10);
        click(new int[]{0, 1}, 100);
        assertEquals(17, checks.maxBurstClicks());
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_C));
    }

    @Test
    void burstOverTheLegitMaximumFailsAtOnce() {
        // 18 clicks in 10 ticks (36 a second): the first count above the margin of 34.
        click(new int[]{0, 1}, 100);
        click(new int[]{2, 2, 2, 1, 2, 2, 2, 1, 2, 2}, 10);
        assertEquals(18, checks.maxBurstClicks());
        assertEquals(1, checks.failures(CheckType.AUTOCLICKER_C));
    }

    @Test
    void clickInEveryTickIsConfirmed() {
        // A clicker at 20 clicks/s: one click per tick. 100 intervals, then the second judged step confirms.
        click(new int[]{1}, 111);
        assertEquals(100, checks.maxOneTickIntervals());
        assertEquals(2, checks.failures(CheckType.AUTOCLICKER_D));
        assertEquals(1, checks.violations(CheckType.AUTOCLICKER_D));
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_A));
    }

    @Test
    void evenEighteenClicksPerSecondFails() {
        // A clicker at ~18 clicks/s: a 2-tick gap every 9th interval (89 of 100 one tick).
        click(new int[]{1, 1, 1, 1, 1, 1, 1, 1, 1, 0}, 600);
        assertTrue(checks.maxOneTickIntervals() >= 88, "max " + checks.maxOneTickIntervals());
        assertTrue(checks.violations(CheckType.AUTOCLICKER_D) > 0);
    }

    @Test
    void clickerTurnedOffIsNotJudgedWithTheNextHumanClicks() {
        // alfa 2026-11-17: an autoclicker at 20 clicks/s, turned off, a pause, then ~12 clicks/s by hand.
        click(new int[]{1}, 200);
        long failed = checks.failures(CheckType.AUTOCLICKER_D);
        assertTrue(failed > 0);
        click(new int[]{0}, 80);
        click(new int[]{1, 0, 1, 1, 0, 1, 0, 1, 0, 0}, 400);
        assertEquals(failed, checks.failures(CheckType.AUTOCLICKER_D));
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_B));
    }

    @Test
    void clickerTurnedOffMidSeriesStopsFailingAtOnce() {
        // The same, but the hand takes over without a pause: the old 1-tick intervals are still in the window.
        click(new int[]{1}, 200);
        long failed = checks.failures(CheckType.AUTOCLICKER_D);
        click(new int[]{1, 0, 1, 1, 0, 1, 0, 1, 0, 0}, 400);
        // At most the step that still held the clicker's last intervals.
        assertTrue(checks.failures(CheckType.AUTOCLICKER_D) <= failed + 1);
    }

    /** {@code clicks} single clicks in consecutive ticks, then {@code pause} ticks without a click. */
    private void run(int clicks, int pause) {
        click(new int[]{1}, clicks);
        click(new int[]{0}, pause);
    }

    @Test
    void clickerHeldForMomentsIsConfirmedOnTheSecondRun() {
        // alfa 2026-11-18: a clicker held for 0.5-0.8 s at a time, 20 clicks/s, with short pauses between.
        run(16, 15);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_I));
        run(13, 20);
        assertEquals(1, checks.failures(CheckType.AUTOCLICKER_I));
        assertEquals(1, checks.violations(CheckType.AUTOCLICKER_I));
        run(11, 20);
        assertEquals(2, checks.violations(CheckType.AUTOCLICKER_I));
        assertEquals(15, checks.maxHeldRun());
        // Far too few intervals for AutoClickerD, which needs 100.
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_D));
    }

    @Test
    void oneLongRunOrShortRunsPassHeldRuns() {
        // One long run counts once; runs of 9 intervals (10 clicks, the legit maximum) never count.
        run(17, 30);
        click(new int[]{1, 1, 0, 1, 0, 1, 1, 0, 0, 1}, 200);
        click(new int[]{0}, 5);
        run(10, 20);
        run(10, 20);
        run(10, 20);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_I));
        // Counted runs more than 20 s apart.
        click(new int[]{0}, 400);
        run(11, 410);
        run(11, 410);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_I));
        // Two runs of 11 clicks within 20 s fail.
        run(11, 20);
        run(11, 20);
        assertEquals(1, checks.failures(CheckType.AUTOCLICKER_I));
    }

    @Test
    void doubleClickBreaksAHeldRun() {
        // A butterfly double click in the middle: two runs of 7 intervals, not one of 15.
        for (int i = 0; i < 3; i++) {
            click(new int[]{1, 1, 1, 1, 1, 1, 1, 1, 2, 1, 1, 1, 1, 1, 1, 1}, 16);
            click(new int[]{0}, 10);
        }
        assertEquals(7, checks.maxHeldRun());
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_I));
    }

    @Test
    void humanAndButterflyClickingPassEvenness() {
        // ~14 clicks/s with double clicks, then a butterfly at ~20 clicks/s (two fingers: several clicks in a tick).
        click(new int[]{1, 0, 2, 0, 1, 1, 0, 1, 0, 2, 0, 1, 0, 1, 0, 1, 0, 1, 1, 1}, 2_000);
        click(new int[]{2, 0, 1, 1, 2, 1, 0, 2, 1, 1}, 2_000);
        // Independent gaps at ~15 clicks/s.
        Random random = new Random(1);
        int[] g = new int[2_000];
        for (int i = 0; i < g.length; i++) {
            g[i] = random.nextDouble() < 0.35D ? 2 : 1;
        }
        gaps(g);
        assertTrue(checks.maxOneTickIntervals() <= 80, "max " + checks.maxOneTickIntervals());
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_D));
    }

    @Test
    void diggingAndPlacingSwingsAreNotClicks() {
        for (int i = 0; i < 400; i++) {
            if (i % 8 == 0) {
                ctx.clientDigging(nanos, 0);
            } else if (i % 8 == 3) {
                ctx.clientDigging(nanos, 2);
            }
            // Holding the button on blocks: break, blockHitDelay, next block; it swings once a tick.
            ctx.clientSwing(nanos);
            if (i % 2 == 0) {
                ctx.clientBlockPlace(nanos, 1);
                ctx.clientSwing(nanos);
            }
            tick();
        }
        assertEquals(0, checks.clicks());
    }

    /** One tick at (0.5, 64, 0.5) with {@code swings} swings, looking along yaw 0 (+z) at {@code pitch}. */
    private void lookTick(int swings, float pitch) {
        for (int i = 0; i < swings; i++) {
            ctx.clientSwing(nanos);
        }
        nanos += TICK;
        ctx.clientFlying(nanos, true, 0.5D, 64.0D, 0.5D, true, 0.0F, pitch, true);
    }

    /** START and ABORT of the block at eye height 2 blocks ahead, as the crosshair slips off it. */
    private void abortedDig() {
        lookTick(0, 0.0F);
        ctx.clientDigging(nanos, com.rajozost.anticheat.core.ConnectionEvents.DIG_START);
        ctx.digTarget(nanos, 0, 65, 2, 49, 0, 0);
        for (int i = 0; i < 10; i++) {
            lookTick(1, 0.0F);
        }
        ctx.clientDigging(nanos, com.rajozost.anticheat.core.ConnectionEvents.DIG_ABORT);
        for (int i = 0; i < 10; i++) {
            lookTick(0, -60.0F);
        }
    }

    /**
     * Back on the block with the button held, the client digs on without a new START (isHittingPosition) and swings
     * every tick: 10 s of it are no clicks.
     */
    @Test
    void digResumedAfterAnAbortIsNoClicking() {
        abortedDig();
        for (int i = 0; i < 200; i++) {
            lookTick(1, 0.1F * (i % 7));
        }
        ctx.clientDigging(nanos, com.rajozost.anticheat.core.ConnectionEvents.DIG_FINISH);
        ctx.digTarget(nanos, 0, 65, 2, 49, 0, 0);
        lookTick(1, 0.0F);
        assertEquals(0, checks.clicks());
    }

    /**
     * Every swing off the block counts, and none on it: a click there would send a START, so it is the held button's
     * (sendClickBlockToController), also after a miss. The one that turns away may still have picked the block with the
     * last packet's pitch.
     */
    @Test
    void clickerAfterAnAbortCounts() {
        abortedDig();
        for (int i = 0; i < 20; i++) {
            lookTick(1, 0.0F);
        }
        assertEquals(0, checks.clicks());
        for (int i = 0; i < 40; i++) {
            lookTick(1, -60.0F);
        }
        for (int i = 0; i < 40; i++) {
            lookTick(1, 0.0F);
        }
        assertEquals(39, checks.clicks());
        // Two swings in one tick are no held button either.
        abortedDig();
        lookTick(2, 0.0F);
        lookTick(1, 0.0F);
        assertEquals(42, checks.clicks());
    }

    /**
     * A target in front of the aborted block: its attacks count. The button held on after the last one digs on once the
     * target is out of the way (sendClickBlockToController, isHittingPosition): no clicks.
     */
    @Test
    void attacksInFrontOfTheAbortedBlockCount() {
        abortedDig();
        for (int i = 0; i < 40; i++) {
            ctx.clientSwing(nanos);
            ctx.clientAttack(nanos, 7);
            lookTick(0, 0.0F);
        }
        for (int i = 0; i < 20; i++) {
            lookTick(1, 0.0F);
        }
        assertEquals(40, checks.clicks());
        // 1.9+: the attack, then its swing.
        ctx.clientVersion(nanos, 774);
        abortedDig();
        for (int i = 0; i < 40; i++) {
            ctx.clientAttack(nanos, 7);
            lookTick(1, 0.0F);
        }
        assertEquals(80, checks.clicks());
    }

    /** Clicks with gaps drawn uniformly from {@code minMs..maxMs} milliseconds, seen per 50 ms tick. */
    private void randomDelayClicker(Random r, int minMs, int maxMs, int clicks) {
        double t = 0;
        int lastTick = 0;
        for (int k = 0; k < clicks; k++) {
            t += minMs + r.nextDouble() * (maxMs - minMs);
            int tick = (int) (t / 50.0D);
            click(new int[]{0}, tick - lastTick);
            ctx.clientSwing(nanos);
            lastTick = tick;
        }
        tick();
    }

    @Test
    void tightRandomisedClickerFailsE() {
        // A clicker randomising 65-80 ms (13-15 clicks per second): only 1- and 2-tick gaps. D does not see it.
        randomDelayClicker(new Random(7), 65, 80, 400);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_D));
        assertTrue(checks.maxTightRun() >= AutoClickerChecks.TIGHT_RUN);
        assertTrue(checks.violations(CheckType.AUTOCLICKER_E) > 0);
    }

    @Test
    void outlierGapsPassE() {
        // The same rate, but a double click or a 3-tick gap every 25 clicks, as human hands add.
        click(new int[]{1, 0, 1, 1, 0, 1, 0, 1, 1, 0, 1, 0, 1, 1, 0, 1, 0, 1, 1, 0, 2, 0, 0, 1, 0, 1, 1, 0, 1, 0,
                1, 1, 0, 1, 0, 1, 1, 0, 1, 0}, 2_000);
        assertTrue(checks.maxTightRun() < AutoClickerChecks.TIGHT_RUN, "run " + checks.maxTightRun());
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_E));
    }

    @Test
    void slowTightClickingPassesE() {
        // 10 clicks per second, every gap exactly 2 ticks: below the rate E judges.
        click(new int[]{1, 0}, 2_000);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_E));
    }

    @Test
    void tightClickingInCombosIsJudgedAcrossPauses() {
        // Red team "clicker-burst" (issue #37): a randomised clicker only in combos shorter than E's 140 intervals,
        // with breaks over 3 s between them. Until the fix every break started E over, so it was never judged.
        Random r = new Random(37);
        for (int combo = 0; combo < 8; combo++) {
            randomDelayClicker(r, 55, 70, 34);
            click(new int[]{0}, 120);
        }
        assertTrue(checks.maxTightRun() >= AutoClickerChecks.TIGHT_RUN, "run " + checks.maxTightRun());
        assertTrue(checks.failures(CheckType.AUTOCLICKER_E) > 0);
    }

    @Test
    void tightRunBeforePauseDoesNotFailHandAfterIt() {
        // 4 tight judgements (130 intervals), a 3 s pause, then a hand at ~14 CPS with double clicks and long gaps:
        // the kept run breaks at the first judgement that holds the hand's outliers.
        randomDelayClicker(new Random(3), 65, 80, 130);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_E));
        click(new int[]{0}, 70);
        click(new int[]{1, 2, 0, 1, 0, 0, 1, 1, 0, 1, 2, 0, 0, 0, 1, 0, 1, 1, 0, 1}, 400);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_E));
    }

    @Test
    void dragCombosStillStartOverAfterAPause() {
        // Drag clicking (two or three clicks a tick, gaps of 0 and 1 only) in drags of 80 intervals with 4 s breaks:
        // windows faster than 20 clicks/s are judged only within one series, as before issue #37.
        for (int drag = 0; drag < 8; drag++) {
            click(new int[]{2, 3, 2, 3, 3}, 30);
            click(new int[]{0}, 80);
        }
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_E));
    }

    @Test
    void pauseKeepsTheJudgementsAfterIt() {
        // A pause only adds judgements whose window still holds intervals from before it: clicking after the pause
        // is judged at the same steps as when the pause started E over (4 tight after it, as before: no failure).
        click(new int[]{2, 1, 0, 1, 0, 0, 1, 2, 0, 1}, 400);
        click(new int[]{0}, 70);
        randomDelayClicker(new Random(4), 65, 80, 130);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_E));
    }

    @Test
    void shortFightsWithPausesAreJudgedTogether() {
        // A clicker at 20 clicks/s only in fights of 60 clicks, 4 s apart: no fight fills a window on its own.
        for (int fight = 0; fight < 10; fight++) {
            click(new int[]{1}, 60);
            click(new int[]{0}, 80);
        }
        assertTrue(checks.violations(CheckType.AUTOCLICKER_D) > 0);
    }

    @Test
    void boundedClickerInShortCombosIsJudgedAcrossPauses() {
        // Red team "clicker-burst": uniform 60-150 ms in combos of 40 clicks with 4 s breaks. No combo fills a block
        // of 50; before 2026-12-20 every 3 s pause started H over, so it was never judged.
        Random r = new Random(51);
        for (int combo = 0; combo < 12; combo++) {
            randomDelayClicker(r, 60, 150, 40);
            click(new int[]{0}, 80);
        }
        assertTrue(checks.maxBoundRun() >= 3, "run " + checks.maxBoundRun());
        assertTrue(checks.violations(CheckType.AUTOCLICKER_H) > 0);
    }

    @Test
    void fixedDelayInShortCombosFailsGAcrossPauses() {
        // 100 ms with 10 ms of jitter in combos of 50 clicks with 4 s breaks: G's window and run outlast the breaks.
        Random r = new Random(52);
        for (int combo = 0; combo < 8; combo++) {
            randomDelayClicker(r, 90, 110, 50);
            click(new int[]{0}, 80);
        }
        assertTrue(checks.violations(CheckType.AUTOCLICKER_G) > 0, "run " + checks.maxSteadyRun());
    }

    @Test
    void tightClickerInCombosOfFourJudgementsFailsAcrossPauses() {
        // Combos of 130 tight intervals (4 tight judgements each) with 4 s breaks: E's run outlasts the breaks
        // (issue #37; until then each break started it over and this clicker was never judged).
        Random r = new Random(53);
        for (int combo = 0; combo < 6; combo++) {
            randomDelayClicker(r, 65, 80, 130);
            click(new int[]{0}, 80);
        }
        assertTrue(checks.failures(CheckType.AUTOCLICKER_E) > 0);
    }

    /** {@code fights} fights with 45 s between them. */
    private AutoClickerChecks shortFights(int fights, Runnable fight) {
        for (int k = 0; k < fights; k++) {
            fight.run();
            click(new int[]{0}, 900);
        }
        return checks;
    }

    /** A new session of short fights with a clicker of min to max ms, {@code clicks} in each. */
    private static AutoClickerChecks clickerFights(long seed, int fights, int clicks, int minMs, int maxMs) {
        AutoClickerChecksTest session = new AutoClickerChecksTest();
        Random r = new Random(seed);
        return session.shortFights(fights, () -> session.randomDelayClicker(r, minMs, maxMs, clicks));
    }

    @Test
    void clickerInShortFightsWithLongBreaksIsJudged() {
        // The red team's "clicker-fights": fights of 3-4 s with 45 s between them never filled a window before the next
        // break cleared it, and no clicker up to 16 clicks/s was ever judged.
        AutoClickerChecks b = clickerFights(60, 18, 60, 51, 67); // 17 clicks/s +- 8 ms
        assertTrue(b.violations(CheckType.AUTOCLICKER_B) > 0, "ratio " + b.minRhythmRatio());
        AutoClickerChecks d = clickerFights(61, 8, 50, 48, 54); // 19.6 clicks/s +- 3 ms
        assertTrue(d.violations(CheckType.AUTOCLICKER_D) > 0, "ones " + d.maxOneTickIntervals());
        AutoClickerChecks e = clickerFights(62, 14, 50, 63, 79); // 14 clicks/s +- 8 ms
        assertTrue(e.violations(CheckType.AUTOCLICKER_E) > 0, "tight " + e.maxTightRun());
        AutoClickerChecks g = clickerFights(63, 16, 30, 117, 133); // 8 clicks/s +- 8 ms
        assertTrue(g.violations(CheckType.AUTOCLICKER_G) > 0, "steady " + g.maxSteadyRun());
        AutoClickerChecks h = clickerFights(64, 16, 40, 64, 118); // 11 clicks/s +- 30 %
        assertTrue(h.violations(CheckType.AUTOCLICKER_H) > 0, "bound " + h.maxBoundRun());
        AutoClickerChecksTest drops = new AutoClickerChecksTest();
        Random r = new Random(65);
        // 55-75 ms, and 110-120 ms more on every fourth click: gaps of 1 and 2 ticks, 3 and 4, never 5.
        AutoClickerChecks j = drops.shortFights(14, () -> drops.dropClicker(r, 55, 75, 0.25D, 110, 120, 50));
        assertTrue(j.violations(CheckType.AUTOCLICKER_J) > 0, "shelf " + j.maxShelfRun());
    }

    @Test
    void windowsOverABreakNeedMoreEvidence() {
        // The end of one fight and the start of the next, as regular as in one fight that fails: a hand comes rested to
        // every fight (legit-highping-200ms-25min came this far), only a clicker keeps it up for many.
        AutoClickerChecks e = clickerFights(66, 2, 131, 63, 79);
        assertTrue(e.maxTightRun() >= AutoClickerChecks.TIGHT_RUN, "tight " + e.maxTightRun());
        assertEquals(0, e.failures(CheckType.AUTOCLICKER_E));
        AutoClickerChecks d = clickerFights(67, 2, 90, 48, 54);
        assertTrue(d.maxOneTickIntervals() > 83, "ones " + d.maxOneTickIntervals());
        assertEquals(0, d.failures(CheckType.AUTOCLICKER_D));
        AutoClickerChecks g = clickerFights(68, 3, 90, 117, 133);
        assertTrue(g.maxSteadyRun() >= AutoClickerChecks.STEADY_RUN, "steady " + g.maxSteadyRun());
        assertEquals(0, g.failures(CheckType.AUTOCLICKER_G));
        AutoClickerChecks h = clickerFights(69, 6, 48, 64, 118);
        assertTrue(h.maxBoundRun() > 3, "bound " + h.maxBoundRun());
        assertEquals(0, h.failures(CheckType.AUTOCLICKER_H));
    }

    @Test
    void windowsOverABreakDoNotCountForF() {
        // A rested hand's windows are near-tight far more often than AutoClickerF's margin allows.
        assertEquals(0, clickerFights(70, 20, 90, 63, 79).fastWindows());
        assertTrue(clickerFights(70, 20, 131, 63, 79).fastWindows() > 0);
    }

    @Test
    void humanFightsWithLongBreaksPass() {
        // The corpus' steadiest hands (HumanClicks) in 60 short fights 31-60 s apart, 5 sessions each.
        for (HumanClicks.Skill skill : new HumanClicks.Skill[]{HumanClicks.CORPUS[0], HumanClicks.CORPUS[1],
                HumanClicks.CORPUS[2]}) {
            for (int seed = 1; seed <= 5; seed++) {
                AutoClickerChecksTest session = new AutoClickerChecksTest();
                session.humanFights(new HumanClicks(skill, new Random(seed)), new Random(seed), 60);
                for (CheckType type : new CheckType[]{CheckType.AUTOCLICKER_B, CheckType.AUTOCLICKER_D,
                        CheckType.AUTOCLICKER_E, CheckType.AUTOCLICKER_G, CheckType.AUTOCLICKER_H,
                        CheckType.AUTOCLICKER_J}) {
                    assertEquals(0, session.checks.violations(type), skill + " " + seed + " " + type.id());
                }
            }
        }
    }

    private void humanFights(HumanClicks hand, Random r, int fights) {
        for (int fight = 0; fight < fights; fight++) {
            double end = 2_000 + 9_000 * r.nextDouble();
            hand.start(clientTicks * 50.0D);
            double next = 50 * r.nextDouble();
            for (double t = 0; t < end; t += 50) {
                for (; next < t + 50; next += hand.interval()) {
                    ctx.clientSwing(nanos);
                }
                tick();
            }
            hand.stop(clientTicks * 50.0D);
            click(new int[]{0}, 620 + r.nextInt(580));
        }
    }

    /** A clicker with a delay of min to max ms; {@code click} sends the packets of the k-th click. */
    private void clicker(Random r, int minMs, int maxMs, int count, IntConsumer click) {
        double at = 0;
        long lastTick = 0;
        for (int k = 0; k < count; k++) {
            at += minMs + (maxMs - minMs) * r.nextDouble();
            for (long until = (long) (at / 50.0D); lastTick < until; lastTick++) {
                tick();
            }
            click.accept(k);
        }
        tick();
    }

    @Test
    void clicksOnTheGroundAreJudged() {
        // Every fourth click misses the target and lands on the ground (C0A, START, and ABORT as the button is up):
        // the six ticks after it used to hide the next clicks, and each gap looked like a hand's.
        clicker(new Random(65), 63, 79, 700, k -> {
            ctx.clientSwing(nanos);
            if (k % 4 == 0) {
                ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
                ctx.clientDigging(nanos, ConnectionEvents.DIG_ABORT);
            }
        });
        assertEquals(700, checks.clicks());
        assertTrue(checks.violations(CheckType.AUTOCLICKER_E) > 0, "tight " + checks.maxTightRun());
    }

    @Test
    void clicksRightAfterAReleaseAreJudged() {
        // A sword block let go right before every fifth click.
        clicker(new Random(66), 63, 79, 700, k -> {
            if (k % 5 == 0) {
                ctx.clientDigging(nanos, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            }
            ctx.clientSwing(nanos);
        });
        assertEquals(700, checks.clicks());
        assertTrue(checks.violations(CheckType.AUTOCLICKER_E) > 0, "tight " + checks.maxTightRun());
    }

    @Test
    void blocksWithClicksOnTheGroundNeedTwiceTheRun() {
        // AutoClickerH: main judged no block with a hidden click in it, and a steady hand reaches both its bounds in four
        // or five of them (keepsprint-slinky-trace6).
        clickerOnTheGround(new Random(65), 5 * AutoClickerChecks.BOUND_BLOCK + 1);
        assertTrue(checks.maxBoundRun() >= 4, "bound " + checks.maxBoundRun());
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_H));
        clickerOnTheGround(new Random(66), 5 * AutoClickerChecks.BOUND_BLOCK);
        assertTrue(checks.violations(CheckType.AUTOCLICKER_H) > 0, "bound " + checks.maxBoundRun());
    }

    /** 11 clicks/s +- 30 %, every tenth on the ground. */
    private void clickerOnTheGround(Random r, int clicks) {
        clicker(r, 64, 118, clicks, k -> {
            ctx.clientSwing(nanos);
            if (k % 10 == 9) {
                ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
                ctx.clientDigging(nanos, ConnectionEvents.DIG_ABORT);
            }
        });
    }

    @Test
    void clicksOnlyTheExactCountSeesMakeNoHeldRun() {
        // AutoClickerI reads a click in every tick: it takes only clicks that cannot be the button held on a block.
        for (int press = 0; press < 3; press++) {
            ctx.clientDigging(nanos, ConnectionEvents.DIG_RELEASE_USE_ITEM);
            click(new int[]{1}, 14);
            click(new int[]{0}, 30);
        }
        assertEquals(42, checks.clicks());
        assertTrue(checks.maxHeldRun() <= 8, "run " + checks.maxHeldRun());
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_I));
    }

    @Test
    void attacksCountWhileADigNeverEnds() {
        // A dig START that is never finished excludes every swing; the attacks are still clicks.
        ctx.clientDigging(nanos, 0);
        for (int i = 0; i < 400; i++) {
            ctx.clientSwing(nanos);
            ctx.clientAttack(nanos, 7);
            tick();
        }
        assertEquals(400, checks.clicks());
        assertTrue(checks.violations(CheckType.AUTOCLICKER_D) > 0);
    }

    @Test
    void longTermJudgesSessionsShorterThanTheStep() {
        java.util.List<com.rajozost.anticheat.core.check.Violation> raised = new java.util.ArrayList<>();
        AutoClickerChecks c = new AutoClickerChecks(CheckConfig::defaults, raised::add);
        ctx.addTickListener(c);
        // Earlier sessions: 49 windows short of a multiple of the step, all near-tight.
        c.setLongTermClicks(651, 651);
        gaps(ctx, this, randomisedClicker(), 585);
        assertTrue(c.fastWindows() < AutoClickerChecks.LONG_TERM_STEP, c.fastWindows() + " windows");
        assertTrue(c.failures(CheckType.AUTOCLICKER_F) > 0, raised.toString());
    }

    /** One click, then {@code gap - 1} ticks without a click, for each gap. */
    private static void gaps(PlayerContext ctx, AutoClickerChecksTest t, int[] gaps, int intervals) {
        for (int i = 0; i < intervals; i++) {
            int gap = gaps[i % gaps.length];
            t.click(new int[]{1}, 1);
            t.click(new int[]{0}, gap - 1);
        }
    }

    /** 1- and 2-tick gaps (about 14 clicks/s) with one 4-tick gap every 50: never tight, always near-tight. */
    private static int[] randomisedClicker() {
        int[] g = new int[50];
        for (int i = 0; i < g.length; i++) {
            g[i] = i % 7 == 3 || i % 7 == 5 ? 2 : 1;
        }
        g[25] = 4;
        return g;
    }

    @Test
    void longTermCatchesAClickerThatNeverStaysTight() {
        java.util.List<com.rajozost.anticheat.core.check.Violation> raised = new java.util.ArrayList<>();
        AutoClickerChecks c = new AutoClickerChecks(CheckConfig::defaults, raised::add);
        ctx.addTickListener(c);
        gaps(ctx, this, randomisedClicker(), 3000);
        assertEquals(0, c.failures(CheckType.AUTOCLICKER_E));
        assertTrue(c.fastWindows() > 250 && c.fastWindows() == c.nearTightWindows(), c.fastWindows() + " windows");
        assertEquals(0, c.failures(CheckType.AUTOCLICKER_F), "fewer than 600 windows are never judged");
        // Earlier sessions bring it past 600 windows.
        c.setLongTermClicks(600, 120);
        gaps(ctx, this, randomisedClicker(), 1000);
        assertTrue(c.violations(CheckType.AUTOCLICKER_F) > 0, raised.toString());
        assertTrue(raised.stream().anyMatch(v -> v.check == CheckType.AUTOCLICKER_F && v.detail.contains("all sessions")));
    }

    @Test
    void longTermPassesAHandWithOutlierGaps() {
        AutoClickerChecks c = new AutoClickerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(c);
        c.setLongTermClicks(1000, 50);
        // A 3-tick gap every 12 intervals: 8 outliers per 100.
        int[] g = new int[12];
        for (int i = 0; i < g.length; i++) {
            g[i] = i % 3 == 1 ? 2 : 1;
        }
        g[7] = 3;
        gaps(ctx, this, g, 6000);
        assertTrue(c.fastWindows() > 500, c.fastWindows() + " windows");
        assertEquals(0, c.nearTightWindows());
        assertEquals(0, c.failures(CheckType.AUTOCLICKER_F));
    }

    @Test
    void longCleanHistoryDoesNotDiluteAClicker() {
        java.util.List<com.rajozost.anticheat.core.check.Violation> raised = new java.util.ArrayList<>();
        AutoClickerChecks c = new AutoClickerChecks(CheckConfig::defaults, raised::add);
        ctx.addTickListener(c);
        // 20,000 fast windows of earlier sessions at a hand's 2.5 % (all of them would hold the share near 4 %).
        c.setLongTermClicks(20000, 500);
        gaps(ctx, this, randomisedClicker(), 5000);
        assertTrue(c.fastWindows() < 500, c.fastWindows() + " windows");
        assertTrue(raised.stream().anyMatch(v -> v.check == CheckType.AUTOCLICKER_F && v.confirmed), raised.toString());
    }

    @Test
    void longHistoryOfAHandStillPasses() {
        AutoClickerChecks c = new AutoClickerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(c);
        c.setLongTermClicks(20000, 1500);
        int[] g = new int[12];
        for (int i = 0; i < g.length; i++) {
            g[i] = i % 3 == 1 ? 2 : 1;
        }
        g[7] = 3;
        gaps(ctx, this, g, 30000);
        assertTrue(c.fastWindows() > AutoClickerChecks.LONG_TERM_MEMORY_WINDOWS, c.fastWindows() + " windows");
        assertEquals(0, c.failures(CheckType.AUTOCLICKER_F));
    }

    @Test
    void handSlowingFromEighteenToEightClicksPerSecondPassesB() {
        // External review: a rate drift was said to pool 2-tick gaps where 3-tick gaps follow them. Those pairs are
        // not counted (only 1- and 2-tick followers are), and the slow part pairs 2-tick gaps more often, not less.
        for (int seed = 60; seed < 64; seed++) {
            AutoClickerChecks c = new AutoClickerChecks(CheckConfig::defaults, v -> { });
            PlayerContext p = new PlayerContext(UUID.randomUUID(), "p");
            p.addTickListener(c);
            Random r = new Random(seed);
            double t = 0;
            int lastTick = 0;
            for (int k = 0; k < 3000; k++) {
                double mean = 55.0D + 70.0D * (k % 600) / 600.0D;
                t += Math.max(15.0D, mean + 0.25D * mean * r.nextGaussian());
                int at = (int) (t / 50.0D);
                for (int i = lastTick; i < at; i++) {
                    p.clientFlying(nanos, false, 0, 0, 0, false, 0, 0, true);
                }
                p.clientSwing(nanos);
                lastTick = at;
            }
            assertTrue(!Double.isNaN(c.minRhythmRatio()), "seed " + seed + " never judged");
            assertEquals(0, c.failures(CheckType.AUTOCLICKER_B), "seed " + seed + " ratio " + c.minRhythmRatio());
        }
    }

    @Test
    void judgedChecksAreTheTenConsecutiveTypes() {
        // fail/pass index the SubCheck array by ordinal distance from AutoClickerA.
        int judged = 0;
        for (CheckType type : CheckType.values()) {
            if (AutoClickerChecks.judges(type)) {
                int index = type.ordinal() - CheckType.AUTOCLICKER_A.ordinal();
                assertTrue(index >= 0 && index < 10, type + " at " + index);
                judged++;
            }
        }
        assertEquals(10, judged);
        assertEquals(9, CheckType.AUTOCLICKER_J.ordinal() - CheckType.AUTOCLICKER_A.ordinal());
    }

    /** Human-like clicks: Gaussian gaps around {@code meanMs} with {@code sdMs}, plus a pause of 6-15 ticks per 30. */
    private void handClicker(Random r, double meanMs, double sdMs, int clicks) {
        double t = 0;
        int lastTick = 0;
        for (int k = 0; k < clicks; k++) {
            t += Math.max(15.0D, meanMs + sdMs * r.nextGaussian());
            if (r.nextInt(30) == 0) {
                t += 300 + r.nextInt(450);
            }
            int tick = (int) (t / 50.0D);
            click(new int[]{0}, tick - lastTick);
            ctx.clientSwing(nanos);
            lastTick = tick;
        }
        tick();
    }

    @Test
    void fixedDelayTenClicksPerSecondFailsG() {
        // 100 ms with 10 ms of jitter: E, D and B never see it (all gaps 1-3 ticks around 2).
        randomDelayClicker(new Random(11), 90, 110, 400);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_E));
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_D));
        assertTrue(checks.maxSteadyRun() >= AutoClickerChecks.STEADY_RUN, "run " + checks.maxSteadyRun());
        assertTrue(checks.violations(CheckType.AUTOCLICKER_G) > 0);
    }

    @Test
    void fixedDelaySevenClicksPerSecondFailsG() {
        randomDelayClicker(new Random(12), 140, 150, 400);
        assertTrue(checks.violations(CheckType.AUTOCLICKER_G) > 0);
    }

    @Test
    void steadyClicksOnTheGroundCountAsLeftOutForG() {
        // A steady hand clicks on whether it hits a player or a block (CrystalPvpTest): every tenth click on the ground
        // is a clicker's no more, one in a hundred still is.
        steadyClicksOnTheGround(new Random(13), 10);
        assertTrue(checks.clicks() == 700 && checks.failures(CheckType.AUTOCLICKER_G) == 0,
                "run " + checks.maxSteadyRun());
        steadyClicksOnTheGround(new Random(14), 100);
        assertTrue(checks.violations(CheckType.AUTOCLICKER_G) > 0, "run " + checks.maxSteadyRun());
    }

    /** 9 clicks/s +- 10 ms, every {@code nth} on the ground. */
    private void steadyClicksOnTheGround(Random r, int nth) {
        clicker(r, 100, 120, 700, k -> {
            ctx.clientSwing(nanos);
            if (k % nth == nth - 1) {
                ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
                ctx.clientDigging(nanos, ConnectionEvents.DIG_ABORT);
            }
        });
    }

    @Test
    void handAtTenClicksPerSecondPassesG() {
        handClicker(new Random(13), 100, 30, 2_000);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_G), "run " + checks.maxSteadyRun());
    }

    @Test
    void fastTightClickingIsNotJudgedByG() {
        // 13-15 clicks per second is E's band: G leaves it alone.
        randomDelayClicker(new Random(7), 65, 80, 400);
        assertEquals(0, checks.maxSteadyRun());
    }

    @Test
    void boundedRandomDelayFailsH() {
        // Uniform 60-170 ms (Vape Extra-like): every block of 50 reaches both 1 and 3 ticks, never 0 or 4+.
        randomDelayClicker(new Random(21), 60, 150, 600);
        assertTrue(checks.maxBoundRun() >= 3, "run " + checks.maxBoundRun());
        assertTrue(checks.violations(CheckType.AUTOCLICKER_H) > 0);
    }

    @Test
    void boundedRandomDelayFailsHWhileTheServerRuns() {
        serverTicks = true;
        randomDelayClicker(new Random(21), 60, 150, 600);
        assertEquals(0, checks.boundPaused());
        assertTrue(checks.violations(CheckType.AUTOCLICKER_H) > 0);
    }

    @Test
    void blocksAroundAServerPauseAreNotJudgedByH() {
        // The red team's legit player under server lag: a stall every 5 s freezes the target on the client and the
        // clicks around it can line up the bounds of a few blocks. A block with a server pause is not judged.
        serverTicks = true;
        pauseEvery = 100;
        pauseTicks = 8;
        randomDelayClicker(new Random(21), 60, 150, 600);
        assertTrue(checks.boundPaused() > 0);
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_H));
    }

    @Test
    void handHesitationsAreNotBounds() {
        // A hand at ~7 clicks/s whose slow gaps thin out (100 ms plus an exponential 40 ms): each block's longest gap
        // (5-9 ticks) is a hesitation reached once or twice, and the same pair of extremes three blocks in a row
        // is chance. With the gap reached fewer than 3 times the block is not judged.
        Random r = new Random(54);
        double t = 0;
        int lastTick = 0;
        for (int k = 0; k < 6_000; k++) {
            t += 100 - 40 * Math.log(1 - r.nextDouble());
            int tick = (int) (t / 50.0D);
            click(new int[]{0}, tick - lastTick);
            ctx.clientSwing(nanos);
            lastTick = tick;
        }
        tick();
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_H), "run " + checks.maxBoundRun());
    }

    @Test
    void slowBoundedClickerReachesItsLongBoundOften() {
        // Uniform 100-300 ms: the 6-tick bound is reached several times in every block, so it stays judged.
        randomDelayClicker(new Random(55), 100, 300, 600);
        assertTrue(checks.violations(CheckType.AUTOCLICKER_H) > 0, "run " + checks.maxBoundRun());
    }

    @Test
    void clicksAfterHittingGrassAreJudged() {
        // A dig START on tall grass (hardness 0) breaks it at once and sends no ABORT. Before 2026-12-20 it counted
        // as a running dig, every later swing was a dig swing, and AutoClicker saw no clicks for the rest of the
        // session (DigClickTest covers the dig state itself).
        ctx.clientSwing(nanos);
        ctx.clientDigging(nanos, com.rajozost.anticheat.core.ConnectionEvents.DIG_START);
        ctx.digTarget(nanos, 1, 63, 1, 31, 0, 0);
        tick();
        click(new int[]{0}, 10);
        long before = checks.clicks();
        // A clicker held for a moment twice (AutoClickerI) and a click in every tick for 400 ticks (AutoClickerD).
        click(new int[]{1}, 12);
        click(new int[]{0}, 20);
        click(new int[]{1}, 400);
        assertEquals(412, checks.clicks() - before);
        assertTrue(checks.violations(CheckType.AUTOCLICKER_I) > 0);
        assertTrue(checks.violations(CheckType.AUTOCLICKER_D) > 0);
    }

    @Test
    void handWithPausesPassesH() {
        handClicker(new Random(22), 80, 25, 3_000);
        assertTrue(checks.maxBoundRun() < 3, "run " + checks.maxBoundRun());
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_H));
    }

    /** A fast random delay with a bounded drop added to some clicks (Vape Extra/Extra+). */
    private void dropClicker(Random r, int minMs, int maxMs, double dropChance, int dropMinMs, int dropMaxMs,
                             int clicks) {
        double t = 0;
        int lastTick = 0;
        for (int k = 0; k < clicks; k++) {
            t += minMs + r.nextDouble() * (maxMs - minMs);
            if (r.nextDouble() < dropChance) {
                t += dropMinMs + r.nextDouble() * (dropMaxMs - dropMinMs);
            }
            int tick = (int) (t / 50.0D);
            click(new int[]{0}, tick - lastTick);
            ctx.clientSwing(nanos);
            lastTick = tick;
        }
        tick();
    }

    @Test
    void boundedDropFailsJ() {
        // 55-85 ms, and on 15 % of the clicks 70-110 ms more: 1-2 tick gaps plus a shelf at 3-4 ticks, never 5+.
        dropClicker(new Random(31), 55, 85, 0.15D, 70, 110, 800);
        assertTrue(checks.maxShelfRun() >= 4, "run " + checks.maxShelfRun());
        assertTrue(checks.violations(CheckType.AUTOCLICKER_J) > 0);
    }

    @Test
    void handWithHesitationsPassesJ() {
        // 12.5 clicks per second; slow gaps are hesitations of 50-400 ms that thin out tick by tick.
        Random r = new Random(32);
        double t = 0;
        int lastTick = 0;
        for (int k = 0; k < 4_000; k++) {
            t += Math.max(15.0D, 70 + 15 * r.nextGaussian());
            if (r.nextInt(12) == 0) {
                t += 50 + -120 * Math.log(1 - r.nextDouble());
            }
            int tick = (int) (t / 50.0D);
            click(new int[]{0}, tick - lastTick);
            ctx.clientSwing(nanos);
            lastTick = tick;
        }
        tick();
        assertEquals(0, checks.failures(CheckType.AUTOCLICKER_J), "run " + checks.maxShelfRun());
    }

    @Test
    void slowBoundedDropIsNotJudgedByJ() {
        // Below 10 clicks per second J leaves it to G and H.
        dropClicker(new Random(33), 100, 130, 0.15D, 70, 110, 800);
        assertEquals(0, checks.maxShelfRun());
    }

    @Test
    void evenClickingWithoutSpreadIsNotJudgedByH() {
        // Only 1- and 2-tick gaps: spread 1, D and E's ground.
        click(new int[]{1, 1, 0}, 3_000);
        assertEquals(0, checks.maxBoundRun());
    }
}
