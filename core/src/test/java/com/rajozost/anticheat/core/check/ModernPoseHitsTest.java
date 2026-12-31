package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.sight.Stance;
import com.rajozost.anticheat.core.tracking.ClientBlocks;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hits of a 1.21.11 client on a modern server that its keys and its last position do not explain: its pose, which the
 * blocks around it tell or the server's word, and where it put its own player back to.
 */
class ModernPoseHitsTest {

    private static final int TARGET = 7;
    /** Its crosshair passes 0.6 above the target's head from 1.62 and is on its chest from 0.4. */
    private static final float OVER = -20F;
    /** Down to the target's feet, 2.2 away: over the box from 1.62, into it from 1.27. */
    private static final float OVER_FROM_STANDING = (float) Math.toDegrees(Math.atan2(-0.35D, 2.2D));

    /** The blocks' answer. */
    private static final class Blocks implements BlockView {
        int pose = SwimPose.OWN;
        Stance asked;

        @Override
        public boolean solid(int x, int y, int z, long ackedSequence) {
            return false;
        }

        @Override
        public int lowestPose(Stance s) {
            asked = s;
            return pose;
        }
    }

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final CombatChecks checks = new CombatChecks(CheckConfig::defaults, v -> { });
    private final ClientBlocks client = new ClientBlocks(null);
    private final Blocks blocks = new Blocks();
    private short nextTx = -1;
    private long now = 1;

    private void start(double targetX, boolean sprints) {
        ctx.serverVersion(0, Protocols.V1_21_11);
        ctx.clientVersion(0, Protocols.V1_21_11);
        ctx.clientTickEnd(0);
        ctx.readsBlocks(client);
        ctx.addListeners(checks);
        ctx.serverJoinGame(now++, 1);
        ctx.serverSpawnPlayer(now++, TARGET, (int) (targetX * 32), 64 * 32, 0);
        ctx.clientEntityAction(now++, sprints ? ConnectionEvents.ACTION_START_SPRINTING
                : ConnectionEvents.ACTION_STOP_SPRINTING);
        for (int i = 0; i < 3; i++) {
            transaction();
            tick(0F);
        }
    }

    private void transaction() {
        short id = nextTx--;
        ctx.serverTransaction(now++, 0, id, false);
        ctx.clientTransaction(now++, 0, id, true);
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
            long lastTick = now - 1;
            attack(pitch);
            assertTrue(checks.hasQueued());
            assertEquals(i, checks.evaluatedAttacks(), "judged once the blocks have answered");
            checks.drain(blocks);
            assertFalse(checks.hasQueued());
            assertEquals(lastTick, blocks.asked.tickNanos, "the pose is the last tick's");
            tick(pitch);
        }
        return failures();
    }

    private long failures() {
        return checks.failures(CheckType.REACH_A) + checks.failures(CheckType.HITBOX_A)
                + checks.failures(CheckType.HITBOX_B);
    }

    @Test
    void aSprinterWithRoomToStandDoesNotLie() {
        start(2.5D, true);
        assertEquals(10, failed(10, OVER));
        assertTrue(blocks.asked.maySwim);
        assertEquals(64.0D, blocks.asked.y);
    }

    @Test
    void oneThatLiesHitsFromItsEye() {
        start(2.5D, false);
        blocks.pose = SwimPose.LYING;
        assertEquals(0, failed(10, OVER));
        assertFalse(blocks.asked.maySwim);
        assertEquals(10, checks.evaluatedAttacks());
    }

    @Test
    void oneThatHadToCrouchHitsFromItsEye() {
        start(2.5D, false);
        blocks.pose = SwimPose.CROUCHED;
        assertEquals(0, failed(10, OVER_FROM_STANDING));
        blocks.pose = SwimPose.OWN;
        attack(OVER_FROM_STANDING);
        checks.drain(blocks);
        tick(OVER_FROM_STANDING);
        assertEquals(1, failures());
    }

    /** Stuck in a block, it keeps the pose it had: also the standing one with its shift key down. */
    @Test
    void oneThatIsStuckHitsFromItsEye() {
        start(2.5D, false);
        ctx.clientEntityAction(now++, ConnectionEvents.ACTION_START_SNEAKING);
        // On its feet from 1.62, before them from 1.27.
        float pitch = (float) Math.toDegrees(Math.atan(0.65D));
        tick(pitch);
        blocks.pose = SwimPose.LYING;
        assertEquals(0, failed(10, pitch));
        blocks.pose = SwimPose.CROUCHED;
        attack(pitch);
        checks.drain(blocks);
        tick(pitch);
        assertEquals(1, failures());
    }

    /** What the server has for its pose is its own until its next tick ends. */
    @Test
    void theServersWordForItsPose() {
        start(2.5D, false);
        ctx.serverEntityPose(now++, 1, ConnectionEvents.POSE_CROUCHING);
        transaction();
        attack(OVER_FROM_STANDING);
        assertFalse(checks.hasQueued());
        assertEquals(0, failures());
        transaction();
        attack(OVER_FROM_STANDING);
        assertTrue(checks.hasQueued(), "it has stood up again since");
        checks.drain(blocks);
        tick(OVER_FROM_STANDING);
        assertEquals(1, failures());
        ctx.serverEntityPose(now++, 1, ConnectionEvents.POSE_FALL_FLYING);
        transaction();
        attack(OVER);
        assertFalse(checks.hasQueued(), "no block has to explain it");
        assertEquals(1, failures());
    }

    /** Also on the ground, where the server ends the glide before it has the pose for it. */
    @Test
    void aGlideEndsWithTheServersAnswer() {
        start(2.5D, false);
        ctx.clientEntityAction(now++, ConnectionEvents.ACTION_START_GLIDING);
        short first = nextTx;
        ctx.serverTransaction(now++, 0, nextTx--, false);
        ctx.serverSelfFlags(now++, ConnectionEvents.FLAG_GLIDING);
        ctx.serverTransaction(now++, 0, nextTx--, false);
        ctx.serverSelfFlags(now++, 0);
        for (int i = 0; i < 20; i++) {
            ctx.serverTransaction(now++, 0, nextTx--, false);
            attack(OVER);
        }
        assertFalse(checks.hasQueued(), "no block has to explain it");
        for (short id = first; id > nextTx; id--) {
            ctx.clientTransaction(now++, 0, id, true);
        }
        attack(OVER);
        assertEquals(0, failures(), "it lies until the tick is over in which the answer came");
        assertFalse(checks.hasQueued());
        attack(OVER);
        checks.drain(blocks);
        tick(OVER);
        assertEquals(1, failures());
    }

    @Test
    void oneThatWasPutBackHitsFromThere() {
        start(4.0D, false);
        for (int i = 0; i < 10; i++) {
            putBack(0.0D, 64.0D, -40.0D);
            putBack(0.9D, 64.0D, 0.0D);
            attack(0F);
            assertEquals(i + 1, checks.evaluatedAttacks());
        }
        assertEquals(0, failures());
        transaction();
        tick(0F);
        attack(0F);
        assertEquals(1, failures(), "it has told where it is since");
        putBack(0.5D, 64.0D, 0.0D);
        attack(0F);
        assertEquals(2, failures(), "too far from there as well");
    }

    /**
     * A right click on the target at {@code targetX}, whose near side the ray from {@code eye} above {@code x} meets.
     * Returns how many rules failed.
     */
    private long rightClick(double x, double eye, double targetX, float pitch) {
        long before = clickFailures();
        double y = eye - (targetX - 0.3D - x) * Math.tan(Math.toRadians(pitch));
        ctx.clientInteractEntity(now++, TARGET, true, -0.3F, (float) y, 0F);
        ctx.clientInteractEntity(now++, TARGET, false, Float.NaN, Float.NaN, Float.NaN);
        tick(pitch);
        return clickFailures() - before;
    }

    private long clickFailures() {
        return checks.failures(CheckType.MISPLACE_A) + checks.failures(CheckType.HITBOX_D)
                + checks.failures(CheckType.REACH_C) + checks.failures(CheckType.REACH_D);
    }

    /** The point lies on the ray of the eye it had, so no block is asked. */
    @Test
    void aRightClickFromTheEyeOfAnyPose() {
        start(2.5D, false);
        for (double eye : new double[] {(double) 1.62F, (double) 1.27F, (double) 0.4F}) {
            assertEquals(0, rightClick(0.0D, eye, 2.5D, 5F), "from " + eye);
        }
        assertEquals(3, checks.judgedHitPoints());
        assertEquals(1, rightClick(0.0D, 1.45D, 2.5D, 5F), "no pose has this eye");
        assertEquals(1, rightClick(0.0D, 1.6D, 2.5D, 5F), "the target shown 0.02 lower");
    }

    @Test
    void aRightClickFromWhereItWasPutBack() {
        start(4.0D, false);
        for (int i = 0; i < 10; i++) {
            putBack(0.0D, 64.0D, -40.0D);
            putBack(0.9D, 64.0D, 0.0D);
            assertEquals(0, rightClick(0.9D, (double) 1.62F, 4.0D, 5F));
        }
        assertEquals(10, checks.judgedHitPoints());
        transaction();
        tick(5F);
        assertTrue(rightClick(0.9D, (double) 1.62F, 4.0D, 5F) > 0, "it has told where it is since");
    }

    /** It dug a block from {@code x, y, z}, which the server gave back. */
    private void putBack(double x, double y, double z) {
        client.stands(x, y, z);
        client.act(ClientBlocks.GONE, 1, 64, 0, 0, 0, 1, now++, ctx.latency().ackedSequence(),
                ctx.latency().sentSequence());
        client.answered(1, ctx.latency().sentSequence());
        transaction();
        now++;
    }

    /** A hit that its keys and position explain does not wait, and one that finds no room is judged as measured. */
    @Test
    void onlyTheDoubtfulOnesWait() {
        start(2.5D, true);
        attack(0F);
        assertFalse(checks.hasQueued());
        assertEquals(1, checks.evaluatedAttacks());
        for (int i = 0; i < 100; i++) {
            attack(OVER);
        }
        assertEquals(101 - SwimHits.SIZE, checks.evaluatedAttacks());
        assertEquals(0, failures());
        checks.drain(blocks);
        tick(0F);
        assertEquals(SwimHits.SIZE, failures());
    }
}
