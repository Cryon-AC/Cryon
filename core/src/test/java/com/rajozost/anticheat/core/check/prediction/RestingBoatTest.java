package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/** A modern server's client among boats at rest: it walks into them, jumps onto them and is pushed by them. */
class RestingBoatTest {

    private enum Cheat { NONE, WALKS_THROUGH, HOVERS }

    private static final int TICKS = 1200;
    private static final int KNOWN = 20;
    private static final double HALF = 0.6875D;
    private static final double HEIGHT = 0.5625D;
    private static final double REACH = 0.2D;
    /** Their places; the player turns back to the middle of them. */
    private static final double[][] BOATS = {{3.0D, 0.0D, 0.5D}, {-2.0D, 0.0D, 0.7D}, {0.5D, 0.0D, 3.1D},
        {0.3D, 0.0D, -2.3D}, {2.6D, 0.0D, 2.4D}};

    private final ClientHasteTest.World world = new ClientHasteTest.World();
    private final List<String> failures = new ArrayList<>();
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A) {
            failures.add(v.detail);
        }
    });
    private final PlayerContext ctx = new PlayerContext(new UUID(0, 1), "t");
    private int pushed;
    private int stood;
    private int cheated;

    private void walk(int protocol, long seed, Cheat cheat) {
        ctx.serverVersion(0L, protocol);
        ctx.clientVersion(0L, protocol);
        ctx.addListeners(checks);
        ctx.addTickListener((pc, n) -> checks.drain(world));
        ctx.clientTickEnd(0L);
        ctx.clientInput(0L, InputKeys.STATE);
        ctx.serverJoinGame(0L, 1);
        Random r = new Random(seed);
        PlayerPhysics p = new PlayerPhysics();
        p.x = 0.5D;
        p.z = 0.5D;
        p.onGround = true;
        long nanos = 1_000_000_000L;
        short id = -1;
        BoxList solids = new BoxList();
        for (int k = 0; k < BOATS.length; k++) {
            double[] b = BOATS[k];
            ctx.serverEntitySpawn(nanos, 10 + k, ConnectionEvents.SPAWN_OTHER, b[0], b[1], b[2]);
            ctx.serverEntityBody(nanos, 10 + k, b[0], b[1], b[2], HALF + 0.21D, HEIGHT);
            ctx.serverEntityBoat(nanos, 10 + k, HALF);
            solids.add(b[0] - HALF, b[1], b[2] - HALF, b[0] + HALF, b[1] + HEIGHT, b[2] + HALF);
        }
        BlockStates blocks = new ModernBlocks().of(world, protocol, 0);
        BlockStates with = (BlockStates) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {BlockStates.class}, (self, method, arguments) -> method.getName().equals("solids")
                        ? solids : method.invoke(blocks, arguments));
        for (int i = 0; i < TICKS; i++) {
            ctx.serverTransaction(nanos, 0, id, false);
            ctx.clientTransaction(nanos + 1L, 0, id--, true);
            if (i % 8 == 0) {
                p.yaw = Math.abs(p.x) > 4.0D || Math.abs(p.z) > 4.0D
                        ? (float) Math.toDegrees(Math.atan2(p.x, -p.z)) : r.nextInt(360);
            }
            boolean moves = i >= KNOWN;
            boolean jump = moves && i / 40 % 2 == 1;
            ctx.clientInput(nanos + 2L, (moves ? InputKeys.FORWARD : 0) | (jump ? InputKeys.JUMP : 0));
            double beforeX = p.x;
            double beforeY = p.y;
            double beforeZ = p.z;
            boolean through = cheat == Cheat.WALKS_THROUGH && beside(p.x, p.y, p.z);
            if (cheat == Cheat.HOVERS && !p.onGround && beside(p.x, p.y, p.z)) {
                p.motionY = 0.0784D;
                cheated++;
            }
            p.tick(through ? blocks : with, moves ? 1 : 0, 0, jump, false);
            cheated += through && inside(p.x, p.y, p.z) && !inside(beforeX, beforeY, beforeZ) ? 1 : 0;
            stood += p.onGround && p.y == HEIGHT ? 1 : 0;
            nanos += 50_000_000L;
            boolean moved = Math.abs(p.x - beforeX) + Math.abs(p.y - beforeY) + Math.abs(p.z - beforeZ) > 4.0e-4D;
            ctx.clientFlying(nanos, moved, p.x, p.y, p.z, true, p.yaw, 0.0F, p.onGround);
            ctx.clientTickDone(nanos + 1L);
            for (double[] b : BOATS) {
                push(p, b);
            }
        }
    }

    private static boolean beside(double x, double y, double z) {
        for (double[] b : BOATS) {
            if (Math.abs(x - b[0]) < 2.0D && Math.abs(z - b[2]) < 2.0D && y < 1.5D) {
                return true;
            }
        }
        return false;
    }

    private static boolean inside(double x, double y, double z) {
        for (double[] b : BOATS) {
            if (Math.abs(x - b[0]) < HALF + 0.29D && Math.abs(z - b[2]) < HALF + 0.29D && y < HEIGHT - 0.01D) {
                return true;
            }
        }
        return false;
    }

    /** {@code AbstractBoat.tick}, after the player's: whoever stands no higher than it, and as near. */
    private void push(PlayerPhysics p, double[] boat) {
        double dx = p.x - boat[0];
        double dz = p.z - boat[2];
        double d = Math.max(Math.abs(dx), Math.abs(dz));
        if (d >= HALF + REACH + 0.3D || d < 0.01F || p.y > boat[1]) {
            return;
        }
        double root = Math.sqrt(d);
        double by = Math.min(1.0D, 1.0D / root) / root * 0.05F;
        p.motionX += dx * by;
        p.motionZ += dz * by;
        pushed++;
    }

    @Test
    void isJudgedAndNotFlagged() {
        for (int protocol : new int[] {Protocols.V1_21_4, Protocols.V1_21_11}) {
            for (long seed = 1; seed <= 4; seed++) {
                RestingBoatTest t = new RestingBoatTest();
                t.walk(protocol, seed, Cheat.NONE);
                String met = "pushed " + t.pushed + " stood " + t.stood + " judged "
                        + t.checks.judged();
                assertTrue(t.failures.isEmpty(), t.failures.size() + " " + met + "\n" + String.join("\n", t.failures));
                assertTrue(t.pushed > TICKS / 60 && t.stood > TICKS / 60, met);
                assertTrue(t.checks.judged() > (TICKS - KNOWN) * 0.9D, met);
            }
        }
    }

    @Test
    void whoWalksThroughOrHoversThereIsCaught() {
        for (Cheat cheat : new Cheat[] {Cheat.WALKS_THROUGH, Cheat.HOVERS}) {
            RestingBoatTest t = new RestingBoatTest();
            t.walk(Protocols.V1_21_11, 1L, cheat);
            assertTrue(t.cheated > 5 && t.failures.size() >= t.cheated / 2, cheat + " " + t.cheated + " times, "
                    + t.failures.size() + " failed, judged " + t.checks.judged());
        }
    }
}
