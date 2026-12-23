package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.InputRule;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.movement.PredictionWorld;

import org.junit.jupiter.api.Test;

/**
 * PredictionA: a sprint stop with the forward key down and no 1.8.9 reason (Slinky Sprint Reset "NoStop": the sprint is
 * turned off while the player keeps running) fails; every stop 1.8.9 makes passes: a released W, the client's own hit,
 * sneaking, an item in use, a wall, hunger, the server's echo of its flags (reported or guessed) and the 600-tick
 * sprint timer. The client is {@link PlayerPhysics} on a flat floor with a wall at z 20, one transaction per tick.
 */
class SprintStopTest {

    private static final float WALK = 0.1F;
    private static final float SPRINT = (float) (0.10000000149011612D * (1.0D + 0.30000001192092896D));
    private static final int WALL_Z = 20;

    /** Stone below y 0; a wall at z {@link #WALL_Z} when {@link #wall} is set. */
    private static final class World implements PredictionWorld {
        boolean wall;

        @Override
        public int state(int x, int y, int z) {
            if (y < 0 || wall && z == WALL_Z && y < 3) {
                return 1 << 4;
            }
            return 0;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    private final World world = new World();
    private final List<String> details = new ArrayList<>();
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A && v.detail.startsWith(InputRule.STOP.cheat)) {
            details.add(v.detail);
        }
    });
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final PlayerPhysics p = new PlayerPhysics();
    private long nanos = 1_000_000_000L;
    private short id = -1;
    private boolean sentSprint;
    private boolean sentSneak;
    private boolean modSprint;
    /** Server packets written this tick that the client processes before its next tick. */
    private int echoes;

    private boolean started;

    /** Wires the checks; {@code reported}: the stream reports the server's flag echoes (live since 2026-12-19). */
    private void start(boolean reported) {
        started = true;
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addHealthListener(checks);
        ctx.addFlagListener(checks);
        ctx.addTickListener((pl, n) -> checks.drain(world));
        if (reported) {
            ctx.serverSelfFlags(0L, -1);
        }
        ctx.serverJoinGame(0L, 1);
        transaction();
        p.x = 0.5;
        p.y = 0.0;
        p.z = 0.5;
        p.onGround = true;
    }

    private void transaction() {
        ctx.serverTransaction(nanos, 0, id, false);
        ctx.clientTransaction(nanos + 1, 0, id, true);
        id--;
    }

    /** One client tick: the click, the move, the sprint and sneak actions, the flying packet. */
    private void tick(int forward, boolean sprint, boolean sneak, boolean attack) {
        if (!started) {
            start(true);
        }
        transaction();
        if (attack) {
            ctx.clientSwing(nanos);
            ctx.clientAttack(nanos, 2);
            if (p.sprinting) {
                // attackTargetEntityWithCurrentItem on a player: the hit slows the motion before the move.
                p.motionX *= 0.6D;
                p.motionZ *= 0.6D;
            }
        }
        p.yaw = 0.0F;
        p.airSprinting = p.sprinting;
        p.sprinting = sprint;
        p.sneaking = sneak;
        if (sprint != p.airSprinting) {
            modSprint = sprint;
        }
        p.moveSpeed = modSprint ? SPRINT : WALK;
        p.tick(world, forward, 0, false, false);
        if (sprint != sentSprint) {
            ctx.clientEntityAction(nanos, sprint ? ConnectionEvents.ACTION_START_SPRINTING
                    : ConnectionEvents.ACTION_STOP_SPRINTING);
            sentSprint = sprint;
        }
        if (sneak != sentSneak) {
            ctx.clientEntityAction(nanos, sneak ? ConnectionEvents.ACTION_START_SNEAKING
                    : ConnectionEvents.ACTION_STOP_SNEAKING);
            sentSneak = sneak;
        }
        ctx.clientFlying(nanos, true, p.x, p.y, p.z, true, 0.0F, 0.0F, p.onGround);
        nanos += 50_000_000L;
    }

    private void run(int ticks) {
        for (int i = 0; i < ticks; i++) {
            tick(1, true, false, false);
        }
    }

    private void flush() {
        // The queue keeps a few ticks back for the lookahead: walk them out.
        for (int i = 0; i < 6; i++) {
            tick(0, false, false, false);
        }
    }

    @Test
    void noStopFails() {
        run(10);
        for (int i = 0; i < 3; i++) {
            // NoStop: the sprint turned off for two ticks with W held, then on again.
            tick(1, false, false, false);
            tick(1, false, false, false);
            run(3);
        }
        flush();
        assertEquals(3, details.size(), String.valueOf(details));
        assertTrue(details.get(0).startsWith("NoStop"), details.get(0));
        assertTrue(checks.violations() > 0);
    }

    @Test
    void releasedForwardKeyPasses() {
        run(10);
        for (int i = 0; i < 3; i++) {
            // A W-tap: W let go for two ticks.
            tick(0, false, false, false);
            tick(0, false, false, false);
            run(3);
        }
        flush();
        assertEquals(0, details.size(), String.valueOf(details));
        assertTrue(checks.judged(InputRule.STOP) >= 3, "judged " + checks.judged(InputRule.STOP));
    }

    @Test
    void stopInTheHitTickPasses() {
        run(10);
        for (int i = 0; i < 3; i++) {
            // Not holding the sprint key: the client's own hit stops the sprint and it stays off with W held.
            tick(1, false, false, true);
            tick(1, false, false, false);
            run(3);
        }
        flush();
        assertEquals(0, details.size(), String.valueOf(details));
    }

    @Test
    void sneakingPasses() {
        run(10);
        tick(1, false, true, false);
        tick(1, false, true, false);
        run(3);
        flush();
        assertEquals(0, details.size(), String.valueOf(details));
    }

    @Test
    void itemUsePasses() {
        run(10);
        ctx.traceItemUse(nanos, ConnectionEvents.USE_BLOCK);
        ctx.clientBlockPlace(nanos, ConnectionEvents.PLACE_FACE_USE_ITEM);
        tick(1, false, false, false);
        ctx.clientDigging(nanos, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        tick(1, false, false, false);
        run(3);
        flush();
        assertEquals(0, details.size(), String.valueOf(details));
    }

    @Test
    void wallPasses() {
        world.wall = true;
        // Sprints into the wall at z 20: the tick after the clip stops the sprint with W still held.
        int guard = 0;
        while (!p.collidedHorizontally && guard++ < 200) {
            tick(1, true, false, false);
        }
        assertTrue(p.collidedHorizontally, "never reached the wall");
        tick(1, false, false, false);
        tick(1, false, false, false);
        flush();
        assertEquals(0, details.size(), String.valueOf(details));
    }

    @Test
    void hungerPassesAndSevenFails() {
        run(10);
        // Food 6 reached while sprinting: the client stops with W held and walks on.
        ctx.serverHealth(nanos, 20.0F, 6);
        tick(1, false, false, false);
        for (int i = 0; i < 3; i++) {
            tick(1, false, false, false);
        }
        flush();
        assertEquals(0, details.size(), String.valueOf(details));
        ctx.serverHealth(nanos, 20.0F, 7);
        run(10);
        tick(1, false, false, false);
        run(3);
        flush();
        assertEquals(1, details.size(), String.valueOf(details));
    }

    @Test
    void hungerOnTheWayPasses() {
        run(10);
        // Sent now, not yet answered: the client may already have 6.
        ctx.serverHealth(nanos, 20.0F, 6);
        ctx.serverTransaction(nanos, 0, id, false);
        id--;
        p.yaw = 0.0F;
        tick(1, false, false, false);
        run(3);
        flush();
        assertEquals(0, details.size(), String.valueOf(details));
    }

    @Test
    void reportedEchoPassesOnlyInItsTick() {
        run(10);
        // The server's echo of its flags with the sprint off, processed right before the next tick.
        ctx.serverSelfFlags(nanos, 0);
        tick(1, false, false, false);
        run(3);
        flush();
        assertEquals(0, details.size(), String.valueOf(details));
        run(10);
        ctx.serverSelfFlags(nanos, 0);
        run(3);
        // Processed three ticks ago: this stop has no reason.
        tick(1, false, false, false);
        run(3);
        flush();
        assertEquals(1, details.size(), String.valueOf(details));
        run(10);
        // An echo that says "sprinting" never stops the sprint.
        ctx.serverSelfFlags(nanos, 8);
        tick(1, false, false, false);
        run(3);
        flush();
        assertEquals(2, details.size(), String.valueOf(details));
    }

    @Test
    void guessedEchoPassesWithoutReports() {
        start(false);
        run(10);
        // A sprinting hit while the server sprints (the sprint key re-sprints at once): its echo may stop the sprint
        // within the next 3 transactions.
        tick(1, true, false, true);
        tick(1, false, false, false);
        run(3);
        flush();
        assertEquals(0, details.size(), String.valueOf(details));
        // Ten ticks on, no flag packet is pending: a stop has no echo to blame.
        run(10);
        tick(1, false, false, false);
        run(3);
        flush();
        assertEquals(1, details.size(), String.valueOf(details));
    }

    @Test
    void sprintTimerPasses() {
        // setSprinting(true) in tick 0 sets 600 ticks; tick 600 counts them out and stops the sprint with W held.
        run(600);
        tick(1, false, false, false);
        run(3);
        flush();
        assertEquals(0, details.size(), String.valueOf(details));
    }

    @Test
    void stopOneTickBeforeTheTimerFails() {
        run(599);
        tick(1, false, false, false);
        run(3);
        flush();
        assertEquals(1, details.size(), String.valueOf(details));
    }
}
