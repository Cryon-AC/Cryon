package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** KillAuraJ on hand-written packet sequences of right clicks on a player, and the hit point rule on its own. */
class InteractAutoBlockTest {

    private static final int TARGET = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;
    private short nextTransaction = -1;

    InteractAutoBlockTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverTransaction(2, 0, nextTransaction, false);
        ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
        ctx.clientTransaction(3, 0, nextTransaction--, true);
        tick();
        tick();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, -90F, 0F, true);
    }

    /** What Minecraft.rightClickMouse sends for a player under the crosshair, hit on its west face. */
    private void rightClick() {
        ctx.clientInteractEntity(t++, TARGET, true, -0.4F, 1.4F, 0.05F);
        ctx.clientInteractEntity(t++, TARGET, false, Float.NaN, Float.NaN, Float.NaN);
    }

    private void block() {
        ctx.traceItemUse(t++, ConnectionEvents.USE_BLOCK);
        ctx.clientBlockPlace(t++, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    private void release() {
        ctx.clientDigging(t++, ConnectionEvents.DIG_RELEASE_USE_ITEM);
    }

    private void attack() {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, TARGET);
    }

    private long failures() {
        return checks.failures(CheckType.KILLAURA_J);
    }

    @Test
    void vanillaBlockHitsWithRightClicksOnThePlayerPass() {
        for (int i = 0; i < 50; i++) {
            attack();
            rightClick();
            block();       // the right click's own C08: a sword starts blocking
            tick();
            tick();
            release();     // the release tick drops every click
            tick();
        }
        assertEquals(0, failures(), raised.toString());
        assertEquals(50, checks.judged(CheckType.KILLAURA_J));
        assertEquals(0, checks.failures(CheckType.KILLAURA_E), raised.toString());
    }

    @Test
    void keepAliveAnsweredBetweenTheTwoPacketsPasses() {
        // The client answers keep-alives from its network thread, so one can land between INTERACT_AT and INTERACT.
        ctx.serverKeepAlive(t++, 42L);
        ctx.clientInteractEntity(t++, TARGET, true, -0.4F, 1.4F, 0.05F);
        ctx.clientKeepAlive(t++, 42L);
        ctx.clientInteractEntity(t++, TARGET, false, Float.NaN, Float.NaN, Float.NaN);
        tick();
        assertEquals(0, failures(), raised.toString());
    }

    @Test
    void twoRightClicksInOneTickPass() {
        // Two use-key presses in one tick: the second rightClickMouse runs after the first started blocking.
        rightClick();
        block();
        rightClick();
        block();
        tick();
        assertEquals(0, failures(), raised.toString());
        assertEquals(2, checks.judged(CheckType.KILLAURA_J));
    }

    @Test
    void shrunkBoxOfADyingOrSleepingPlayerPasses() {
        ctx.clientInteractEntity(t++, TARGET, true, 0.2F, 0.1F, -0.05F);
        ctx.clientInteractEntity(t++, TARGET, false, Float.NaN, Float.NaN, Float.NaN);
        tick();
        ctx.clientInteractEntity(t++, TARGET, true, 0.1F, 0.3F, 0.1F);
        ctx.clientInteractEntity(t++, TARGET, false, Float.NaN, Float.NaN, Float.NaN);
        tick();
        assertEquals(0, failures(), raised.toString());
    }

    @Test
    void absolutePositionAsHitPointFails() {
        // LiquidBounce-style interact AutoBlock: C02(target, target.positionVector).
        ctx.clientInteractEntity(t++, TARGET, true, 2.5F, 64F, 0.5F);
        ctx.clientInteractEntity(t++, TARGET, false, Float.NaN, Float.NaN, Float.NaN);
        block();
        tick();
        assertEquals(1, failures());
        assertTrue(raised.get(0).detail.contains("not on its hitbox"), raised.get(0).detail);
    }

    @Test
    void hitPointInsideTheBoxFails() {
        ctx.clientInteractEntity(t++, TARGET, true, 0F, 0F, 0F);
        ctx.clientInteractEntity(t++, TARGET, false, Float.NaN, Float.NaN, Float.NaN);
        tick();
        ctx.clientInteractEntity(t++, TARGET, true, 0F, 1.62F, 0F);
        ctx.clientInteractEntity(t++, TARGET, false, Float.NaN, Float.NaN, Float.NaN);
        tick();
        assertEquals(2, failures());
    }

    @Test
    void interactAloneFails() {
        ctx.clientInteractEntity(t++, TARGET, false, Float.NaN, Float.NaN, Float.NaN);
        block();
        tick();
        assertEquals(1, failures());
        assertTrue(raised.get(0).detail.contains("without INTERACT_AT"), raised.get(0).detail);
    }

    @Test
    void interactAtAloneFails() {
        ctx.clientInteractEntity(t++, TARGET, true, -0.4F, 1.4F, 0.05F);
        block();
        tick();
        ctx.clientInteractEntity(t++, TARGET, true, -0.4F, 1.4F, 0.05F);
        tick();
        assertEquals(2, failures());
        assertTrue(raised.get(0).detail.contains("without INTERACT directly after"), raised.get(0).detail);
    }

    /** ViaBackwards drops an older client's INTERACT on a 26.1+ server, whose packet has it all. */
    @Test
    void interactAtIsAllA26ServerGets() {
        assertEquals(0, interactAtAlone(Protocols.V1_21_11, Protocols.V26_1));
        assertEquals(0, interactAtAlone(Protocols.V26_4, Protocols.V26_4));
        assertEquals(1, interactAtAlone(Protocols.V1_21_11, Protocols.V1_21_11));
    }

    private static long interactAtAlone(int client, int server) {
        InteractAutoBlockTest t = new InteractAutoBlockTest();
        t.ctx.serverVersion(t.t++, server);
        t.ctx.clientVersion(t.t++, client);
        t.ctx.clientInteractEntity(t.t++, TARGET, true, -0.3F, 1.4F, 0.05F);
        t.tick();
        return t.failures();
    }

    @Test
    void packetBetweenTheTwoFailsOnce() {
        ctx.clientInteractEntity(t++, TARGET, true, -0.4F, 1.4F, 0.05F);
        ctx.clientSwing(t++);
        ctx.clientInteractEntity(t++, TARGET, false, Float.NaN, Float.NaN, Float.NaN);
        tick();
        assertEquals(1, failures(), raised.toString());
    }

    @Test
    void rightClickWhileBlockingFails() {
        block();
        tick();
        rightClick();
        tick();
        assertEquals(1, failures());
        assertTrue(raised.get(0).detail.contains("while blocking"), raised.get(0).detail);
    }

    @Test
    void rightClickInTheTickOfAReleaseFails() {
        block();
        tick();
        release();
        rightClick();
        block();
        tick();
        block();
        tick();
        rightClick();   // release after the click, same tick
        release();
        tick();
        assertEquals(2, failures(), raised.toString());
    }

    @Test
    void entitiesThatAreNotTrackedPlayersAreOnlyHeldToThePacketPair() {
        // A villager or armor stand: its box is unknown, and an armor stand's interactAt may end the click.
        ctx.clientInteractEntity(t++, 99, true, 0F, 0.9F, 0F);
        ctx.clientInteractEntity(t++, 99, false, Float.NaN, Float.NaN, Float.NaN);
        tick();
        ctx.clientInteractEntity(t++, 99, true, 0F, 0.9F, 0F);
        tick();
        assertEquals(0, failures(), raised.toString());
        ctx.clientInteractEntity(t++, 99, false, Float.NaN, Float.NaN, Float.NaN);
        tick();
        assertEquals(1, failures());
    }

    @Test
    void vanillaHitPointsAreOnTheBox() {
        // calculateIntercept of random rays with a player's expanded box, as EntityRenderer.getMouseOver does it, at
        // any coordinates; the client sends (float) (hit - position).
        Random r = new Random(5);
        int checked = 0;
        for (int n = 0; n < 200_000; n++) {
            double scale = r.nextBoolean() ? 100 : 29_000_000;
            double px = (r.nextDouble() - 0.5) * scale;
            double py = r.nextDouble() * 250;
            double pz = (r.nextDouble() - 0.5) * scale;
            boolean shrunk = r.nextInt(10) == 0;
            float w = shrunk ? 0.2F : 0.6F;
            float h = shrunk ? 0.2F : 1.8F;
            float half = w / 2.0F;
            double border = 0.1F;
            double[] box = {px - half - border, py - border, pz - half - border,
                px + half + border, py + h + border, pz + half + border};
            // Eye within 3.5 blocks (sometimes inside the box), looking at a random point of the box.
            boolean inside = r.nextInt(20) == 0;
            double ex = inside ? px + (r.nextDouble() - 0.5) * w : px + (r.nextDouble() - 0.5) * 7;
            double ey = inside ? py + r.nextDouble() * h : py + r.nextDouble() * 4 - 1;
            double ez = inside ? pz + (r.nextDouble() - 0.5) * w : pz + (r.nextDouble() - 0.5) * 7;
            double tx = box[0] + r.nextDouble() * (box[3] - box[0]);
            double ty = box[1] + r.nextDouble() * (box[4] - box[1]);
            double tz = box[2] + r.nextDouble() * (box[5] - box[2]);
            double dx = tx - ex;
            double dy = ty - ey;
            double dz = tz - ez;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (len < 1e-6) {
                continue;
            }
            double bx = ex + dx / len * 4.5;
            double by = ey + dy / len * 4.5;
            double bz = ez + dz / len * 4.5;
            double[] hit = intercept(box, ex, ey, ez, bx, by, bz);
            if (hit == null) {
                continue;
            }
            float fx = (float) (hit[0] - px);
            float fy = (float) (hit[1] - py);
            float fz = (float) (hit[2] - pz);
            assertFalse(InteractVector.madeUp(Protocols.V1_8, fx, fy, fz, 0.0D, false), fx + " " + fy + " " + fz + " shrunk " + shrunk);
            checked++;
        }
        assertTrue(checked > 150_000, "checked " + checked);
        // 2026-12-20: only made-up points are KillAuraJ's; outside the box is a bigger or moved box (HitboxD, ReachD).
        assertTrue(InteractVector.madeUp(Protocols.V1_8, 0F, 0F, 0F, 0.0D, false), "the target's position");
        assertTrue(InteractVector.madeUp(Protocols.V1_8, 0F, 1.62F, 0F, 0.0D, false), "the eye point");
        assertTrue(InteractVector.madeUp(Protocols.V1_8, Float.NaN, 1F, 0.4F, 0.0D, false));
        assertTrue(InteractVector.madeUp(Protocols.V1_8, 3.5F, 1F, 0F, 0.0D, false), "farther out than any box reaches");
        assertFalse(InteractVector.madeUp(Protocols.V1_8, 0.5F, 1F, 0F, 0.0D, false), "a box grown or moved 0.1");
        assertFalse(InteractVector.madeUp(Protocols.V1_8, 0.54F, 1.2F, -0.1F, 0.0D, false), "Drip Lite reach 3.14: the box moved 0.14 closer");
        assertFalse(InteractVector.madeUp(Protocols.V1_8, 0F, 1.62F, 0.1F, 0.0D, true), "the eye inside a box moved towards it");
        assertTrue(InteractVector.madeUp(Protocols.V1_8, Float.NaN, 1F, 0.4F, 0.0D, true));
    }

    /** {@code AxisAlignedBB.calculateIntercept} of 1.8.9 in doubles: the closest face point between a and b. */
    private static double[] intercept(double[] box, double ax, double ay, double az, double bx, double by,
                                      double bz) {
        double[] best = null;
        double bestSq = 0;
        for (int axis = 0; axis < 3; axis++) {
            for (int side = 0; side < 2; side++) {
                double plane = box[axis + 3 * side];
                double[] a = {ax, ay, az};
                double[] b = {bx, by, bz};
                double d = b[axis] - a[axis];
                if (d * d < 1.0E-7D) {
                    continue;
                }
                double f = (plane - a[axis]) / d;
                if (f < 0 || f > 1) {
                    continue;
                }
                double[] p = {a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f, a[2] + (b[2] - a[2]) * f};
                boolean in = true;
                for (int o = 0; o < 3; o++) {
                    if (o != axis && (p[o] < box[o] || p[o] > box[o + 3])) {
                        in = false;
                    }
                }
                if (!in) {
                    continue;
                }
                double sq = (p[0] - ax) * (p[0] - ax) + (p[1] - ay) * (p[1] - ay) + (p[2] - az) * (p[2] - az);
                if (best == null || sq < bestSq) {
                    best = p;
                    bestSq = sq;
                }
            }
        }
        return best;
    }
}
