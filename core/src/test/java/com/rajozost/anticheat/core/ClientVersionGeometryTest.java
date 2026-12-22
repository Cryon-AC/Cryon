package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The version a client joined with reaches the attack geometry ({@link PlayerContext#clientVersion}): a 1.21.4 client
 * (ViaVersion) is judged on its own box, without 1.8's 0.1 border, from the same packets.
 */
class ClientVersionGeometryTest {

    private static final int TARGET = 7;
    private static final int START_SPRINTING = 3;
    private static final int STOP_SPRINTING = 4;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<AttackResult> results = new ArrayList<>();
    private short nextTx = -1;
    private long now = 1;

    /** Attacker at the origin facing +x (yaw -90), target feet at {@code fixedX}/32 and {@code fixedY}/32 up. */
    private void start(int protocol, int fixedX, int fixedY) {
        start(protocol, true, fixedX, fixedY);
    }

    private void start(int protocol, boolean tickEnd, int fixedX, int fixedY) {
        ctx.clientVersion(0, protocol);
        if (tickEnd) {
            ctx.clientTickEnd(0);
        }
        ctx.addAttackListener((p, a) -> {
            AttackResult copy = new AttackResult();
            copy.status = a.status;
            copy.minPointDistance = a.minPointDistance;
            copy.minRayDistance = a.minRayDistance;
            results.add(copy);
        });
        ctx.serverJoinGame(now++, 1);
        ctx.serverSpawnPlayer(now++, TARGET, fixedX, 64 * 32 + fixedY, 0);
        sync();
        tick();
        sync();
        tick();
    }

    private void sync() {
        short id = nextTx--;
        ctx.serverTransaction(now++, 0, id, false);
        ctx.clientTransaction(now++, 0, id, true);
    }

    private void tick() {
        ctx.clientFlying(now++, true, 0, 64, 0, true, -90F, 0F, true);
    }

    private AttackResult attack() {
        ctx.clientSwing(now++);
        ctx.clientAttack(now++, TARGET);
        tick();
        AttackResult r = results.get(results.size() - 1);
        assertEquals(AttackResult.Status.OK, r.status);
        return r;
    }

    /** Front face at 3.04375: within reach for 1.8 (border), beyond it for 1.21.4. */
    @Test
    void reachUsesTheJoinedVersionsBox() {
        start(47, 107, 0);
        assertEquals(2.94375D, attack().minRayDistance, 1.0e-5D);
    }

    @Test
    void reachOfA1214ClientHasNoBorder() {
        start(769, 107, 0);
        assertEquals(3.04375D, attack().minRayDistance, 1.0e-5D);
    }

    /**
     * Without the translator's tick-end flying packet (ViaVersion before 5.13) a tick may pass without one: after a span
     * that may hold such a tick the eye is within the move threshold of the reported position; in a span proven one tick
     * it is the reported position, as on 1.8.
     */
    @Test
    void withoutTickEndTheEyeIsExactOnlyInASpanProvenOneTick() {
        start(769, false, 107, 0);
        assertTrue(ctx.skipsTicks());
        assertEquals(3.04375D, attack().minRayDistance, 1.0e-5D);
        now += 200_000_000L;
        assertEquals(3.04375D - 2.0E-4D, attack().minRayDistance, 1.0e-5D);
    }

    /**
     * A sprinting 1.21.4 client may swim (eye 0.4): its nearest point to a target below is from there. Until a sprint
     * action tells the state, it may be sprinting.
     */
    @Test
    void sprintingModernClientMaySwim() {
        start(769, 80, -64);
        double unknown = attack().minPointDistance;
        ctx.clientEntityAction(now++, STOP_SPRINTING);
        tick();
        double standing = attack().minPointDistance;
        assertTrue(unknown < standing - 0.5D, unknown + " / " + standing);
        ctx.clientEntityAction(now++, START_SPRINTING);
        tick();
        double swimming = attack().minPointDistance;
        assertTrue(swimming < standing - 0.5D, standing + " -> " + swimming);
    }

    /**
     * A sneaking target is 1.5 high for a 1.14+ viewer once the flag is certainly processed (the eye at 1.62 looks over
     * it), 1.8 high while the change waits for its transaction, and always for a 1.8 viewer.
     */
    @Test
    void sneakingTargetIsLowerForModernViewers() {
        start(769, 64, 0);
        ctx.clientEntityAction(now++, STOP_SPRINTING);
        tick();
        assertEquals(1.7D, attack().minRayDistance, 1.0e-5D);
        ctx.serverEntityFlags(now++, TARGET, 2);
        tick();
        assertEquals(1.7D, attack().minRayDistance, 1.0e-5D);
        sync();
        tick();
        assertEquals(Double.POSITIVE_INFINITY, attack().minRayDistance);
        ctx.serverEntityFlags(now++, TARGET, 0);
        assertEquals(1.7D, attack().minRayDistance, 1.0e-5D);
    }

    @Test
    void sneakingTargetKeepsItsBoxForOldViewers() {
        start(47, 64, 0);
        ctx.clientEntityAction(now++, STOP_SPRINTING);
        ctx.serverEntityFlags(now++, TARGET, 2);
        sync();
        tick();
        tick();
        assertEquals(1.6D, attack().minRayDistance, 1.0e-5D);
    }

    /**
     * ViaVersion's rotation packet before a 1.21+ use-item packet: the tick's attacks came before it and were aimed
     * with its rotation, whether a flying packet of the tick follows or not.
     */
    @Test
    void attackBeforeAUseIsJudgedWithTheUseRotation() {
        start(769, 107, 0);
        ctx.clientSwing(now++);
        ctx.clientAttack(now++, TARGET);
        ctx.clientUseRotation(now++, 0, 64, 0, -90F, 0F, true);
        assertEquals(1, results.size());
        assertEquals(3.04375D, results.get(0).minRayDistance, 1.0e-5D);
    }

    /**
     * A use with the rotation last sent may have been the tick's only flying packet (an idle tick): the target, walking
     * 1 block towards the attacker, may have taken its next interpolation step there or only with the next tick.
     */
    @Test
    void targetMayHaveMovedATickAfterAnIdleUse() {
        assertEquals(3.04375D + 2.0D / 3.0D, approach(false), 1.0e-5D);
        assertEquals(3.04375D + 1.0D / 3.0D, approach(true), 1.0e-5D);
    }

    private double approach(boolean use) {
        start(769, 139, 0);
        ctx.serverEntityRelativeMove(now++, TARGET, -32, 0, 0, true);
        sync();
        tick();
        if (use) {
            ctx.clientUseRotation(now++, 0, 64, 0, -90F, 0F, true);
            ctx.clientBlockPlace(now++, 255);
        }
        return attack().minRayDistance;
    }

    /**
     * A 1.21 client that skips idle ticks may send more attacks before its next flying packet than one tick holds
     * (sixteen): the rest are judged when they arrive, in any direction (UNAIMED, ReachB), never dropped.
     */
    @Test
    void attacksBeyondASpanAreJudgedOnArrival() {
        start(767, false, 107, 0);
        CombatChecks checks = new CombatChecks(CheckConfig::defaults, v -> { });
        ctx.addAttackListener(checks);
        for (int i = 0; i < 20; i++) {
            ctx.clientSwing(now++);
            ctx.clientAttack(now++, TARGET);
        }
        assertEquals(4, results.size());
        for (AttackResult r : results) {
            assertEquals(AttackResult.Status.UNAIMED, r.status);
            assertEquals(3.04375D - 2.0E-4D - AttackGeometry.REACH_SLACK, r.minPointDistance, 1.0e-6D);
        }
        assertEquals(4, ctx.unaimedAttacks());
        assertEquals(0, ctx.droppedAttacks());
        assertEquals(4, checks.failedAttacks(CheckType.REACH_B));
        tick();
        assertEquals(20, results.size());
        assertEquals(AttackResult.Status.OK, results.get(19).status);
    }

    @Test
    void attacksBeyondASpanWithinReachPass() {
        start(767, false, 96, 0);
        CombatChecks checks = new CombatChecks(CheckConfig::defaults, v -> { });
        ctx.addAttackListener(checks);
        for (int i = 0; i < 20; i++) {
            ctx.clientSwing(now++);
            ctx.clientAttack(now++, TARGET);
        }
        tick();
        assertEquals(20, results.size());
        assertEquals(4, ctx.unaimedAttacks());
        assertEquals(0, checks.failedAttacks(CheckType.REACH_A) + checks.failedAttacks(CheckType.REACH_B)
                + checks.failedAttacks(CheckType.HITBOX_A));
    }

    /** A client that ends every tick with a flying packet holds sixteen attacks a tick; the rest are dropped. */
    @Test
    void attacksBeyondATickOfAnExactClientAreDropped() {
        start(47, 96, 0);
        for (int i = 0; i < 20; i++) {
            ctx.clientSwing(now++);
            ctx.clientAttack(now++, TARGET);
        }
        assertEquals(0, results.size());
        tick();
        assertEquals(16, results.size());
        assertEquals(4, ctx.droppedAttacks());
        assertEquals(0, ctx.unaimedAttacks());
    }
}
