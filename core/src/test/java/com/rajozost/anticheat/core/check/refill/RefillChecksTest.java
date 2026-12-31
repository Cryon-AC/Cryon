package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.sim.LootSimulation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** RefillA/B on hand-written inventory sequences. */
class RefillChecksTest {

    private static final long MS = 1_000_000L;
    private static final int OPEN_INVENTORY = 2;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final RefillChecks checks = new RefillChecks(CheckConfig::defaults, raised::add);
    private long t = 10 * MS;
    private short nextTransaction = -1;

    RefillChecksTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverGameMode(0, 0);
        tick();
    }

    private void tick() {
        ctx.clientFlying(t, true, 0.5, 64, 0.5, true, 0F, 10F, true);
        t += 50 * MS;
    }

    private void open() {
        ctx.clientStatus(t, OPEN_INVENTORY);
    }

    private void click(int slot) {
        ctx.clientWindowClick(t, 0, slot, 0, 1);
    }

    private void close() {
        ctx.clientCloseWindow(t, 0);
        tick();
    }

    private long count(CheckType type) {
        return raised.stream().filter(v -> v.check == type && v.confirmed).count();
    }

    @Test
    void humanInventoryUsePasses() {
        close();
        for (int i = 0; i < 10; i++) {
            open();
            for (int k = 0; k < 4 + i % 3; k++) {
                tick();
            }
            click(9 + i);
            click(10 + i);
            tick();
            close();
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(10, checks.opensJudged());
    }

    @Test
    void notJudgedBeforeStateIsKnown() {
        click(9);
        tick();
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void clickWithoutOpeningFailsOncePerSpan() {
        close();
        click(9);
        click(10);
        tick();
        click(11);
        assertEquals(1, checks.failures(CheckType.REFILL_A));
        assertEquals(0, count(CheckType.REFILL_A), raised.toString());
        open();
        tick();
        tick();
        tick();
        click(12);
        close();
        click(13);
        assertEquals(2, checks.failures(CheckType.REFILL_A));
        assertEquals(1, count(CheckType.REFILL_A), raised.toString());
    }

    @Test
    void clickWithoutOpeningRenewsAtACloseAndAfterASecond() {
        close();
        click(9);
        ctx.clientCloseWindow(t, 0);
        click(10);
        assertEquals(2, checks.failures(CheckType.REFILL_A));
        assertEquals(1, count(CheckType.REFILL_A), raised.toString());
        raised.clear();
        RefillChecksTest never = new RefillChecksTest();
        never.close();
        never.click(9);
        for (int i = 1; i < RefillChecks.SPAN_TICKS; i++) {
            never.tick();
        }
        never.click(10);
        assertEquals(1, never.checks.failures(CheckType.REFILL_A));
        never.tick();
        never.click(11);
        assertEquals(2, never.checks.failures(CheckType.REFILL_A));
        assertEquals(1, never.count(CheckType.REFILL_A), never.raised.toString());
    }

    @Test
    void clickCrossingAServerCloseIsNotJudged() {
        open();
        tick();
        tick();
        tick();
        click(9);
        ctx.serverCloseWindow(t, 0);
        ctx.serverTransaction(t, 0, nextTransaction, false);
        click(10);
        assertEquals(0, checks.failures(CheckType.REFILL_A));
        ctx.clientTransaction(t + MS, 0, nextTransaction--, true);
        tick();
        click(11);
        assertEquals(1, checks.failures(CheckType.REFILL_A), raised.toString());
    }

    @Test
    void instantFirstClicksFailAndThirdIsConfirmed() {
        close();
        for (int i = 0; i < 3; i++) {
            open();
            tick();
            t -= 40 * MS;
            click(9);
            t += 40 * MS;
            tick();
            close();
        }
        assertEquals(3, checks.failures(CheckType.REFILL_B));
        assertEquals(1, count(CheckType.REFILL_B), raised.toString());
    }

    /** Opens, and clicks these slots in the tick after. */
    private void openAndClick(int... slots) {
        open();
        tick();
        t -= 40 * MS;
        for (int slot : slots) {
            click(slot);
        }
        t += 40 * MS;
        tick();
        close();
    }

    @Test
    void aKeyRightAfterTheInventoryKeyIsAHandUnderTheCursor() {
        close();
        for (int i = 0; i < 20; i++) {
            openAndClick(13);
            openAndClick(12, 22);
        }
        assertTrue(raised.isEmpty(), raised.toString());
        assertEquals(40, checks.opensJudged());
    }

    @Test
    void aFarSlotAfterTheOneUnderTheCursorFails() {
        close();
        for (int i = 0; i < 3; i++) {
            openAndClick(13, 17);
        }
        assertEquals(1, count(CheckType.REFILL_B), raised.toString());
    }

    @Test
    void aSlotAFlickAwayTakesFive() {
        close();
        for (int i = 0; i < 4; i++) {
            openAndClick(10);
        }
        assertEquals(0, count(CheckType.REFILL_B), raised.toString());
        openAndClick(10);
        assertEquals(1, count(CheckType.REFILL_B), raised.toString());
    }

    @Test
    void theOpeningTickReadsNoClickUnderTheCursorEither() {
        close();
        for (int i = 0; i < 3; i++) {
            open();
            click(13);
            tick();
            close();
        }
        assertEquals(1, count(CheckType.REFILL_B), raised.toString());
    }

    /** Refills as fast as the keys go: the inventory key and the first number key or click 20 to 80 ms apart. */
    @Test
    void quickHandsPass() {
        for (int i = 0; i < 240; i++) {
            LootSimulation.Config cfg = new LootSimulation.Config();
            cfg.seed = i;
            cfg.refill = true;
            cfg.chests = 150;
            cfg.rollMs = 20 + 20 * (i % 4);
            cfg.numberKeys = i / 4 % 2 == 0;
            cfg.potions = i / 8 % 2 == 0 ? 1.0 : 0.6;
            cfg.bitsPerSecond = 8 + 2 * (i / 16 % 3);
            cfg.hangs = i / 48 % 2 * 0.1;
            cfg.jitterMs = i % 3 * 10;
            List<Violation> flags = new ArrayList<>();
            PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
            player.addListeners(new RefillChecks(CheckConfig::defaults, flags::add));
            player.addListeners(new RefillPaceChecks(CheckConfig::defaults, flags::add));
            player.addListeners(new ChestStealerChecks(CheckConfig::defaults, flags::add));
            player.clientVersion(0, 47);
            new LootSimulation(cfg, player).run();
            int seed = i;
            assertTrue(flags.stream().noneMatch(v -> v.confirmed), () -> seed + ": " + flags);
        }
    }

    /** Confirmed reports of 150 refills with the clicker on, the mouse in full flight as the screen opens. */
    private static long autoclicker(long seed, double cps, double speed) {
        Random r = new Random(seed);
        RefillChecksTest hand = new RefillChecksTest();
        hand.close();
        for (int i = 0; i < 150; i++) {
            hand.open();
            hand.tick();
            double angle = r.nextDouble() * 2 * Math.PI;
            double press = r.nextDouble() * 1000 / cps;
            for (int tick = 1; tick <= 6; tick++) {
                for (; press < 50 * tick; press += 1000 / cps * (0.8 + 0.4 * r.nextDouble())) {
                    // The cursor starts in the middle of the first row's fifth slot, at its upper edge.
                    int column = (int) Math.floor(4.5 + Math.cos(angle) * speed * press / 1000);
                    int row = (int) Math.floor(Math.sin(angle) * speed * press / 1000);
                    if (column >= 0 && column < 9 && row >= 0 && row < 3) {
                        hand.click(9 + 9 * row + column);
                    }
                }
                hand.tick();
            }
            hand.close();
        }
        return hand.count(CheckType.REFILL_B);
    }

    @Test
    void anAutoclickerOnWhileTheInventoryOpensPasses() {
        for (double speed : new double[] {0, 10, 20, 30, 40, 50, 60}) {
            for (int cps = 8; cps <= 20; cps += 4) {
                for (int seed = 0; seed < 25; seed++) {
                    assertEquals(0, autoclicker(seed, cps, speed), speed + " slots/s, " + cps + " cps, seed " + seed);
                }
            }
        }
    }

    @Test
    void creativeIsNotJudged() {
        close();
        ctx.serverGameMode(t, 1);
        click(9);
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void autoArmorIsNamedFromTheClickedItem() {
        close();
        ctx.clientClickedItem(t, 307);
        click(15);
        assertEquals(1, raised.size());
        assertEquals("AutoArmor: shift-click on iron chestplate in slot 15 in the inventory without opening it",
                raised.get(0).detail);
        assertEquals(PlayerContext.NO_ITEM, ctx.window().clickedItem());
    }

    @Test
    void moduleNames() {
        assertEquals("AutoArmor", RefillChecks.module(-1, 6));
        assertEquals("AutoArmor", RefillChecks.module(317, 40));
        assertEquals("Refill", RefillChecks.module(373, 12));
        assertEquals("Refill", RefillChecks.module(282, 12));
        assertEquals("InvManager", RefillChecks.module(1, 12));
        assertEquals("Refill/AutoArmor", RefillChecks.module(PlayerContext.NO_ITEM, 12));
        assertEquals("Refill: number key on potion in slot 20", RefillChecks.describe(373, 20, 2));
        assertEquals("AutoArmor: drop on empty slot in slot 8", RefillChecks.describe(-1, 8, 4));
    }
}
