package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.SwimPose;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WallB and WallE with paintings and item frames in front of the target. The random fights pick with the clients' own
 * rule and their own boxes ({@link Shown}, from the decompiled 1.7.10, 1.8.9 and 1.9.4-1.21.11), written apart from
 * the check's.
 */
class HangingCoverTest {

    private static final long MS = 1_000_000L;
    private static final int TARGET = 7;
    private static final int HUNG = 20;
    private static final int WEST = 1;
    private static final int[][] SIZES = {{0, 0}, {1, 1}, {2, 1}, {1, 2}, {2, 2}, {4, 2}, {4, 3}, {4, 4}};

    /** One player at (0.5, 64, 0.5) and its target. */
    private static final class Fight {
        final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        final List<Violation> raised = new ArrayList<>();
        final EntityWallChecks checks = new EntityWallChecks(CheckConfig::defaults, raised::add);
        long now;
        short transaction = -1;
        float yaw = -90.0F;
        float pitch;

        Fight(int protocol, double targetX, double targetZ) {
            if (protocol != 47) {
                ctx.clientVersion(now, protocol);
            }
            ctx.addListeners(checks);
            ctx.serverJoinGame(now, 1);
            ctx.serverPlayerPosLook(now, 0.5, 64, 0.5, -90F, 0F, 0);
            ctx.clientFlying(now += MS, true, 0.5, 64, 0.5, true, -90F, 0F, false);
            ctx.serverSpawnPlayer(now, TARGET, (int) Math.round(targetX * 32), 64 * 32, (int) Math.round(targetZ * 32));
            // Surely not sprinting: a 1.13+ client could swim otherwise.
            ctx.clientEntityAction(now += MS, 3);
            tick(1);
            ctx.clientEntityAction(now += MS, 4);
            tick(5);
        }

        void roundTrip() {
            short id = transaction--;
            ctx.serverTransaction(now += MS, 0, id, false);
            ctx.clientTransaction(now += MS, 0, id, true);
        }

        void tick(int count) {
            for (int i = 0; i < count; i++) {
                // Answers in every tick: a client that may leave ticks out is then known to have left out none.
                roundTrip();
                ctx.clientFlying(now += 50 * MS, true, 0.5, 64, 0.5, true, yaw, pitch, true);
            }
        }

        void hang(int id, int width, int height, int x, int y, int z, int facing) {
            ctx.serverSpawnHanging(now += MS, id, width, height, x, y, z, facing);
        }

        void attack() {
            ctx.clientSwing(now += MS);
            ctx.clientAttack(now += MS, TARGET);
            ctx.clientFlying(now += 50 * MS, true, 0.5, 64, 0.5, true, yaw, pitch, true);
        }
    }

    /** A painting two wide and two high at x 2.97 to 3.03, over a doorway: the target stands behind it. */
    private static Fight doorway(int protocol) {
        Fight f = new Fight(protocol, 3.0, 0.5);
        f.hang(HUNG, 2, 2, 1, 64, 0, WEST);
        f.roundTrip();
        f.tick(1);
        return f;
    }

    @ParameterizedTest
    @ValueSource(ints = {5, 47, 110, 340, 754, 767})
    void anAuraThroughAPaintingFails(int protocol) {
        Fight f = doorway(protocol);
        f.attack();
        f.attack();
        assertEquals(2, f.raised.size(), f.raised.toString());
        assertTrue(f.raised.get(0).detail.contains("through painting #" + HUNG), f.raised.toString());
        assertTrue(f.raised.get(1).confirmed);
    }

    @Test
    void anAuraThroughAnItemFrameFailsWallE() {
        Fight f = new Fight(47, 3.0, 0.5);
        f.hang(HUNG, 0, 0, 1, 65, 0, WEST);
        f.roundTrip();
        f.tick(1);
        f.attack();
        assertEquals(1, f.raised.size(), f.raised.toString());
        assertEquals(CheckType.WALL_E, f.raised.get(0).check);
        assertTrue(f.raised.get(0).detail.contains("aimed through item frame #" + HUNG), f.raised.toString());
    }

    @Test
    void aimingPastThePaintingPasses() {
        Fight f = new Fight(47, 3.0, 0.5);
        // It hides the target's feet only.
        f.hang(HUNG, 1, 1, 1, 64, 0, WEST);
        f.roundTrip();
        f.tick(1);
        f.attack();
        assertEquals(1, f.checks.judged());
        assertTrue(f.raised.isEmpty(), f.raised.toString());
    }

    @Test
    void aPaintingTheClientMayNotHaveYetIsNoCover() {
        Fight f = new Fight(47, 3.0, 0.5);
        f.hang(HUNG, 2, 2, 1, 64, 0, WEST);
        f.attack();
        assertTrue(f.raised.isEmpty(), f.raised.toString());
    }

    @Test
    void aBrokenPaintingIsNoCoverOnceTheClientMayHaveHeard() {
        Fight f = doorway(47);
        f.roundTrip();
        f.ctx.serverDestroyEntities(f.now += MS, new int[]{HUNG});
        f.attack();
        assertTrue(f.raised.isEmpty(), f.raised.toString());
    }

    /** 1.8.9 loses what hangs in a column that is sent again; a trace's own columns are written after it was hung. */
    @Test
    void aColumnSentAgainTakesThePaintingAway() {
        Fight f = doorway(47);
        f.ctx.traceChunk(f.now, ConnectionEvents.CHUNK_LOAD | ConnectionEvents.CHUNK_ANSWERED, 0, 0);
        f.ctx.traceChunk(f.now, ConnectionEvents.CHUNK_LOAD, 1, 0);
        f.attack();
        assertEquals(1, f.raised.size());
        f.ctx.traceChunk(f.now, ConnectionEvents.CHUNK_LOAD, 0, 0);
        f.attack();
        assertEquals(1, f.raised.size());
        f.hang(HUNG, 2, 2, 1, 64, 0, WEST);
        f.roundTrip();
        f.tick(1);
        f.attack();
        assertEquals(2, f.raised.size());
    }

    @Test
    void aMovedPaintingIsNoCoverAndLeavesTheRestToTheServer() {
        Fight f = doorway(47);
        assertFalse(f.ctx.hangings().partial());
        f.ctx.serverEntityRelativeMove(f.now, HUNG, 0, 0, 0, false);
        f.attack();
        assertTrue(f.raised.isEmpty(), f.raised.toString());
        assertTrue(f.ctx.hangings().partial());
    }

    /** ViaBackwards hangs a painting again when its picture comes behind it: a new one takes its place. */
    @Test
    void aMovedPaintingHungAgainIsACoverAgain() {
        Fight f = doorway(47);
        f.ctx.serverEntityRelativeMove(f.now, HUNG, 0, 0, 0, false);
        f.ctx.serverEntityRelativeMove(f.now, HUNG, 0, 0, 0, false);
        f.hang(HUNG, 2, 2, 1, 65, 0, WEST);
        assertFalse(f.ctx.hangings().partial());
        f.roundTrip();
        f.tick(1);
        f.attack();
        assertEquals(1, f.raised.size(), f.raised.toString());
    }

    /** What a modern server does right after it hung it. */
    @Test
    void aPaintingToldWhereItHangsStaysACoverOnce() {
        Fight f = doorway(47);
        f.ctx.serverEntityTeleport(f.now, HUNG, 63, 65 * 32, 32, false);
        f.attack();
        assertEquals(1, f.raised.size(), f.raised.toString());
        assertFalse(f.ctx.hangings().partial());
        f.ctx.serverEntityTeleport(f.now, HUNG, 63, 65 * 32, 32, false);
        f.attack();
        assertEquals(1, f.raised.size(), f.raised.toString());
        assertTrue(f.ctx.hangings().partial());
    }

    /** The server sends a frame a move of 0 when its item changes: it hangs where it was. */
    @Test
    void anItemFrameWhoseItemChangedStaysACover() {
        Fight f = new Fight(47, 3.0, 0.5);
        f.hang(HUNG, 0, 0, 1, 65, 0, WEST);
        f.roundTrip();
        f.ctx.serverEntityRelativeMove(f.now, HUNG, 0, 0, 0, false);
        f.ctx.serverEntityTeleport(f.now, HUNG, 63, 65 * 32 + 16, 16, false);
        f.tick(1);
        f.attack();
        assertEquals(1, f.raised.size(), f.raised.toString());
        f.ctx.serverEntityTeleport(f.now, HUNG, 64, 65 * 32 + 16, 16, false);
        f.attack();
        assertEquals(1, f.raised.size(), f.raised.toString());
    }

    @Test
    void anUnknownPictureIsNoCover() {
        Fight f = new Fight(47, 3.0, 0.5);
        f.hang(HUNG, -1, -1, 1, 64, 0, WEST);
        f.roundTrip();
        f.tick(1);
        f.attack();
        assertTrue(f.raised.isEmpty(), f.raised.toString());
    }

    /** With the eye in a painting's box 1.8.9 takes whatever else the look meets. */
    @Test
    void anEyeInsideAPaintingIsNotJudged() {
        Fight f = doorway(47);
        f.hang(HUNG + 1, 2, 2, 0, 65, 0, 3);
        f.hang(HUNG + 2, 2, 2, 0, 65, 1, 2);
        f.roundTrip();
        f.ctx.serverPlayerPosLook(f.now, 0.5, 64, 0.5, -90F, 0F, 0);
        f.tick(1);
        assertEquals(0, f.checks.eyeInside());
        // One hung through the middle of the block the player stands in.
        f.hang(HUNG + 3, 4, 4, 0, 64, 0, 0);
        PlayerContext ctx = f.ctx;
        for (int i = 0; i < 3; i++) {
            ctx.clientFlying(f.now += 50 * MS, true, 0.5, 64, 0.05, true, f.yaw, f.pitch, true);
        }
        ctx.clientAttack(f.now += MS, TARGET);
        ctx.clientFlying(f.now += 50 * MS, true, 0.5, 64, 0.05, true, f.yaw, f.pitch, true);
        assertEquals(1, f.checks.eyeInside());
        assertTrue(f.raised.isEmpty(), f.raised.toString());
    }

    @Test
    void aWallOfMapsBeyondTheCapIsLeftToTheServer() {
        Fight f = new Fight(47, 3.0, 0.5);
        for (int i = 0; i < 1024; i++) {
            f.hang(100 + i, 0, 0, i, 70, 5, 0);
        }
        assertFalse(f.ctx.hangings().partial());
        f.hang(5000, 0, 0, 0, 70, 5, 0);
        assertTrue(f.ctx.hangings().partial());
        assertEquals(1024, f.ctx.hangings().size());
        f.ctx.serverRespawn(f.now);
        assertFalse(f.ctx.hangings().partial());
    }

    /** Hung, broken and hung again for an hour: only what the client may still show is kept. */
    @Test
    void brokenOnesAreForgotten() {
        Fight f = new Fight(47, 3.0, 0.5);
        for (int i = 0; i < 5_000; i++) {
            f.hang(100 + i, 1, 1, 3, 70, 5, 0);
            f.ctx.serverDestroyEntities(f.now, new int[]{100 + i});
            f.roundTrip();
        }
        assertTrue(f.ctx.hangings().size() < 100, f.ctx.hangings().size() + " kept");
        assertFalse(f.ctx.hangings().partial());
    }

    // ---- random fights ---------------------------------------------------------------------------------------------

    /** What the client shows: its box with the pick border, as its own code sets it up. */
    private static final class Shown {
        final double[] box;

        Shown(double... box) {
            this.box = box;
        }

        /** {@code EntityHanging.updateBoundingBox} of 1.8.9 (the same numbers up to 1.21.11). */
        static Shown hanging(int protocol, int width, int height, int x, int y, int z, int facing) {
            int pixelsWide = width == 0 ? 12 : width * 16;
            int pixelsHigh = height == 0 ? 12 : height * 16;
            int[] front = {0, -1, 0, 1};
            int frontX = front[facing];
            int frontZ = facing == 0 ? 1 : facing == 2 ? -1 : 0;
            int leftX = facing == 0 ? 1 : facing == 2 ? -1 : 0;
            int leftZ = facing == 1 ? 1 : facing == 3 ? -1 : 0;
            double cx = x + 0.5 - frontX * 0.46875 + (pixelsWide % 32 == 0 ? 0.5 : 0.0) * leftX;
            double cy = y + 0.5 + (pixelsHigh % 32 == 0 ? 0.5 : 0.0);
            double cz = z + 0.5 - frontZ * 0.46875 + (pixelsWide % 32 == 0 ? 0.5 : 0.0) * leftZ;
            double wx = (frontX != 0 ? 1.0 : pixelsWide) / 32.0;
            double wy = pixelsHigh / 32.0;
            double wz = (frontZ != 0 ? 1.0 : pixelsWide) / 32.0;
            double b = protocol > 47 || width == 0 ? 0.0 : 0.1F;
            return new Shown(cx - wx - b, cy - wy - b, cz - wz - b, cx + wx + b, cy + wy + b, cz + wz + b);
        }

        /** {@code EntityHanging.setDirection} of 1.7.10, in the block of the wall (as ViaRewind sends it). */
        static Shown hanging17(int width, int height, int x, int y, int z, int facing) {
            int pixelsWide = width == 0 ? 9 : width * 16;
            int pixelsHigh = height == 0 ? 9 : height * 16;
            x += facing == 1 ? 1 : facing == 3 ? -1 : 0;
            z += facing == 0 ? -1 : facing == 2 ? 1 : 0;
            float wx = pixelsWide;
            float wz = pixelsWide;
            if (facing != 2 && facing != 0) {
                wx = 0.5F;
            } else {
                wz = 0.5F;
            }
            wx /= 32.0F;
            wz /= 32.0F;
            float wy = pixelsHigh / 32.0F;
            float cx = x + 0.5F;
            float cy = y + 0.5F;
            float cz = z + 0.5F;
            float aside = pixelsWide == 32 || pixelsWide == 64 ? 0.5F : 0.0F;
            if (facing == 2) {
                cz -= 0.5625F;
                cx -= aside;
            } else if (facing == 1) {
                cx -= 0.5625F;
                cz += aside;
            } else if (facing == 0) {
                cz += 0.5625F;
                cx += aside;
            } else {
                cx += 0.5625F;
                cz -= aside;
            }
            cy += pixelsHigh == 32 || pixelsHigh == 64 ? 0.5F : 0.0F;
            float less = -0.03125F;
            double b = 0.1F;
            return new Shown(cx - wx - less - b, cy - wy - less - b, cz - wz - less - b, cx + wx + less + b,
                    cy + wy + less + b, cz + wz + less + b);
        }

        /** Where the look enters the box, 0 with the eye in it, or infinity. */
        double entry(double[] eye, double[] look) {
            double in = 0.0;
            double out = Double.POSITIVE_INFINITY;
            for (int a = 0; a < 3; a++) {
                double t0 = (box[a] - eye[a]) / look[a];
                double t1 = (box[a + 3] - eye[a]) / look[a];
                in = Math.max(in, Math.min(t0, t1));
                out = Math.min(out, Math.max(t0, t1));
            }
            return in <= out ? in : Double.POSITIVE_INFINITY;
        }
    }

    /** {@code getMouseOver}'s loop over the entities: the index it picks, or -1. */
    private static int pick(List<Shown> shown, double[] eye, double[] look) {
        int picked = -1;
        double nearest = 4.5;
        for (int i = 0; i < shown.size(); i++) {
            double entry = shown.get(i).entry(eye, look);
            if (entry == 0.0 && nearest >= 0.0) {
                picked = i;
                nearest = 0.0;
            } else if (entry < nearest || nearest == 0.0 && entry < 4.5) {
                picked = i;
                nearest = entry;
            }
        }
        return nearest > 3.0 ? -1 : picked;
    }

    @ParameterizedTest
    @ValueSource(ints = {5, 47, 110, 340, 754, 767})
    void noHitTheClientItselfPickedFails(int protocol) {
        Random r = new Random(590L + protocol);
        int legit = 0;
        int through = 0;
        int caught = 0;
        for (int i = 0; i < 12_000; i++) {
            double angle = r.nextDouble() * Math.PI * 2.0;
            double away = 1.0 + r.nextDouble() * 2.3;
            double targetX = Math.round((0.5 + Math.sin(angle) * away) * 32) / 32.0;
            double targetZ = Math.round((0.5 + Math.cos(angle) * away) * 32) / 32.0;
            Fight f = new Fight(protocol, targetX, targetZ);
            List<Shown> shown = new ArrayList<>();
            double b = protocol > 47 ? 0.0 : 0.1F;
            float half = 0.6F / 2.0F;
            Shown target = new Shown(targetX - half - b, 64 - b, targetZ - half - b, targetX + half + b,
                    64 + (double) 1.8F + b, targetZ + half + b);
            shown.add(target);
            boolean known = true;
            for (int n = 1 + r.nextInt(3); n > 0; n--) {
                int[] size = SIZES[r.nextInt(SIZES.length)];
                int x = r.nextInt(5) - 2;
                int y = 63 + r.nextInt(3);
                int z = r.nextInt(5) - 2;
                int facing = r.nextInt(4);
                f.hang(HUNG + n, size[0], size[1], x, y, z, facing);
                Shown hung = protocol == 5 ? Shown.hanging17(size[0], size[1], x, y, z, facing)
                        : Shown.hanging(protocol, size[0], size[1], x, y, z, facing);
                if (r.nextInt(8) == 0) {
                    // Broken: the client has heard of it.
                    f.ctx.serverDestroyEntities(f.now, new int[]{HUNG + n});
                } else {
                    shown.add(r.nextInt(shown.size() + 1), hung);
                }
            }
            f.roundTrip();
            // Somewhere at the target.
            double aimX = targetX + (r.nextDouble() - 0.5) * 0.9 - 0.5;
            double aimY = r.nextDouble() * 1.9 - 1.62;
            double aimZ = targetZ + (r.nextDouble() - 0.5) * 0.9 - 0.5;
            f.yaw = (float) -Math.toDegrees(Math.atan2(aimX, aimZ));
            f.pitch = (float) -Math.toDegrees(Math.atan2(aimY, Math.hypot(aimX, aimZ)));
            f.tick(3);
            double[] eye = {0.5, 64 + (double) 1.62F, 0.5};
            double yaw = Math.toRadians(f.yaw);
            double pitch = Math.toRadians(f.pitch);
            double[] look = {-Math.sin(yaw) * Math.cos(pitch), -Math.sin(pitch), Math.cos(yaw) * Math.cos(pitch)};
            if (target.entry(eye, look) > 3.0) {
                continue;
            }
            boolean own = pick(shown, eye, look) == shown.indexOf(target);
            f.attack();
            // Room to stand: no lower eye than the packets tell.
            f.checks.drain((x, y, z, maySwim, slack, acked) -> SwimPose.OWN);
            f.tick(1);
            if (own) {
                legit++;
                assertTrue(f.raised.isEmpty(), "trial " + i + ": " + f.raised);
            } else {
                through++;
                caught += f.raised.isEmpty() ? 0 : 1;
            }
        }
        System.out.println("protocol " + protocol + ": " + legit + " own picks, 0 failures; " + through + " through, " + caught
                + " caught");
        assertTrue(legit > 2_000, legit + " own picks");
        assertTrue(caught > through * 4 / 5, caught + " of " + through + " caught");
    }
}
