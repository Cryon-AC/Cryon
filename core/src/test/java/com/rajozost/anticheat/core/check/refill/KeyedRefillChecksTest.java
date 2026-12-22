package com.rajozost.anticheat.core.check.refill;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.self.InputKeys;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RefillA/B for 1.21.2+ against a client in 1.21.11's order: a tick opens the inventory in {@code handleKeybinds}, lets
 * go of every key, sends that and its movement; clicks come between ticks.
 */
class KeyedRefillChecksTest {

    private static final long TICK = 50_000_000L;
    private static final long MS = 1_000_000L;
    private static final int WALK = InputKeys.FORWARD | InputKeys.SPRINT;
    private static final int SWAP = 2;

    private final List<Violation> flags = new ArrayList<>();
    private PlayerContext ctx;
    private KeyedRefillChecks refill;
    private long t;
    private short tx = -1;
    private int sentKeys;
    private double x;
    private float yaw;
    /** How far the mouse turns the player each tick. */
    private float turn;

    private void start(int protocol) {
        ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.clientVersion(0L, protocol);
        ctx.clientTickEnd(0L);
        ctx.clientInput(0L, InputKeys.STATE);
        refill = new KeyedRefillChecks(CheckConfig::defaults, flags::add);
        ctx.addListeners(refill);
        ctx.serverJoinGame(1L, 1);
        sentKeys = 0;
    }

    private void tick(int keys) {
        tick(keys, true);
    }

    /** One tick: its attack or use came before (at {@link #inTick}), then the keys if they changed, then the move. */
    private void tick(int keys, boolean moves) {
        t++;
        long now = t * TICK;
        ctx.serverTransaction(now - TICK / 2, 0, tx, false);
        ctx.clientTransaction(now - TICK / 2 + MS, 0, tx, true);
        tx--;
        if (keys != sentKeys) {
            ctx.clientInput(now - MS, keys);
            sentKeys = keys;
        }
        if (moves) {
            x += 0.2D;
        }
        yaw += turn;
        ctx.clientFlying(now, moves, x, 64.0D, 0.5D, turn != 0F, yaw, 0F, true);
    }

    private void ticks(int n, int keys) {
        for (int i = 0; i < n; i++) {
            tick(keys);
        }
    }

    /** Just before the next tick's own packets. */
    private long inTick() {
        return (t + 1) * TICK - 2 * MS;
    }

    private void attack() {
        ctx.clientAttack(inTick(), 77);
        ctx.clientSwing(inTick());
    }

    private void click(int slot, int mode, long afterTickMs) {
        ctx.clientWindowClick(t * TICK + afterTickMs * MS, 0, slot, 0, mode);
    }

    private void close(long afterTickMs) {
        ctx.clientCloseWindow(t * TICK + afterTickMs * MS, 0);
    }

    private long confirmed(CheckType type) {
        return flags.stream().filter(v -> v.check == type && v.confirmed).count();
    }

    @Test
    void vanillaInventoriesPass() {
        start(774);
        for (int round = 0; round < 30; round++) {
            ticks(10, WALK);
            // Attacking until the tick before the inventory key; the opening tick lets go of the keys.
            attack();
            tick(WALK);
            tick(0);
            if (round % 3 == 0) {
                // A click pressed in the fight lands on the new screen, in the middle of the inventory.
                click(13, 0, 5);
            }
            ticks(3, 0);
            click(20, 0, 5);
            click(38, 0, 20);
            // Closed in the same gap as a click: the keys were up.
            close(30);
            tick(WALK);
        }
        assertEquals(30L, refill.clicksJudged());
        assertEquals(0L, refill.failures(CheckType.REFILL_A));
        assertEquals(0L, refill.failures(CheckType.REFILL_B));
        assertTrue(flags.isEmpty(), flags.toString());
    }

    /** From 1.21.9 an attack click can still run in the tick that opened the screen: one accidental click passes. */
    @Test
    void anAttackInTheOpeningTickPasses() {
        start(774);
        for (int round = 0; round < 20; round++) {
            ticks(5, WALK);
            attack();
            tick(0);
            click(13, 0, 5);
            ticks(4, 0);
            click(30, 1, 5);
            close(30);
        }
        assertTrue(flags.isEmpty(), flags.toString());
    }

    @Test
    void silentClickWhileRunningIsFlagged() {
        start(774);
        for (int round = 0; round < 2; round++) {
            ticks(20, WALK);
            click(20, SWAP, 5);
            close(5);
        }
        assertEquals(2L, refill.failures(CheckType.REFILL_A));
        assertEquals(1L, confirmed(CheckType.REFILL_A));
        assertTrue(flags.get(0).detail.contains("forward+sprint"), flags.get(0).detail);
    }

    /** Left open, InventoryWalkC judges the keys at every tick end: not reported twice. */
    @Test
    void aWindowLeftOpenIsInventoryWalks() {
        start(774);
        for (int round = 0; round < 5; round++) {
            ticks(20, WALK);
            click(20, SWAP, 5);
            tick(WALK);
            close(5);
        }
        assertTrue(flags.isEmpty(), flags.toString());
    }

    /** Only the keys every version lets go of behind a screen count, and only a tick that surely ran. */
    @Test
    void toggledKeysAndUnprovenTicksPass() {
        start(772);
        for (int round = 0; round < 5; round++) {
            ticks(5, InputKeys.SHIFT | InputKeys.SPRINT);
            click(20, SWAP, 5);
            close(5);
            tick(WALK);
            // Riding, or a chunk not loaded before 1.21.4: no position, so no proof the player's tick ran.
            tick(WALK, false);
            click(20, SWAP, 5);
            close(5);
        }
        assertTrue(flags.isEmpty(), flags.toString());
        start(773);
        ticks(5, InputKeys.SHIFT);
        click(20, SWAP, 5);
        close(5);
        assertEquals(1L, refill.failures(CheckType.REFILL_A));
    }

    /** AutoArmor between attacks, standing still: an armour slot right after an attack is no accidental click. */
    @Test
    void armourSlotRightAfterAnAttackIsFlagged() {
        start(774);
        for (int round = 0; round < 3; round++) {
            ticks(10, 0);
            attack();
            tick(0);
            click(6, 1, 5);
            close(6);
        }
        assertEquals(3L, refill.failures(CheckType.REFILL_B));
        assertEquals(1L, confirmed(CheckType.REFILL_B));
        assertEquals(0L, refill.failures(CheckType.REFILL_A));
    }

    /** Picked up and put down in two slots within the tick after a use. */
    @Test
    void twoSlotsRightAfterAUseAreFlagged() {
        start(774);
        for (int round = 0; round < 3; round++) {
            ticks(10, 0);
            ctx.clientBlockPlace(inTick(), 255);
            tick(0);
            click(20, 0, 5);
            click(38, 0, 5);
            close(6);
        }
        assertEquals(3L, refill.failures(CheckType.REFILL_B));
        assertEquals(1L, confirmed(CheckType.REFILL_B));
    }

    /** AutoArmor while the mouse still turns: no screen was open in the frames before that tick. */
    @Test
    void armourSlotWhileTurningIsFlagged() {
        start(774);
        for (int round = 0; round < 3; round++) {
            turn = 3F;
            ticks(10, 0);
            click(6, 1, 5);
            close(6);
        }
        assertEquals(3L, refill.failures(CheckType.REFILL_B));
        assertEquals(1L, confirmed(CheckType.REFILL_B));
    }

    /** The mouse turns until the opening tick; the first real click comes 150 ms later. */
    @Test
    void turningUntilTheScreenOpensPasses() {
        start(774);
        for (int round = 0; round < 20; round++) {
            turn = 3F;
            ticks(10, WALK);
            tick(0);
            turn = 0F;
            if (round % 2 == 0) {
                click(13, 0, 30);
            }
            ticks(3, 0);
            click(6, 1, 5);
            click(7, 1, 40);
            close(45);
        }
        assertTrue(flags.isEmpty(), flags.toString());
    }

    /** A boat turns its passenger while the inventory is open. */
    @Test
    void turningInABoatPasses() {
        start(774);
        ticks(5, 0);
        ctx.serverAttachEntity(t * TICK, 1, 50);
        ticks(5, 0);
        turn = 3F;
        for (int round = 0; round < 20; round++) {
            ticks(10, 0);
            click(6, 1, 5);
            click(7, 1, 10);
            close(15);
        }
        assertTrue(flags.isEmpty(), flags.toString());
        assertEquals(0L, refill.failures(CheckType.REFILL_B));
    }

    @Test
    void creativeAndUnreportedKeysAreNotJudged() {
        start(774);
        ctx.serverGameMode(2L, 1);
        ticks(5, WALK);
        click(20, SWAP, 5);
        close(5);
        ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.clientVersion(0L, 774);
        ctx.clientTickEnd(0L);
        refill = new KeyedRefillChecks(CheckConfig::defaults, flags::add);
        ctx.addListeners(refill);
        ctx.serverJoinGame(1L, 1);
        for (int i = 0; i < 5; i++) {
            t++;
            ctx.clientFlying(t * TICK, true, i, 64.0D, 0.5D, false, 0F, 0F, true);
        }
        click(20, SWAP, 5);
        close(5);
        assertEquals(0L, refill.clicksJudged());
        assertTrue(flags.isEmpty(), flags.toString());
    }
}
