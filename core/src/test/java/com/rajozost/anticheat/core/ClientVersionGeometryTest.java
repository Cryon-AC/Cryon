package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.SkippedTicks;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.SwimPose;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The version a client joined with reaches the attack geometry ({@link PlayerContext#clientVersion}): a 1.21.4 client
 * (ViaVersion) is judged on its own box, without 1.8's 0.1 border, from the same packets.
 */
class ClientVersionGeometryTest {

    private static final int TARGET = 7;
    private static final int START_SNEAKING = 0;
    private static final int STOP_SNEAKING = 1;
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
            copy.copyFrom(a);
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
        return attack(-90F);
    }

    /** An attack in a tick that ends turned to {@code yaw}. */
    private AttackResult attack(float yaw) {
        ctx.clientSwing(now++);
        ctx.clientAttack(now++, TARGET);
        ctx.clientFlying(now++, true, 0, 64, 0, true, yaw, 0F, true);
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
        for (int i = 0; i < 21; i++) {
            // A 1.9+ client sends a rotation only when it turned.
            ctx.clientFlying(now++, true, 0, 64, 0, true, i % 2 == 0 ? -90F : -91F, 0F, true);
        }
        assertEquals(3.04375D, attack().minRayDistance, 1.0e-5D);
        now += 200_000_000L;
        assertEquals(3.04375D - 2.0E-4D, attack().minRayDistance, 1.0e-5D);
    }

    /**
     * A client that skips idle ticks is judged like one that ends each tick with a packet while its packets come too
     * close together for a tick without one: the eye is the reported one (1.12.2 leaves out moves up to 0.03) and the
     * rotation that tick's, not the one before it. A gap long enough for a tick brings both back, until the window of
     * packets the timing is judged on ({@code SkippedTicks}) is past it.
     */
    @Test
    void aSpanOfOneTickLeavesNoRoomForASkippedOne() {
        start(340, 107, 0);
        assertTrue(ctx.skipsTicks());
        assertEquals(3.04375D - 0.03D, attack().minRayDistance, 1.0e-5D, "the first packets may all have come late");
        ticks(20);
        assertEquals(3.04375D, attack().minRayDistance, 1.0e-5D);
        assertEquals(Double.POSITIVE_INFINITY, attack(0F).minRayDistance, "turned away from the target");
        tick();

        now += 150_000_000L;
        assertEquals(3.04375D - 0.03D, attack().minRayDistance, 1.0e-5D);
        assertEquals(3.04375D - 0.03D, attack(0F).minRayDistance, 1.0e-5D, "may be the skipped tick's attack");
        ticks(20);
        assertEquals(3.04375D, attack().minRayDistance, 1.0e-5D);
    }

    /**
     * ViaVersion takes a teleport's answer for the movement of the tick after it, so that tick has no flying packet if it
     * moved nothing: a hit in it was aimed as the answer says, and the target is a tick further than the packets tell.
     */
    @Test
    void anAnswerMayHideTheTickAfterIt() {
        start(769, 107, 0);
        assertEquals(Double.POSITIVE_INFINITY, attack(0F).minRayDistance, "turned away in the hit's own tick");
        teleport();
        assertEquals(3.04375D - 2.0E-4D, attack(0F).minRayDistance, 1.0e-5D, "may be the hidden tick's hit");
        assertEquals(1, ctx.spans().tickGap());
        assertEquals(Double.POSITIVE_INFINITY, attack(90F).minRayDistance);
        assertEquals(0, ctx.spans().tickGap());

        ctx.serverEntityRelativeMove(now++, TARGET, 96, 0, 0, true);
        sync();
        teleport();
        tick();
        TrackedPlayer target = ctx.entities().get(TARGET);
        assertEquals(2, target.branchCount(), "one step of three towards the target, or two");
        assertEquals(4.34375D, Math.min(target.branchX(0), target.branchX(1)), 1.0e-9D);
        assertEquals(5.34375D, Math.max(target.branchX(0), target.branchX(1)), 1.0e-9D);
    }

    /** A 1.8 client ends every tick with a packet, the one after an answer too. */
    @Test
    void anAnswerHidesNoTickOfA18Client() {
        start(47, 107, 0);
        ctx.serverEntityRelativeMove(now++, TARGET, 96, 0, 0, true);
        sync();
        teleport();
        tick();
        assertEquals(1, ctx.entities().get(TARGET).branchCount());
        assertEquals(0, ctx.spans().tickGap());
    }

    /** An S08 to where the player stands, facing +x, and its answer. */
    private void teleport() {
        sync();
        ctx.serverPlayerPosLook(now++, 0, 64, 0, -90F, 0F, 0);
        ctx.clientFlying(now++, true, 0, 64, 0, true, -90F, 0F, false);
        sync();
    }

    private void ticks(int count) {
        for (int i = 0; i < count; i++) {
            tick();
        }
    }

    /**
     * A 1.17+ click that ViaVersion cancels (a sword's use while it blocks with a shield) leaves its position-and-look
     * packet before the tick's own, which has the same rotation: one tick, not two. Counted as two, the tick after it
     * that sent nothing was hidden, and an attack made in that tick was judged with the next one's rotation.
     */
    @Test
    void aUsesFlyingPacketHidesNoSkippedTick() {
        start(765, 96, 0);
        for (int i = 0; i < 25; i++) {
            now += SkippedTicks.TICK_NANOS;
            ctx.clientFlying(now, true, 0, 64, 0, true, i % 2 == 0 ? -90F : -91F, 0F, true);
        }
        // The use's packet, then the tick's own a little late.
        now += SkippedTicks.TICK_NANOS;
        long tick = now;
        ctx.clientFlying(now, true, 0, 64, 0, true, -91F, 0F, true);
        now += 35_000_000L;
        ctx.clientFlying(now, true, 0.0D, 64, 0.05D, true, -91F, 0F, true);
        // A tick that attacks and sends no flying packet, then one that turns away.
        now = tick + SkippedTicks.TICK_NANOS;
        ctx.clientAttack(now, TARGET);
        ctx.clientSwing(now);
        now += SkippedTicks.TICK_NANOS;
        ctx.clientFlying(now, false, 0, 0, 0, true, 0F, 0F, true);
        assertEquals(1, results.size());
        assertEquals(2.7D, results.get(0).minRayDistance, 1.0e-2D);
    }

    /**
     * A 1.14+ client that toggles sneaking between its hits: each hit has the eye of the state it last sent, 1.27 or
     * 1.62, never both. The target's feet are 2 blocks up, so the sneaking eye is farther from it.
     */
    @Test
    void theEyeIsTheOneOfTheSneakStateLastSent() {
        start(769, 64, 64);
        ctx.clientEntityAction(now++, STOP_SPRINTING);
        ticks(3);
        double standing = attack().minPointDistance;
        assertEquals(Math.hypot(1.7D, 0.38D), standing, 1.0e-4D);
        double sneaking = Math.hypot(1.7D, 0.73D);
        for (int i = 0; i < 3; i++) {
            // Sent in the tick that made it, after that tick's attack.
            ctx.clientSwing(now++);
            ctx.clientAttack(now++, TARGET);
            ctx.clientEntityAction(now++, START_SNEAKING);
            tick();
            assertEquals(standing, results.get(results.size() - 1).minPointDistance, 1.0e-4D);
            ctx.clientSwing(now++);
            ctx.clientAttack(now++, TARGET);
            ctx.clientEntityAction(now++, STOP_SNEAKING);
            tick();
            assertEquals(sneaking, results.get(results.size() - 1).minPointDistance, 1.0e-4D);
        }
        assertEquals(standing, attack().minPointDistance, 1.0e-4D);
    }

    /** Two attacks of one tick with the sneak change between them: each has its own eye. */
    @Test
    void attacksOfOneTickKeepTheirOwnSneakState() {
        start(769, 64, 64);
        ctx.clientEntityAction(now++, STOP_SPRINTING);
        ticks(3);
        ctx.clientAttack(now++, TARGET);
        ctx.clientSwing(now++);
        ctx.clientEntityAction(now++, START_SNEAKING);
        ctx.clientAttack(now++, TARGET);
        ctx.clientSwing(now++);
        tick();
        assertEquals(2, results.size());
        assertEquals(Math.hypot(1.7D, 0.38D), results.get(0).minPointDistance, 1.0e-4D);
        assertEquals(Math.hypot(1.7D, 0.73D), results.get(1).minPointDistance, 1.0e-4D);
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
        // No packet says a 1.14+ client crouches or lies for want of room: the world does (standUp: there is room).
        AttackResult stood = attack();
        assertEquals(unknown, stood.minPointDistance, 1.0e-9D);
        assertFalse(stood.maySwim);
        stood.standUp(SwimPose.OWN);
        double standing = stood.minPointDistance;
        assertTrue(unknown < standing - 0.5D, unknown + " / " + standing);
        ctx.clientEntityAction(now++, START_SPRINTING);
        tick();
        double swimming = attack().minPointDistance;
        assertTrue(swimming < standing - 0.5D, standing + " -> " + swimming);
        AttackResult hit = results.get(results.size() - 1);
        assertTrue(hit.swimEye);
        assertTrue(hit.maySwim);
        hit.standUp(SwimPose.OWN);
        assertEquals(standing, hit.minPointDistance, 1.0e-9D, "out of water it stood");
    }

    /** A hit the standing eye explains never asks whether the client swam, also when the other eye is nearer. */
    @Test
    void aHitFromTheStandingEyeNeedsNoSwimming() {
        start(769, 80, 0);
        AttackResult hit = attack();
        assertEquals(2.2D, hit.minRayDistance, 1.0e-5D);
        assertFalse(hit.swimEye);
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
        AttackResult over = attack();
        over.standUp(SwimPose.OWN);
        assertEquals(Double.POSITIVE_INFINITY, over.minRayDistance);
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
     * A client that skips idle ticks sends nothing after an attack in one. A teleport it handles in the next tick is
     * answered first: the attack was still aimed from where, and as, the client last reported itself.
     */
    @Test
    void attackInAnIdleTickIsJudgedFromBeforeATeleport() {
        start(340, false, 90, 0);
        ctx.clientAttack(now++, TARGET);
        ctx.clientSwing(now++);
        ctx.serverPlayerPosLook(now++, 50.0D, 64.0D, 50.0D, 90.0F, 0.0F, 0);
        ctx.clientFlying(now++, true, 50.0D, 64.0D, 50.0D, true, 90.0F, 0.0F, false);
        assertEquals(1, ctx.teleportAnswers());
        ctx.clientFlying(now++, true, 50.0D, 64.0D, 50.0D, true, 90.0F, 0.0F, true);
        assertEquals(1, results.size());
        assertEquals(AttackResult.Status.OK, results.get(0).status);
        assertEquals(0.0D, results.get(0).reachExpansion, 1.0e-9D);
        assertTrue(results.get(0).swung);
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
        assertEquals(4, checks.failures(CheckType.REACH_B));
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
        assertEquals(0, checks.failures(CheckType.REACH_A) + checks.failures(CheckType.REACH_B)
                + checks.failures(CheckType.HITBOX_A));
    }

    /** A rider's eye is where its vehicle puts it: an attack judged on arrival has no distance, not an endless one. */
    @Test
    void attacksOfARiderBeyondASpanAreNotJudgedOnReach() {
        start(767, false, 96, 0);
        CombatChecks checks = new CombatChecks(CheckConfig::defaults, v -> { });
        ctx.addAttackListener(checks);
        ctx.serverAttachEntity(now++, ctx.selfEntityId(), 4242);
        for (int i = 0; i < 20; i++) {
            ctx.clientSwing(now++);
            ctx.clientAttack(now++, TARGET);
        }
        assertEquals(4, results.size());
        for (AttackResult r : results) {
            assertEquals(AttackResult.Status.VEHICLE, r.status);
            assertTrue(Double.isNaN(r.minPointDistance));
        }
        assertEquals(0, checks.failures(CheckType.REACH_B));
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
