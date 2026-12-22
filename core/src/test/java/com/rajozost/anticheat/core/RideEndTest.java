package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The end of a ride whose vehicle leaves the client's world: an {@code S13} dismounts its rider on the client
 * ({@code World.removeEntity}) and the 1.8.8 server writes nothing else for it. Before 2026-12-22 the rider counted as
 * riding until its next vehicle or world.
 */
class RideEndTest {

    private static final int SELF = 1;
    private static final int TARGET = 7;
    /** A tracked mob, and a vehicle no model follows (no {@code S0F}). */
    private static final int PIG = 21;
    private static final int BOAT = 99;
    private static final double GROUND = 64.0D;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Integer> verdicts = new ArrayList<>();
    private final List<String> seen = new ArrayList<>();
    private short nextTx = -1;
    private long t = 1;
    /** Where the attacker reports itself. */
    private double x;

    RideEndTest() {
        ctx.addAttackListener((p, a) -> {
            verdicts.add(HitValidator.verdict(CheckConfig.defaults(), a));
            seen.add(a.status + " " + a.minPointDistance);
        });
        ctx.serverJoinGame(0, SELF);
        footTick();
        sync();
    }

    /** Writes a transaction and has the client answer it, so everything written before is certainly applied. */
    private void sync() {
        short id = nextTx--;
        ctx.serverTransaction(t++, 0, id, false);
        ctx.clientTransaction(t++, 0, id, true);
    }

    private static int fixed(double blocks) {
        return (int) Math.round(blocks * 32.0D);
    }

    private void footTick() {
        ctx.clientFlying(t++, true, x, GROUND, 0, true, -90F, 0F, true);
    }

    /** 1.8.9 sends only the look ({@code C05}) while riding. */
    private void ridingTick() {
        ctx.clientFlying(t++, false, 0, 0, 0, true, -90F, 0F, false);
    }

    private void ticks(int ticks) {
        for (int i = 0; i < ticks; i++) {
            sync();
            footTick();
        }
    }

    /** An attack on the target in the next tick: the verdict when it is resolved, and none refused at arrival. */
    private int attack() {
        ctx.clientAttack(t++, TARGET);
        boolean refused = ctx.lastAttackPointExcess() > 0.0D;
        footTick();
        int verdict = verdicts.get(verdicts.size() - 1);
        assertEquals(verdict == HitValidator.REACH, refused, "arrival and tick disagree: " + seen);
        return verdict;
    }

    private void mountSelf(int vehicle) {
        ctx.serverSpawnMob(t++, PIG, 90, fixed(x), fixed(GROUND), 0);
        ctx.serverAttachEntity(t++, SELF, vehicle);
        sync();
        ridingTick();
        ridingTick();
        assertTrue(ctx.selfPossiblyRiding());
    }

    private void vehicleGone(int vehicle) {
        ctx.serverDestroyEntities(t++, new int[]{vehicle});
    }

    @Test
    void theRideEndsWithItsVehicle() {
        for (int vehicle : new int[]{PIG, BOAT}) {
            mountSelf(vehicle);
            vehicleGone(vehicle);
            ridingTick();
            assertTrue(ctx.selfPossiblyRiding(), "the client may not have seen it");
            assertFalse(ctx.selfCertainlyNotRiding());
            sync();
            footTick();
            assertFalse(ctx.selfPossiblyRiding(), "vehicle " + vehicle);
            assertTrue(ctx.selfCertainlyNotRiding());
        }
    }

    /** Checks difference positions: the tick that leads from before the ride to where it ended is still the ride's. */
    @Test
    void theTickThatLeadsOutOfTheRideBelongsToIt() {
        List<Boolean> riding = new ArrayList<>();
        ctx.addTickListener((p, nanos) -> riding.add(p.selfPossiblyRiding()));
        mountSelf(BOAT);
        vehicleGone(BOAT);
        sync();
        riding.clear();
        x = 40.0D;
        footTick();
        footTick();
        assertEquals(Arrays.asList(true, false), riding);
    }

    /**
     * A 1.9+ client sends no flying packet for a tick that changed nothing. A move too far for the tick after such a
     * pause shows there was none, but the way from where it mounted to where it is put off is no move.
     */
    @Test
    void theWayOutOfARideIsNoProofThatNoTickWasSkipped() {
        ctx.clientVersion(t++, 340);
        t = 1_000_000_000L;
        for (int i = 0; i < 20; i++) {
            footTick();
            t += 50_000_000L;
        }
        mountSelf(BOAT);
        vehicleGone(BOAT);
        sync();
        t += 150_000_000L;
        x = 40.0D;
        footTick();
        assertTrue(ctx.skippedBeforeTick() > 0);
    }

    /** The other vehicle's rider keeps riding, and so does the player. */
    @Test
    void onlyTheRidersOfTheVehicleLeave() {
        ctx.serverSpawnPlayer(t++, TARGET, fixed(3), fixed(GROUND), 0);
        ctx.serverAttachEntity(t++, TARGET, PIG + 1);
        mountSelf(PIG);
        vehicleGone(500);
        sync();
        ridingTick();
        assertTrue(ctx.selfPossiblyRiding());
        vehicleGone(PIG);
        sync();
        footTick();
        assertFalse(ctx.selfPossiblyRiding());
        assertTrue(ctx.riding().riding(TARGET));
    }

    /** The player attacks where the ride ended, before its first position there: nothing says where its eye is. */
    @Test
    void theFirstAttackAfterTheRideIsNotJudgedFromBeforeIt() {
        ctx.serverSpawnPlayer(t++, TARGET, fixed(42), fixed(GROUND), 0);
        mountSelf(BOAT);
        vehicleGone(BOAT);
        sync();
        x = 40.0D;
        assertEquals(HitValidator.ALLOW, attack(), seen.toString());
        assertEquals(HitValidator.ALLOW, attack(), seen.toString());
        x = 30.0D;
        footTick();
        assertEquals(HitValidator.REACH, attack(), "judged again from its own positions: " + seen);
    }

    /**
     * A target that rode far away from where it mounted and is put off there. {@code tracked}: on a vehicle the model
     * follows, else on one whose place nothing says; {@code destroyed}: the vehicle is gone, else an {@code S1B}.
     */
    private void targetLeaves(boolean tracked, boolean destroyed) {
        int vehicle = tracked ? PIG : BOAT;
        ctx.serverSpawnPlayer(t++, TARGET, fixed(40), fixed(GROUND), 0);
        if (tracked) {
            ctx.serverSpawnMob(t++, PIG, 90, fixed(40), fixed(GROUND), 0);
        }
        ctx.serverAttachEntity(t++, TARGET, vehicle);
        ticks(2);
        if (tracked) {
            for (int i = 0; i < 38; i++) {
                ctx.serverEntityRelativeMove(t++, PIG, -32, 0, 0, true);
                ticks(1);
            }
            ticks(3);
        }
        if (destroyed) {
            vehicleGone(vehicle);
        } else {
            ctx.serverAttachEntity(t++, TARGET, -1);
        }
    }

    /**
     * The client shows the target on top of the vehicle at x = 2, next to the attacker; its own updates still say
     * x = 40, and the first one after the ride is interpolated from there by a model that does not know better. Hits
     * on it are legitimate all along: before 2026-12-22 those after a boat were ReachB failures at up to 38 blocks.
     */
    @Test
    void hitsRightAfterTheTargetLeavesItsVehicleAreAllowed() {
        for (boolean destroyed : new boolean[]{false, true}) {
            for (boolean tracked : new boolean[]{true, false}) {
                String what = (tracked ? "pig" : "boat") + (destroyed ? " gone" : " left");
                targetLeaves(tracked, destroyed);
                assertEquals(HitValidator.ALLOW, attack(), what + " unprocessed " + seen);
                sync();
                assertEquals(HitValidator.ALLOW, attack(), what + " " + seen);
                assertEquals(HitValidator.ALLOW, attack(), what + " " + seen);
                ctx.serverEntityTeleport(t++, TARGET, fixed(2), fixed(GROUND), 0, true);
                for (int i = 0; i < 10; i++) {
                    if (i % 2 == 1) {
                        ctx.serverEntityRelativeMove(t++, TARGET, 0, 0, 4, true);
                    }
                    sync();
                    assertEquals(HitValidator.ALLOW, attack(), what + " tick " + i + " " + seen);
                }
                ctx.serverDestroyEntities(t++, new int[]{TARGET, PIG});
                ticks(2);
            }
        }
    }

    /** Once its own updates are interpolated it is judged like any other: hits from ten blocks away fail again. */
    @Test
    void aTargetThatLeftItsVehicleIsJudgedAgain() {
        for (boolean destroyed : new boolean[]{false, true}) {
            for (boolean tracked : new boolean[]{true, false}) {
                targetLeaves(tracked, destroyed);
                ctx.serverEntityTeleport(t++, TARGET, fixed(10), fixed(GROUND), 0, true);
                for (int i = 0; i < 12; i++) {
                    ctx.serverEntityRelativeMove(t++, TARGET, 0, 0, i % 2 == 0 ? 4 : -4, true);
                    ticks(2);
                }
                assertEquals(HitValidator.REACH, attack(), (tracked ? "pig" : "boat") + (destroyed ? " gone " : " left ")
                        + seen);
                ctx.serverDestroyEntities(t++, new int[]{TARGET, PIG});
                ticks(2);
            }
        }
    }

    /** A rider that leaves the viewer's range and comes back on foot gets no {@code S1B}. */
    @Test
    void aRiderThatLeftTheWorldComesBackOnFoot() {
        ctx.serverSpawnPlayer(t++, TARGET, fixed(10), fixed(GROUND), 0);
        ctx.serverAttachEntity(t++, TARGET, BOAT);
        ticks(2);
        ctx.serverDestroyEntities(t++, new int[]{BOAT, TARGET});
        ticks(2);
        ctx.serverSpawnPlayer(t++, TARGET, fixed(10), fixed(GROUND), 0);
        ticks(2);
        assertEquals(HitValidator.REACH, attack(), seen.toString());
    }
}
