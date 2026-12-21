package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Attacks while the attacker or the target rides (review 2026-12-21): judged by ReachB on where the vehicles' tracked
 * positions put the riders, instead of being allowed whatever the distance.
 */
class RidingReachTest {

    private static final int SELF = 1;
    private static final int TARGET = 7;
    private static final int HORSE = 20;
    private static final int PIG = 21;
    private static final int OTHER_HORSE = 22;
    private static final int BOAT = 99;
    private static final double GROUND = 64.0D;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<AttackResult.Status> statuses = new ArrayList<>();
    private final List<Integer> verdicts = new ArrayList<>();
    private final List<Double> distances = new ArrayList<>();
    private short nextTx = -1;
    private long t = 1;

    RidingReachTest() {
        ctx.addAttackListener((p, a) -> {
            statuses.add(a.status);
            verdicts.add(HitValidator.verdict(CheckConfig.defaults(), a));
            distances.add(a.minPointDistance);
        });
        ctx.serverJoinGame(0, SELF);
    }

    /** Writes a transaction and has the client answer it, so everything written before is certainly applied. */
    private void sync() {
        short id = nextTx--;
        ctx.serverTransaction(t++, 0, id, false);
        ctx.clientTransaction(t++, 0, id, true);
    }

    private void spawnTarget(double x) {
        ctx.serverSpawnPlayer(t++, TARGET, fixed(x), fixed(GROUND), 0);
    }

    private void spawnMob(int id, int type, double x) {
        ctx.serverSpawnMob(t++, id, type, fixed(x), fixed(GROUND), 0);
    }

    private static int fixed(double blocks) {
        return (int) Math.round(blocks * 32.0D);
    }

    /** A tick on foot at the origin: a flying packet with position, looking along +x. */
    private void footTick() {
        ctx.clientFlying(t++, true, 0, GROUND, 0, true, -90F, 0F, true);
    }

    /** A riding tick: 1.8.9 sends only the look ({@code C05}) and its input. */
    private void ridingTick() {
        ctx.clientFlying(t++, false, 0, 0, 0, true, -90F, 0F, false);
    }

    /** An attack on the target in the next riding tick; returns the arrival bound (excess over 3.0). */
    private double attack(boolean riding) {
        ctx.clientAttack(t++, TARGET);
        double excess = ctx.lastAttackPointExcess();
        if (riding) {
            ridingTick();
        } else {
            footTick();
        }
        return excess;
    }

    /** The attacker stands at the origin, then mounts {@code vehicle}; both certainly applied. */
    private void mount(int vehicle) {
        footTick();
        sync();
        footTick();
        ctx.serverAttachEntity(t++, SELF, vehicle);
        sync();
        ridingTick();
        ridingTick();
    }

    @Test
    void riderOnHorseFarFromTargetIsRefused() {
        // The attacker last reported the origin, then rode its horse to x = 20; the target stands 3.5 blocks further.
        spawnMob(HORSE, 100, 0.0D);
        spawnTarget(23.5D);
        mount(HORSE);
        for (int i = 0; i < 40; i++) {
            ctx.serverEntityRelativeMove(t++, HORSE, 16, 0, 0, true);
            sync();
            ridingTick();
        }
        double excess = attack(true);
        assertEquals(AttackResult.Status.VEHICLE, statuses.get(0));
        assertEquals(HitValidator.REACH, (int) verdicts.get(0), "distance " + distances.get(0));
        assertTrue(excess > 0.0D, "refused at arrival too: " + excess);
    }

    @Test
    void riderOnHorseNextToTargetIsAllowed() {
        // Far from the origin it last reported, but next to the target: the eye rides with the horse.
        spawnMob(HORSE, 100, 0.0D);
        spawnTarget(22.5D);
        mount(HORSE);
        for (int i = 0; i < 40; i++) {
            ctx.serverEntityRelativeMove(t++, HORSE, 16, 0, 0, true);
            sync();
            ridingTick();
        }
        attack(true);
        assertEquals(AttackResult.Status.VEHICLE, statuses.get(0));
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0), "distance " + distances.get(0));
    }

    @Test
    void edgeOfReachFromARearingHorseIsAllowed() {
        // The worst seat: rearing 0.7 forward. Eye up to 0.7 + 3.0 + border + half width from the target's center.
        spawnMob(HORSE, 100, 0.0D);
        spawnTarget(0.7D + 3.0D + 0.1D + 0.3D - 0.01D);
        mount(HORSE);
        attack(true);
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0), "distance " + distances.get(0));
    }

    @Test
    void targetOnPigBeyondReachIsRefused() {
        spawnMob(PIG, 90, 6.0D);
        spawnTarget(30.0D);
        ctx.serverAttachEntity(t++, TARGET, PIG);
        sync();
        footTick();
        attack(false);
        assertEquals(AttackResult.Status.VEHICLE, statuses.get(0));
        assertEquals(HitValidator.REACH, (int) verdicts.get(0), "distance " + distances.get(0));
    }

    @Test
    void targetOnPigWithinReachIsAllowedThoughItsOwnUpdatesAreFarAway() {
        // The target's own position is stale (no updates while it rides): only the pig's counts.
        spawnMob(PIG, 90, 2.5D);
        spawnTarget(30.0D);
        ctx.serverAttachEntity(t++, TARGET, PIG);
        sync();
        footTick();
        attack(false);
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0), "distance " + distances.get(0));
    }

    @Test
    void unprocessedMountKeepsBothPlaces() {
        // The client may not have mounted yet: the target may still stand where its own updates put it.
        spawnMob(PIG, 90, 30.0D);
        spawnTarget(2.5D);
        sync();
        footTick();
        ctx.serverAttachEntity(t++, TARGET, PIG);
        attack(false);
        assertEquals(AttackResult.Status.VEHICLE, statuses.get(0));
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0), "distance " + distances.get(0));
        // Once processed, only the pig's place remains.
        sync();
        footTick();
        attack(false);
        assertEquals(HitValidator.REACH, (int) verdicts.get(1), "distance " + distances.get(1));
    }

    @Test
    void attackerMountingKeepsTheFootEyeUntilProcessed() {
        spawnMob(HORSE, 100, 30.0D);
        spawnTarget(3.0D);
        footTick();
        sync();
        footTick();
        ctx.serverAttachEntity(t++, SELF, HORSE);
        attack(false);
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0), "distance " + distances.get(0));
        sync();
        ridingTick();
        attack(true);
        assertEquals(HitValidator.REACH, (int) verdicts.get(1), "distance " + distances.get(1));
    }

    @Test
    void dismountedRiderIsJudgedOnItsVehicleTopUntilItsUpdatesCatchUp() {
        // The target mounted far from here (its own position stays there) and rode the horse next to the attacker.
        spawnMob(OTHER_HORSE, 100, 40.0D);
        spawnTarget(40.0D);
        ctx.serverAttachEntity(t++, TARGET, OTHER_HORSE);
        sync();
        footTick();
        for (int i = 0; i < 38; i++) {
            ctx.serverEntityRelativeMove(t++, OTHER_HORSE, -32, 0, 0, true);
            sync();
            footTick();
        }
        for (int i = 0; i < 3; i++) {
            sync();
            footTick();
        }
        // Dismount: the client puts it on the horse's top (x = 2.0, y = 65.6) until its teleport is interpolated.
        ctx.serverAttachEntity(t++, TARGET, -1);
        sync();
        footTick();
        attack(false);
        assertEquals(AttackResult.Status.DEGRADED, statuses.get(0));
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0), "distance " + distances.get(0));
        ctx.serverEntityTeleport(t++, TARGET, fixed(2.0D), fixed(GROUND), 0, true);
        for (int i = 0; i < 8; i++) {
            sync();
            footTick();
            attack(false);
            assertEquals(HitValidator.ALLOW, (int) verdicts.get(verdicts.size() - 1),
                    "tick " + i + " " + statuses.get(statuses.size() - 1) + " distance "
                            + distances.get(distances.size() - 1));
        }
    }

    @Test
    void untrackedVehicleIsNotJudged() {
        // A vehicle the model does not track: nothing bounds the rider.
        spawnTarget(10.0D);
        mount(BOAT);
        double excess = attack(true);
        assertEquals(AttackResult.Status.VEHICLE, statuses.get(0));
        assertTrue(Double.isNaN(excess));
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0));
    }

    @Test
    void otherReleasesAreNotJudged() {
        // Only 1.8's seats are modelled.
        ctx.clientVersion(0, 5);
        spawnMob(HORSE, 100, 0.0D);
        spawnTarget(10.0D);
        mount(HORSE);
        attack(true);
        assertTrue(Double.isNaN(distances.get(0)));
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0));
    }

    @Test
    void seatOffsetsFollowTheVehicle() {
        RidingReach reach = new RidingReach(ctx, ctx.self(), ctx.entities(), ctx.mobs(), new AttackGeometry());
        assertTrue(reach.seat(-1));
        assertTrue(reach.seat(90));
        assertTrue(reach.seat(100));
        assertTrue(!reach.seat(93), "a chicken seats its rider its own way");
        assertTrue(!reach.seat(55), "untracked mob type");
    }
}
