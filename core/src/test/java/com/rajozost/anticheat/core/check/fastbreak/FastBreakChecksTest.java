package com.rajozost.anticheat.core.check.fastbreak;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FastBreakChecksTest {

    private static final long TICK = 50_000_000L;
    private static final int DELAY = FastBreakChecks.BREAK_DELAY_TICKS;
    private static final int STONE = 1;
    private static final int DIRT = 3;
    private static final int LOG = 17;
    private static final int OBSIDIAN = 49;
    private static final int HAND = 0;
    private static final int WOODEN_PICKAXE = 270;
    private static final int IRON_PICKAXE = 257;
    private static final int DIAMOND_PICKAXE = 278;
    private static final int DIAMOND_SHOVEL = 277;
    private static final int IRON_AXE = 258;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
    private final FastBreakChecks checks = new FastBreakChecks(CheckConfig::defaults, v -> { });
    private long nanos;
    private short tx = -1;
    private int nextX;

    FastBreakChecksTest() {
        ctx.addDigListener(checks);
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.serverJoinGame(0L, 1);
    }

    private void tick(boolean onGround) {
        nanos += TICK;
        ctx.clientFlying(nanos, false, 0, 0, 0, false, 0, 0, onGround);
    }

    private void ticks(int n) {
        for (int i = 0; i < n; i++) {
            tick(true);
        }
    }

    /** One server transaction, answered at once: everything sent before it is applied on the client. */
    private void sync() {
        ctx.serverTransaction(nanos, 0, tx, false);
        ctx.clientTransaction(nanos, 0, tx, true);
        tx--;
    }

    /** Vanilla client ticks to break: ceil(1 / damage) in floats, as {@code curBlockDamageMP} sums them. */
    private static int vanillaTicks(int block, int item, int efficiency, float multiplier) {
        float d = (float) BreakSpeed.damage(block, item, efficiency) * multiplier;
        float sum = 0.0F;
        int n = 0;
        while (sum < 1.0F) {
            sum += d;
            n++;
        }
        return n;
    }

    /**
     * One block mined: START (and the swing, damage in the same tick for a fresh click), then FINISH in the tick that
     * reaches {@code damageTicks} of damage. {@code wait} ticks are spent first (the break delay, or not).
     */
    private void mine(int block, int item, int efficiency, int wait, int damageTicks, boolean fresh) {
        ticks(wait);
        int x = nextX++;
        if (fresh) {
            ctx.clientSwing(nanos);
        }
        ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
        ctx.digTarget(nanos, x, 64, 0, block, item, efficiency);
        if (!fresh) {
            ctx.clientSwing(nanos);
        }
        // Fresh click: damage in the START tick. Held: the first damage is the next tick.
        ticks(fresh ? damageTicks - 1 : damageTicks);
        ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
        ctx.digTarget(nanos, x, 64, 0, block, item, efficiency);
        tick(true);
    }

    /** A vanilla client holding the button: 5 delay ticks, START, then damage from the next tick. */
    private void mineVanillaHeld(int block, int item, int efficiency, int blocks) {
        int n = vanillaTicks(block, item, efficiency, 1.0F);
        for (int i = 0; i < blocks; i++) {
            mine(block, item, efficiency, DELAY, n, false);
        }
    }

    /**
     * FastMine: damage scaled by {@code speed}, {@code delayMs} between breaks instead of the 250 ms break delay,
     * holding the button (START in the tick the delay ends, damage from the next).
     */
    private void mineFastMine(int block, int item, int efficiency, double speed, int delayMs, int blocks) {
        int n = vanillaTicks(block, item, efficiency, (float) speed);
        int wait = Math.max(0, delayMs / 50);
        for (int i = 0; i < blocks; i++) {
            mine(block, item, efficiency, wait, n, false);
        }
    }

    @Test
    void vanillaHardnessValues() {
        // Wiki break times (ticks of damage): stone by hand 150 (151 as a float sum), wooden pickaxe 23, obsidian
        // with diamond 188.
        assertEquals(151, vanillaTicks(STONE, HAND, 0, 1.0F));
        assertEquals(23, vanillaTicks(STONE, WOODEN_PICKAXE, 0, 1.0F));
        assertEquals(188, vanillaTicks(OBSIDIAN, DIAMOND_PICKAXE, 0, 1.0F));
        // Obsidian needs a diamond pickaxe: iron is the no-harvest 1/100 rule.
        assertEquals(834, vanillaTicks(OBSIDIAN, IRON_PICKAXE, 0, 1.0F));
        // Efficiency V on diamond: 8 + 26 = 34, stone 1.5 -> 0.7556 per tick, 2 ticks.
        assertEquals(2, vanillaTicks(STONE, DIAMOND_PICKAXE, 5, 1.0F));
        // Efficiency counts only on a tool that is effective: a hand stays 1.
        assertEquals(BreakSpeed.damage(DIRT, HAND, 0), BreakSpeed.damage(DIRT, HAND, 5));
        assertTrue(Double.isInfinite(BreakSpeed.damage(31, HAND, 0)), "tall grass breaks at once");
        assertTrue(Double.isNaN(BreakSpeed.damage(7, DIAMOND_PICKAXE, 5)), "bedrock is never judged");
    }

    @Test
    void vanillaHeldMiningPasses() {
        mineVanillaHeld(STONE, WOODEN_PICKAXE, 0, 20);
        mineVanillaHeld(STONE, IRON_PICKAXE, 0, 20);
        mineVanillaHeld(DIRT, DIAMOND_SHOVEL, 0, 20);
        mineVanillaHeld(LOG, IRON_AXE, 0, 20);
        mineVanillaHeld(STONE, DIAMOND_PICKAXE, 5, 20);
        mineVanillaHeld(STONE, HAND, 0, 3);
        assertEquals(0, checks.failures());
        assertEquals(103, checks.judged());
    }

    @Test
    void vanillaFreshClicksAfterTheDelayPass() {
        int n = vanillaTicks(STONE, IRON_PICKAXE, 0, 1.0F);
        for (int i = 0; i < 30; i++) {
            // A new click damages in its START tick; the break delay still runs first.
            mine(STONE, IRON_PICKAXE, 0, DELAY, n, true);
        }
        assertEquals(0, checks.failures());
    }

    @Test
    void attackTicksDealNoDamage() {
        int n = vanillaTicks(STONE, IRON_PICKAXE, 0, 1.0F);
        for (int hits = 0; hits < 2; hits++) {
            int x = nextX++;
            ticks(DELAY);
            ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
            ctx.digTarget(nanos, x, 64, 0, STONE, IRON_PICKAXE, 0);
            ticks(1);
            ctx.clientDigging(nanos, ConnectionEvents.DIG_ABORT);
            ticks(3);
            if (hits > 0) {
                ctx.clientSwing(nanos);
                ctx.clientAttack(nanos, 7);
            }
            ticks(n - 3);
            ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
            ctx.digTarget(nanos, x, 64, 0, STONE, IRON_PICKAXE, 0);
            tick(true);
            assertEquals(hits, checks.failures(), "the crosshair was on the entity in that tick");
        }
    }

    @Test
    void miningInTheAirIsFiveTimesSlower() {
        int n = vanillaTicks(STONE, DIAMOND_PICKAXE, 0, 0.2F);
        ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
        ctx.digTarget(nanos, 0, 64, 0, STONE, DIAMOND_PICKAXE, 0);
        for (int i = 0; i < n; i++) {
            tick(false);
        }
        ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
        ctx.digTarget(nanos, 0, 64, 0, STONE, DIAMOND_PICKAXE, 0);
        assertEquals(0, checks.failures());

        // The same block in the air at ground speed fails.
        tick(false);
        int fast = vanillaTicks(STONE, DIAMOND_PICKAXE, 0, 1.0F);
        for (int i = 0; i < 3; i++) {
            for (int k = 0; k < DELAY + 2; k++) {
                tick(false);
            }
            ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
            ctx.digTarget(nanos, 1, 64, 0, STONE, DIAMOND_PICKAXE, 0);
            for (int k = 0; k < fast; k++) {
                tick(false);
            }
            ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
            ctx.digTarget(nanos, 1, 64, 0, STONE, DIAMOND_PICKAXE, 0);
        }
        assertEquals(3, checks.failures());
    }

    @Test
    void hasteIsAllowedAndItsRemovalCountsUntilAcked() {
        ctx.serverEntityEffect(nanos, 1, FastBreakChecks.HASTE, 1);
        sync();
        int n = vanillaTicks(STONE, IRON_PICKAXE, 0, 1.4F);
        ticks(1);
        ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
        ctx.digTarget(nanos, 0, 64, 0, STONE, IRON_PICKAXE, 0);
        // Haste II is removed on the server, but the client has not seen it yet.
        ctx.serverRemoveEntityEffect(nanos, 1, FastBreakChecks.HASTE);
        ticks(n);
        ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
        ctx.digTarget(nanos, 0, 64, 0, STONE, IRON_PICKAXE, 0);
        assertEquals(0, checks.failures());

        // Once acked, the same speed without Haste fails.
        sync();
        for (int i = 0; i < 3; i++) {
            mine(STONE, IRON_PICKAXE, 0, DELAY, n, false);
        }
        assertEquals(3, checks.failures());
    }

    @Test
    void miningFatigueSlowsTheClient() {
        ctx.serverEntityEffect(nanos, 1, FastBreakChecks.MINING_FATIGUE, 0);
        sync();
        ticks(1);
        mineVanillaHeld(DIRT, DIAMOND_SHOVEL, 0, 5);
        assertEquals(5, checks.failures(), "ground speed under Mining Fatigue I is 3.3 times vanilla");
    }

    @Test
    void theFasterItemOfStartAndFinishCounts() {
        // The slot change to the pickaxe reached the server after START was read: FINISH sees the pickaxe.
        int n = vanillaTicks(STONE, DIAMOND_PICKAXE, 0, 1.0F);
        ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
        ctx.digTarget(nanos, 0, 64, 0, STONE, HAND, 0);
        ticks(n);
        ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
        ctx.digTarget(nanos, 0, 64, 0, STONE, DIAMOND_PICKAXE, 0);
        assertEquals(0, checks.failures());
    }

    @Test
    void aChangedBlockOrCreativeIsNotJudged() {
        ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
        ctx.digTarget(nanos, 0, 64, 0, STONE, HAND, 0);
        ticks(2);
        ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
        ctx.digTarget(nanos, 0, 64, 0, DIRT, HAND, 0);
        ctx.serverGameMode(nanos, ConnectionEvents.GAME_MODE_CREATIVE);
        ticks(10);
        ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
        ctx.digTarget(nanos, 1, 64, 0, OBSIDIAN, HAND, 0);
        ticks(1);
        ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
        ctx.digTarget(nanos, 1, 64, 0, OBSIDIAN, HAND, 0);
        assertEquals(0, checks.judged());
    }

    @Test
    void handAndEveryPickaxeTierUseClientFloatTicks() {
        // Independent tick counts. At 150 additions 1F/1.5F/100F is still below 1F.
        int[] tools = {HAND, WOODEN_PICKAXE, 274, IRON_PICKAXE, DIAMOND_PICKAXE, 285};
        int[] damageTicks = {151, 23, 12, 8, 6, 4};
        for (int i = 0; i < tools.length; i++) {
            mine(STONE, tools[i], 0, DELAY, damageTicks[i], false);
            mine(STONE, tools[i], 0, DELAY, damageTicks[i], true);
        }
        assertEquals(12, checks.judged());
        assertEquals(0, checks.failures());
        for (int i = 0; i < tools.length; i++) {
            mine(STONE, tools[i], 0, DELAY, damageTicks[i] - 1, false);
        }
        assertEquals(6, checks.failures());
    }

    @Test
    void hasteAndEfficiencyOnInstantAndTimedBlocks() {
        ctx.serverEntityEffect(nanos, 1, FastBreakChecks.HASTE, 1);
        sync();
        // Stone at Efficiency V + Haste II breaks on START. The client sends no FINISH or five-tick delay.
        for (int x = 0; x < 5; x++) {
            ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
            ctx.digTarget(nanos, x, 64, 0, STONE, DIAMOND_PICKAXE, 5);
            tick(true);
        }
        assertEquals(0, checks.judged());
        // (8 + 26) * 1.4F / 50 / 30 on obsidian takes 32 damage ticks.
        mine(OBSIDIAN, DIAMOND_PICKAXE, 5, 0, 32, false);
        mine(OBSIDIAN, DIAMOND_PICKAXE, 5, DELAY, 32, true);
        assertEquals(2, checks.judged());
        assertEquals(0, checks.failures());
        mine(OBSIDIAN, DIAMOND_PICKAXE, 5, DELAY, 31, true);
        assertEquals(1, checks.failures());
    }

    @Test
    void hasteCanArriveAfterFlyingBeforeTheLastDamageTick() {
        ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
        ctx.digTarget(nanos, 1, 64, 0, STONE, IRON_PICKAXE, 0);
        ticks(7);
        // Six normal ticks, then Haste III applied before the seventh tick's click.
        ctx.serverEntityEffect(nanos, 1, FastBreakChecks.HASTE, 2);
        sync();
        ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
        ctx.digTarget(nanos, 1, 64, 0, STONE, IRON_PICKAXE, 0);
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures());
    }

    @Test
    void hasteRemovalBetweenFlyingAndFinishNeedsAnAck() {
        for (int i = 0; i < 2; i++) {
            ctx.serverEntityEffect(nanos, 1, FastBreakChecks.HASTE, 2);
            sync();
            ticks(DELAY);
            ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
            ctx.digTarget(nanos, i, 64, 0, STONE, IRON_PICKAXE, 0);
            ticks(5);
            // 4 ticks at 1.6 times normal, then a tick needing Haste to reach 1.
            ctx.serverRemoveEntityEffect(nanos, 1, FastBreakChecks.HASTE);
            if (i == 1) {
                sync();
            }
            ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
            ctx.digTarget(nanos, i, 64, 0, STONE, IRON_PICKAXE, 0);
            assertEquals(i, checks.failures());
            tick(true);
        }
    }

    @Test
    void highLegacyFatigueCannotSubtractEarlierProgressUnderUncertainHaste() {
        ctx.clientVersion(nanos, 4);
        ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
        ctx.digTarget(nanos, 1, 64, 0, STONE, IRON_PICKAXE, 0);
        ticks(8); // seven normal damage ticks
        ctx.serverEntityEffect(nanos, 1, FastBreakChecks.MINING_FATIGUE, 5);
        sync();
        ctx.serverEntityEffect(nanos, 1, FastBreakChecks.HASTE, 9); // not necessarily applied
        tick(true);
        ctx.serverRemoveEntityEffect(nanos, 1, FastBreakChecks.MINING_FATIGUE);
        ctx.serverRemoveEntityEffect(nanos, 1, FastBreakChecks.HASTE);
        sync();
        ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
        ctx.digTarget(nanos, 1, 64, 0, STONE, IRON_PICKAXE, 0);
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures());
    }

    @Test
    void underwaterTimesWithAndWithoutAquaAffinityPass() {
        // DigTarget has no water or helmet field. The model must accept both legit times.
        mine(STONE, IRON_PICKAXE, 0, DELAY, 38, false);
        mine(STONE, IRON_PICKAXE, 0, DELAY, 8, false);
        assertEquals(2, checks.judged());
        assertEquals(0, checks.failures());
    }

    @Test
    void fatigueFollowsTheClientVersion() {
        ctx.serverEntityEffect(nanos, 1, FastBreakChecks.MINING_FATIGUE, 0);
        sync();
        // 1.8.9: 6 * 0.3F / 1.5F / 30. 1.7.10: 6 * (1 - 0.2F) / 1.5F / 30.
        mine(STONE, IRON_PICKAXE, 0, DELAY, 25, false);
        assertEquals(0, checks.failures());
        mine(STONE, IRON_PICKAXE, 0, DELAY, 24, false);
        assertEquals(1, checks.failures());
        ctx.clientVersion(nanos, 5);
        mine(STONE, IRON_PICKAXE, 0, DELAY, 10, false);
        assertEquals(1, checks.failures());
        mine(STONE, IRON_PICKAXE, 0, DELAY, 9, false);
        assertEquals(2, checks.failures());
    }

    @Test
    void creativeStartsDoNotCountAsTimedBreaks() {
        ctx.serverGameMode(nanos, ConnectionEvents.GAME_MODE_CREATIVE);
        sync();
        for (int i = 0; i < 10; i++) {
            ctx.clientSwing(nanos);
            ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
            ctx.digTarget(nanos, i, 64, 0, STONE, HAND, 0);
            tick(true);
        }
        assertEquals(0, checks.judged());
        assertEquals(0, checks.failures());
    }

    @Test
    void fastMineHighSettingFails() {
        // Speed 2x, break delay 0 ms.
        mineFastMine(STONE, IRON_PICKAXE, 0, 2.0D, 0, 10);
        assertEquals(10, checks.failures());
        assertTrue(checks.violations() >= 8, "violations " + checks.violations());
        assertTrue(checks.maxSpeed() > 2.0D, "max speed " + checks.maxSpeed());
    }

    @Test
    void fastMineLowSettingFails() {
        // Speed 1.2x with the vanilla 250 ms break delay, on the blocks a miner breaks most.
        mineFastMine(STONE, WOODEN_PICKAXE, 0, 1.2D, 250, 10);
        mineFastMine(STONE, IRON_PICKAXE, 0, 1.2D, 250, 10);
        mineFastMine(LOG, IRON_AXE, 0, 1.2D, 250, 10);
        assertEquals(30, checks.failures());
        assertTrue(checks.violations() > 20, "violations " + checks.violations());
    }

    @Test
    void fastMineWithoutBreakDelayFails() {
        // Speed 1x, break delay 0 ms: the 5 skipped ticks are a third of an iron pickaxe on stone.
        mineFastMine(STONE, IRON_PICKAXE, 0, 1.0D, 0, 10);
        // The first block has no delay before it.
        assertEquals(9, checks.failures());
        assertTrue(checks.violations() > 5);
    }

    @Test
    void breakDelayShortenedTo150MsFails() {
        // Speed 1x, 150 ms: two delay ticks skipped on a block of 3 damage ticks (diamond shovel on dirt).
        mineFastMine(DIRT, DIAMOND_SHOVEL, 0, 1.0D, 150, 10);
        assertEquals(9, checks.failures());
    }

    @Test
    void fastMineHighSettingOnHardBlocksFails() {
        mineFastMine(OBSIDIAN, DIAMOND_PICKAXE, 0, 2.0D, 0, 3);
        mineFastMine(STONE, DIAMOND_PICKAXE, 3, 2.0D, 0, 5);
        assertEquals(8, checks.failures());
    }

    /** START, 3 ticks, the crosshair slips off (ABORT) and is back 2 ticks later; FINISH after {@code damageTicks}. */
    private void mineResumed(int block, int item, int damageTicks) {
        int x = nextX++;
        ctx.clientSwing(nanos);
        ctx.clientDigging(nanos, ConnectionEvents.DIG_START);
        ctx.digTarget(nanos, x, 64, 0, block, item, 0);
        ticks(3);
        ctx.clientDigging(nanos, ConnectionEvents.DIG_ABORT);
        ticks(2);
        for (int i = 1; i < damageTicks; i++) {
            ctx.clientSwing(nanos);
            tick(true);
        }
        ctx.clientDigging(nanos, ConnectionEvents.DIG_FINISH);
        ctx.digTarget(nanos, x, 64, 0, block, item, 0);
        ctx.clientSwing(nanos);
        tick(true);
    }

    /** With the button held the client digs on from 0 after an ABORT, without a new START. */
    @Test
    void digResumedAfterAnAbortIsTimedFromTheAbort() {
        int n = vanillaTicks(STONE, IRON_PICKAXE, 0, 1.0F);
        for (int i = 0; i < 10; i++) {
            mineResumed(STONE, IRON_PICKAXE, n);
            ticks(DELAY);
        }
        assertEquals(10, checks.judged());
        assertEquals(0, checks.failures(), "max x" + checks.maxSpeed());
        for (int i = 0; i < 10; i++) {
            mineResumed(STONE, IRON_PICKAXE, n - 4);
            ticks(DELAY);
        }
        assertEquals(10, checks.failures());
    }

    private void dig(int action, int x, int block, int item) {
        ctx.clientDigging(nanos, action);
        if (action != ConnectionEvents.DIG_ABORT) {
            ctx.digTarget(nanos, x, 64, 0, block, item, 0);
        }
    }

    @Test
    void finishAfterAnAbortIsTimedFromTheAbort() {
        // The server breaks a block it aborted too (it only compares the position), so an ABORT must not hide the
        // break: 8 ticks of iron pickaxe on stone, sent after 5, and at once (the server then finishes it alone).
        for (int i = 0; i < 3; i++) {
            ticks(DELAY);
            dig(ConnectionEvents.DIG_START, i, STONE, IRON_PICKAXE);
            ticks(5);
            dig(ConnectionEvents.DIG_ABORT, i, STONE, IRON_PICKAXE);
            dig(ConnectionEvents.DIG_FINISH, i, STONE, IRON_PICKAXE);
            tick(true);
        }
        assertEquals(3, checks.judged());
        assertEquals(3, checks.failures());
    }

    @Test
    void lookingAwayAndBackWithTheButtonHeldFinishesWithoutAStart() {
        // resetBlockRemoving clears the damage but keeps currentBlock: back on the block, onPlayerDamageBlock goes on
        // from 0 without a START, and FINISH follows a full dig after the ABORT.
        dig(ConnectionEvents.DIG_START, 0, STONE, IRON_PICKAXE);
        ticks(5);
        dig(ConnectionEvents.DIG_ABORT, 0, STONE, IRON_PICKAXE);
        ticks(1);
        ticks(7);
        dig(ConnectionEvents.DIG_FINISH, 0, STONE, IRON_PICKAXE);
        tick(true);
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures());

        // One tick less than the full dig since the ABORT fails.
        ticks(DELAY);
        dig(ConnectionEvents.DIG_START, 1, STONE, IRON_PICKAXE);
        ticks(5);
        dig(ConnectionEvents.DIG_ABORT, 1, STONE, IRON_PICKAXE);
        ticks(7);
        dig(ConnectionEvents.DIG_FINISH, 1, STONE, IRON_PICKAXE);
        assertEquals(1, checks.failures());
    }

    @Test
    void aToolTakenOutLaterDoesNotCountForTheWholeDig() {
        // Sword in hand while "digging", the pickaxe only for the FINISH: the client restarts a dig when the held item
        // changes, so the hand's ticks stay the hand's.
        for (int i = 0; i < 3; i++) {
            ctx.clientHeldItemChange(nanos, 0);
            ticks(DELAY);
            dig(ConnectionEvents.DIG_START, i, STONE, HAND);
            ticks(8);
            ctx.clientHeldItemChange(nanos, 3);
            dig(ConnectionEvents.DIG_FINISH, i, STONE, IRON_PICKAXE);
            tick(true);
        }
        assertEquals(3, checks.failures());
    }

    @Test
    void aToolSwitchedInTheStartTickCounts() {
        // clickMouse sends START before onPlayerDamageBlock syncs the slot of the same tick.
        ctx.clientHeldItemChange(nanos, 0);
        ticks(1);
        ctx.clientSwing(nanos);
        dig(ConnectionEvents.DIG_START, 0, STONE, HAND);
        ctx.clientHeldItemChange(nanos, 3);
        ticks(7);
        dig(ConnectionEvents.DIG_FINISH, 0, STONE, IRON_PICKAXE);
        assertEquals(1, checks.judged());
        assertEquals(0, checks.failures());
    }

    @Test
    void anInstantStartElsewhereDoesNotHideTheBreakBeforeIt() {
        // Packet mine: START stone, START grass (breaks at once, the server keeps the stone), FINISH stone.
        for (int i = 0; i < 3; i++) {
            ticks(DELAY);
            dig(ConnectionEvents.DIG_START, i, STONE, IRON_PICKAXE);
            dig(ConnectionEvents.DIG_START, 100 + i, 31, IRON_PICKAXE);
            dig(ConnectionEvents.DIG_FINISH, i, STONE, IRON_PICKAXE);
            tick(true);
        }
        assertEquals(3, checks.failures());
        // Grass alone is never timed.
        ticks(DELAY);
        dig(ConnectionEvents.DIG_START, 50, 31, IRON_PICKAXE);
        ticks(3);
        dig(ConnectionEvents.DIG_START, 51, 31, IRON_PICKAXE);
        assertEquals(3, checks.judged());
    }
}
