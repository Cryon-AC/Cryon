package com.rajozost.anticheat.core.check.sprint;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.self.InputKeys;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SprintA's 1.21.2+ branch against a client that runs 1.21.11's sprint rules: the tick's keys, then the sprint stop
 * (no forward impulse out of water, or food 6 or less) before its movement packet.
 */
class SprintChecksTest {

    private static final long TICK = 50_000_000L;
    private static final MotionView OPEN_AIR = (a, b, c, d, e, f, acked) -> true;
    private static final MotionView WATER = (a, b, c, d, e, f, acked) -> false;

    private final List<Violation> flags = new ArrayList<>();
    private PlayerContext ctx;
    private SprintChecks sprint;
    private MotionView view = OPEN_AIR;
    private long t;
    private short tx = -1;
    private int sentKeys;
    private boolean sentSprint;
    private double x = 0.5D;

    private void start() {
        ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.clientVersion(0L, 774);
        ctx.clientTickEnd(0L);
        ctx.clientInput(0L, InputKeys.STATE);
        sprint = new SprintChecks(CheckConfig::defaults, flags::add);
        ctx.addListeners(sprint);
        ctx.serverJoinGame(1L, 1);
    }

    /** One tick: the keys if they changed, the sprint state if it changed, the movement packet; then the drain. */
    private void tick(int keys, boolean sprinting) {
        t++;
        long now = t * TICK;
        ctx.serverTransaction(now - TICK / 2, 0, tx, false);
        ctx.clientTransaction(now - TICK / 2 + 1_000_000L, 0, tx, true);
        tx--;
        if (keys != sentKeys) {
            ctx.clientInput(now - 2_000_000L, keys);
            sentKeys = keys;
        }
        if (sprinting != sentSprint) {
            ctx.clientEntityAction(now - 1_000_000L, sprinting ? ConnectionEvents.ACTION_START_SPRINTING
                    : ConnectionEvents.ACTION_STOP_SPRINTING);
            sentSprint = sprinting;
        }
        x += sprinting ? 0.28D : 0.2D;
        ctx.clientFlying(now, true, x, 64.0D, 0.5D, true, 0F, 0F, true);
        sprint.drain(view);
    }

    /** A vanilla client: sprints while the forward impulse lasts (food above 6), stops in the tick it ends. */
    private void vanilla(int ticks, int keys, boolean fed) {
        for (int i = 0; i < ticks; i++) {
            tick(keys, InputKeys.forward(keys) > 0 && fed);
        }
    }

    private long confirmed() {
        return flags.stream().filter(v -> v.check == CheckType.SPRINT_A && v.confirmed).count();
    }

    private static final int W = InputKeys.FORWARD | InputKeys.SPRINT;

    @Test
    void vanillaStopsInTheSameTick() {
        start();
        for (int i = 0; i < 30; i++) {
            vanilla(15, W, true);
            vanilla(3, InputKeys.LEFT | InputKeys.SPRINT, true);
            vanilla(5, W | InputKeys.BACKWARD, true);
            vanilla(4, W | InputKeys.RIGHT, true);
        }
        assertTrue(sprint.judged() > 400, "judged " + sprint.judged());
        assertEquals(0L, sprint.omniTicks());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    @Test
    void omniSprintIsFlagged() {
        start();
        vanilla(10, W, true);
        for (int i = 0; i < 20; i++) {
            tick(InputKeys.LEFT | InputKeys.SPRINT, true);
        }
        assertEquals(20L, sprint.omniTicks());
        assertTrue(confirmed() > 0L, flags.toString());
        assertTrue(flags.get(0).detail.contains("left+sprint"), flags.get(0).detail);
    }

    /** Swimming keeps the sprint without the forward key: water in the box is never judged. */
    @Test
    void waterIsNotJudged() {
        start();
        view = WATER;
        vanilla(10, W, true);
        for (int i = 0; i < 20; i++) {
            tick(InputKeys.LEFT | InputKeys.SPRINT, true);
        }
        assertEquals(0L, sprint.omniTicks());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    @Test
    void hungerStopsTheSprintOnceProcessed() {
        start();
        vanilla(10, W, true);
        // Food 6: a tick before the client answered a transaction after the S06 may still sprint; it stops in the
        // first tick after it processed it.
        ctx.serverHealth(t * TICK + 1L, 20F, 6);
        t++;
        x += 0.28D;
        ctx.clientFlying(t * TICK, true, x, 64.0D, 0.5D, true, 0F, 0F, true);
        sprint.drain(view);
        vanilla(20, W, false);
        assertEquals(0L, sprint.hungryTicks());
        assertTrue(flags.isEmpty(), flags.toString());
        // A client that keeps sprinting hungry.
        for (int i = 0; i < 10; i++) {
            tick(W, true);
        }
        assertEquals(10L, sprint.hungryTicks());
        assertTrue(confirmed() > 0L, flags.toString());
        assertTrue(flags.get(0).detail.contains("food 6"), flags.get(0).detail);
    }

    @Test
    void flightAllowedMaySprintHungry() {
        start();
        ctx.serverAbilities(1L, 4, 0.05F, 0.1F);
        ctx.serverHealth(2L, 20F, 3);
        vanilla(20, W, true);
        assertEquals(0L, sprint.hungryTicks());
        assertTrue(flags.isEmpty(), flags.toString());
    }

    @Test
    void aRespawnRestoresTheFood() {
        start();
        ctx.serverHealth(1L, 20F, 2);
        vanilla(5, W, false);
        ctx.serverRespawn(t * TICK + 1L);
        ctx.serverPlayerPosLook(t * TICK + 2L, x, 64.0D, 0.5D, 0F, 0F, 0);
        ctx.clientFlying(t * TICK + 3L, true, x, 64.0D, 0.5D, true, 0F, 0F, true);
        sentSprint = false;
        vanilla(20, W, true);
        assertEquals(0L, sprint.hungryTicks());
        assertTrue(flags.isEmpty(), flags.toString());
    }
}
