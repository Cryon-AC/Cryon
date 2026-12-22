package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hits of a 1.21.11 client on a modern server that its keys and its last position do not explain, answered with what the
 * blocks tell: its pose, and where it was put back to.
 */
class PoseHitsTest {

    private static final int TARGET = 7;

    /** The blocks' answer. */
    private static final class Blocks implements BlockView {
        int pose = UPRIGHT;
        double[] back = {};
        boolean swims;
        long lastAcked;
        double y;

        @Override
        public boolean solid(int x, int y, int z, long ackedSequence) {
            return false;
        }

        @Override
        public int pose(double x, double y, double z, double scale, boolean swims, long ackedSequence, long lastAcked,
                        long lastNanos) {
            this.swims = swims;
            this.lastAcked = lastAcked;
            this.y = y;
            return pose;
        }

        @Override
        public int putBack(long since, double[] out) {
            System.arraycopy(back, 0, out, 0, back.length);
            return back.length / 3;
        }
    }

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final CombatChecks checks = new CombatChecks(CheckConfig::defaults, v -> { });
    private final Blocks blocks = new Blocks();
    private short nextTx = -1;
    private long now = 1;

    private void start(double targetX, boolean sprints) {
        ctx.serverVersion(0, 774);
        ctx.clientVersion(0, 774);
        ctx.clientTickEnd(0);
        checks.asksBlocks();
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(now++, 1);
        ctx.serverSpawnPlayer(now++, TARGET, (int) (targetX * 32), 64 * 32, 0);
        ctx.clientEntityAction(now++, sprints ? ConnectionEvents.ACTION_START_SPRINTING
                : ConnectionEvents.ACTION_STOP_SPRINTING);
        for (int i = 0; i < 3; i++) {
            short id = nextTx--;
            ctx.serverTransaction(now++, 0, id, false);
            ctx.clientTransaction(now++, 0, id, true);
            tick(0F);
        }
    }

    private void tick(float pitch) {
        ctx.clientFlying(now++, true, 0, 64, 0, true, -90F, pitch, true);
    }

    private void attack(float pitch) {
        ctx.clientAttack(now++, TARGET);
        ctx.clientSwing(now++);
        tick(pitch);
    }

    /** How many of {@code hits} hits failed Reach or Hitbox once the blocks had answered. */
    private long failed(int hits, float pitch) {
        for (int i = 0; i < hits; i++) {
            attack(pitch);
            assertTrue(checks.hasQueuedForBlocks());
            assertEquals(i, checks.evaluatedAttacks(), "judged once the blocks have answered");
            checks.drainBlocks(blocks);
            assertFalse(checks.hasQueuedForBlocks());
            tick(pitch);
        }
        return checks.failedAttacks(CheckType.REACH_A) + checks.failedAttacks(CheckType.HITBOX_A)
                + checks.failedAttacks(CheckType.HITBOX_B);
    }

    /** Its crosshair passes 0.6 above the target's head from 1.62 and is on its chest from 0.4. */
    @Test
    void aSprinterWithRoomToStandDoesNotLie() {
        start(2.5D, true);
        assertEquals(10, failed(10, -20F));
        assertTrue(blocks.swims);
        assertEquals(64.0D, blocks.y);
    }

    @Test
    void oneThatLiesHitsFromItsEye() {
        start(2.5D, false);
        blocks.pose = BlockView.LYING;
        assertEquals(0, failed(10, -20F));
        assertFalse(blocks.swims);
        assertEquals(10, checks.evaluatedAttacks());
    }

    /** Down to its feet: over the box from 1.62, into it from 1.27. */
    @Test
    void oneThatHadToCrouchHitsFromItsEye() {
        start(2.5D, false);
        float pitch = (float) Math.toDegrees(Math.atan2(-0.35D, 2.2D));
        blocks.pose = BlockView.CROUCHING;
        assertEquals(0, failed(10, pitch));
        blocks.pose = BlockView.UPRIGHT;
        attack(pitch);
        checks.drainBlocks(blocks);
        tick(pitch);
        assertEquals(1, checks.failedAttacks(CheckType.HITBOX_A));
    }

    @Test
    void oneThatWasPutBackHitsFromThere() {
        start(4.0D, false);
        blocks.back = new double[] {0.0D, 64.0D, -40.0D, 0.9D, 64.0D, 0.0D};
        assertEquals(0, failed(10, 0F));
        blocks.back = new double[] {0.5D, 64.0D, 0.0D};
        attack(0F);
        checks.drainBlocks(blocks);
        tick(0F);
        assertEquals(1, checks.failedAttacks(CheckType.REACH_A) + checks.failedAttacks(CheckType.HITBOX_B));
    }

    /** A hit that its keys and position explain does not wait, and one that finds no room is judged as measured. */
    @Test
    void onlyTheDoubtfulOnesWait() {
        start(2.5D, true);
        attack(0F);
        assertFalse(checks.hasQueuedForBlocks());
        assertEquals(1, checks.evaluatedAttacks());
        for (int i = 0; i < 100; i++) {
            attack(-20F);
        }
        assertEquals(101 - PoseHits.SIZE, checks.evaluatedAttacks());
        assertEquals(0, checks.failedAttacks(CheckType.HITBOX_A));
        checks.drainBlocks(blocks);
        tick(0F);
        assertEquals(PoseHits.SIZE, checks.failedAttacks(CheckType.HITBOX_A));
    }

    /** One of a target that is only known by a box round it is judged where the player was, or not at all. */
    @Test
    void theDegradedNeedACertainEye() {
        start(8.0D, false);
        PoseHits hits = new PoseHits(ctx);
        AttackResult hit = new AttackResult();
        hit.status = AttackResult.Status.DEGRADED;
        hit.minPointDistance = 7.0D;
        assertTrue(PoseHits.doubtful(ctx, hit));
        for (int pose = BlockView.UPRIGHT; pose <= BlockView.LYING; pose++) {
            assertTrue(hits.add(ctx, hit, ctx.entities().get(TARGET), 0L, 0L));
            assertNull(hits.take(), "not answered");
            blocks.pose = pose;
            hits.answer(blocks);
            assertEquals(pose == BlockView.UPRIGHT ? AttackResult.Status.DEGRADED
                    : AttackResult.Status.NO_ATTACKER_STATE, hits.take().status);
        }
        hit.minPointDistance = 2.0D;
        assertFalse(PoseHits.doubtful(ctx, hit));
    }
}
