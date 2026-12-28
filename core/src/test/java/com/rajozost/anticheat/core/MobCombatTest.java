package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Hits on mobs are judged with the mob's 1.8.9 box by listeners that accept mobs, and stay unknown to the rest. */
class MobCombatTest {

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Integer> verdicts = new ArrayList<>();
    private final List<Double> rays = new ArrayList<>();
    private final List<Boolean> mobFlags = new ArrayList<>();
    private final List<AttackResult.Status> others = new ArrayList<>();
    private final CheckConfig cfg = CheckConfig.defaults();
    private short nextTx = -1;

    MobCombatTest() {
        ctx.addAttackListener(new AttackListener() {
            @Override
            public void onAttack(PlayerContext player, AttackResult a) {
                verdicts.add(a.status == AttackResult.Status.OK ? HitValidator.verdict(cfg, a) : -2);
                rays.add(a.minRayDistance);
                mobFlags.add(a.mob);
            }

            @Override
            public boolean acceptsMobs() {
                return true;
            }
        });
        ctx.addAttackListener((p, a) -> others.add(a.status));
        ctx.serverJoinGame(0, 1);
    }

    private void sync(long t) {
        short id = nextTx--;
        ctx.serverTransaction(t, 0, id, false);
        ctx.clientTransaction(t, 0, id, true);
    }

    /** Mob of {@code type} with its feet at x = {@code blocks}; the attacker at the origin looks along +x. */
    private void attack(int type, double blocks, float pitch) {
        ctx.serverSpawnMob(10, 7, type, (int) Math.round(blocks * 32), 64 * 32, 0);
        sync(11);
        ctx.clientFlying(12, true, 0, 64, 0, true, -90F, pitch, true);
        sync(13);
        ctx.clientFlying(14, true, 0, 64, 0, true, -90F, pitch, true);
        ctx.clientSwing(15);
        ctx.clientAttack(15, 7);
        ctx.clientFlying(16, false, 0, 0, 0, true, -90F, pitch, true);
    }

    @Test
    void zombieWithinReachConnects() {
        attack(54, 3.3, 0F);
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0));
        assertTrue(mobFlags.get(0));
        // 3.3 is sent as 106/32 = 3.3125; half width 0.3 + border 0.1.
        assertEquals(2.9125, rays.get(0), 1e-5);
        assertEquals(AttackResult.Status.UNKNOWN_TARGET, others.get(0), "listeners that do not judge mobs");
    }

    @Test
    void zombieBeyondReachIsRefused() {
        attack(54, 3.5, 0F);
        assertEquals(HitValidator.REACH, (int) verdicts.get(0));
        assertEquals(3.1, rays.get(0), 1e-5);
    }

    @Test
    void wideMobUsesItsOwnBox() {
        // Spider: half width 0.7 + border 0.1, so a spider 3.6 away is within reach (a player's box would be 3.2 away);
        // the look 20 degrees down enters its top at 2.97.
        attack(52, 3.6, 20F);
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0));
        assertTrue(rays.get(0) < 3.0, "ray " + rays.get(0));
    }

    @Test
    void lowMobIsMissedAboveIt() {
        // Silverfish 0.3 high: a level look at eye height passes far above it.
        attack(60, 2.0, 0F);
        assertEquals(HitValidator.HITBOX, (int) verdicts.get(0));
    }

    /** A skeleton 3.4375 away, hit after {@code update} (if any) and one more tick; the box's side in the way. */
    private double skeletonRay(int protocol, Runnable update) {
        ctx.clientVersion(0, protocol);
        ctx.serverSpawnMob(10, 7, 51, 110, 64 * 32, 0);
        sync(11);
        ctx.clientFlying(12, true, 0, 64, 0, true, -90F, 0F, true);
        update.run();
        sync(13);
        ctx.clientFlying(14, true, 0, 64, 0, true, -90F, 0F, true);
        ctx.clientSwing(15);
        ctx.clientAttack(15, 7);
        ctx.clientFlying(16, false, 0, 0, 0, true, -90F, 0F, true);
        return 110 / 32.0 - 0.1 - rays.get(0);
    }

    /** A wither skeleton grows on the client's first tick from the box's corner, not around its position. */
    @Test
    void skeletonReachesFurtherUntilItsFirstUpdate() {
        assertEquals(0.42, skeletonRay(47, () -> { }), 1e-5);
    }

    @Test
    void skeletonsBoxIsAroundItAfterAMove() {
        assertEquals(0.36, skeletonRay(47, () -> ctx.serverEntityRelativeMove(12, 7, 0, 0, 0, true)), 1e-5);
    }

    @Test
    void skeletonsBoxIsAroundItAfterATurn() {
        assertEquals(0.36, skeletonRay(47, () -> ctx.serverEntityRotation(12, 7, true)), 1e-5);
    }

    /** Hits a zombie 3.5 away (3.1 by the server's path) two ticks after an {@code S12} towards the attacker. */
    private int knockedZombie(int protocol, int velocityX) {
        ctx.clientVersion(0, protocol);
        ctx.serverSpawnMob(10, 7, 54, 112, 64 * 32, 0);
        ctx.serverEntityRotation(10, 7, true);
        long t = 11;
        for (int i = 0; i < 12; i++) {
            sync(t++);
            ctx.clientFlying(t++, true, 0, 64, 0, true, -90F, 0F, true);
        }
        ctx.serverEntityVelocity(t++, 7, velocityX, 0, 0);
        for (int i = 0; i < 2; i++) {
            sync(t++);
            ctx.clientFlying(t++, true, 0, 64, 0, true, -90F, 0F, true);
        }
        ctx.clientSwing(t);
        ctx.clientAttack(t, 7);
        ctx.clientFlying(t + 1, false, 0, 0, 0, true, -90F, 0F, true);
        return verdicts.get(0);
    }

    /** A 1.7 client moves the mob by its motion before any update shows it; a 1.8 one waits for the update. */
    @Test
    void mobMovesByItsOwnMotionOn17Only() {
        assertEquals(HitValidator.ALLOW, knockedZombie(5, -1600));
        verdicts.clear();
        assertEquals(HitValidator.REACH, knockedZombie(47, -1600));
    }

    @Test
    void standingMobIsJudgedAsStrictlyOn17() {
        assertEquals(HitValidator.REACH, knockedZombie(5, 0));
    }

    /** Knocked away from the attacker, it comes no nearer. */
    @Test
    void mobKnockedAwayIsNoNearerOn17() {
        assertEquals(HitValidator.REACH, knockedZombie(5, 1600));
    }

    /** Hits a slime of {@code size} 110/32 away, which the server moved before or not; false if it is unknown. */
    private boolean slime(int protocol, int size, boolean moves) {
        ctx.clientVersion(0, protocol);
        ctx.serverSpawnMob(10, 7, 55, 110, 63 * 32, 0);
        ctx.serverSlimeSize(10, 7, size);
        sync(11);
        ctx.clientFlying(12, true, 0, 64, 0, true, -90F, 0F, true);
        if (moves) {
            ctx.serverEntityRelativeMove(12, 7, 0, 0, 0, true);
        }
        sync(13);
        ctx.clientFlying(14, true, 0, 64, 0, true, -90F, 0F, true);
        ctx.clientSwing(15);
        ctx.clientAttack(15, 7);
        ctx.clientFlying(16, false, 0, 0, 0, true, -90F, 0F, true);
        return verdicts.get(0) != -2;
    }

    @Test
    void slimeHasTheBoxOfItsSize() {
        assertTrue(slime(47, 8, true));
        assertEquals(4.08 / 2, 110 / 32.0 - 0.1 - rays.get(0), 1e-5);
        assertTrue(mobFlags.get(0));
    }

    @Test
    void slimeGrowsFromItsCornerAtTheSpawn() {
        assertTrue(slime(47, 8, false));
        // The eye is inside a box that reaches 3.78: distance 0.
        assertEquals(0.0, rays.get(0), 1e-5);
    }

    @Test
    void slimeOf17ClientsMovesAsItGetsItsSize() {
        assertEquals(2.4 / 2, slimeReach(5, false), 1e-6);
        // From the middle of a box of size 1 or 4 in the constructor, to be on x and z.
        assertTrue(ctx.mobs().get(7).maxRadius() > 0.6, "" + ctx.mobs().get(7).maxRadius());
        assertEquals(2.4 / 2, slimeReach(5, true), 1e-6);
    }

    /** Its spawn packet's motion comes before its size. */
    @Test
    void slimeOf17ClientsMovesByItsSpawnMotion() {
        ctx.clientVersion(0, 5);
        ctx.serverSpawnMob(10, 7, 55, 110, 63 * 32, 0);
        ctx.serverSlimeSize(10, 7, 4);
        ctx.serverSpawnMob(10, 8, 55, 110, 63 * 32, 0);
        ctx.serverEntityVelocity(10, 8, 0, 4000, 0);
        ctx.serverSlimeSize(10, 8, 4);
        sync(11);
        ctx.clientFlying(12, true, 0, 64, 0, true, -90F, 0F, true);
        ctx.clientFlying(14, true, 0, 64, 0, true, -90F, 0F, true);
        double still = ctx.mobs().get(7).maxRadius();
        double hops = ctx.mobs().get(8).maxRadius();
        assertTrue(hops > still + 0.05, still + ", " + hops);
    }

    /** How far a slime of size 4 reaches from its position as it is hit. */
    private double slimeReach(int protocol, boolean moves) {
        verdicts.clear();
        assertTrue(slime(protocol, 4, moves), "known on " + protocol);
        return ctx.mobs().get(7).halfWidth();
    }

    @Test
    void slimeHasTheBoxOfTheClientsRelease() {
        assertEquals(2.04 / 2, slimeReach(340, true), 1e-6);
        assertEquals(2.0808 / 2, slimeReach(765, true), 1e-6);
        assertEquals(2.08 / 2, slimeReach(774, true), 1e-6);
    }

    /** Up to 1.14 the box keeps its lowest corner at the spawn, 0.3 (1.14: 1.02) from the position; newer are around it. */
    @Test
    void slimeGrowsFromItsCornerOnOldClientsOnly() {
        assertEquals(2.04 - 0.3, slimeReach(340, false), 1e-6);
        assertEquals(2.0808 - 1.02, slimeReach(498, false), 1e-6);
        assertEquals(2.0808 / 2, slimeReach(573, false), 1e-6);
        assertEquals(2.08 / 2, slimeReach(774, false), 1e-6);
    }

    /** How far a mob of {@code type} reaches from its position once it was a baby or grown and {@code then} not. */
    private double babyReach(int protocol, int type, boolean baby, boolean then, boolean moves) {
        ctx.clientVersion(0, protocol);
        ctx.serverSpawnMob(10, 7, type, 110, 64 * 32, 0);
        ctx.serverMobBaby(10, 7, baby);
        ctx.serverEntityRelativeMove(10, 7, 0, 0, 0, true);
        long t = 11;
        for (int i = 0; i < 6; i++) {
            sync(t++);
            ctx.clientFlying(t++, true, 0, 64, 0, true, -90F, 0F, true);
        }
        if (then != baby) {
            ctx.serverMobBaby(t++, 7, then);
        }
        if (moves) {
            ctx.serverEntityRelativeMove(t++, 7, 0, 0, 0, true);
        }
        for (int i = 0; i < 6; i++) {
            sync(t++);
            ctx.clientFlying(t++, true, 0, 64, 0, true, -90F, 0F, true);
        }
        return ctx.mobs().get(7).halfWidth();
    }

    @Test
    void babyHasTheBoxOfTheClientsRelease() {
        for (int protocol : new int[]{5, 47, 340, 754, 774, 775, 778}) {
            assertEquals(0.9 / 4, babyReach(protocol, 92, true, true, false), 1e-6, "cow on " + protocol);
            double zombie = protocol <= 47 ? 0.6 / 2 : protocol < 775 ? 0.6 / 4 : 0.49 / 2;
            assertEquals(zombie, babyReach(protocol, 54, true, true, false), 1e-6, "zombie on " + protocol);
        }
        assertEquals(0.99, height(775, 54), 1e-6);
        assertEquals(0.98, height(778, 54), 1e-6);
        assertEquals(1.95 / 2, height(774, 54), 1e-6);
    }

    private double height(int protocol, int type) {
        babyReach(protocol, type, true, true, false);
        return ctx.mobs().get(7).height();
    }

    /** Up to 1.16.5 a baby that grows up keeps the box's lowest corner until its next update; newer are around it. */
    @Test
    void babyGrowsFromItsCornerOnOldClientsOnly() {
        for (int protocol : new int[]{47, 340, 754}) {
            assertEquals(0.9 - 0.225, babyReach(protocol, 92, true, false, false), 1e-6, "still on " + protocol);
            assertEquals(0.45, babyReach(protocol, 92, true, false, true), 1e-6, "moved on " + protocol);
        }
        assertEquals(0.45, babyReach(774, 92, true, false, false), 1e-6);
        assertEquals(0.45, babyReach(5, 92, true, false, false), 1e-6); // a 1.7 client moves the cow instead
    }

    @Test
    void untrackedTypeIsUnknown() {
        attack(55, 5.0, 0F); // A slime of unknown size (older traces).
        assertEquals(-2, (int) verdicts.get(0));
        assertFalse(mobFlags.get(0));
    }

    /** An end crystal (2 x 2) seen by a 1.9+ client, which has no pick border; {@code yaw} -90 looks along +x. */
    private void attackCrystal(double blocks, float yaw, boolean moved) {
        ctx.clientVersion(0, 774);
        ctx.clientTickEnd(0);
        ctx.serverSpawnObject(10, 7, ConnectionEvents.OBJECT_ENDER_CRYSTAL, (int) Math.round(blocks * 32), 64 * 32,
                0, 0, 0, 0);
        if (moved) {
            ctx.serverEntityTeleport(10, 7, (int) Math.round(blocks * 32) + 8, 64 * 32, 0, false);
        }
        sync(11);
        ctx.clientFlying(12, true, 0, 64, 0, true, yaw, 0F, true);
        sync(13);
        ctx.clientFlying(14, true, 0, 64, 0, true, yaw, 0F, true);
        ctx.clientAttack(15, 7);
        ctx.clientSwing(15);
        ctx.clientFlying(16, false, 0, 0, 0, true, yaw, 0F, true);
    }

    @Test
    void endCrystalWithinReachConnects() {
        attackCrystal(3.9, -90F, false);
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0));
        assertTrue(mobFlags.get(0));
        // 3.9 is sent as 125/32 = 3.90625; half width 1.0, no border; less the item pick's 0.1F.
        assertEquals(2.90625 - 0.1F, rays.get(0), 1e-5);
    }

    @Test
    void endCrystalBeyondReachIsRefused() {
        attackCrystal(4.2, -90F, false);
        assertEquals(HitValidator.REACH, (int) verdicts.get(0));
    }

    @Test
    void lookBesideTheCrystalMisses() {
        // Its near face is 1.5 away and 1 wide to either side: 45 degrees passes it.
        attackCrystal(2.5, -45F, false);
        assertEquals(HitValidator.HITBOX, (int) verdicts.get(0));
    }

    @Test
    void movedCrystalIsUnknown() {
        attackCrystal(6.0, -90F, true);
        assertEquals(-2, (int) verdicts.get(0));
    }

    /** Nothing changes for a 1.8.9 client: its crystals stay unknown targets. */
    @Test
    void crystalsOf18ClientsAreNotTracked() {
        ctx.serverSpawnObject(10, 7, ConnectionEvents.OBJECT_ENDER_CRYSTAL, 6 * 32, 64 * 32, 0, 0, 0, 0);
        assertEquals(0, ctx.mobs().size());
    }

    /** 1.9+ clients see the same mobs with their own release's boxes, and pick them without the 0.1 border. */
    @Test
    void newerClientsAreJudgedOnTheirOwnBoxes() {
        ctx.clientVersion(1, 340);
        attack(54, 3.5, 0F);
        assertTrue(mobFlags.get(0));
        assertEquals(HitValidator.REACH, (int) verdicts.get(0));
        // 3.5 less the half width 0.3 and the 0.03 a tick without a flying packet may have moved.
        assertEquals(3.17, rays.get(0), 1e-5);
    }
}
