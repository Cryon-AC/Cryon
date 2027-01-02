package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * InteractB-D for 1.9+ clients: the release's pick (eye heights, rotation, border) against the 1.8.9 one. The player
 * stands at (0.5, 64, 0.5), flying packets every 50 ms (no skipped ticks).
 */
class ModernInteractTest {

    private static final long MS = 1_000_000L;
    private static final int COVER = 8;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final InteractChecks checks = new InteractChecks(CheckConfig::defaults, raised::add);
    private long now;
    private double px = 0.5;
    private double pz = 0.5;
    private double py = 64;
    private float yaw = -90F;
    private float pitch;
    private float sentYaw = -90F;
    private float sentPitch;
    private short nextTransaction = -1;

    private void start(int protocol) {
        ctx.addListeners(checks);
        ctx.clientVersion(now, protocol);
        ctx.serverJoinGame(now, 1);
        ctx.serverPlayerPosLook(now, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(now += MS, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        roundTrip();
        // Not sprinting (1.13+ would otherwise also pick from the swimming eye).
        ctx.clientEntityAction(now += MS, ConnectionEvents.ACTION_STOP_SPRINTING);
        for (int i = 0; i < 80; i++) {
            tick();
        }
    }

    private void roundTrip() {
        short id = nextTransaction--;
        ctx.serverTransaction(now += MS, 0, id, false);
        ctx.clientTransaction(now += MS, 0, id, true);
    }

    /** As every client, a look only when it turned (from 1.17 an equal one may belong to a cancelled use). */
    private void tick() {
        boolean turned = yaw != sentYaw || pitch != sentPitch;
        ctx.clientFlying(now += 50 * MS, true, px, py, pz, turned, yaw, pitch, true);
        sentYaw = yaw;
        sentPitch = pitch;
    }

    /** The main thread's drain (which lower poses had room?) and the client's next tick, which judges what it answered. */
    private void answered() {
        checks.drain(world, now, InteractChecks.NEVER, 1, 1);
        tick();
    }

    /** The floor at y 63, full blocks from {@link #ceiling} up over the player's column, and no lines of sight cut. */
    private final BlockView world = new BlockView() {
        @Override
        public boolean solid(int x, int y, int z, long ackedSequence) {
            return wall && x == 1 && y >= 65;
        }

        @Override
        public int type(int x, int y, int z, long ackedSequence) {
            return y < 64 || x == 0 && z == 0 && y >= ceiling ? 1 : 0;
        }
    };
    private int ceiling = 256;
    private boolean wall;

    private void sneak() {
        ctx.clientEntityAction(now += MS, ConnectionEvents.ACTION_START_SNEAKING);
        for (int i = 0; i < 5; i++) {
            tick();
        }
    }

    private void dig(int x, int y, int z) {
        ctx.clientDigging(now += MS, ConnectionEvents.DIG_START);
        ctx.digTarget(now, x, y, z, 1, 0, 0);
        tick();
    }

    /**
     * Sneaking, a slightly downward look (slope 0.11) east at block (3, 64, 0): from the 1.14+ crouching eye (65.27)
     * the ray enters its west face at 64.995; from 1.8's sneaking eye (65.54) it passes over the block.
     */
    private void crouchedDig() {
        sneak();
        pitch = (float) Math.toDegrees(Math.atan(0.11));
        tick();
        tick();
        dig(3, 64, 0);
        dig(3, 64, 0);
    }

    @Test
    void crouchingEyeOf114Passes() {
        start(Protocols.V1_16);
        crouchedDig();
        assertEquals(2, checks.digsJudged());
        assertTrue(raised.isEmpty(), raised.toString());
    }

    @Test
    void sameDigFrom18EyeFailsD() {
        start(Protocols.V1_8);
        crouchedDig();
        assertEquals(2, checks.failures(CheckType.INTERACT_D));
    }

    @Test
    void sameDigFrom113EyeFailsD() {
        // 1.13 sneaks with 1.54 (the crouching pose came with 1.14).
        start(Protocols.V1_13);
        crouchedDig();
        // Its swimming eye would explain them: judged once the world has said there is room to stand.
        assertEquals(0, checks.failures(CheckType.INTERACT_D));
        answered();
        assertEquals(2, checks.failures(CheckType.INTERACT_D));
    }

    /**
     * The dig was aimed with the previous tick's rotation and the tick's own flying packet looks far away: up to 1.10
     * the pick used that previous (head) yaw, from 1.11 the tick's own rotation, so only the newer client fails.
     */
    private void digThenTurn(int protocol) {
        start(protocol);
        pitch = 40F; // onto the floor block (2, 63, 0), 1.93 ahead
        tick();
        tick();
        ctx.clientDigging(now += MS, ConnectionEvents.DIG_START);
        ctx.digTarget(now, 2, 63, 0, 1, 0, 0);
        float aimed = yaw;
        yaw = aimed + 150F;
        pitch = -40F;
        tick();
        yaw = aimed;
    }

    @Test
    void previousRotationPassesUpTo110() {
        digThenTurn(Protocols.V1_9);
        assertEquals(1, checks.digsJudged());
        assertEquals(0, checks.failures(CheckType.INTERACT_D));
    }

    /** A dig behind the last tick's packet, before an answer: of an idle tick in the same long frame, with its look. */
    @Test
    void aTickThatSharedItsFrameDigsWithTheLastLook() {
        start(Protocols.V1_16);
        pitch = 40F;
        tick();
        tick();
        ctx.clientDigging(now += MS, ConnectionEvents.DIG_START);
        ctx.digTarget(now, 2, 63, 0, 1, 0, 0);
        roundTrip();
        yaw += 150F;
        pitch = -40F;
        tick();
        assertEquals(1, checks.digsJudged());
        assertEquals(0, checks.failures(CheckType.INTERACT_D));
    }

    @Test
    void previousRotationFailsFrom111() {
        digThenTurn(Protocols.V1_11);
        assertEquals(1, checks.failures(CheckType.INTERACT_D));
    }

    /** Digs the floor block ahead with the previous tick's yaw while the tick's own flying packet turns away. */
    private long turningDig(int protocol, float pitchBefore, float pitchNow) {
        start(protocol);
        pitch = pitchBefore;
        tick();
        tick();
        ctx.clientDigging(now += MS, ConnectionEvents.DIG_START);
        ctx.digTarget(now, 2, 63, 0, 1, 0, 0); // 1.93 ahead at a pitch of 40
        yaw += 60F;
        pitch = pitchNow;
        tick();
        assertEquals(1, checks.digsJudged());
        return checks.failures(CheckType.INTERACT_D);
    }

    /**
     * 1.21.11+ with ViaVersion's attack range on the held item: the client first picks 3 blocks along
     * {@code getHeadLookAngle} (the previous tick's yaw, the live pitch) and takes the block it finds there.
     */
    @Test
    void itemPickTakesThePreviousYawFrom12111() {
        assertEquals(0, turningDig(Protocols.V1_21_11, 20F, 40F));
    }

    @Test
    void previousYawFailsBefore12111() {
        assertEquals(1, turningDig(Protocols.V1_21_11 - 1, 20F, 40F));
    }

    @Test
    void itemPickDoesNotTakeThePreviousPitch() {
        assertEquals(1, turningDig(Protocols.V1_21_11, 40F, -20F));
    }

    @Test
    void vanillaDigsPassOnEveryRelease() {
        int[] releases = {Protocols.V1_9, Protocols.V1_11, Protocols.V1_13, Protocols.V1_14, Protocols.V1_16,
                Protocols.V1_18_2, Protocols.V1_20_5, Protocols.V1_21_11};
        for (int protocol : releases) {
            ModernInteractTest t = new ModernInteractTest();
            t.start(protocol);
            int digs = t.randomFloorDigs(protocol, 400);
            assertTrue(digs > 80, "digs " + digs);
            assertEquals(digs, t.checks.digsJudged());
            assertTrue(t.raised.isEmpty(), protocol + ": " + t.raised);
        }
    }

    /** Random looks, sneaking now and then; each tick's pick (its own rotation, the release's eye) digs the floor. */
    private int randomFloorDigs(int protocol, int ticks) {
        Random random = new Random(protocol);
        int digs = 0;
        boolean sneaking = false;
        for (int i = 0; i < ticks; i++) {
            if (random.nextInt(20) == 0) {
                sneaking = !sneaking;
                ctx.clientEntityAction(now += MS, sneaking ? ConnectionEvents.ACTION_START_SNEAKING
                        : ConnectionEvents.ACTION_STOP_SNEAKING);
                tick();
                tick();
            }
            yaw = random.nextFloat() * 360.0F - 180.0F;
            pitch = random.nextFloat() * 180.0F - 90.0F;
            px = random.nextDouble() * 2;
            pz = random.nextDouble() * 2;
            tick();
            // From 1.11 the pick of the next tick uses that tick's rotation: keep it.
            double eye = !sneaking ? (double) 1.62F : Protocols.sneakEyeHeight(protocol);
            Vec3 d = new Vec3();
            LookVector.variant(Protocols.lookFormula(protocol), 0, yaw, pitch, d);
            if (d.y >= 0) {
                continue;
            }
            double t = -eye / d.y;
            if (t > 4.5) {
                continue;
            }
            dig((int) Math.floor(px + d.x * t), 63, (int) Math.floor(pz + d.z * t));
            digs++;
        }
        return digs;
    }

    // ---- InteractB: the 1.9+ pick border is 0 ----

    private void spawnCover(double x, double z) {
        ctx.serverSpawnPlayer(now, COVER, (int) Math.round(x * 32), 64 * 32, (int) Math.round(z * 32));
        roundTrip();
        for (int i = 0; i < 5; i++) {
            tick();
        }
    }

    /**
     * A chest at (4, 64, 0) clicked on its west face near z 0.97; another player at (2.5, 64, 1.15): every line of
     * sight passes through the 0.1 border of its box (1.8's pick takes the player) but beside the box itself.
     */
    private void clickPastCover(int protocol) {
        start(protocol);
        spawnCover(2.5, 1.15);
        double hy = 64.5;
        double hz = 0.97;
        double dx = 4.0 - px;
        double dy = hy - (64 + (double) 1.62F);
        double dz = hz - pz;
        yaw = (float) -Math.toDegrees(Math.atan2(dx, dz));
        pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        tick();
        tick();
        for (int i = 0; i < 2; i++) {
            ctx.clientBlockPlace(now += MS, 4);
            ctx.placeTarget(now, 4, 64, 0, 0, (int) ((float) (hy - 64) * 16.0F) & 0xFF,
                    (int) ((float) hz * 16.0F) & 0xFF);
            tick();
        }
    }

    @Test
    void lineThroughTheBorderFailsBOn18() {
        clickPastCover(Protocols.V1_8);
        assertEquals(2, checks.failures(CheckType.INTERACT_B));
    }

    @Test
    void lineThroughTheBorderPassesBFrom19() {
        clickPastCover(Protocols.V1_11);
        assertEquals(2, checks.playerJudged());
        assertEquals(0, checks.failures(CheckType.INTERACT_B));
    }

    // ---- end crystals as covers (InteractB) ------------------------------------------------------------------------

    /** Clicks the middle of the top of the obsidian at (3, 63, 0), on which crystal #7 stands. */
    private void clickBase() {
        ctx.clientBlockPlace(now += MS, 1);
        ctx.placeTarget(now, 3, 63, 0, 8, 16, 8);
        tick();
        answered();
    }

    private void crystal() {
        ctx.serverSpawnObject(now += MS, 7, ConnectionEvents.OBJECT_ENDER_CRYSTAL, 3 * 32 + 16, 64 * 32, 16, 0, 0, 0);
    }

    /** A crystal aura that places while a crystal stands there on the client. */
    @Test
    void clickOnTheBaseThroughItsCrystalFailsB() {
        start(Protocols.V1_21_11);
        clickBase();
        assertEquals(0, checks.failures(CheckType.INTERACT_B));
        crystal();
        clickBase(); // not surely shown yet
        assertEquals(0, checks.failures(CheckType.INTERACT_B));
        roundTrip();
        clickBase();
        assertEquals(1, checks.failures(CheckType.INTERACT_B));
        assertTrue(raised.get(0).detail.contains("end crystal #7"), raised.toString());
    }

    /** "Crystal optimizer" mods take the crystal out of the client's world at the hit; the next one counts again. */
    @Test
    void crystalTheClientHitIsNoCover() {
        start(Protocols.V1_21_11);
        crystal();
        roundTrip();
        ctx.clientAttack(now += MS, 7);
        ctx.clientSwing(now += MS);
        tick();
        clickBase();
        assertEquals(0, checks.failures(CheckType.INTERACT_B));
        ctx.serverDestroyEntities(now += MS, new int[]{7});
        crystal();
        roundTrip();
        clickBase();
        assertEquals(1, checks.failures(CheckType.INTERACT_B));
    }

    /** Written, but the transaction before it is not answered: the client still has the crystal. */
    @Test
    void destroyNotProcessedYetStillCovers() {
        start(Protocols.V1_21_11);
        crystal();
        roundTrip();
        short before = nextTransaction--;
        ctx.serverTransaction(now += MS, 0, before, false);
        ctx.serverDestroyEntities(now += MS, new int[]{7});
        clickBase();
        assertEquals(1, checks.failures(CheckType.INTERACT_B));
        ctx.clientTransaction(now += MS, 0, before, true);
        clickBase(); // it may be gone now
        roundTrip();
        clickBase();
        assertEquals(1, checks.failures(CheckType.INTERACT_B));
    }

    /** The side of the base is open: the lines to it pass below the crystal's box. */
    @Test
    void sideOfTheBaseIsOpen() {
        start(Protocols.V1_21_11);
        ctx.serverSpawnObject(now += MS, 7, ConnectionEvents.OBJECT_ENDER_CRYSTAL, 3 * 32 + 16, 65 * 32, 16, 0, 0, 0);
        roundTrip();
        ctx.clientBlockPlace(now += MS, 4);
        ctx.placeTarget(now, 3, 64, 0, 0, 2, 8);
        tick();
        assertEquals(1, checks.playerJudged());
        assertEquals(0, checks.failures(CheckType.INTERACT_B));
    }

    /** An eye inside the crystal's box picks the crystal, whatever is behind it. */
    @Test
    void eyeInsideTheCrystalCannotClickABlock() {
        start(Protocols.V1_21_11);
        ctx.serverSpawnObject(now += MS, 7, ConnectionEvents.OBJECT_ENDER_CRYSTAL, 16, 65 * 32, 16, 0, 0, 0);
        roundTrip();
        clickBase();
        assertEquals(1, checks.failures(CheckType.INTERACT_B));
    }

    /** At the edge of the box the eye may be on either side. */
    @Test
    void eyeAtTheCrystalsEdgePasses() {
        start(Protocols.V1_21_11);
        ctx.serverSpawnObject(now += MS, 7, ConnectionEvents.OBJECT_ENDER_CRYSTAL, 16 - 32, 65 * 32, 16, 0, 0, 0);
        roundTrip();
        clickBase();
        assertEquals(0, checks.failures(CheckType.INTERACT_B));
    }

    /** Players and crystals of a 1.8.9 client: no crystal is tracked. */
    @Test
    void crystalOfA18ClientIsNoCover() {
        start(Protocols.V1_8);
        crystal();
        roundTrip();
        clickBase();
        assertEquals(0, checks.playerJudged());
    }

    // ---- 1.9+ under a low block: a lower eye without a packet that says it --------------------------------------------

    /** Digs the block at (3, y, 0), aimed just under its upper edge from {@code eye} over the feet: higher eyes look over it. */
    private void digFrom(double eye, int y) {
        pitch = (float) Math.toDegrees(Math.atan2(py + eye - (y + 0.99), 2.5));
        tick();
        tick();
        dig(3, y, 0);
        answered();
    }

    /**
     * Digs only the crouching (1.27, up to 1.13.2 1.54) or the swimming (0.4) eye explains: the client's own where a block
     * leaves no room for the standing box (1.5 blocks high) or the crouching one either (1 high), a cheat's in the open and
     * for a client without that pose. A 1.13 client that swam in stays down under both.
     */
    @Test
    void digsFromALowerPoseAreJudgedByTheWorld() {
        double lying = (double) 0.4F;
        double crouching = (double) 1.27F;
        double sneaking = SelfState.EYE_HEIGHT_SNEAKING;
        double standing = (double) 1.62F;
        for (int protocol : new int[]{Protocols.V1_9, Protocols.V1_12, Protocols.V1_13, Protocols.V1_14, Protocols.V1_21_11}) {
            for (int[] room : new int[][]{{0, 65}, {1, 66}, {0, 66}, {0, 256}}) {
                for (double eye : new double[]{lying, crouching, sneaking, standing}) {
                    ModernInteractTest test = new ModernInteractTest();
                    test.start(protocol);
                    test.py = 64.0 + 0.5 * room[0];
                    test.ceiling = room[1];
                    for (int i = 0; i < 20; i++) {
                        test.digFrom(eye, 65);
                    }
                    double height = room[1] - test.py;
                    double lowest = height >= 1.8 ? standing : protocol < Protocols.V1_13 ? sneaking
                            : protocol >= Protocols.V1_14 && height >= 1.5 ? crouching : lying;
                    String what = protocol + ", " + height + " high, eye " + eye + ": ";
                    assertEquals(eye >= lowest ? 0 : 20, test.checks.failures(CheckType.INTERACT_D), what + test.raised);
                    assertEquals(0, test.checks.failures(CheckType.INTERACT_C), what + test.raised);
                    assertEquals(eye < lowest, !test.raised.isEmpty(), what + test.raised);
                }
            }
        }
    }

    /** 1.21.11, lying under a block at 65 (true) or a cheat in the open that acts as if it did. */
    private ModernInteractTest lying(boolean roof) {
        start(Protocols.V1_21_11);
        ceiling = roof ? 65 : 256;
        return this;
    }

    private void judged(CheckType type, int failures) {
        for (int i = 0; i < 12; i++) {
            answered();
        }
        assertEquals(failures, checks.failures(type), raised.toString());
        assertEquals(failures > 0, !raised.isEmpty(), raised.toString());
    }

    /** InteractE: the bottom face of a block at 65, below it only from the eye at 64.4. */
    @Test
    void bottomFacesFromBelowOnlyWhenLying() {
        for (boolean roof : new boolean[]{true, false}) {
            ModernInteractTest test = new ModernInteractTest().lying(roof);
            test.pitch = (float) Math.toDegrees(Math.atan2(64.4 - 65.1, 2.5));
            test.tick();
            for (int i = 0; i < 5; i++) {
                test.checks.onRawFields(test.ctx, ConnectionEvents.RAW_DIG, ConnectionEvents.DIG_START, 3, 65, 0, 0, test.now);
                test.dig(3, 65, 0);
            }
            test.answered();
            assertEquals(5, test.checks.facesJudged());
            test.judged(CheckType.INTERACT_E, roof ? 0 : 5);
        }
    }

    /** InteractC: a block whose nearest point is 4.49 from the lying eye and 4.53 from the standing one. */
    @Test
    void reachIsMeasuredFromTheLyingEye() {
        for (boolean roof : new boolean[]{true, false}) {
            ModernInteractTest test = new ModernInteractTest().lying(roof);
            test.px = 0.51;
            test.tick();
            for (int i = 0; i < 5; i++) {
                test.dig(5, 64, 0);
            }
            test.judged(CheckType.INTERACT_C, roof ? 0 : 5);
        }
    }

    /** InteractB: an end crystal around the standing eye covers everything, the lying eye is below it. */
    @Test
    void theLyingEyeLooksUnderACrystal() {
        for (boolean roof : new boolean[]{true, false}) {
            ModernInteractTest test = new ModernInteractTest().lying(roof);
            test.ctx.serverSpawnObject(test.now += MS, 7, ConnectionEvents.OBJECT_ENDER_CRYSTAL, 16, 65 * 32, 16, 0, 0, 0);
            test.roundTrip();
            for (int i = 0; i < 5; i++) {
                test.clickBase();
            }
            test.judged(CheckType.INTERACT_B, roof ? 0 : 5);
        }
    }

    /** InteractA: a wall from 65 up hides the block on the floor behind it from every eye but the lying one. */
    @Test
    void theLyingEyeLooksUnderAWall() {
        for (boolean roof : new boolean[]{true, false}) {
            ModernInteractTest test = new ModernInteractTest().lying(roof);
            test.wall = true;
            for (int i = 0; i < 5; i++) {
                test.digFrom((double) 0.4F, 64);
            }
            test.checks.drain(test.world, test.now + 1000 * MS, InteractChecks.NEVER, 1, 1);
            test.checks.drain(test.world, test.now + 1050 * MS, InteractChecks.NEVER, 1, 1);
            assertFalse(test.checks.hasQueued());
            test.judged(CheckType.INTERACT_A, roof ? 0 : 5);
        }
    }

    /** What nobody answers any more (a world change, a quit) passes; more than sixteen waiting too. */
    @Test
    void clicksNobodyAnswersPass() {
        lying(false);
        for (int i = 0; i < 40; i++) {
            pitch = (float) Math.toDegrees(Math.atan2(64.4 - 65.9, 2.5));
            dig(3, 65, 0);
        }
        checks.clear();
        assertFalse(checks.hasQueued());
        tick();
        assertEquals(0, checks.failures(CheckType.INTERACT_D), raised.toString());
        dig(3, 65, 0);
        answered();
        assertEquals(1, checks.failures(CheckType.INTERACT_D));
    }
}
