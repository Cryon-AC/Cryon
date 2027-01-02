package com.rajozost.anticheat.core.check.inventory;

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
 * InventoryWalkC's 1.21.2+ branch against a client that lets go of every key when a screen opens (1.21.11
 * {@code KeyMapping.releaseAll}) and presses them again after its own close ({@code KeyMapping.setAll}).
 */
class InventoryWalkChecksTest {

    private static final long TICK = 50_000_000L;

    private final List<Violation> flags = new ArrayList<>();
    private PlayerContext ctx;
    private InventoryWalkChecks walk;
    private long t;
    private short tx = -1;
    private int sentKeys;

    private void start(int protocol) {
        ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.clientVersion(0L, protocol);
        ctx.clientTickEnd(0L);
        ctx.clientInput(0L, InputKeys.STATE);
        walk = new InventoryWalkChecks(CheckConfig::defaults, flags::add);
        ctx.addListeners(walk);
        ctx.serverJoinGame(1L, 1);
        sentKeys = 0;
    }

    /** One tick: the keys if they changed, then the movement packet. */
    private void tick(int keys) {
        t++;
        long now = t * TICK;
        ctx.serverTransaction(now - TICK / 2, 0, tx, false);
        ctx.clientTransaction(now - TICK / 2 + 1_000_000L, 0, tx, true);
        tx--;
        if (keys != sentKeys) {
            ctx.clientInput(now - 1_000_000L, keys);
            sentKeys = keys;
        }
        ctx.clientFlying(now, true, 0.5D, 64.0D, 0.5D, true, 0F, 0F, true);
    }

    private void ticks(int n, int keys) {
        for (int i = 0; i < n; i++) {
            tick(keys);
        }
    }

    /** A click in window {@code id}, between frames (after the tick's packets). */
    private void click(int id) {
        ctx.clientWindowClick(t * TICK + 10_000_000L, id, 12, 0, 0);
    }

    private long confirmed() {
        return flags.stream().filter(v -> v.check == CheckType.INVENTORY_WALK_C && v.confirmed).count();
    }

    private static final int WALK = InputKeys.FORWARD | InputKeys.SPRINT;

    @Test
    void vanillaLetsGoOfEveryKey() {
        start(774);
        for (int round = 0; round < 20; round++) {
            ticks(20, WALK | InputKeys.JUMP);
            // The server opens a chest; the screen opens before the next tick, which sends the keys let go of.
            ctx.serverOpenWindow(t * TICK + 5_000_000L, 1);
            // A click before any tick ran (a frame without a tick), keys still the old ones on the wire.
            click(1);
            ticks(1, 0);
            for (int i = 0; i < 10; i++) {
                click(1);
                tick(0);
            }
            ctx.clientCloseWindow(t * TICK + 20_000_000L, 1);
            ticks(5, WALK);
        }
        assertTrue(walk.judged() >= 200, "judged " + walk.judged());
        assertEquals(0L, walk.keyTicks());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    /** Auto-jump armed before the screen opened presses jump for one tick behind it. */
    @Test
    void oneAutoJumpTickPasses() {
        start(774);
        ticks(5, InputKeys.FORWARD);
        ctx.serverOpenWindow(t * TICK + 5_000_000L, 1);
        click(1);
        ticks(1, InputKeys.JUMP);
        ticks(20, 0);
        assertEquals(0L, walk.keyTicks());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    @Test
    void inventoryMoveIsFlagged() {
        start(774);
        ctx.serverOpenWindow(t * TICK + 5_000_000L, 1);
        click(1);
        for (int i = 0; i < 20; i++) {
            click(1);
            tick(WALK);
        }
        assertEquals(20L, walk.keyTicks());
        assertTrue(confirmed() > 0L, flags.toString());
        assertTrue(flags.get(0).detail.contains("forward+sprint"), flags.get(0).detail);
    }

    @Test
    void jumpingInTheInventoryIsFlaggedFromTheSecondTick() {
        start(776);
        click(0);
        ticks(20, InputKeys.JUMP);
        assertEquals(19L, walk.keyTicks());
        assertTrue(confirmed() > 0L, flags.toString());
    }

    /** Before 1.21.9 a toggled sneak or sprint key stays down behind a screen. */
    @Test
    void toggleKeysCountFrom1219() {
        start(772);
        click(0);
        ticks(20, InputKeys.SHIFT | InputKeys.SPRINT);
        assertEquals(0L, walk.keyTicks());
        assertTrue(flags.isEmpty(), flags.toString());
        start(776);
        click(0);
        ticks(20, InputKeys.SHIFT);
        assertEquals(20L, walk.keyTicks());
    }

    /** 1.21.9-26.1: the debug modifier key may be a movement key's, which then works behind a screen. */
    @Test
    void oneKeyMayBeTheDebugModifiers() {
        for (int protocol : new int[] {773, 774, 775}) {
            flags.clear();
            start(protocol);
            click(0);
            for (int i = 0; i < 5; i++) {
                ticks(4, InputKeys.FORWARD);
                ticks(4, 0);
            }
            assertTrue(flags.isEmpty(), flags.toString());
            ctx.keys().behindScreen().shared(InputKeys.FORWARD);
            ticks(20, InputKeys.FORWARD);
            assertEquals(1, flags.size(), "staff is told once");
            assertEquals(CheckType.INVENTORY_WALK_E, flags.get(0).check);
            ticks(5, InputKeys.LEFT);
            assertTrue(confirmed() > 0L, "not on that key");
        }
    }

    @Test
    void aSecondKeyIsNot() {
        start(774);
        click(0);
        ticks(4, InputKeys.FORWARD);
        assertTrue(flags.isEmpty(), flags.toString());
        ticks(5, InputKeys.LEFT);
        assertTrue(confirmed() > 0L, flags.toString());
    }

    @Test
    void oneKeyIsFlaggedOnceTheClientSaidItIsNot() {
        start(774);
        click(0);
        ticks(4, InputKeys.FORWARD);
        ctx.keys().behindScreen().shared(0);
        ticks(5, InputKeys.FORWARD);
        assertTrue(confirmed() > 0L, flags.toString());
    }

    /** Not proven (no click since the server opened it) or closed by the server: keys are not judged. */
    @Test
    void onlyAProvenWindowCounts() {
        start(774);
        ctx.serverOpenWindow(t * TICK + 5_000_000L, 1);
        ticks(20, WALK);
        click(1);
        ctx.serverCloseWindow(t * TICK + 20_000_000L, 1);
        ticks(20, WALK);
        assertEquals(0L, walk.judged());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    @Test
    void withoutKeysNothingIsJudged() {
        ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.clientVersion(0L, 774);
        ctx.clientTickEnd(0L);
        walk = new InventoryWalkChecks(CheckConfig::defaults, flags::add);
        ctx.addListeners(walk);
        ctx.serverJoinGame(1L, 1);
        click(0);
        for (int i = 0; i < 20; i++) {
            t++;
            ctx.clientFlying(t * TICK, true, 0.5D, 64.0D, 0.5D, true, 0F, 0F, true);
        }
        assertEquals(0L, walk.judged());
    }
}
