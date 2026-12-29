package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.core.self.InputKeys;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

/** A modern server's client in a close fight: another player walks into it and pushes it, tick after tick. */
class PushedByOthersTest {

    private static final int TICKS = 1200;

    private final ClientHasteTest.World world = new ClientHasteTest.World();
    private final List<String> failures = new ArrayList<>();
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A) {
            failures.add(v.detail);
        }
    });
    private final PlayerContext ctx = new PlayerContext(new UUID(0, 1), "t");
    private int pushed;

    /** {@code farther}: a cheat goes so much farther in each tick in which it is pushed. */
    private void fight(int protocol, long seed, double farther) {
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
        double otherX = 1.5D;
        double otherZ = 0.5D;
        long nanos = 1_000_000_000L;
        short id = -1;
        ctx.clientInput(nanos, InputKeys.FORWARD);
        ctx.serverEntitySpawn(nanos, 2, -1, otherX, 0.0D, otherZ);
        for (int i = 0; i < TICKS; i++) {
            ctx.serverTransaction(nanos, 0, id, false);
            ctx.clientTransaction(nanos + 1L, 0, id--, true);
            if (i % 6 == 0) {
                p.yaw = r.nextInt(360);
                otherX = Math.round((p.x + r.nextDouble() - 0.5D) * 32.0D) / 32.0D;
                otherZ = Math.round((p.z + r.nextDouble() - 0.5D) * 32.0D) / 32.0D;
                ctx.serverEntityPosition(nanos + 2L, 2, otherX, 0.0D, otherZ, true, true);
                ctx.serverTransaction(nanos + 3L, 0, id, false);
                ctx.clientTransaction(nanos + 4L, 0, id--, true);
            }
            double beforeX = p.x;
            double beforeZ = p.z;
            // It is there three ticks later; until then it is on its way, and does not push here.
            if (i % 6 > 2) {
                push(p, otherX, otherZ, farther);
            }
            p.tick(new ModernBlocks().of(world, protocol, 0), 1, 0, false, false);
            nanos += 50_000_000L;
            boolean moved = Math.hypot(p.x - beforeX, p.z - beforeZ) > 2.0e-4D;
            ctx.clientFlying(nanos, moved, p.x, p.y, p.z, true, p.yaw, 0.0F, p.onGround);
            ctx.clientTickDone(nanos + 1L);
        }
    }

    private void push(PlayerPhysics p, double x, double z, double farther) {
        double dx = p.x - x;
        double dz = p.z - z;
        double d = Math.max(Math.abs(dx), Math.abs(dz));
        if (d >= 0.6D || d < 0.01F) {
            return;
        }
        double root = Math.sqrt(d);
        double by = Math.min(1.0D, 1.0D / root) / root * 0.05F;
        p.motionX += dx * by + Math.copySign(farther, p.motionX);
        p.motionZ += dz * by;
        pushed++;
    }

    @Test
    void isJudgedAndNotFlagged() {
        for (int protocol : new int[] {Protocols.V1_21_4, Protocols.V1_21_11}) {
            for (long seed = 1; seed <= 4; seed++) {
                PushedByOthersTest t = new PushedByOthersTest();
                t.fight(protocol, seed, 0.0D);
                assertTrue(t.failures.isEmpty(), String.join("\n", t.failures));
                assertTrue(t.pushed > TICKS / 6, "pushed " + t.pushed + " judged " + t.checks.judged());
                assertTrue(t.checks.judged() > TICKS * 0.9D, "judged " + t.checks.judged());
            }
        }
    }

    @Test
    void whoGoesFartherIsCaught() {
        fight(Protocols.V1_21_11, 1L, 0.1D);
        assertTrue(failures.size() > pushed / 2, failures.size() + " of " + pushed + " judged " + checks.judged());
    }
}
