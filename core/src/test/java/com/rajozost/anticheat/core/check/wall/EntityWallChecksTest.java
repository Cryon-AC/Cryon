package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WallB end to end: the player at (0.5, 64, 0.5) looks along +x at a target at (3.5, 64, 0.5); another player stands
 * between them at {@link #COVER} (1.75, 64, 0.5) unless moved.
 */
class EntityWallChecksTest {

    private static final long MS = 1_000_000L;
    private static final int TARGET = 7;
    private static final int COVER = 8;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private CheckConfig config = CheckConfig.defaults();
    private final Set<Integer> unreliable = new HashSet<>();
    private boolean mobNearEye;
    private final EntityWallChecks checks = new EntityWallChecks(() -> config, raised::add, new CameraWatch(),
            new EntityWallChecks.Occluders() {
                @Override
                public boolean unreliable(int entityId) {
                    return unreliable.contains(entityId);
                }

                @Override
                public boolean otherEntityNearEye() {
                    return mobNearEye;
                }
            });
    private long now;
    private short nextTransaction = -1;
    private float yaw = -90F;
    private float pitch;

    EntityWallChecksTest() {
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.serverJoinGame(now, 1);
        ctx.serverPlayerPosLook(now, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(now += MS, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.serverSpawnPlayer(now, TARGET, 112, 64 * 32, 16);
        ctx.serverSpawnPlayer(now, COVER, 56, 64 * 32, 16);
        roundTrip();
        for (int i = 0; i < 5; i++) {
            tick();
        }
    }

    /** A transaction written now and answered: the client has processed everything sent before it. */
    private void roundTrip() {
        short id = nextTransaction--;
        ctx.serverTransaction(now += MS, 0, id, false);
        ctx.clientTransaction(now += MS, 0, id, true);
    }

    private void tick() {
        ctx.clientFlying(now += 50 * MS, true, 0.5, 64, 0.5, true, yaw, pitch, true);
    }

    /** Turns to look at (x, z) at pitch 0 and holds it for two ticks. */
    private void lookAt(double x, double z) {
        yaw = (float) -Math.toDegrees(Math.atan2(x - 0.5, z - 0.5));
        tick();
        tick();
    }

    private boolean raisedFor(CheckType type) {
        for (Violation v : raised) {
            if (v.check == type) {
                return true;
            }
        }
        return false;
    }

    private void attack(int target) {
        ctx.clientSwing(now += MS);
        ctx.clientAttack(now += MS, target);
        tick();
    }

    private void moveCover(double x, double z) {
        moveCover(x, 64.0D, z);
    }

    /** Moves the cover with a teleport the client has certainly processed, then lets it settle. */
    private void moveCover(double x, double y, double z) {
        ctx.serverEntityTeleport(now, COVER, (int) Math.round(x * 32), (int) Math.round(y * 32),
                (int) Math.round(z * 32), true);
        roundTrip();
        for (int i = 0; i < 5; i++) {
            tick();
        }
    }

    @Test
    void attackThroughAnotherPlayerFails() {
        attack(TARGET);
        attack(TARGET);
        assertEquals(2, checks.judged());
        assertEquals(2, checks.failures());
        assertTrue(raised.get(0).detail.contains("through player #8"), raised.get(0).detail);
        assertTrue(raised.get(1).confirmed);
        assertEquals(CheckType.WALL_B, raised.get(0).check);
    }

    @Test
    void hittingThePlayerInFrontPasses() {
        attack(COVER);
        assertTrue(raised.isEmpty());
    }

    @Test
    void coverBesideTheLineOfSightPasses() {
        moveCover(1.75, 1.5);
        attack(TARGET);
        // Not between the eye and the target at all: nothing to judge.
        assertEquals(0, checks.judged());
        assertTrue(raised.isEmpty());
    }

    @Test
    void halfCoveredTargetPasses() {
        // Half a player width to the side: part of the target stays visible.
        moveCover(1.75, 0.2);
        lookAt(3.5, 0.9);
        attack(TARGET);
        assertTrue(raised.isEmpty(), raised.toString());
        // WallE judged it: the look reaches the visible part beside the cover.
        assertEquals(1, checks.aimedJudged());
    }

    @Test
    void aimingThroughTheHalfCoveringPlayerFailsWallE() {
        // As above, but the look runs through the cover's middle: vanilla's mouse-over picks the cover.
        moveCover(1.75, 0.2);
        attack(TARGET);
        attack(TARGET);
        assertEquals(0, checks.failures());
        assertEquals(2, checks.aimedJudged());
        assertEquals(2, checks.aimedFailures());
        assertEquals(CheckType.WALL_E, raised.get(0).check);
        assertTrue(raised.get(0).detail.contains("aimed through player #8"), raised.get(0).detail);
        assertTrue(raised.get(1).confirmed);
    }

    /** A client of {@code protocol} that surely does not sprint (1.13+ could swim otherwise). */
    private static EntityWallChecksTest walking(int protocol) {
        EntityWallChecksTest t = new EntityWallChecksTest();
        t.ctx.clientVersion(t.now, protocol);
        t.ctx.clientEntityAction(t.now += MS, 3);
        t.tick();
        t.ctx.clientEntityAction(t.now += MS, 4);
        t.tick();
        // Answers in every tick: a client that may leave ticks out is then known to have left out none.
        for (int i = 0; i < 5; i++) {
            t.roundTrip();
            t.tick();
        }
        return t;
    }

    /**
     * The cover stands 0.9 higher. A standing eye (1.62) and 1.12's sneaking one (1.54) see only through it to the target;
     * below 1.4 one sees under it. A 1.14+ client without room to stand has such an eye: the blocks around it say so.
     */
    @Test
    void aCoverOnlyALowerPoseSeesUnderIsAProofWithRoomToStand() {
        for (int protocol : new int[]{47, 340, Protocols.V1_14, Protocols.V1_21_11}) {
            for (int pose : new int[]{SwimPose.OWN, SwimPose.CROUCHED, SwimPose.LYING}) {
                aCoverALowerPoseSeesUnder(protocol, pose);
            }
        }
    }

    private static void aCoverALowerPoseSeesUnder(int protocol, int pose) {
        EntityWallChecksTest t = walking(protocol);
        t.moveCover(1.75, 64.90625, 0.5);
        t.attack(TARGET);
        t.attack(TARGET);
        boolean asks = protocol >= Protocols.V1_14;
        assertEquals(asks ? 0 : 2, t.checks.failures(), Protocols.name(protocol));
        assertEquals(asks, t.checks.hasQueued(), Protocols.name(protocol));
        t.checks.drain((x, y, z, maySwim, slack, acked) -> pose);
        t.attack(COVER);
        boolean proof = !asks || pose == SwimPose.OWN;
        assertEquals(proof ? 2 : 0, t.checks.failures(), Protocols.name(protocol));
        // Half in the way, with the look through its middle.
        t = walking(protocol);
        t.moveCover(1.75, 64.90625, protocol == 47 ? 0.2 : 0.28);
        t.pitch = 10F;
        t.attack(TARGET);
        t.attack(TARGET);
        t.checks.drain((x, y, z, maySwim, slack, acked) -> pose);
        t.attack(COVER);
        assertEquals(0, t.checks.failures(), Protocols.name(protocol));
        assertEquals(proof ? 1 : 0, Math.min(1, t.checks.aimedFailures()), Protocols.name(protocol));
    }

    /** On one level every eye looks into the cover: a lower pose changes nothing. */
    @Test
    void aCoverOnTheSameLevelHidesTheTargetFromEveryPose() {
        for (int protocol : new int[]{Protocols.V1_14, Protocols.V1_21_11}) {
            EntityWallChecksTest t = walking(protocol);
            t.moveCover(1.75, 0.5);
            t.attack(TARGET);
            assertEquals(1, t.checks.failures(), Protocols.name(protocol));
        }
    }

    @Test
    void lookingAwayFromTheTargetIsNotWallEs() {
        // No look ray reaches the target: HitboxA's attack.
        moveCover(1.75, 0.2);
        lookAt(3.5, 3.0);
        attack(TARGET);
        assertEquals(0, checks.aimedJudged());
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void wallEOffJudgesNothingAndWallBStillDoes() {
        config = config.with(CheckType.WALL_E, new CheckSettings(false, true, 2.5D, 0.05D, 0.0D));
        moveCover(1.75, 0.2);
        attack(TARGET);
        assertEquals(0, checks.aimedJudged());
        assertEquals(1, checks.judged());
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void wallBOffStillJudgesWallE() {
        config = config.with(CheckType.WALL_B, new CheckSettings(false, true, 2.5D, 0.05D, 0.0D));
        moveCover(1.75, 0.2);
        attack(TARGET);
        assertEquals(0, checks.judged());
        assertEquals(1, checks.aimedFailures());
    }

    @Test
    void coverRightInFrontOfTheTargetFails() {
        // Next to the target the cover is no wider than the target, but it still hides it: the lines converge.
        moveCover(2.6, 0.5);
        attack(TARGET);
        assertEquals(1, checks.failures());
    }

    @Test
    void coverBehindTheTargetPasses() {
        // Overlapping the target from behind: every line enters the target first.
        moveCover(3.9, 0.5);
        attack(TARGET);
        assertEquals(0, checks.eyeInside());
        assertTrue(raised.isEmpty());
    }

    @Test
    void eyeInsideAnotherPlayerIsNotJudged() {
        moveCover(0.7, 0.5);
        attack(TARGET);
        assertEquals(0, checks.judged());
        assertEquals(1, checks.eyeInside());
        assertTrue(raised.isEmpty());
    }

    @Test
    void coverTheClientMayNotHaveYetDoesNotCount() {
        ctx.serverDestroyEntities(now, new int[]{COVER});
        ctx.serverSpawnPlayer(now, COVER, 56, 64 * 32, 16);
        // No transaction answered since the respawn of the cover.
        attack(TARGET);
        assertEquals(0, checks.judged());
        assertTrue(raised.isEmpty());
    }

    @Test
    void destroyedCoverDoesNotCount() {
        ctx.serverDestroyEntities(now, new int[]{COVER});
        attack(TARGET);
        assertTrue(raised.isEmpty());
    }

    @Test
    void deadOrSpectatingCoverDoesNotCount() {
        unreliable.add(COVER);
        attack(TARGET);
        assertEquals(0, checks.judged());
        assertTrue(raised.isEmpty());
    }

    @Test
    void mobNearTheEyeSkipsTheAttack() {
        mobNearEye = true;
        attack(TARGET);
        assertEquals(0, checks.judged());
        assertTrue(raised.isEmpty());
    }

    @Test
    void movingCoverIsJudgedOnlyWhereEveryPositionCovers() {
        // A move the client may or may not have applied in the last tick: the cover is only what both positions
        // share, which no longer hides the whole target.
        ctx.serverEntityRelativeMove(now, COVER, 0, 0, 32, true);
        tick();
        attack(TARGET);
        assertTrue(!raisedFor(CheckType.WALL_B), raised.toString());
        // What both positions share still holds the straight look: WallE.
        assertEquals(1, checks.aimedFailures());
    }

    @Test
    void standingStillAgainstTheCoverIsJudgedOnceThePositionRepeats() {
        // The eye 0.0002 outside the cover's box: inside it with the 0.03 left-out-position slack.
        moveCover(0.90625, 0.5);
        ctx.clientFlying(now += 50 * MS, false, 0, 0, 0, true, -90F, 0F, true);
        ctx.clientSwing(now += MS);
        ctx.clientAttack(now += MS, TARGET);
        ctx.clientFlying(now += 50 * MS, false, 0, 0, 0, true, -90F, 0F, true);
        assertEquals(0, checks.judged());
        // The forced position update repeats the last one exactly: the player stood still.
        tick();
        assertEquals(1, checks.stillHeld());
        assertEquals(1, checks.failures());
    }

    @Test
    void aMovedPlayerAgainstTheCoverIsNotJudged() {
        moveCover(0.90625, 0.5);
        ctx.clientFlying(now += 50 * MS, false, 0, 0, 0, true, -90F, 0F, true);
        ctx.clientSwing(now += MS);
        ctx.clientAttack(now += MS, TARGET);
        ctx.clientFlying(now += 50 * MS, true, 0.49, 64, 0.5, true, -90F, 0F, true);
        assertEquals(0, checks.stillHeld());
        assertEquals(0, checks.failures());
        assertEquals(1, checks.eyeInside());
    }
}
