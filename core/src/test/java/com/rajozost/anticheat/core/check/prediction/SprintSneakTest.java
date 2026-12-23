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
import com.rajozost.anticheat.core.self.GameModeTracker;

import org.junit.jupiter.api.Test;

/**
 * PredictionA, sneaking: {@code MovementInputFromOptions} scales a sneaking player's input by 0.3, so {@code moveForward < 0.8} and
 * {@code EntityPlayerSP.onLivingUpdate} stops the sprint before the move and sends the stop ahead of the flying packet.
 * A client that keeps the sprint (flag, modifier and report) while sneaking fails; every vanilla path passes: the stop
 * in the sneak's own tick, sneaking without ever sprinting, and the state a respawn leaves. The client is
 * {@link PlayerPhysics} on a flat floor, one transaction per tick.
 */
class SprintSneakTest {

    /** The sprint modifier's UUID halves (EntityLivingBase.sprintingSpeedBoostModifierUUID). */
    private static final long SPRINT_MOST = 0x662A6B8DDA3E4C1CL;
    private static final long SPRINT_LEAST = 0x881396EA6097278DL;
    private static final float WALK = 0.1F;
    private static final float SPRINT = (float) (0.10000000149011612D * (1.0D + 0.30000001192092896D));

    private static final class World implements PredictionWorld {
        @Override
        public int state(int x, int y, int z) {
            return y < 0 ? 1 << 4 : 0;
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
    private int predictionFailures;
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A && v.detail.startsWith(InputRule.SNEAK.cheat)) {
            details.add(v.detail);
        } else if (v.check == CheckType.PREDICTION_A && !v.detail.startsWith(InputRule.STOP.cheat)) {
            predictionFailures++;
        }
    });
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final PlayerPhysics p = new PlayerPhysics();
    private long nanos = 1_000_000_000L;
    private short id = -1;
    private boolean sentSprint;
    private boolean sentSneak;
    private boolean modSprint;

    SprintSneakTest() {
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addHealthListener(checks);
        ctx.addFlagListener(checks);
        ctx.addTickListener((pl, n) -> checks.drain(world));
        ctx.serverSelfFlags(0L, -1);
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

    /**
     * One client tick: the move, then the sprint and sneak actions (sprint first, as onUpdateWalkingPlayer) and the
     * flying packet. {@code sprint} is the client's flag for the move, {@code jump} the jump key.
     */
    private void tick(int forward, int strafe, boolean sprint, boolean sneak, boolean jump) {
        transaction();
        p.yaw = 0.0F;
        p.airSprinting = p.sprinting;
        p.sprinting = sprint;
        p.sneaking = sneak;
        if (sprint != p.airSprinting) {
            modSprint = sprint;
        }
        p.moveSpeed = modSprint ? SPRINT : WALK;
        p.tick(world, forward, strafe, jump, false);
        boolean echo = false;
        if (sprint != sentSprint) {
            ctx.clientEntityAction(nanos, sprint ? ConnectionEvents.ACTION_START_SPRINTING
                    : ConnectionEvents.ACTION_STOP_SPRINTING);
            sentSprint = sprint;
            echo = true;
        }
        if (sneak != sentSneak) {
            ctx.clientEntityAction(nanos, sneak ? ConnectionEvents.ACTION_START_SNEAKING
                    : ConnectionEvents.ACTION_STOP_SNEAKING);
            sentSneak = sneak;
        }
        ctx.clientFlying(nanos, true, p.x, p.y, p.z, true, 0.0F, 0.0F, p.onGround);
        if (echo) {
            // The server's setSprinting marks the attribute: its tracker sends the S20 to the player itself at the
            // end of the tick, processed before the client's next tick.
            attributes(sprint);
        }
        nanos += 50_000_000L;
    }

    /** S20 for the own movement speed: base 0.1, the sprint modifier (x1.3, operation 2) when sprinting. */
    private void attributes(boolean sprinting) {
        if (sprinting) {
            ctx.serverMovementSpeed(nanos, 0.10000000149011612D, new long[]{SPRINT_MOST}, new long[]{SPRINT_LEAST},
                    new double[]{0.30000001192092896D}, new int[]{2});
        } else {
            ctx.serverMovementSpeed(nanos, 0.10000000149011612D, new long[0], new long[0], new double[0], new int[0]);
        }
    }

    /**
     * A tick standing still: the flying packet carries no position (the client sends one only after a move of 0.03 or
     * 20 ticks without one).
     */
    private void idle() {
        transaction();
        p.airSprinting = p.sprinting;
        p.tick(world, 0, 0, false, false);
        ctx.clientFlying(nanos, false, 0.0D, 0.0D, 0.0D, false, 0.0F, 0.0F, p.onGround);
        nanos += 50_000_000L;
    }

    /** Lets the lookahead drain the last ticks. */
    private void settle() {
        for (int i = 0; i < 8; i++) {
            tick(0, 0, false, sentSneak, false);
        }
    }

    @Test
    void sprintKeptWhileSneakingFails() {
        for (int i = 0; i < 20; i++) {
            tick(1, 0, true, false, false);
        }
        for (int i = 0; i < 40; i++) {
            tick(1, 0, true, true, false);
        }
        settle();
        assertTrue(details.size() >= 1, "PredictionA missed a sprint kept while sneaking");
        assertTrue(details.get(0).contains("the closest move at walk speed"), details.get(0));
        assertEquals(0, predictionFailures, "PredictionA explains the move with the reported sprint");
    }

    @Test
    void sprintKeptWhileSneakingSidewaysAndJumpingFails() {
        for (int i = 0; i < 20; i++) {
            tick(1, 0, true, false, false);
        }
        for (int i = 0; i < 40; i++) {
            tick(1, i % 2 == 0 ? 1 : -1, true, true, i % 12 == 0);
        }
        settle();
        assertTrue(details.size() >= 1, "PredictionA missed a sprint kept while sneaking");
    }

    @Test
    void sneakStopsTheSprintInItsOwnTick() {
        for (int r = 0; r < 5; r++) {
            for (int i = 0; i < 20; i++) {
                tick(1, 0, true, false, false);
            }
            for (int i = 0; i < 20; i++) {
                tick(1, 0, false, true, i % 7 == 0);
            }
            tick(1, 0, false, false, false);
        }
        settle();
        assertEquals(0, details.size(), details.toString());
        assertEquals(0, predictionFailures);
        assertTrue(checks.judged() > 150, "judged " + checks.judged());
    }

    @Test
    void sneakingWithoutSprintPasses() {
        for (int i = 0; i < 200; i++) {
            tick(1, i % 30 < 15 ? 0 : 1, false, true, i % 11 == 0);
        }
        settle();
        assertEquals(0, details.size(), details.toString());
    }

    @Test
    void respawnWhileSprintingThenSneakingPasses() {
        for (int i = 0; i < 20; i++) {
            tick(1, 0, true, false, false);
        }
        // The server respawns the player; the client's new entity has neither the sprint nor its modifier, and its
        // serverSprintState starts false, so it never sends a stop: the server only knows from the respawn.
        // S07, the new player's S20 (no sprint modifier) and the spawn's S08; the client answers the S08 with its C06
        // (handlePlayerPosLook: the teleport position, on-ground false) before its first tick as the new entity.
        ctx.serverRespawn(nanos);
        attributes(false);
        ctx.serverPlayerPosLook(nanos, 0.5D, 0.0D, 10.5D, 0.0F, 0.0F, 0);
        ctx.serverTransaction(nanos, 0, id, false);
        p.x = 0.5D;
        p.y = 0.0D;
        p.z = 10.5D;
        p.onGround = false;
        p.sprinting = false;
        p.airSprinting = false;
        modSprint = false;
        sentSprint = false;
        p.motionX = 0.0D;
        p.motionY = 0.0D;
        p.motionZ = 0.0D;
        ctx.clientFlying(nanos, true, p.x, p.y, p.z, true, 0.0F, 0.0F, false);
        ctx.clientTransaction(nanos + 1, 0, id, true);
        id--;
        nanos += 1_000_000L;
        long judged = checks.judged();
        for (int i = 0; i < 60; i++) {
            tick(1, 0, false, true, false);
        }
        settle();
        assertEquals(0, details.size(), details.toString());
        assertTrue(checks.judged() - judged > 40, "the sneaking ticks after the respawn were not judged");
        assertEquals(0, predictionFailures);
    }

    /**
     * A failure is not repeated by the ticks that relearn the state after it: the unknown ticks of a game-mode change
     * right after the failed tick, the ticks without a position and the new start after it judge nothing, and the
     * next failure counts once again (review of #69: the result of an earlier tick was read on unjudged ticks).
     */
    @Test
    void relearningAfterAFailureDoesNotRepeatIt() {
        for (int i = 0; i < 20; i++) {
            tick(1, 0, true, false, false);
        }
        tick(1, 0, true, true, false);
        ctx.serverGameMode(nanos, GameModeTracker.CREATIVE);
        for (int i = 0; i < 20; i++) {
            tick(0, 0, false, false, false);
        }
        ctx.serverGameMode(nanos, GameModeTracker.SURVIVAL);
        tick(0, 0, false, false, false);
        for (int i = 0; i < 3; i++) {
            idle();
        }
        long judged = checks.judged();
        for (int i = 0; i < 40; i++) {
            tick(1, 0, i >= 10, false, false);
        }
        long relearned = checks.judged() - judged;
        tick(1, 0, true, true, false);
        tick(1, 0, false, false, false);
        settle();
        assertEquals(2, checks.broken(InputRule.SNEAK), "each sprint kept while sneaking fails once, the relearning never");
        assertEquals(2, checks.judged(InputRule.SNEAK));
        assertTrue(relearned > 20, "relearned " + relearned);
        assertEquals(0, predictionFailures);
    }
}
